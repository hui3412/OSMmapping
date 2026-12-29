package net.osmand.plus.stm

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import net.osmand.PlatformUtil
import net.osmand.plus.tripend.TripEnd
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.notifications.NotificationHelper

/** Follows one transit trip with the screen off and vibrates before each stop where the user gets off. Ends by itself. */
class GetOffService : Service(), LocationListener {

	private val app get() = application as OsmandApplication
	private val locations by lazy { getSystemService(LOCATION_SERVICE) as LocationManager }
	private val notifications by lazy { getSystemService(NOTIFICATION_SERVICE) as NotificationManager }
	private val handler = Handler(Looper.getMainLooper())
	private var wakeLock: PowerManager.WakeLock? = null
	private var rules: GetOffRules? = null
	private var interval = 0L
	private var shown = ""
	private var savedAt = 0L

	private val tick = object : Runnable {
		override fun run() {
			val current = rules ?: return
			// Turned off in Settings during the ride
			if (!app.settings.GET_OFF_REMINDER.get()) return stopSelf()
			handler.postDelayed(this, TICK)
			current.onTime(System.currentTimeMillis() / 1000)?.let { alert(it) }
			after(current)
			if (!current.finished && SystemClock.elapsedRealtime() - savedAt >= SAVE_EVERY) save()
		}
	}

	private fun save() {
		savedAt = SystemClock.elapsedRealtime()
		GetOffReminder.save(app)
	}

	override fun onBind(intent: Intent?): IBinder? = null

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
		// Without an intent Android has started it again after ending the app
		val current = if (intent == null) GetOffReminder.restore(app) else if (intent.action == ACTION_STOP) null else GetOffReminder.rules
		try {
			// Always go to the foreground first: Android ends an app that starts this service and doesn't
			val notification = ongoing(current)
			if (Build.VERSION.SDK_INT >= 29) {
				startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
			} else {
				startForeground(NOTIFICATION_ID, notification)
			}
		} catch (e: Exception) {
			log.error("Get-off reminder cannot run in the background", e)
			if (current != null) popUp(getString(R.string.get_off_reminder), getString(R.string.get_off_stopped))
			stopSelf()
			return START_NOT_STICKY
		}
		if (current == null) {
			stopSelf()
			return START_NOT_STICKY
		}
		rules = current
		stayAwake()
		handler.removeCallbacks(tick)
		handler.post(tick)
		return START_STICKY
	}

	/** Without this the timetable part would sleep with the phone, exactly when there are no positions to wake it. */
	private fun stayAwake() {
		if (wakeLock != null) return
		val power = getSystemService(POWER_SERVICE) as PowerManager
		wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:get_off").apply {
			setReferenceCounted(false)
			acquire(MAX_TIME)
		}
	}

	private fun after(current: GetOffRules) {
		if (current.finished) {
			stopSelf()
			return
		}
		listen(if (current.isClose(System.currentTimeMillis() / 1000)) 3000 else 8000)
		val text = text(current)
		if (text != shown) notifications.notify(NOTIFICATION_ID, ongoing(current))
	}

	@SuppressLint("MissingPermission")
	private fun listen(every: Long) {
		if (interval == every) return
		interval = every
		locations.removeUpdates(this)
		for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
			try {
				if (provider in locations.allProviders) {
					locations.requestLocationUpdates(provider, every, 0f, this, Looper.getMainLooper())
				}
			} catch (e: Exception) {
				log.error("Get-off reminder: no $provider location", e)
			}
		}
	}

	override fun onLocationChanged(location: Location) {
		val current = rules ?: return
		val age = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000_000L
		if (age > 30 || !location.hasAccuracy()) return
		val fix = GetOffRules.Fix(GetOffRules.Point(location.latitude, location.longitude), location.accuracy,
			if (location.hasSpeed()) location.speed else null, System.currentTimeMillis() / 1000 - age.coerceAtLeast(0),
			location.provider == LocationManager.GPS_PROVIDER)
		current.onFix(fix)?.let { alert(it) }
		after(current)
	}

	// Needed on older Android versions, which call these without a default
	override fun onProviderEnabled(provider: String) = Unit
	override fun onProviderDisabled(provider: String) = Unit
	@Deprecated("Deprecated in Java")
	override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

	override fun onTaskRemoved(rootIntent: Intent?) {
		TripEnd.onTaskRemoved(app)
		super.onTaskRemoved(rootIntent)
	}

	override fun onDestroy() {
		handler.removeCallbacks(tick)
		locations.removeUpdates(this)
		wakeLock?.let { if (it.isHeld) it.release() }
		wakeLock = null
		// A new trip may have been started in the meantime
		if (rules == null || GetOffReminder.rules === rules) GetOffReminder.ended(app)
		rules = null
		super.onDestroy()
	}

	private fun title(stop: String, change: Boolean) =
		getString(if (change) R.string.get_off_change_at else R.string.get_off_at, stop)

	private fun text(current: GetOffRules): String {
		val left = current.stopsLeft
		return title(current.stopName, current.changes) + "\n" +
			if (left == null) getString(R.string.get_off_will_vibrate)
			else resources.getQuantityString(R.plurals.get_off_stops_left, left, left)
	}

	private fun openMap() = PendingIntent.getActivity(this, 73, Intent(this, MapActivity::class.java)
		.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

	private fun ongoing(current: GetOffRules?): Notification {
		app.notificationHelper.createNotificationChannel()
		val text = if (current == null) getString(R.string.get_off_reminder) + "\n" else text(current)
		shown = text
		val stop = PendingIntent.getService(this, 74, Intent(this, GetOffService::class.java).setAction(ACTION_STOP),
			PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
		return NotificationCompat.Builder(this, NotificationHelper.NOTIFICATION_CHANEL_ID)
			.setSmallIcon(R.drawable.ic_action_bus_dark)
			.setContentTitle(text.substringBefore('\n'))
			.setContentText(text.substringAfter('\n'))
			.setContentIntent(openMap())
			.setOngoing(true)
			.setSilent(true)
			.setCategory(NotificationCompat.CATEGORY_SERVICE)
			.addAction(0, getString(R.string.get_off_stop), stop)
			.build()
	}

	private fun alert(alert: GetOffRules.Alert) {
		// Not a second time when the app is ended now
		save()
		val times = if (alert.stopsAhead > 0) 1 else 3
		vibrate(times)
		if (app.settings.GET_OFF_SOUND.get()) beep(times)
		val goal = title(alert.stop, alert.change)
		val soon = getString(if (app.settings.GET_OFF_EARLY.get() == "stops_1") R.string.get_off_next else R.string.get_off_soon)
		if (alert.stopsAhead == 0) popUp(goal, soon)
		else popUp(resources.getQuantityString(R.plurals.get_off_in_stops, alert.stopsAhead, alert.stopsAhead), goal)
	}

	/** On top of the screen, also when it is locked. */
	private fun popUp(title: String, text: String) {
		if (Build.VERSION.SDK_INT >= 26) {
			// Vibration and beeps are made here, so that one and three can be told apart
			notifications.createNotificationChannel(NotificationChannel(ALERTS, getString(R.string.get_off_reminder),
				NotificationManager.IMPORTANCE_HIGH).apply {
				enableVibration(false)
				lockscreenVisibility = Notification.VISIBILITY_PUBLIC
				setSound(null, null)
			})
		}
		val builder = NotificationCompat.Builder(this, ALERTS)
			.setSmallIcon(R.drawable.ic_action_bus_dark)
			.setContentTitle(title)
			.setContentText(text)
			.setContentIntent(openMap())
			.setPriority(NotificationCompat.PRIORITY_MAX)
			.setCategory(NotificationCompat.CATEGORY_ALARM)
			.setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
			.setAutoCancel(true)
			.setTimeoutAfter(10 * 60_000L)
		if (Build.VERSION.SDK_INT < 26) {
			// Older versions only show it on top of the screen when it vibrates or sounds
			builder.setVibrate(longArrayOf(0))
		}
		// Cancelled first, so that a second one also appears on top
		notifications.cancel(ALERT_ID)
		notifications.notify(ALERT_ID, builder.build())
	}

	private fun beep(times: Int) {
		val tone = try {
			ToneGenerator(AudioManager.STREAM_NOTIFICATION, 100)
		} catch (e: RuntimeException) {
			log.error("Get-off reminder cannot beep", e)
			return
		}
		for (i in 0 until times) handler.postDelayed({ tone.startTone(ToneGenerator.TONE_PROP_BEEP, 250) }, i * 900L)
		handler.postDelayed({ tone.release() }, times * 900L)
	}

	@Suppress("DEPRECATION")
	private fun vibrate(times: Int) {
		val pattern = if (times == 1) ONE else THREE
		val vibrator = getSystemService(VIBRATOR_SERVICE) as? Vibrator ?: return
		// As an alarm, so that it also works with the screen off and in "Do not disturb"
		val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
		if (Build.VERSION.SDK_INT >= 26) {
			vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1), attributes)
		} else {
			vibrator.vibrate(pattern, -1, attributes)
		}
	}

	companion object {
		private val log = PlatformUtil.getLog(GetOffService::class.java)
		private const val NOTIFICATION_ID = 13
		private const val ALERT_ID = 14
		private const val ACTION_STOP = "stop_get_off"
		private const val TICK = 5000L
		private const val SAVE_EVERY = 60_000L
		private const val MAX_TIME = 8 * 3600_000L

		private const val ALERTS = "get_off_alerts"
		private val ONE = longArrayOf(0, 600)
		private val THREE = longArrayOf(0, 600, 300, 600, 300, 600)
	}
}
