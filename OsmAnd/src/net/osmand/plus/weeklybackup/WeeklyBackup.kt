package net.osmand.plus.weeklybackup

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.text.format.DateUtils
import net.osmand.PlatformUtil
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.backtrack.BacktrackExport
import net.osmand.plus.backtrack.BacktrackHelper
import net.osmand.plus.settings.backend.backup.SettingsExporter
import net.osmand.plus.settings.backend.backup.SettingsHelper.ExportProgressListener
import net.osmand.plus.settings.backend.backup.exporttype.ExportType
import net.osmand.plus.stm.GetOffReminder
import net.osmand.plus.utils.AndroidUtils
import net.osmand.util.Algorithms
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.LocalDate
import kotlin.concurrent.thread

/**
 * Once a week, when the app is opened, puts a file with the user's own things in a folder they chose. "Import from file"
 * reads it back. It only ever deletes files that it made itself, and only after the new one is complete.
 */
class WeeklyBackup private constructor(private val app: OsmandApplication) {

	enum class Problem { NONE, FOLDER, FAILED }

	private val settings = app.settings
	private val prefs = app.getSharedPreferences("weekly_backup", Context.MODE_PRIVATE)
	private val resolver: ContentResolver get() = app.contentResolver

	@Volatile
	var running = false
		private set
	private var planned = false

	/** Called on the main thread when a backup starts or ends. */
	var onChange: (() -> Unit)? = null

	val folder: Uri? get() = prefs.getString(FOLDER, null)?.let { Uri.parse(it) }
	val folderName: String? get() = prefs.getString(FOLDER_NAME, null)
	val last: Long get() = prefs.getLong(LAST, 0)
	val problem: Problem get() = Problem.entries.find { it.name == prefs.getString(PROBLEM, null) } ?: Problem.NONE

	/** Remembers the folder. False when the app may not write there. */
	fun choose(tree: Uri): Boolean {
		if (!AndroidUtils.takePersistableUriPermission(app, tree, ACCESS)) return false
		val old = folder
		if (old != null && old != tree) AndroidUtils.releasePersistableUriPermission(app, old, ACCESS)
		val editor = prefs.edit().putString(FOLDER, tree.toString()).putString(FOLDER_NAME, nameOf(tree)).remove(PROBLEM)
		// The files in the old folder are left alone from now on
		if (old != tree) editor.remove(BACKUPS).remove(HISTORIES).remove(UNFINISHED).remove(LAST).remove(TRIED).remove(HISTORY_OWED)
		editor.apply()
		return true
	}

	private fun nameOf(tree: Uri): String {
		val id = DocumentsContract.getTreeDocumentId(tree)
		val name = try {
			query(DocumentsContract.buildDocumentUriUsingTree(tree, id), Document.COLUMN_DISPLAY_NAME)
		} catch (e: Exception) {
			null
		}
		return name ?: id.substringAfterLast('/').substringAfterLast(':')
	}

	private fun query(document: Uri, column: String): String? =
		resolver.query(document, arrayOf(column), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

	private fun isDue(now: Long): Boolean {
		if (!settings.WEEKLY_BACKUP.get() || folder == null) return false
		// After a problem it tries again the next day. A clock that was turned back must not stop it.
		// A history copy that didn't get there is still owed, though the settings did
		val from = if (settings.WEEKLY_BACKUP_HISTORY.get() && prefs.getBoolean(HISTORY_OWED, false)) 0 else last
		return BackupRules.isDue(from, prefs.getLong(TRIED, 0), now)
	}

	private fun isNavigating(): Boolean {
		val routing = app.routingHelper
		return routing.isFollowingMode || routing.isRoutePlanningMode || GetOffReminder.rules != null
	}

	/** Waits a little, so that opening the app stays quick. */
	fun onAppOpened() = plan(DELAY)

	/** The switch was just turned on, or a folder chosen. */
	fun onTurnedOn() = plan(0)

	private fun plan(delay: Long) {
		if (planned || running || !isDue(System.currentTimeMillis())) return
		planned = true
		app.runInUIThread({
			planned = false
			if (app.isApplicationInitializing) plan(DELAY)
			else if (isDue(System.currentTimeMillis()) && !isNavigating()) start(false)
		}, delay)
	}

	/** Makes a backup now, for the button in Settings. */
	fun backUpNow() {
		if (isNavigating()) app.showToastMessage(R.string.weekly_backup_navigating) else start(true)
	}

	private fun start(asked: Boolean) {
		val tree = folder ?: return
		if (running || app.isApplicationInitializing) return
		running = true
		prefs.edit().putLong(TRIED, System.currentTimeMillis()).apply()
		onChange?.invoke()
		thread(name = "Weekly backup") {
			Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
			var problem: Problem? = Problem.NONE
			try {
				save(tree, asked)
			} catch (e: Interrupted) {
				// Navigation started. It is tried again the next time the app is opened.
				problem = null
				prefs.edit().remove(TRIED).apply()
			} catch (e: Throwable) {
				log.error("Weekly backup", e)
				problem = if (isFolderThere(tree)) Problem.FAILED else Problem.FOLDER
			} finally {
				Algorithms.removeAllFiles(workFolder())
			}
			if (problem != null) prefs.edit().putString(PROBLEM, problem.name).commit()
			app.runInUIThread {
				running = false
				if (!asked && problem == Problem.FOLDER) app.showToastMessage(R.string.weekly_backup_no_folder_toast)
				onChange?.invoke()
			}
		}
	}

	@Volatile
	var restoring = false
		private set

	/** Brings back a Backtrack copy, for the button in Settings. Entries that are already there are not added twice. */
	fun restoreHistory(file: Uri) {
		if (restoring) return
		restoring = true
		onChange?.invoke()
		BacktrackHelper.get(app).restore({ resolver.openInputStream(file) }) { added ->
			restoring = false
			when (added) {
				null -> app.showToastMessage(R.string.backtrack_restore_failed)
				0 -> app.showToastMessage(R.string.backtrack_restore_nothing)
				else -> app.showToastMessage(R.string.backtrack_restored)
			}
			onChange?.invoke()
		}
	}

	/** The history copies made until now are never deleted. */
	fun keepHistories() {
		prefs.edit().remove(HISTORIES).commit()
	}

	private class Interrupted : IOException("Navigation started")

	private fun workFolder() = File(app.cacheDir, "weekly_backup")

	private fun save(tree: Uri, asked: Boolean) {
		if (!isFolderThere(tree)) throw FileNotFoundException("The backup folder is gone")
		// A file that was cut off because the app was closed
		prefs.getString(UNFINISHED, null)?.let { delete(it) }
		prefs.edit().remove(UNFINISHED).commit()

		val work = workFolder()
		Algorithms.removeAllFiles(work)
		if (!work.mkdirs()) throw IOException("No room for the backup")
		val today = LocalDate.now()
		// Otherwise only the history copy is still owed. More of these would push out the older weeks.
		if (asked || BackupRules.isDue(last, 0, System.currentTimeMillis())) {
			val backup = File(work, "Local Map backup $today.osf")
			export(backup)
			copy(backup, tree, BACKUPS, "application/octet-stream")
			prefs.edit().putLong(LAST, System.currentTimeMillis())
				.putBoolean(HISTORY_OWED, settings.WEEKLY_BACKUP_HISTORY.get()).commit()
		}

		if (settings.WEEKLY_BACKUP_HISTORY.get()) {
			val history = File(work, "Backtrack copy $today.json")
			// False also when there is no history yet
			if (BacktrackExport.write(app, history) { !isNavigating() }) copy(history, tree, HISTORIES, "application/json")
			else if (isNavigating()) throw Interrupted()
			prefs.edit().remove(HISTORY_OWED).commit()
		}
	}

	private fun export(file: File) {
		val items = app.fileSettingsHelper.getFilteredSettingsItems(TYPES, true, false, true)
		if (items.isEmpty()) throw IOException("Nothing to back up")
		lateinit var exporter: SettingsExporter
		exporter = SettingsExporter(file, ExportProgressListener { if (isNavigating()) exporter.cancel() }, true)
		items.forEach { exporter.addSettingsItem(it) }
		exporter.export()
		if (exporter.isCancelled || isNavigating()) throw Interrupted()
	}

	/** Copies the file to the chosen folder, then deletes the oldest ones this app put there. */
	private fun copy(file: File, tree: Uri, list: String, type: String) {
		val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
		val target = DocumentsContract.createDocument(resolver, parent, type, file.name) ?: throw IOException("Cannot make a file there")
		prefs.edit().putString(UNFINISHED, target.toString()).commit()
		try {
			val out = resolver.openOutputStream(target) ?: throw IOException("Cannot write there")
			out.use { file.inputStream().use { input -> input.copyTo(it, 1 shl 16) } }
			// Some cloud folders don't know the size yet
			val size = query(target, Document.COLUMN_SIZE)?.toLongOrNull() ?: 0
			if (size > 0 && size != file.length()) throw IOException("Only $size of ${file.length()} bytes were saved")
		} catch (e: Exception) {
			delete(target.toString())
			prefs.edit().remove(UNFINISHED).commit()
			throw e
		}
		val files = prefs.getString(list, "")!!.split('\n').filter { it.isNotEmpty() } +
			BackupRules.entry(LocalDate.now().toString(), target.toString())
		val (old, kept) = BackupRules.split(files)
		prefs.edit().putString(list, kept.joinToString("\n")).remove(UNFINISHED).commit()
		old.forEach { delete(BackupRules.address(it)) }
	}

	private fun delete(document: String) {
		try {
			DocumentsContract.deleteDocument(resolver, Uri.parse(document))
		} catch (e: Exception) {
			// The user may have moved or deleted it
			log.warn("Old backup not deleted: $e")
		}
	}

	private fun isFolderThere(tree: Uri): Boolean = try {
		resolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission } && query(
			DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), Document.COLUMN_DOCUMENT_ID) != null
	} catch (e: Exception) {
		false
	}

	/** "Today", "Sunday", or a date when it is longer ago. Null when there is no backup yet. */
	fun lastDay(context: Context): String? {
		val time = last
		if (time == 0L) return null
		if (DateUtils.isToday(time)) return context.getString(R.string.today)
		val recent = System.currentTimeMillis() - time in 0 until BackupRules.WEEK - DateUtils.DAY_IN_MILLIS
		return DateUtils.formatDateTime(context, time,
			if (recent) DateUtils.FORMAT_SHOW_WEEKDAY else DateUtils.FORMAT_SHOW_DATE)
	}

	companion object {
		private val log = PlatformUtil.getLog(WeeklyBackup::class.java)
		private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
		private const val DELAY = 20_000L
		private const val FOLDER = "folder"
		private const val FOLDER_NAME = "folder_name"
		private const val LAST = "last"
		private const val TRIED = "tried"
		private const val PROBLEM = "problem"
		private const val BACKUPS = "backups"
		private const val HISTORIES = "histories"
		private const val UNFINISHED = "unfinished"
		private const val HISTORY_OWED = "history_owed"

		/** Everything here is small and the user's own. No maps, voices or map sources. */
		private val TYPES = listOf(ExportType.PROFILE, ExportType.GLOBAL, ExportType.QUICK_ACTIONS, ExportType.FAVORITES,
			ExportType.TRACKS, ExportType.GPX_DIR, ExportType.ACTIVE_MARKERS, ExportType.HISTORY_MARKERS, ExportType.ITINERARY_GROUPS,
			ExportType.POI_TYPES, ExportType.AVOID_ROADS, ExportType.SEARCH_HISTORY, ExportType.NAVIGATION_HISTORY,
			ExportType.OSM_NOTES, ExportType.OSM_EDITS, ExportType.ONLINE_ROUTING_ENGINES, ExportType.CUSTOM_RENDER_STYLE,
			ExportType.CUSTOM_ROUTING)

		@Volatile
		private var instance: WeeklyBackup? = null

		@JvmStatic
		fun get(app: OsmandApplication): WeeklyBackup = instance ?: synchronized(this) {
			instance ?: WeeklyBackup(app).also { instance = it }
		}
	}
}
