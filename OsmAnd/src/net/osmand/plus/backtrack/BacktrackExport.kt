package net.osmand.plus.backtrack

import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import net.osmand.PlatformUtil
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.mapcontextmenu.other.ShareMenu.NativeShareDialogBuilder
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.UiUtilities
import java.io.File
import java.time.LocalDate
import kotlin.concurrent.thread

/** Puts the whole history in one file and opens Android's share sheet, which can also save it. */
class BacktrackExport(activity: MapActivity, private var night: Boolean) {

	private val app = activity.app
	/** Null while the screen is made again, e.g. when the phone is turned. */
	private var activity: MapActivity? = activity
	private val helper = BacktrackHelper.get(app)
	private var dialog: AlertDialog? = null
	private var bar: ProgressBar? = null
	private var writing = false
	private var percent = 0
	/** A file that was finished while there was no screen to share it from. */
	private var waiting: Pair<File, Boolean>? = null

	@Volatile
	private var cancelled = false

	/** Warns first: the file tells where the user lives. */
	fun ask() {
		val activity = activity ?: return
		dialog = AlertDialog.Builder(UiUtilities.getThemedContext(activity, night)).setTitle(R.string.backtrack_export)
			.setMessage(R.string.backtrack_export_warning)
			.setNegativeButton(R.string.shared_string_cancel, null)
			.setPositiveButton(R.string.shared_string_export) { _, _ -> start() }.show()
	}

	fun cancel() {
		cancelled = true
		if (running === this) running = null
		detach()
	}

	/** The screen goes away. The writing goes on. */
	fun detach() {
		dialog?.dismiss()
		dialog = null
		bar = null
		activity = null
	}

	/** Shows it on the new screen. */
	fun attach(activity: MapActivity, night: Boolean) {
		if (this.activity != null) return
		this.activity = activity
		this.night = night
		showProgress()
		waiting?.let { finish(it.first, it.second) }
	}

	private fun start() {
		running = this
		showProgress()
		// Addresses that are still missing, but don't wait for long
		helper.names.lookUp { write() }
		app.runInUIThread({ write() }, 15_000)
	}

	private fun showProgress() {
		val activity = activity ?: return
		val themed = UiUtilities.getThemedContext(activity, night)
		fun dp(size: Int) = AndroidUtils.dpToPx(themed, size.toFloat())
		val progress = ProgressBar(themed, null, android.R.attr.progressBarStyleHorizontal).apply {
			isIndeterminate = !writing
			progress = percent
		}
		bar = progress
		dialog = AlertDialog.Builder(themed).setTitle(R.string.backtrack_export)
			.setView(LinearLayout(themed).apply {
				orientation = LinearLayout.VERTICAL
				setPadding(dp(24), dp(8), dp(24), dp(8))
				addView(TextView(themed).apply {
					setText(R.string.backtrack_exporting)
					textSize = 15f
					setTextColor(ColorUtilities.getSecondaryTextColor(themed, night))
				})
				addView(progress, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40)))
			})
			.setCancelable(false)
			.setNegativeButton(R.string.shared_string_cancel) { _, _ -> cancel() }.show()
	}

	private fun write() {
		if (writing || cancelled) return
		writing = true
		bar?.isIndeterminate = false
		thread(name = "Backtrack export") {
			val file = File(folder(app), "backtrack-${LocalDate.now()}.json")
			var done = false
			try {
				deleteFiles(app)
				folder(app).mkdirs()
				file.bufferedWriter().use { out ->
					var shown = -1
					done = BacktrackJson(out).write(source(helper), System.currentTimeMillis()) { value ->
						if (value != shown) {
							shown = value
							app.runInUIThread {
								percent = value
								bar?.progress = value
							}
						}
						!cancelled
					}
				}
			} catch (e: Exception) {
				log.error("Backtrack export", e)
				done = false
			}
			if (!done) file.delete()
			app.runInUIThread { finish(file, done) }
		}
	}

	private fun finish(file: File, done: Boolean) {
		if (cancelled) {
			file.delete()
			return
		}
		val activity = activity
		if (activity == null) {
			waiting = file to done
			return
		}
		running = null
		dialog?.dismiss()
		dialog = null
		if (!done) return app.showToastMessage(R.string.backtrack_export_failed)
		if (AndroidUtils.isActivityNotDestroyed(activity)) NativeShareDialogBuilder()
			.addFileWithSaveAction(file, app, activity, false)
			.setChooserTitle(app.getString(R.string.backtrack_export))
			.setExtraStream(AndroidUtils.getUriForFile(app, file))
			.setExtraSubject(file.name)
			.setType("application/json")
			.build(app)
	}

	companion object {
		private val log = PlatformUtil.getLog(BacktrackExport::class.java)

		/** The export that is being written, so that a new screen can show it. */
		var running: BacktrackExport? = null
			private set

		private fun folder(app: OsmandApplication) = File(File(app.cacheDir, "share"), "backtrack")

		private fun source(helper: BacktrackHelper) = object : BacktrackSource {
			override fun stays(): List<Stay> {
				val name = helper.names.favourites()
				return helper.store.stays().map { it.copy(name = name(it.lat, it.lon, it.name)) }
			}

			override fun cars() = helper.store.allParked()
			override fun dotCount() = helper.store.dotCount()
			override fun dotsAfter(time: Long) = helper.store.dotsAfter(time, 5000)
		}

		/** The same file for the weekly backup. False when there is no history, or [goOn] said to stop. */
		fun write(app: OsmandApplication, file: File, goOn: () -> Boolean): Boolean {
			val source = source(BacktrackHelper.get(app))
			if (source.dotCount() == 0L && source.stays().isEmpty() && source.cars().isEmpty()) return false
			return file.bufferedWriter().use { BacktrackJson(it).write(source, System.currentTimeMillis()) { goOn() } }
		}

		/** The last export stays in the cache for the app it was shared with, until the next one. */
		fun deleteFiles(app: OsmandApplication) {
			folder(app).listFiles()?.forEach { it.delete() }
		}
	}
}
