package net.osmand.plus.tripend

import android.Manifest
import android.app.ActivityManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import net.osmand.Location
import net.osmand.PlatformUtil
import net.osmand.data.LatLon
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.notifications.NotificationHelper
import net.osmand.plus.parkwalk.ParkWalk
import net.osmand.plus.stm.ScheduledResult
import net.osmand.plus.stops.StopStays
import net.osmand.plus.tripend.TripEndRules.Trip
import net.osmand.util.MapUtils
import java.time.LocalTime
import java.time.ZoneId

/**
 * Ends navigation that nobody uses any more: when the app is closed, or after a long time in one place.
 * In the background it goes on as long as it moves.
 */
object TripEnd {

	private val log = PlatformUtil.getLog(TripEnd::class.java)
	private const val TICK = 60_000L
	private const val NOTIFICATION_ID = 17

	private val handler = Handler(Looper.getMainLooper())
	private var ticking: Runnable? = null
	private var place: LatLon? = null
	private var since = 0L
	private var stay = 0L
	private var hiddenAt = 0L

	private fun isTrip(app: OsmandApplication) = app.routingHelper.let { it.isFollowingMode || it.isPauseNavigation }

	private fun isPlan(app: OsmandApplication) = app.routingHelper.isRoutePlanningMode || app.targetPointsHelper.pointToNavigate != null

	/** Navigation was started, paused or ended. */
	@JvmStatic
	fun onChanged(app: OsmandApplication) {
		handler.post {
			if (!isTrip(app)) {
				ticking?.let { handler.removeCallbacks(it) }
				ticking = null
				return@post
			}
			NotificationManagerCompat.from(app).cancel(NOTIFICATION_ID)
			place = null
			since = SystemClock.elapsedRealtime()
			if (ticking == null) {
				stay = 0
				ticking = object : Runnable {
					override fun run() {
						if (tick(app)) handler.postDelayed(this, TICK) else ticking = null
					}
				}.also { handler.post(it) }
			} else save(app, trip(app))
		}
	}

	/** Whether the trip goes on. */
	private fun tick(app: OsmandApplication): Boolean {
		if (!isTrip(app)) return false
		val location = app.locationProvider.lastKnownLocation
		if (location != null && hasMoved(location)) {
			place = LatLon(location.latitude, location.longitude)
			since = SystemClock.elapsedRealtime()
		}
		val trip = trip(app)
		val still = SystemClock.elapsedRealtime() - since
		if (TripEndRules.isOver(trip, still, System.currentTimeMillis())) {
			log.info("Navigation ends after ${still / TripEndRules.MINUTE} minutes in one place")
			end(app)
			if (!trip.arrived) tell(app)
			return false
		}
		// a pause is not made longer
		if (!trip.paused) save(app, trip)
		return true
	}

	private fun hasMoved(location: Location): Boolean {
		val from = place ?: return true
		val distance = MapUtils.getDistance(from.latitude, from.longitude, location.latitude, location.longitude)
		return distance > TripEndRules.MOVED + if (location.hasAccuracy()) location.accuracy else 0f
	}

	private fun trip(app: OsmandApplication): Trip {
		val routing = app.routingHelper
		val stops = app.targetPointsHelper.intermediatePointsNavigation
		stops.forEach { stay = maxOf(stay, StopStays.seconds(app.settings, it.latLon) * 1000L) }
		return Trip(
			arrived = routing.isRouteWasFinished && stops.isEmpty() && ParkWalk.pending(app) == null,
			paused = routing.isPauseNavigation,
			open = app.settings.MAP_ACTIVITY_ENABLED || isInCar(app),
			stay = stay,
			transitEnd = if (routing.isPublicTransportMode) transitEnd(app) else 0)
	}

	private fun transitEnd(app: OsmandApplication): Long {
		val result = app.transportRoutingHelper.currentRouteResult as? ScheduledResult ?: return 0
		// Timetables count from noon minus 12 hours, which matters on days when the clock changes
		return (result.day.atTime(LocalTime.NOON).atZone(ZoneId.of("America/Toronto")).toEpochSecond() - 43200 + result.finish) * 1000
	}

	private fun isInCar(app: OsmandApplication) = app.carNavigationSession?.hasStarted() == true

	private fun save(app: OsmandApplication, trip: Trip) {
		val now = System.currentTimeMillis()
		app.settings.TRIP_KEPT.set("$now;${TripEndRules.keptUntil(trip, now)}")
	}

	private fun end(app: OsmandApplication) {
		// this one has no screen, so nothing is asked and no sheet is closed behind Android's back
		app.osmandMap.mapActions.stopNavigationWithoutConfirm()
		app.osmandMap.refreshMap()
	}

	private fun tell(app: OsmandApplication) {
		if (Build.VERSION.SDK_INT >= 33 &&
			ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
		app.notificationHelper.createNotificationChannel()
		val open = PendingIntent.getActivity(app, 77, Intent(app, MapActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
			PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
		NotificationManagerCompat.from(app).notify(NOTIFICATION_ID, NotificationCompat.Builder(app, NotificationHelper.NOTIFICATION_CHANEL_ID)
			.setSmallIcon(R.drawable.ic_action_start_navigation)
			.setContentTitle(app.getString(R.string.trip_end_title))
			.setContentText(app.getString(R.string.trip_end_text))
			.setContentIntent(open)
			.setAutoCancel(true)
			.build())
	}

	/** The app was swiped away. Its services, such as Backtrack, may go on, but navigation does not. */
	@JvmStatic
	fun onTaskRemoved(app: OsmandApplication) {
		// Another window of the app may still be open, and in the car the phone is not needed
		if (app.settings.MAP_ACTIVITY_ENABLED || isInCar(app)) return
		if (isTrip(app) || isPlan(app)) {
			log.info("Navigation ends: the app was closed")
			end(app)
		}
	}

	@JvmStatic
	fun onMapHidden(app: OsmandApplication) {
		hiddenAt = SystemClock.elapsedRealtime()
		if (!isTrip(app) && isPlan(app)) {
			val now = System.currentTimeMillis()
			app.settings.TRIP_KEPT.set("$now;${now + TripEndRules.PLAN}")
		}
	}

	/** A route that was only looked at yesterday is not shown today. */
	@JvmStatic
	fun onMapShown(app: OsmandApplication) {
		val away = hiddenAt != 0L && SystemClock.elapsedRealtime() - hiddenAt > TripEndRules.PLAN
		hiddenAt = 0
		if (away && !isTrip(app) && !isInCar(app) && isPlan(app)) end(app)
	}

	/** At the start of the app, before anything reads the last trip. */
	@JvmStatic
	fun onAppStart(app: OsmandApplication) {
		val settings = app.settings
		if (!settings.FOLLOW_THE_ROUTE.get() && settings.pointToNavigate == null) return
		val saved = settings.TRIP_KEPT.get().split(';').map { it.toLongOrNull() ?: 0 }
		val seen = saved.getOrElse(0) { 0 }
		val until = saved.getOrElse(1) { 0 }
		if (!TripEndRules.isOverAtStart(seen, until, closedAt(app), System.currentTimeMillis())) return
		log.info("The trip of the last time is over")
		settings.FOLLOW_THE_ROUTE.set(false)
		settings.FOLLOW_THE_GPX_ROUTE.set(null)
		// "Previous route" on the route screen still has them
		settings.clearIntermediatePoints()
		settings.clearPointToNavigate()
		settings.clearPointToStart()
	}

	/** When the app was last swiped away or stopped in Android's settings, 0 if something else ended it last. */
	private fun closedAt(app: OsmandApplication): Long {
		if (Build.VERSION.SDK_INT < 30) return 0
		return try {
			val last = app.getSystemService(ActivityManager::class.java)
				.getHistoricalProcessExitReasons(null, 0, 5).firstOrNull { it.processName == app.packageName }
			if (last?.reason == android.app.ApplicationExitInfo.REASON_USER_REQUESTED) last.timestamp else 0
		} catch (e: Exception) {
			log.error("Cannot see how the app was closed", e)
			0
		}
	}
}
