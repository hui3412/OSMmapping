package net.osmand.plus.backtrack

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import net.osmand.PlatformUtil
import net.osmand.plus.tripend.TripEnd
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.notifications.NotificationHelper

/**
 * Records the general backtrack while the app is closed or the screen is off. It asks for a position only now and then,
 * so the GPS sleeps in between, and also uses positions other apps have already asked for. While the phone stays in one
 * place the GPS sleeps longer, until the motion sensor notices that the user is on the move again.
 */
class BacktrackService : Service(), LocationListener {

	private val app get() = application as OsmandApplication
	private val helper by lazy { BacktrackHelper.get(app) }
	private val manager by lazy { getSystemService(LOCATION_SERVICE) as LocationManager }
	private val sensors by lazy { getSystemService(SENSOR_SERVICE) as SensorManager }
	private val motion by lazy { sensors.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) }

	/** Positions arrive on the thread of the history, so the phone stays awake until they are written. */
	private val worker by lazy { Handler(helper.looper) }
	@Volatile
	private var listening = false
	private var still = false
	private var lastMotion = 0L

	private val onMotion = object : TriggerEventListener() {
		override fun onTrigger(event: TriggerEvent?) {
			worker.post {
				lastMotion = System.currentTimeMillis()
				setStill(false)
			}
		}
	}

	/** No position for a long time: indoors, where searching with the GPS only costs battery. */
	private val onSilence = Runnable { setStill(true) }

	override fun onBind(intent: Intent?): IBinder? = null

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
		// Android ended the app and brought the service back by itself. Without "Allow all the time" it would run but get
		// no positions, so say that it is paused. Opening the app starts it properly.
		val blind = intent == null && !BacktrackHelper.canStartInBackground(app)
		if (intent?.action == ACTION_STOP) app.settings.BACKTRACK_ON.set(false)
		val on = app.settings.BACKTRACK_ON.get()
		try {
			// Always go to the foreground first: Android ends an app that starts this service and doesn't
			val notification = notification()
			if (Build.VERSION.SDK_INT >= 29) {
				startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
			} else {
				startForeground(NOTIFICATION_ID, notification)
			}
		} catch (e: Exception) {
			// Not allowed from the background, e.g. after Android ended the app. It starts again when the app is opened.
			log.error("Backtrack cannot run in the background now", e)
			if (on) showPaused(app)
			stopSelf(startId)
			return START_NOT_STICKY
		}
		if (!on) {
			stopSelf()
			return START_NOT_STICKY
		}
		if (blind || !BacktrackHelper.canRecord(app)) {
			showPaused(app)
			// Not when the app was opened just now and has asked for a start
			stopSelf(startId)
			return START_NOT_STICKY
		}
		if (!running) {
			running = true
			instance = this
			hidePaused(this)
			helper.onServiceStarted()
			listen()
		}
		return START_STICKY
	}

	@Synchronized
	@SuppressLint("MissingPermission")
	private fun listen() {
		if (!running) return
		listening = true
		val interval = app.settings.BACKTRACK_INTERVAL_SEC.get() * 1000L
		val gps = if (still) maxOf(interval, if (motion != null) STILL_GPS else STILL_GPS_NO_SENSOR) else interval
		// Each of these searches for Wi-Fi and wakes the phone, all night long. The motion sensor notices when it goes on.
		val network = if (still && motion != null) maxOf(interval, STILL_NETWORK) else interval
		for ((provider, time) in listOf(LocationManager.GPS_PROVIDER to gps, LocationManager.NETWORK_PROVIDER to network,
			LocationManager.PASSIVE_PROVIDER to interval)) {
			try {
				// Asking again replaces the earlier interval
				if (provider in manager.allProviders) manager.requestLocationUpdates(provider, time, 0f, this, helper.looper)
			} catch (e: Exception) {
				log.error("Backtrack: no $provider location", e)
			}
		}
		worker.removeCallbacks(onSilence)
		if (!still) worker.postDelayed(onSilence, SILENCE)
	}

	@Synchronized
	private fun setStill(value: Boolean) {
		if (!listening || still == value) return
		still = value
		try {
			if (still) motion?.let { sensors.requestTriggerSensor(onMotion, it) }
			else motion?.let { sensors.cancelTriggerSensor(onMotion, it) }
		} catch (e: Exception) {
			log.error("Backtrack: no motion sensor", e)
		}
		listen()
	}

	@Synchronized
	private fun stopListening() {
		listening = false
		worker.removeCallbacks(onSilence)
		manager.removeUpdates(this)
		motion?.let { sensors.cancelTriggerSensor(onMotion, it) }
	}

	override fun onLocationChanged(location: Location) {
		if (!listening) return
		val resting = helper.onLocation(location)
		worker.removeCallbacks(onSilence)
		if (resting) {
			// Someone walking around an office sets the sensor off all the time
			if (System.currentTimeMillis() - lastMotion > MOTION_PAUSE) setStill(true)
		} else {
			setStill(false)
		}
		if (!still) worker.postDelayed(onSilence, SILENCE)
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
		if (running && instance === this) {
			running = false
			instance = null
			stopListening()
			helper.onServiceStopped()
		}
		super.onDestroy()
	}

	private fun notification(): Notification {
		app.notificationHelper.createNotificationChannel()
		val stop = PendingIntent.getService(this, 72, Intent(this, BacktrackService::class.java).setAction(ACTION_STOP), FLAGS)
		return builder(this)
			.setContentTitle(getString(R.string.backtrack_running))
			.setContentText(getString(R.string.backtrack_running_descr))
			.setOngoing(true)
			.setCategory(NotificationCompat.CATEGORY_SERVICE)
			.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
			.addAction(0, getString(R.string.shared_string_turn_off), stop)
			.build()
	}

	companion object {
		private val log = PlatformUtil.getLog(BacktrackService::class.java)
		private const val NOTIFICATION_ID = 12
		private const val PAUSED_ID = 15
		private const val DAMAGED_ID = 16
		private const val ACTION_STOP = "stop_backtrack"
		private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

		/** How often to use the GPS while the phone stays in one place. */
		private const val STILL_GPS = 300_000L
		private const val STILL_GPS_NO_SENSOR = 120_000L
		private const val STILL_NETWORK = 120_000L
		private const val SILENCE = 600_000L
		private const val MOTION_PAUSE = 180_000L

		@Volatile
		var running = false
			private set

		@Volatile
		private var instance: BacktrackService? = null

		private fun open(context: Context): PendingIntent = PendingIntent.getActivity(context, 71,
			Intent(context, MapActivity::class.java)
				.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), FLAGS)

		private fun builder(context: Context) = NotificationCompat.Builder(context, NotificationHelper.NOTIFICATION_CHANEL_ID)
			.setSmallIcon(R.drawable.ic_notification_track)
			.setContentIntent(open(context))
			.setSilent(true)

		/** Without this the user would not know that nothing is recorded any more. Opening the app starts it again. */
		@SuppressLint("MissingPermission")
		fun showPaused(app: OsmandApplication) {
			try {
				app.notificationHelper.createNotificationChannel()
				NotificationManagerCompat.from(app).notify(PAUSED_ID, builder(app)
					.setContentTitle(app.getString(R.string.backtrack_paused))
					.setContentText(app.getString(R.string.backtrack_paused_descr))
					.setAutoCancel(true)
					.build())
			} catch (e: Exception) {
				log.error("Backtrack notification", e)
			}
		}

		@SuppressLint("MissingPermission")
		fun showDamaged(app: OsmandApplication) {
			try {
				app.notificationHelper.createNotificationChannel()
				val text = app.getString(R.string.backtrack_damaged_descr)
				NotificationManagerCompat.from(app).notify(DAMAGED_ID, builder(app)
					.setContentTitle(app.getString(R.string.backtrack_damaged))
					.setContentText(text)
					.setStyle(NotificationCompat.BigTextStyle().bigText(text))
					.setAutoCancel(true)
					.build())
			} catch (e: Exception) {
				log.error("Backtrack notification", e)
			}
		}

		fun hidePaused(context: Context) = NotificationManagerCompat.from(context).cancel(PAUSED_ID)

		/** Uses a changed interval at once. */
		fun refresh() {
			instance?.listen()
		}
	}
}
