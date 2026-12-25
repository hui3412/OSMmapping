package net.osmand.plus.stm

import android.view.View
import android.widget.ImageView
import android.widget.TextView
import net.osmand.Location
import net.osmand.data.LatLon
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.routepreparationmenu.AddPointBottomSheetDialog
import net.osmand.plus.routepreparationmenu.data.PointType
import net.osmand.plus.utils.ColorUtilities
import net.osmand.router.TransportRoutePlanner.TransportRouteResultSegment
import net.osmand.router.TransportRouteResult
import net.osmand.router.TransportRoutingConfiguration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * The ride the user is in already, after "I'm on board". While it is set, transit trips start in that vehicle. It is
 * only in memory and forgotten with any other start, travel mode or time, and when the trip or the ride ends.
 */
object OnBoard {

	/** A ride with what is needed to show it and to follow it without the timetable. */
	internal class Active(val ride: OnBoardRide, val points: List<StmRouter.Point>, val line: RideLine)

	private val zone = ZoneId.of("America/Toronto")
	private const val AFTER_GETTING_OFF = 5 * 60_000L
	private const val POSITION_AGE = 30

	@Volatile private var active: Active? = null
	/** By then the user has left the vehicle on every trip that was found. */
	@Volatile private var over = Long.MAX_VALUE
	private var starting = false

	/** Seconds since the start of that day in the timetable. */
	internal fun seconds(day: LocalDate): Int {
		val now = LocalDateTime.now(zone)
		return (ChronoUnit.DAYS.between(day, now.toLocalDate()) * 86400 + now.toLocalTime().toSecondOfDay()).toInt()
	}

	/** Null for a position without a time that makes sense. */
	internal fun fix(location: Location, now: Int): RideFix? {
		val age = (System.currentTimeMillis() - location.time) / 1000
		if (age > 86400) return null
		return RideFix(StmRouter.Point(location.latitude, location.longitude), now - age.toInt().coerceAtLeast(0),
			if (location.hasAccuracy()) location.accuracy else 60f, if (location.hasSpeed()) location.speed else null,
			if (location.hasBearing()) location.bearing else null)
	}

	/** Where it is now, or null when the user is not on board. */
	internal fun current(): OnBoardRide? {
		val ride = active?.ride ?: return null
		return if (System.currentTimeMillis() > over) null else ride.at(seconds(ride.day))
	}

	/** The next stop, where the trip starts. */
	@JvmStatic
	fun startPoint(): LatLon? {
		val points = active?.points ?: return null
		return current()?.let { points[it.next] }?.let { LatLon(it.lat, it.lon) }
	}

	// Start and end

	/** Call in the background. */
	internal fun prepare(finder: RideFinder, router: StmRouter, ride: OnBoardRide) =
		Active(ride, ride.pattern.path.indices.map { router.stops[ride.pattern.stop(it)].point }, finder.line(ride.pattern))

	/** The user has confirmed the ride. Keeps a destination that is set, or asks for one. */
	internal fun start(activity: MapActivity, confirmed: Active) {
		val app = activity.app
		active = confirmed
		over = Long.MAX_VALUE
		StmPlanner.leaveNow()
		if (isPlanned(app)) {
			// Only the stop was corrected
			replan(app)
			return
		}
		starting = true
		try {
			activity.mapActions.enterRoutePlanningMode(null, null)
		} finally {
			starting = false
		}
		if (app.targetPointsHelper.pointToNavigate == null) {
			// After the route screen, which it belongs to
			app.runInUIThread({
				if (active != null && app.targetPointsHelper.pointToNavigate == null) {
					AddPointBottomSheetDialog.showInstance(activity, PointType.TARGET)
				}
			}, 600)
		}
	}

	/** A trip from somewhere else begins, or the start was changed. */
	@JvmStatic
	fun onStartChanged() {
		if (!starting) active = null
	}

	@JvmStatic
	fun onModeChanged(app: OsmandApplication) {
		if (!starting && active != null) app.runInUIThread { stop(app) }
	}

	/** Plans from the user's position again. False when the user was not on board. */
	@JvmStatic
	fun stop(app: OsmandApplication): Boolean {
		if (active == null) return false
		active = null
		replan(app)
		return true
	}

	private fun isPlanned(app: OsmandApplication) = app.routingHelper.isRoutePlanningMode || app.routingHelper.isFollowingMode

	private fun replan(app: OsmandApplication) {
		if (isPlanned(app)) app.targetPointsHelper.updateRouteAndRefresh(true)
		app.osmandMap.mapView.mapActivity?.mapRouteInfoMenu?.updateMenu()
	}

	// The trip

	@JvmStatic
	fun isAboard(leg: TransportRouteResultSegment?) = leg is ScheduledLeg && leg.stayOn != null

	/** Where a route is drawn from: not from the user's position when it starts in a vehicle. */
	@JvmStatic
	fun routeStart(route: TransportRouteResult?, start: LatLon?): LatLon? =
		route?.segments?.firstOrNull()?.takeIf { isAboard(it) }?.getStart()?.location ?: start

	/** Null when the user is not on board. Runs in the background. */
	internal fun routes(app: OsmandApplication, cfg: TransportRoutingConfiguration, end: LatLon, mixed: Boolean,
		stops: List<TripStop>): List<TransportRouteResult>? {
		val known = active ?: return null
		val today = LocalDate.now(zone)
		val now = seconds(today)
		var ride = known.ride.on(today)
		// A bus in traffic is not where the timetable says
		val position = app.locationProvider.lastKnownLocation?.let { fix(it, now) }
		if (position != null && ride.pattern.type != "subway" && now - position.time <= POSITION_AGE && position.accuracy <= 60) {
			ride = ride.corrected(known.line, position)
		}
		val there = ride.at(now)
		if (there == null || System.currentTimeMillis() > over) {
			app.runInUIThread { if (active === known) stop(app) }
			return emptyList()
		}
		val options = StopTrips.Options(app, mixed)
		fun timetable(date: LocalDate) = StmTimetable.loadedFor(date) ?: StmRouter().also { StmTimetable.load(app, it, date) }
		val router = timetable(today)
		val places = (stops.map { it.location } + end).map { StmRouter.Point(it.latitude, it.longitude) }
		fun planner(avoid: AvoidedRides?) = OnBoardTrips(router, there, places, now, options.buffer, options.vehicleBuffer,
			options.endMode != AccessMode.WALK) { points, within ->
			StmTrips(points, options.walkSpeed, options.buffer, options.walkSpeed, options.endMode.speed(options.walkSpeed), false,
				options.endMode != AccessMode.WALK, options.vehicleBuffer, within, avoid) { day -> if (day == 0) router else timetable(today.plusDays(day.toLong())) }
		}
		val order = IntArray(places.size) { it + 1 }
		val stays = IntArray(places.size + 1) { stops.getOrNull(it - 1)?.stay ?: 0 }
		val planner = planner(options.avoid)
		val found = planner.plan(order, stays, options.limit.coerceAtMost(MOST))
		AvoidChoices.hidesAll = found.isEmpty() && options.avoid != null && planner(null).plan(order, stays, 1).isNotEmpty()
		if (found.isEmpty() && !AvoidChoices.hidesAll) app.showToastMessage(app.getString(R.string.stops_no_trip_then))
		val moment = StmPlanner.Moment(today, now, false, false)
		val results = found.map { trip ->
			val first = checkNotNull(trip.first().ride)
			StopTrips.result(cfg, planner.trips, trip, stops, moment, options, app.getString(R.string.on_board_stay))
				.also { it.advice = advice(app, planner.trips.router(trip.first().day), first, there) }
		}
		synchronized(this) {
			if (active === known) {
				active = Active(ride, known.points, known.line)
				val leaves = found.maxOfOrNull { it.first().ride!!.arrival + it.first().day * StmTrips.DAY }
				over = if (leaves == null) Long.MAX_VALUE else System.currentTimeMillis() + (leaves - now) * 1000L + AFTER_GETTING_OFF
			}
		}
		return results
	}

	private fun advice(app: OsmandApplication, router: StmRouter, first: StmRouter.Ride, ride: OnBoardRide): String {
		val stop = OnBoardRide.stopName(router, first.trip.pattern, first.to)
		return when {
			OnBoardTrips.turnsBack(router, first) ->
				app.getString(R.string.on_board_go_back, stop, StmBoard.shortHead(first.next!!.trip.pattern.head))
			first.to == ride.next -> app.getString(R.string.on_board_get_off, stop)
			else -> app.getString(R.string.on_board_stay_to, stop)
		}
	}

	// In place of the start on the route screen

	/** Call after the row was set up as usual. */
	@JvmStatic
	fun updateRow(activity: MapActivity, view: View, night: Boolean) {
		val ride = current()
		val button = view.findViewById<View>(R.id.from_button)
		view.findViewById<TextView>(R.id.fromTitle).setText(if (ride == null) R.string.route_from else R.string.on_board)
		button.contentDescription = activity.getString(if (ride == null) R.string.shared_string_swap else R.string.on_board_end)
		if (ride == null) return
		view.findViewById<TextView>(R.id.fromText).text = activity.getString(R.string.on_board_line_toward, ride.ref, ride.head)
		view.findViewById<View>(R.id.FromLayout).setOnClickListener { OnBoardSheet.show(activity, true) }
		view.findViewById<View>(R.id.from_button_description).visibility = View.GONE
		view.findViewById<ImageView>(R.id.from_button_image_view).setImageDrawable(activity.app.uiUtilities.getPaintedIcon(
			R.drawable.ic_action_close, ColorUtilities.getDefaultIconColor(activity, night)))
		button.visibility = View.VISIBLE
		button.setOnClickListener { stop(activity.app) }
	}

	/** False when the user is not on board. */
	@JvmStatic
	fun updateIcon(activity: MapActivity, view: View, night: Boolean): Boolean {
		val ride = current() ?: return false
		view.findViewById<ImageView>(R.id.fromIcon).setImageDrawable(activity.app.uiUtilities.getPaintedIcon(
			icon(ride.pattern.type), ColorUtilities.getActiveColor(activity, night)))
		return true
	}

	private fun icon(type: String) = when (type) {
		"subway" -> R.drawable.ic_action_transport_subway
		"bus" -> R.drawable.ic_action_bus_dark
		else -> R.drawable.ic_action_train
	}

	private const val MOST = 5
}

/** The positions of the last hour while the map was open. The last one before a station tells where the métro was taken. */
internal object RecentPositions {
	private const val KEEP = 3600_000L
	private const val EVERY = 1500L
	private const val EVERY_OLD = 20_000L
	private val seen = ArrayList<Location>()

	/** Call on the main thread. */
	fun add(location: Location) {
		val time = location.time
		val last = seen.lastOrNull()?.time ?: 0L
		// A clock that was set back would leave the old ones at the end
		if (time < last - 60_000) seen.clear() else if (time < last + EVERY) return
		seen.add(location)
		val now = System.currentTimeMillis()
		var kept = 0L
		seen.removeAll { old ->
			val drop = now - old.time > KEEP || now - old.time > 60_000 && old.time - kept < EVERY_OLD
			if (!drop) kept = old.time
			drop
		}
	}

	fun all(): List<Location> = seen.toList()
}
