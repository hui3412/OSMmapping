package net.osmand.plus.update

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.storage.StorageManager
import androidx.annotation.StringRes
import androidx.core.content.IntentCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import net.osmand.PlatformUtil
import net.osmand.osm.io.NetworkUtils
import net.osmand.plus.BuildConfig
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.util.Algorithms
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Looks for a newer version on the update page, gets it and hands it to Android, which asks before it installs. Only plain
 * downloads; nothing about the user or the phone is sent. [UpdateBuilder] does the work with the files.
 */
class AppUpdate private constructor(private val app: OsmandApplication) {

	enum class Step { NONE, CHECKING, AVAILABLE, PREPARING, DOWNLOADING, BUILDING, READY }

	/** [size] is the download. While busy, [done] of [total] is finished. [problem] is what went wrong last time. */
	data class State(val step: Step = Step.NONE, val version: Int = 0, val size: Long = 0, val done: Long = 0,
		val total: Long = 0, val problem: String? = null) {
		val busy get() = step == Step.PREPARING || step == Step.DOWNLOADING || step == Step.BUILDING
	}

	/** Why it stopped, in words for the user. */
	private class Stop(val text: String) : IOException(text)

	private val prefs = app.getSharedPreferences("app_update", Context.MODE_PRIVATE)
	private val folder = folder(app)
	private val parts = File(folder, "parts")
	private val installer get() = app.packageManager.packageInstaller
	private val worker = Executors.newSingleThreadExecutor { Thread(it, "App update") }
	private val listeners = CopyOnWriteArraySet<(State) -> Unit>()

	@Volatile
	var state = State()
		private set

	@Volatile
	private var manifest: UpdateManifest? = null

	@Volatile
	private var cancelled = false
	private var keepParts = false

	@Volatile
	private var connection: HttpURLConnection? = null

	/** Set by the page that opened the installer. It gets Android's question, or null when
	 * there is none. */
	var onQuestion: ((Intent?) -> Unit)? = null

	/** When the update page was last read, or 0. */
	val lastChecked get() = prefs.getLong(CHECKED, 0)

	init {
		worker.execute { guarded { restore() } }
	}

	private fun guarded(action: () -> Unit) {
		try {
			action()
		} catch (e: Exception) {
			log.error("App update", e)
		}
	}

	private fun show(new: State) {
		state = new
		app.runInUIThread { listeners.forEach { it(state) } }
	}

	fun addListener(listener: (State) -> Unit) {
		listeners.add(listener)
	}

	fun removeListener(listener: (State) -> Unit) {
		listeners.remove(listener)
	}

	// Looking for a newer version

	/** Called when Settings opens: once a day, and without a word when it doesn't work. */
	fun checkIfDue() {
		val now = System.currentTimeMillis()
		if (!app.settings.CHECK_FOR_UPDATES.get() || state.busy || state.step == Step.CHECKING) return
		if (now - prefs.getLong(CHECKED, 0) in 0 until DAY || now - prefs.getLong(TRIED, 0) in 0 until HOUR) return
		if (!app.settings.isInternetConnectionAvailable) return
		prefs.edit().putLong(TRIED, now).apply()
		worker.execute {
			guarded {
				if (state.busy) return@guarded
				val found = evaluate(fetchManifest())
				// The user may have started the update meanwhile
				if (!state.busy) show(found)
			}
		}
	}

	fun checkNow() {
		if (state.busy || state.step == Step.CHECKING) return
		val before = state
		show(state.copy(step = Step.CHECKING, problem = null))
		worker.execute {
			try {
				show(evaluate(fetchManifest()))
			} catch (e: Exception) {
				log.error("Cannot check for updates", e)
				show(before.copy(problem = explain(e, R.string.update_no_answer)))
			}
		}
	}

	private fun fetchManifest(): UpdateManifest {
		val text = open("manifest.json", null).use { it.readBytes().toString(Charsets.UTF_8) }
		val result = UpdateManifest.parse(text)
		prefs.edit().putLong(CHECKED, System.currentTimeMillis()).apply()
		return result
	}

	/** What to show for the published version. Remembers it for the next time the app starts. */
	private fun evaluate(found: UpdateManifest): State {
		if (found.versionCode <= BuildConfig.VERSION_CODE) {
			clear()
			return State()
		}
		if (found.packageName != app.packageName || found.certificates != certificates()) {
			clear()
			return State(problem = app.getString(R.string.update_other_key))
		}
		if (readySession(found) != null) {
			manifest = found
			return State(Step.READY, found.versionCode)
		}
		abandonSessions()
		folder.mkdirs()
		// Written in two steps, so that a half-written list is never read
		val temporary = File(folder, "manifest.tmp")
		temporary.writeText(found.text)
		temporary.renameTo(File(folder, MANIFEST))
		prefs.edit().putInt(VERSION, found.versionCode).apply()
		manifest = found
		val size = UpdateBuilder(found, File(app.applicationInfo.sourceDir), parts).use {
			it.deleteOldParts()
			it.match(quick = true)
			it.downloadSize
		}
		return State(Step.AVAILABLE, found.versionCode, size)
	}

	/** After the app was closed. A finished update is still there, an unfinished one carries on from its downloaded parts. */
	private fun restore() {
		val file = File(folder, MANIFEST)
		if (!file.exists()) return clear()
		try {
			show(evaluate(UpdateManifest.parse(file.readText())))
		} catch (e: IOException) {
			log.error("Saved update", e)
			clear()
		}
	}

	private fun clear() {
		manifest = null
		abandonSessions()
		Algorithms.removeAllFiles(folder)
	}

	private fun certificates(): Set<String> {
		@Suppress("DEPRECATION")
		val signatures = if (Build.VERSION.SDK_INT >= 28) {
			val info: PackageInfo = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
			info.signingInfo?.apkContentsSigners
		} else {
			app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNATURES).signatures
		}
		return signatures.orEmpty().map { UpdateBuilder.sha(it.toByteArray()) }.toSet()
	}

	// Getting it

	/** True when the user has to be asked first because the download may cost money. */
	fun isMetered(): Boolean {
		val network = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
		// Without any connection Android also says that it is metered
		return network.activeNetwork != null && network.isActiveNetworkMetered
	}

	/** Called by [UpdateService], which keeps the app running. */
	fun start(allowMetered: Boolean) {
		val before = state
		val chosen = manifest
		if (before.step != Step.AVAILABLE || chosen == null) return
		cancelled = false
		keepParts = false
		show(State(Step.PREPARING, before.version, before.size))
		worker.execute {
			show(try {
				getUpdate(chosen, before.size, allowMetered)
			} catch (e: Exception) {
				log.error("App update", e)
				val problem = if (e is UpdateCancelled) null else explain(e, R.string.update_failed)
				if (e is UpdateCancelled && !keepParts) Algorithms.removeAllFiles(parts)
				again().copy(problem = problem)
			})
		}
	}

	/** Back to offering the update, now with only what is still missing. */
	private fun again(): State {
		val current = manifest ?: return State()
		return try {
			evaluate(current)
		} catch (e: Exception) {
			log.error("App update", e)
			State(Step.AVAILABLE, current.versionCode, current.size)
		}
	}

	private fun getUpdate(chosen: UpdateManifest, agreedSize: Long, allowMetered: Boolean): State {
		var current = chosen
		var restarts = 0
		// The saved list may be a day old. Without internet the parts may already be complete.
		try {
			current = fetchManifest()
		} catch (e: IOException) {
			log.warn("Using the saved update list", e)
		}
		while (true) {
			if (current.sha != manifest?.sha) {
				val new = evaluate(current)
				if (new.step != Step.AVAILABLE) return new
				// Much more than what the user agreed to: ask again
				if (isMetered() && new.size > agreedSize + 10_000_000) return new.copy(problem = app.getString(R.string.update_newer))
			}
			try {
				return build(current, allowMetered)
			} catch (e: UpdateGone) {
				if (++restarts > 3) throw Stop(app.getString(R.string.update_being_published))
				val next = fetchManifest()
				if (next.sha == current.sha) throw Stop(app.getString(R.string.update_being_published))
				current = next
			}
		}
	}

	private fun build(current: UpdateManifest, allowMetered: Boolean): State {
		val version = current.versionCode
		return UpdateBuilder(current, File(app.applicationInfo.sourceDir), parts) { cancelled }.use { builder ->
			show(State(Step.PREPARING, version))
			builder.match { done, total -> progress(State(Step.PREPARING, version, 0, done, total)) }
			val size = builder.downloadSize
			checkSpace(current.size + builder.roomNeeded + SPARE_ROOM)
			show(State(Step.DOWNLOADING, version, size, 0, size))
			builder.download({ path, from, to -> open(path, from to to) }, before = {
				if (!allowMetered && isMetered()) throw Stop(app.getString(R.string.update_wifi_lost))
			}) { done, total -> progress(State(Step.DOWNLOADING, version, size, done, total)) }
			show(State(Step.BUILDING, version, size, 0, current.size))
			val session = writeSession(current, builder) { done -> progress(State(Step.BUILDING, version, size, done, current.size)) }
			prefs.edit().putInt(SESSION, session).putString(SESSION_SHA, current.sha).commit()
			State(Step.READY, version, size)
		}
	}

	private var lastProgress = 0L

	private fun progress(new: State) {
		val now = System.currentTimeMillis()
		if (now - lastProgress in 0 until 300) return
		lastProgress = now
		show(new)
	}

	private fun checkSpace(needed: Long) {
		val free = try {
			if (Build.VERSION.SDK_INT >= 26) {
				val storage = app.getSystemService(StorageManager::class.java)
				storage.getAllocatableBytes(storage.getUuidForPath(app.noBackupFilesDir))
			} else app.noBackupFilesDir.usableSpace
		} catch (e: IOException) {
			app.noBackupFilesDir.usableSpace
		}
		if (free < needed) throw Stop(app.getString(R.string.update_no_space, megabytes(needed - free)))
	}

	/** Nothing is installed here: that only happens after the whole file was checked, and Android has asked the user. */
	private fun writeSession(current: UpdateManifest, builder: UpdateBuilder, progress: (Long) -> Unit): Int {
		val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
		params.setAppPackageName(app.packageName)
		params.setSize(current.size)
		if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
		abandonSessions()
		val id = installer.createSession(params)
		try {
			installer.openSession(id).use { session ->
				session.openWrite("base.apk", 0, current.size).use { out ->
					builder.write(out) { done, _ -> progress(done) }
					session.fsync(out)
				}
			}
			return id
		} catch (e: Exception) {
			abandon(id)
			throw e
		}
	}

	/** Stops the download. What has been downloaded is deleted, unless [keep] is set. */
	fun cancel(keep: Boolean = false) {
		if (!state.busy) return
		keepParts = keep
		cancelled = true
		val open = connection
		thread(name = "Stop update") { runCatching { open?.disconnect() } }
	}

	// Installing it

	/** Asks Android to install the finished update. Its question comes back in [onAnswer]. */
	fun install() {
		worker.execute {
			val current = manifest
			val id = if (current == null) null else readySession(current)
			try {
				if (id == null) throw IOException("The finished update is no longer there")
				val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
				val answer = PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java), flags)
				prefs.edit().putInt(FROM, BuildConfig.VERSION_CODE).commit()
				installer.openSession(id).use { it.commit(answer.intentSender) }
			} catch (e: Exception) {
				log.error("Cannot install the update", e)
				notInstalled(app.getString(R.string.update_failed))
			}
		}
	}

	/** What Android says about the installation. */
	fun onAnswer(intent: Intent) {
		val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
		when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
			PackageInstaller.STATUS_PENDING_USER_ACTION -> {
				val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
				val page = onQuestion
				if (!isOnScreen()) {
					// Android would not show it now. Tapping the notification asks again.
					page?.invoke(null)
					UpdateService.showReady(app)
				} else if (page != null) page(question) else guarded { app.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
			}
			PackageInstaller.STATUS_SUCCESS -> Unit
			else -> {
				log.error("Update not installed: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
				if (id != prefs.getInt(SESSION, -1)) return
				val problem = when (status) {
					PackageInstaller.STATUS_FAILURE_ABORTED -> null
					PackageInstaller.STATUS_FAILURE_STORAGE -> app.getString(R.string.update_no_space_install)
					else -> app.getString(R.string.update_refused)
				}
				worker.execute { notInstalled(problem) }
			}
		}
	}

	/** Android throws the file away, but the downloaded parts are still here for the next try. */
	private fun notInstalled(problem: String?) {
		abandonSessions()
		show(again().copy(problem = problem))
		app.runInUIThread { onQuestion?.invoke(null) }
	}

	private fun readySession(current: UpdateManifest): Int? {
		val id = prefs.getInt(SESSION, -1)
		if (id < 0 || prefs.getString(SESSION_SHA, null) != current.sha) return null
		return id.takeIf { installer.mySessions.any { it.sessionId == id } }
	}

	private fun abandonSessions() {
		// A notification saying it is ready would now only fail
		if (prefs.contains(SESSION)) UpdateService.hideResult(app)
		prefs.edit().remove(SESSION).remove(SESSION_SHA).commit()
		installer.mySessions.forEach { abandon(it.sessionId) }
	}

	private fun abandon(id: Int) {
		try {
			installer.abandonSession(id)
		} catch (e: Exception) {
			log.warn("Update session $id", e)
		}
	}

	// Internet

	private fun open(path: String, range: Pair<Long, Long>?): InputStream {
		val request = NetworkUtils.getHttpURLConnection(ADDRESS + path)
		try {
			request.connectTimeout = 20_000
			request.readTimeout = 30_000
			// Java would otherwise send the model of the phone
			request.setRequestProperty("User-Agent", "Mozilla/5.0")
			if (range == null) {
				request.setRequestProperty("Cache-Control", "no-cache")
			} else {
				request.setRequestProperty("Accept-Encoding", "identity")
				request.setRequestProperty("Range", "bytes=${range.first}-${range.second - 1}")
			}
			connection = request
			if (cancelled && state.busy) throw UpdateCancelled()
			val code = request.responseCode
			if (code == 404 && range != null) throw UpdateGone()
			if (code != 200 && code != 206) throw IOException("HTTP $code")
			val stream = request.inputStream
			// A server may ignore the range and send everything
			if (range != null && code == 200) {
				var left = range.first
				val buffer = ByteArray(1 shl 16)
				while (left > 0) {
					val count = stream.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
					if (count < 0) throw IOException("Short answer")
					left -= count
				}
			}
			return object : FilterInputStream(stream) {
				override fun close() {
					try {
						// Reading to the end lets the next request use the same connection
						if (range == null || code == 206) super.close() else request.disconnect()
					} finally {
						connection = null
					}
				}
			}
		} catch (e: Exception) {
			request.disconnect()
			throw e
		}
	}

	private fun explain(e: Exception, @StringRes other: Int): String = when {
		e is Stop -> e.text
		folder.usableSpaceNow() < 30_000_000 -> app.getString(R.string.update_no_space_now)
		!app.settings.isInternetConnectionAvailable(true) -> app.getString(R.string.update_offline)
		e is UpdateDamaged -> app.getString(R.string.update_damaged)
		e is IOException -> app.getString(other)
		else -> app.getString(R.string.update_failed)
	}

	private fun File.usableSpaceNow() = (if (exists()) this else app.noBackupFilesDir).usableSpace

	companion object {
		private val log = PlatformUtil.getLog(AppUpdate::class.java)
		private const val ADDRESS = "https://hui3412.github.io/OSMmapping/"
		private const val MANIFEST = "manifest.json"
		private const val CHECKED = "checked"
		private const val TRIED = "tried"
		private const val VERSION = "version"
		/** The version that was installed when Android was asked to install the new one. */
		private const val FROM = "from"
		private const val SESSION = "session"
		private const val SESSION_SHA = "session_sha"
		private const val HOUR = 3_600_000L
		private const val DAY = 24 * HOUR
		private const val SPARE_ROOM = 200_000_000L

		@Volatile
		private var instance: AppUpdate? = null

		@JvmStatic
		fun get(app: OsmandApplication): AppUpdate = instance ?: synchronized(this) {
			instance ?: AppUpdate(app).also { instance = it }
		}

		private fun folder(app: OsmandApplication) = File(app.noBackupFilesDir, "update")

		/** Once the new version runs, the pieces of the update are not needed any more. */
		@JvmStatic
		fun tidyUp(app: OsmandApplication) {
			UpdateService.hideUpdated(app)
			val version = app.getSharedPreferences("app_update", Context.MODE_PRIVATE).getInt(VERSION, 0)
			if (instance == null && version in 1..BuildConfig.VERSION_CODE && folder(app).exists()) get(app)
		}

		/** Android closed the app to update it, and doesn't say when it is done. */
		fun onReplaced(app: OsmandApplication) {
			val prefs = app.getSharedPreferences("app_update", Context.MODE_PRIVATE)
			val from = prefs.getInt(FROM, 0)
			prefs.edit().remove(FROM).apply()
			if (from in 1 until BuildConfig.VERSION_CODE) UpdateService.showUpdated(app, UpdateText.news(app, from))
		}

		fun megabytes(bytes: Long): String {
			val value = maxOf(bytes, 100_000L) / 1e6
			return String.format(Locale.getDefault(), if (value < 10) "%.1f MB" else "%.0f MB", value)
		}

		/** The app is on the screen, so it may open Android's install question. */
		fun isOnScreen(): Boolean {
			val info = ActivityManager.RunningAppProcessInfo()
			ActivityManager.getMyMemoryState(info)
			return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
		}

		/** Keeps a settings page up to date while it is on the screen, and checks when the page opens. Call it once, in onCreate. */
		@JvmStatic
		fun follow(fragment: Fragment, app: OsmandApplication, refresh: Runnable) {
			val listener: (State) -> Unit = { refresh.run() }
			fragment.lifecycle.addObserver(object : DefaultLifecycleObserver {
				override fun onResume(owner: LifecycleOwner) {
					get(app).addListener(listener)
					get(app).checkIfDue()
					refresh.run()
				}

				override fun onPause(owner: LifecycleOwner) = get(app).removeListener(listener)
			})
		}
	}
}
