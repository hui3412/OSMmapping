package net.osmand.plus.batterysaver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import net.osmand.plus.OsmandApplication
import net.osmand.plus.batterysaver.BatterySaverRules.State
import net.osmand.plus.utils.AndroidUtils

/**
 * Saves power while the battery is low: the map is drawn less often and prepares nothing in advance. The battery is only
 * listened to while the map screen is open; its level is known at once when that opens. Use on the main thread, except [isOn].
 */
object BatterySaver {

	@Volatile
	private var on = false

	/** Whether the app should save power now. Cheap: it may be asked on every frame, from any thread. */
	@JvmStatic
	fun isOn() = on

	/** True while the question waits for an answer. */
	internal var isAsking = false
		private set
	internal var percent = -1
		private set
	private var charging = false

	/** Map screens that are open: a new one can start before the old one stops. */
	private var screens = 0

	private val receiver = object : BroadcastReceiver() {
		override fun onReceive(context: Context, intent: Intent) = read(context.applicationContext as OsmandApplication, intent)
	}

	/** Goes on as it was before the app was closed. */
	@JvmStatic
	fun load(app: OsmandApplication) {
		on = app.settings.BATTERY_SAVER.get()
	}

	@JvmStatic
	fun start(app: OsmandApplication) {
		if (screens++ > 0) return
		AndroidUtils.registerBroadcastReceiver(app, Intent.ACTION_BATTERY_CHANGED, receiver)?.let { read(app, it) }
	}

	@JvmStatic
	fun stop(app: OsmandApplication) {
		if (--screens > 0) return
		app.unregisterReceiver(receiver)
		isAsking = false
		BatterySaverCard.hide()
	}

	/** The answer to the question, or the switch in the settings. */
	@JvmStatic
	fun choose(app: OsmandApplication, on: Boolean) = apply(app, BatterySaverRules.choose(on, percent, System.currentTimeMillis()))

	private fun read(app: OsmandApplication, intent: Intent) {
		val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
		val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
		if (level < 0 || scale <= 0) return
		percent = level * 100 / scale
		charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
		apply(app, BatterySaverRules.next(saved(app), percent))
	}

	private fun saved(app: OsmandApplication) = app.settings.run {
		State(BATTERY_SAVER.get(), BATTERY_SAVER_KEEP.get(), BATTERY_SAVER_ASKED.get())
	}

	private fun apply(app: OsmandApplication, state: State) {
		if (state != saved(app)) app.settings.run {
			BATTERY_SAVER_KEEP.set(state.keep)
			BATTERY_SAVER_ASKED.set(state.askedAt)
			BATTERY_SAVER.set(state.on)
		}
		val ask = screens > 0 && BatterySaverRules.shouldAsk(state, percent, charging, System.currentTimeMillis())
		val changed = on != state.on
		if (!changed && isAsking == ask) return
		on = state.on
		isAsking = ask
		if (changed) app.osmandMap?.mapView?.applyDrawingSpeed()
		// The question comes and goes with the buttons of the map
		app.osmandMap?.refreshMap()
	}
}
