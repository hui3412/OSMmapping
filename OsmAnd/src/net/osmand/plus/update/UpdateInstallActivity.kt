package net.osmand.plus.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ProgressBar
import net.osmand.PlatformUtil
import net.osmand.plus.OsmandApplication

/** Shown for a moment while Android checks the finished update, until its own install question appears. */
class UpdateInstallActivity : Activity() {

	private val update by lazy { AppUpdate.get(application as OsmandApplication) }

	private val question: (Intent?) -> Unit = { intent ->
		try {
			// Opened from a notification, so the About page is not there to say what went wrong
			if (intent != null) startActivity(intent) else update.state.problem?.let { (application as OsmandApplication).showToastMessage(it) }
		} catch (e: Exception) {
			PlatformUtil.getLog(UpdateInstallActivity::class.java).error("Cannot open the installer", e)
		}
		finish()
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		// Android ended the app meanwhile: no answer will come. The update is still ready.
		if (savedInstanceState != null) return finish()
		setContentView(FrameLayout(this).apply {
			addView(ProgressBar(context), FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
				FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
		})
		update.onQuestion = question
		update.install()
	}

	override fun onDestroy() {
		if (update.onQuestion === question) update.onQuestion = null
		super.onDestroy()
	}

	companion object {
		fun intent(context: Context): Intent =
			Intent(context, UpdateInstallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
	}
}
