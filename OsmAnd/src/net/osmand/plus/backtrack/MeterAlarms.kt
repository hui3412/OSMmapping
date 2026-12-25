package net.osmand.plus.backtrack

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.format.DateUtils
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import net.osmand.PlatformUtil
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity

/** Tells 10 minutes before the parking meter ends, and at the end. Used on the thread of the history only. */
class MeterAlarms(private val app: OsmandApplication, private val store: BacktrackStore) {

	private val alarms = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager

	private fun key(bike: Boolean) = if (bike) "meter_bike" else "meter_car"

	/** What was shown already for the meter that ends then. */
	private fun told(bike: Boolean, end: Long): MeterRules.Alert? {
		val (time, alert) = store.state(key(bike))?.split(';')?.takeIf { it.size == 2 } ?: return null
		return if (time == "$end") MeterRules.Alert.entries.find { it.name == alert } else null
	}

	/** Sets the alarms anew for the spot as it is now, or removes them when it is null or has no meter. */
	fun plan(bike: Boolean, spot: ParkedCar?) {
		for (code in 0..3) alarms.cancel(alarm(bike, code))
		val end = spot?.meter ?: 0
		val now = System.currentTimeMillis()
		// The notification of an earlier meter
		if (end == 0L || told(bike, end) == null) NotificationManagerCompat.from(app).cancel(id(bike))
		if (spot == null || end == 0L) return
		// The phone was off at the end
		if (now >= end) return check(spot)
		val exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
		for (next in MeterRules.alarms(now, end, exact)) {
			if (told(bike, end).let { it != null && it >= next.alert }) continue
			val code = next.alert.ordinal * 2
			try {
				if (exact) {
					alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.at, alarm(bike, code))
				} else {
					alarms.setWindow(AlarmManager.RTC_WAKEUP, next.at, next.window, alarm(bike, code))
					// The one above waits while the phone has been lying still for long. This one doesn't, but may be late.
					alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.at, alarm(bike, code + 1))
				}
			} catch (e: SecurityException) {
				log.error("Parking meter alarm", e)
				alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.at, alarm(bike, code + 1))
			}
		}
	}

	/** An alarm came. Two can come for the same moment, but only one notification is shown. */
	fun check(spot: ParkedCar) {
		val now = System.currentTimeMillis()
		val alert = MeterRules.due(now, spot.meter, told(spot.bike, spot.meter)) ?: return
		show(spot, MeterRules.left(now, spot.meter))
		store.saveState(mapOf(key(spot.bike) to "${spot.meter};${alert.name}"))
	}

	@SuppressLint("MissingPermission")
	private fun show(spot: ParkedCar, left: Int) {
		val manager = NotificationManagerCompat.from(app)
		if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(CHANNEL,
			app.getString(R.string.meter), NotificationManager.IMPORTANCE_DEFAULT))
		val open = PendingIntent.getActivity(app, 78, Intent(app, MapActivity::class.java)
			.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), FLAGS)
		val found = PendingIntent.getBroadcast(app, if (spot.bike) 98 else 88, intent(spot.bike, MeterReceiver.FOUND), FLAGS)
		try {
			manager.notify(id(spot.bike), NotificationCompat.Builder(app, CHANNEL)
				.setSmallIcon(if (spot.bike) R.drawable.ic_action_bicycle_dark else R.drawable.ic_action_parking_dark)
				.setContentTitle(if (left == 0) app.getString(R.string.meter_ended_now)
					else app.resources.getQuantityString(R.plurals.meter_ends_in, left, left))
				.setContentText(app.getString(if (spot.bike) R.string.parked_bike else R.string.backtrack_car) + " · " +
					DateUtils.formatDateTime(app, spot.meter, DateUtils.FORMAT_SHOW_TIME))
				.setCategory(NotificationCompat.CATEGORY_REMINDER)
				.setContentIntent(open)
				.setAutoCancel(true)
				.addAction(0, app.getString(R.string.meter_found), found)
				.build())
		} catch (e: Exception) {
			log.error("Parking meter notification", e)
		}
	}

	private fun id(bike: Boolean) = if (bike) 32 else 31

	private fun intent(bike: Boolean, action: String) =
		Intent(app, MeterReceiver::class.java).setAction(action).putExtra(MeterReceiver.BIKE, bike)

	private fun alarm(bike: Boolean, code: Int) = PendingIntent.getBroadcast(app, (if (bike) 90 else 80) + code,
		intent(bike, MeterReceiver.ALARM), FLAGS)

	private companion object {
		val log = PlatformUtil.getLog(MeterAlarms::class.java)
		const val CHANNEL = "parking_meter"
		const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
	}
}

/** An alarm of the parking meter, or "Found it" in its notification. The app may have been ended since. */
class MeterReceiver : BroadcastReceiver() {

	override fun onReceive(context: Context, intent: Intent) {
		val app = context.applicationContext as? OsmandApplication ?: return
		val helper = BacktrackHelper.get(app)
		val bike = intent.getBooleanExtra(BIKE, false)
		val pending = goAsync()
		if (intent.action == FOUND) helper.unpark(bike) {} else helper.checkMeter(bike)
		helper.background { pending.finish() }
	}

	companion object {
		const val ALARM = "parking_meter_alarm"
		const val FOUND = "parking_meter_found"
		const val BIKE = "bike"
	}
}
