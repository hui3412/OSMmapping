package net.osmand.plus.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import net.osmand.plus.OsmandApplication

/** Android answers here when the app asks it to install an update, and says when the new version is in place. */
class UpdateReceiver : BroadcastReceiver() {

	override fun onReceive(context: Context, intent: Intent) {
		// While Android makes or restores a backup the application is a different one
		val app = context.applicationContext as? OsmandApplication ?: return
		if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) AppUpdate.onReplaced(app) else AppUpdate.get(app).onAnswer(intent)
	}
}
