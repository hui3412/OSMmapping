package net.osmand.plus.update

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import net.osmand.PlatformUtil
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.notifications.NotificationHelper

/** Keeps the app running while it gets an update, also with the screen off. Ends by itself. */
class UpdateService : Service() {

	private val app get() = application as OsmandApplication
	private val update by lazy { AppUpdate.get(app) }
	private var wakeLock: PowerManager.WakeLock? = null
	private var shown = ""
	private val listener: (AppUpdate.State) -> Unit = { onState(it) }

	override fun onBind(intent: Intent?): IBinder? = null

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
		try {
			// Always go to the foreground first: Android ends an app that starts this service and doesn't
			val notification = progress(update.state)
			if (Build.VERSION.SDK_INT >= 29) {
				startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
			} else {
				startForeground(NOTIFICATION_ID, notification)
			}
		} catch (e: Exception) {
			// The download still works as long as the app stays open
			log.error("The update cannot run in the background", e)
		}
		if (intent?.action == ACTION_STOP) {
			update.cancel()
		} else {
			NotificationManagerCompat.from(this).cancel(RESULT_ID)
			update.start(intent?.getBooleanExtra(ALLOW_METERED, false) == true)
		}
		if (update.state.busy) {
			update.addListener(listener)
			stayAwake()
		} else {
			stopSelf()
		}
		return START_NOT_STICKY
	}

	private fun stayAwake() {
		if (wakeLock != null) return
		val power = getSystemService(POWER_SERVICE) as PowerManager
		wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:update").apply {
			setReferenceCounted(false)
			acquire(MAX_TIME)
		}
	}

	private fun onState(state: AppUpdate.State) {
		if (state.busy) {
			val text = text(state)
			if (text != shown) {
				shown = text
				notify(NOTIFICATION_ID, progress(state))
			}
			return
		}
		update.removeListener(listener)
		if (state.step == AppUpdate.Step.READY && AppUpdate.isOnScreen() && !app.routingHelper.isFollowingMode) {
			startActivity(UpdateInstallActivity.intent(this))
		} else if (state.step == AppUpdate.Step.READY) {
			notify(RESULT_ID, result(getString(R.string.update_ready), getString(R.string.update_ready_descr),
				PendingIntent.getActivity(this, 74, UpdateInstallActivity.intent(this), FLAGS)))
		} else if (state.problem != null && !AppUpdate.isOnScreen()) {
			notify(RESULT_ID, result(getString(R.string.update_stopped), state.problem, open()))
		}
		stopSelf()
	}

	@SuppressLint("MissingPermission")
	private fun notify(id: Int, notification: Notification) {
		try {
			NotificationManagerCompat.from(this).notify(id, notification)
		} catch (e: SecurityException) {
			log.warn("No permission for notifications", e)
		}
	}

	/** Android 15 and later stop a download that takes more than six hours. It can carry on later. */
	override fun onTimeout(startId: Int, fgsType: Int) {
		update.cancel(keep = true)
		stopSelf()
	}

	override fun onDestroy() {
		update.removeListener(listener)
		wakeLock?.release()
		wakeLock = null
		super.onDestroy()
	}

	private fun open(): PendingIntent = PendingIntent.getActivity(this, 73, Intent(this, MapActivity::class.java)
		.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), FLAGS)

	private fun builder() = NotificationCompat.Builder(this, NotificationHelper.NOTIFICATION_CHANEL_ID)
		.setSmallIcon(R.drawable.ic_notification_save)
		.setSilent(true)

	private fun text(state: AppUpdate.State) = UpdateText.summary(this, state).orEmpty()

	private fun progress(state: AppUpdate.State): Notification {
		app.notificationHelper.createNotificationChannel()
		val stop = PendingIntent.getService(this, 75, Intent(this, UpdateService::class.java).setAction(ACTION_STOP), FLAGS)
		val percent = if (state.total > 0) (state.done * 100 / state.total).toInt() else 0
		return builder()
			.setContentTitle(getString(R.string.update_downloading))
			.setContentText(text(state))
			.setProgress(100, percent, state.total <= 0)
			.setContentIntent(open())
			.setOngoing(true)
			.setCategory(NotificationCompat.CATEGORY_PROGRESS)
			.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
			.addAction(0, getString(R.string.shared_string_cancel), stop)
			.build()
	}

	private fun result(title: String, text: String, tap: PendingIntent) = builder()
		.setContentTitle(title)
		.setContentText(text)
		.setStyle(NotificationCompat.BigTextStyle().bigText(text))
		.setContentIntent(tap)
		.setAutoCancel(true)
		.build()

	companion object {
		private val log = PlatformUtil.getLog(UpdateService::class.java)
		private const val NOTIFICATION_ID = 21
		private const val RESULT_ID = 22
		private const val ACTION_STOP = "stop_update"
		private const val ALLOW_METERED = "allow_metered"
		private const val MAX_TIME = 6 * 3_600_000L
		private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

		/** Call it from a page the user is looking at: Android refuses it in the background. */
		fun start(context: Context, allowMetered: Boolean) {
			ContextCompat.startForegroundService(context,
				Intent(context, UpdateService::class.java).putExtra(ALLOW_METERED, allowMetered))
		}
	}
}
