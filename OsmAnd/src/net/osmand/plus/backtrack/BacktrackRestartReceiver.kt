package net.osmand.plus.backtrack

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import net.osmand.plus.OsmandApplication

/** The phone was turned on or the app was updated, which both end the recording. Only enabled while it is
 * wanted, or while a parking meter runs. */
class BacktrackRestartReceiver : BroadcastReceiver() {

	override fun onReceive(context: Context, intent: Intent) {
		if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
		// While Android makes or restores a backup the application is a different one
		val app = context.applicationContext as? OsmandApplication ?: return
		val helper = BacktrackHelper.get(app)
		helper.startAfterRestart()
		// Until the alarms of a parking meter are set again
		val pending = goAsync()
		helper.background { pending.finish() }
	}
}
