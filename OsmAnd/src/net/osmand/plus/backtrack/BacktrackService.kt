package net.osmand.plus.backtrack

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import net.osmand.PlatformUtil
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.notifications.NotificationHelper

/**
 * Records the general backtrack while the app is closed or the screen is off. It asks for a position only now and then,
 * so the GPS sleeps in between, and also uses positions other apps have already asked for.
 */
class BacktrackService : Service(), LocationListener {

	private val app get() = application as OsmandApplication
	private val manager by lazy { getSystemService(LOCATION_SERVICE) as LocationManager }

	override fun onBind(intent: Intent?): IBinder? = null

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
		if (intent?.action == ACTION_STOP) app.settings.BACKTRACK_ON.set(false)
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
			stopSelf()
			return START_NOT_STICKY
		}
		if (!app.settings.BACKTRACK_ON.get()) {
			stopSelf()
			return START_NOT_STICKY
		}
		if (!running) {
			running = true
			listen()
		}
		return START_STICKY
	}

	@SuppressLint("MissingPermission")
	private fun listen() {
		val interval = app.settings.BACKTRACK_INTERVAL_SEC.get() * 1000L
		for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
			try {
				if (provider in manager.allProviders) {
					manager.requestLocationUpdates(provider, interval, 0f, this, Looper.getMainLooper())
				}
			} catch (e: Exception) {
				log.error("Backtrack: no $provider location", e)
			}
		}
	}

	override fun onLocationChanged(location: Location) = BacktrackHelper.get(app).onLocation(location)

	// Needed on older Android versions, which call these without a default
	override fun onProviderEnabled(provider: String) = Unit
	override fun onProviderDisabled(provider: String) = Unit
	@Deprecated("Deprecated in Java")
	override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

	override fun onDestroy() {
		manager.removeUpdates(this)
		running = false
		super.onDestroy()
	}

	private fun notification(): android.app.Notification {
		app.notificationHelper.createNotificationChannel()
		val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
		val open = PendingIntent.getActivity(this, 71, Intent(this, MapActivity::class.java)
			.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
		val stop = PendingIntent.getService(this, 72, Intent(this, BacktrackService::class.java).setAction(ACTION_STOP), flags)
		return NotificationCompat.Builder(this, NotificationHelper.NOTIFICATION_CHANEL_ID)
			.setSmallIcon(R.drawable.ic_notification_track)
			.setContentTitle(getString(R.string.backtrack_running))
			.setContentText(getString(R.string.backtrack_running_descr))
			.setContentIntent(open)
			.setOngoing(true)
			.setSilent(true)
			.setCategory(NotificationCompat.CATEGORY_SERVICE)
			.addAction(0, getString(R.string.shared_string_turn_off), stop)
			.build()
	}

	companion object {
		private val log = PlatformUtil.getLog(BacktrackService::class.java)
		private const val NOTIFICATION_ID = 12
		private const val ACTION_STOP = "stop_backtrack"

		@Volatile
		var running = false
			private set
	}
}
