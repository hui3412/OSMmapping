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
import net.osmand.plus.BuildConfig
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
				notify(app, NOTIFICATION_ID, progress(state))
			}
			return
		}
		update.removeListener(listener)
		if (state.step == AppUpdate.Step.READY && AppUpdate.isOnScreen() && !app.routingHelper.isFollowingMode) {
			startActivity(UpdateInstallActivity.intent(this))
		} else if (state.step == AppUpdate.Step.READY) {
			showReady(app)
		} else if (state.problem != null && !AppUpdate.isOnScreen()) {
			showResult(app, getString(R.string.update_stopped), state.problem, open(app))
		}
		stopSelf()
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

	private fun text(state: AppUpdate.State) = UpdateText.summary(this, state).orEmpty()

	private fun progress(state: AppUpdate.State): Notification {
		app.notificationHelper.createNotificationChannel()
		val stop = PendingIntent.getService(this, 75, Intent(this, UpdateService::class.java).setAction(ACTION_STOP), FLAGS)
		val percent = if (state.total > 0) (state.done * 100 / state.total).toInt() else 0
		return builder(app)
			.setContentTitle(getString(R.string.update_downloading))
			.setContentText(text(state))
			.setProgress(100, percent, state.total <= 0)
			.setContentIntent(open(app))
			.setOngoing(true)
			.setCategory(NotificationCompat.CATEGORY_PROGRESS)
			.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
			.addAction(0, getString(R.string.shared_string_cancel), stop)
			.build()
	}

	companion object {
		private val log = PlatformUtil.getLog(UpdateService::class.java)
		private const val NOTIFICATION_ID = 21
		private const val RESULT_ID = 22
		private const val UPDATED_ID = 76
		private const val ACTION_STOP = "stop_update"
		private const val ALLOW_METERED = "allow_metered"
		private const val MAX_TIME = 6 * 3_600_000L
		private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

		private fun open(app: OsmandApplication): PendingIntent = PendingIntent.getActivity(app, 73,
			Intent(app, MapActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), FLAGS)

		private fun builder(app: OsmandApplication) = NotificationCompat.Builder(app, NotificationHelper.NOTIFICATION_CHANEL_ID)
			.setSmallIcon(R.drawable.ic_notification_save)
			.setSilent(true)

		@SuppressLint("MissingPermission")
		private fun notify(app: OsmandApplication, id: Int, notification: Notification) {
			try {
				NotificationManagerCompat.from(app).notify(id, notification)
			} catch (e: SecurityException) {
				log.warn("No permission for notifications", e)
			}
		}

		private fun showResult(app: OsmandApplication, title: String, text: String, tap: PendingIntent, more: String = text,
			id: Int = RESULT_ID) {
			app.notificationHelper.createNotificationChannel()
			notify(app, id, builder(app)
				.setContentTitle(title)
				.setContentText(text)
				.setStyle(NotificationCompat.BigTextStyle().bigText(more))
				.setContentIntent(tap)
				.setAutoCancel(true)
				.build())
		}

		fun showReady(app: OsmandApplication) = showResult(app, app.getString(R.string.update_ready),
			app.getString(R.string.update_ready_descr), PendingIntent.getActivity(app, 74, UpdateInstallActivity.intent(app), FLAGS))

		/** Opened up, it lists what is new. */
		fun showUpdated(app: OsmandApplication, news: List<WhatsNew.Release>) {
			val text = app.getString(R.string.update_done_descr)
			showResult(app, app.getString(R.string.update_done, BuildConfig.VERSION_CODE.toString()), text, open(app),
				(listOf(text) + news.flatMap { it.changes }.map { "• $it" }).joinToString("\n"), UPDATED_ID)
		}

		/** "Ready" or "stopped", once that is no longer so. */
		fun hideResult(app: OsmandApplication) = NotificationManagerCompat.from(app).cancel(RESULT_ID)

		/** The app was opened, maybe not by tapping the notification. */
		fun hideUpdated(app: OsmandApplication) = NotificationManagerCompat.from(app).cancel(UPDATED_ID)

		/** Call it from a page the user is looking at: Android refuses it in the background. */
		fun start(context: Context, allowMetered: Boolean) {
			ContextCompat.startForegroundService(context,
				Intent(context, UpdateService::class.java).putExtra(ALLOW_METERED, allowMetered))
		}
	}
}
