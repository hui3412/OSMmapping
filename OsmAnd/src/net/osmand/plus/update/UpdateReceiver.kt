package net.osmand.plus.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import net.osmand.plus.OsmandApplication

/** Android answers here when the app asks it to install an update. */
class UpdateReceiver : BroadcastReceiver() {

	override fun onReceive(context: Context, intent: Intent) {
		AppUpdate.get(context.applicationContext as OsmandApplication).onAnswer(intent)
	}
}
