package net.osmand.plus.times

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import net.osmand.Location
import net.osmand.data.LatLon
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.batterysaver.BatterySaver
import net.osmand.plus.routing.RouteCalculationParams
import net.osmand.plus.routing.RouteService
import net.osmand.plus.routing.RoutingHelper
import net.osmand.plus.routing.RoutingHelperUtils
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.stm.AccessMode
import net.osmand.plus.stm.OnBoard
import net.osmand.plus.stm.StmPlanner
import net.osmand.plus.stm.StmRouter
import net.osmand.plus.stm.StmTimetable
import net.osmand.plus.stm.StopTrips
import net.osmand.plus.stm.TripStop
import net.osmand.plus.routing.OtherRoutes
import net.osmand.plus.alongroute.AlongSearch
import net.osmand.plus.stops.OrderSearch
import net.osmand.plus.utils.OsmAndFormatter
import net.osmand.router.GeneralRouter.RoutingParameterType
import net.osmand.router.RouteCalculationProgress
import net.osmand.util.MapUtils
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.Future

/**
 * Travel times for any mode, calculated beside the navigation: road routes go through
 * [RoutingHelper.startSideCalculation] and timetables through a router of their own, so the active route, its settings
 * and its listeners are never touched. A real calculation always goes first. Nothing runs during navigation, or when no
 * screen asks. Use on the main thread.
 */
internal class TravelTimes private constructor(private val app: OsmandApplication) : TimeQueue.Host<TravelTimes.Trip> {

	enum class Kind { ROAD, TIMETABLE }

	/** [planned] for the trip on the route screen. The rest is for timetables only: [live] when [moment] goes on with the clock. */
	class Trip(val mode: ApplicationMode, val kind: Kind, val from: LatLon, val stops: List<TripStop>, val to: LatLon,
		val planned: Boolean, val moment: StmPlanner.Moment? = null, val live: Boolean = true, val options: StopTrips.Options? = null)

	private val settings = app.settings
	private val handler = Handler(Looper.getMainLooper())
	private val steady = SteadyStart()
	private val queue = TimeQueue(this)
	private val tick = Runnable { queue.run() }
	private var progress: RouteCalculationProgress? = null
	private var timetable: Future<*>? = null

	// For the screens

	fun seconds(job: TimeQueue.Job<Trip>): Int? = queue.seconds(job.key)

	/** Remembers the time of the real route. */
	fun put(job: TimeQueue.Job<Trip>, seconds: Int) = queue.put(job.key, seconds)

	/** Calculates what is missing after [delay], in this order. Replaces what this client asked for before. */
	fun request(client: Any, jobs: List<TimeQueue.Job<Trip>>, delay: Long, onTime: (TimeKey, Int?) -> Unit) =
		// To save power only the route screen gets new times
		queue.request(client, if (BatterySaver.isOn()) jobs.filter { it.work.planned } else jobs, delay, onTime)

	fun cancel(client: Any) = queue.cancel(client)

	/** Where the user is, the same place until it makes a difference. */
	fun position(): LatLon? = app.locationProvider.lastStaleKnownLocation?.let {
		val (lat, lon) = steady.of(it.latitude, it.longitude)
		LatLon(lat, lon)
	}

	/** Null when no time can be given for this trip, so that nothing has to be shown. */
	fun trip(mode: ApplicationMode, from: LatLon, to: LatLon, stops: List<TripStop> = emptyList(),
		planned: Boolean = false, leaveNow: Boolean = false): TimeQueue.Job<Trip>? {
		val kind = kindOf(mode) ?: return null
		val places = listOf(from) + stops.map { it.location } + to
		if (!isInReach(mode, kind, places)) return null
		val trip: Trip
		val variant: String
		if (kind == Kind.ROAD) {
			trip = Trip(mode, kind, from, stops, to, planned)
			variant = roadSettings(mode)
		} else {
			val now = ZonedDateTime.now(StmPlanner.moment().zone)
			val moment = if (leaveNow) momentNow(now, false) else StmPlanner.moment()
			val live = leaveNow || StmPlanner.isLive()
			// Only the timetable of today is in memory, and a second one may not fit
			if (moment.date != now.toLocalDate()) return null
			// It has no trips that began yesterday to look back at
			if (moment.arrive && moment.seconds < EARLIEST_ARRIVAL) return null
			val options = StopTrips.Options(app, mode == ApplicationMode.MIXED)
			trip = Trip(mode, kind, from, stops, to, planned, moment, live, options)
			variant = listOf(moment.date, if (live) "now" else moment.seconds, moment.arrive, moment.daily, options.walkSpeed,
				options.buffer, options.vehicleBuffer, options.startMode, options.endMode, options.avoid, stops.map { it.stay }).joinToString()
		}
		val positions = places.flatMap { listOf(it.latitude, it.longitude) }.toDoubleArray()
		return TimeQueue.Job(TimeKey(mode.stringKey, TimeKey.places(*positions), variant), trip)
	}

	/** The mode Directions would use: in "Browse map" that is the one of the last trip. */
	fun currentMode(): ApplicationMode {
		val selected = settings.applicationMode
		if (selected != ApplicationMode.DEFAULT) return selected
		val standard = settings.DEFAULT_APPLICATION_MODE.get()
		if (standard != ApplicationMode.DEFAULT) return standard
		return settings.LAST_ROUTING_APPLICATION_MODE?.takeIf { it != ApplicationMode.DEFAULT }
			?: ApplicationMode.values(app).firstOrNull { it != ApplicationMode.DEFAULT } ?: selected
	}

	/** False when a trip is planned or followed, so that times from here to another place make no sense. */
	fun isIdle(): Boolean = app.routingHelper.let {
		!app.isApplicationInitializing && !it.isFollowingMode && !it.isPauseNavigation && !it.isRoutePlanningMode
	}

	/** True when the route screen may compare modes. */
	fun isPlanning(): Boolean = app.routingHelper.let {
		!app.isApplicationInitializing && it.isRoutePlanningMode && !it.isFollowingMode && !it.isPauseNavigation
			// A track is the same for every mode, and nobody is on board of another vehicle
			&& it.currentGPXRoute == null && OnBoard.startPoint() == null
	}

	/** True while a screen waits for the times of the planned trip. */
	fun isWorking(): Boolean = queue.any { it.planned }

	fun isCalculatingRoute() = app.routingHelper.isRouteBeingCalculated || app.transportRoutingHelper.isRouteBeingCalculated

	// What can be calculated

	/** Null when this mode would need another app or the internet. */
	private fun kindOf(mode: ApplicationMode): Kind? = when {
		mode == ApplicationMode.DEFAULT -> null
		mode == ApplicationMode.TIMETABLE || mode == ApplicationMode.MIXED -> Kind.TIMETABLE
		mode.isDerivedRoutingFrom(ApplicationMode.PUBLIC_TRANSPORT) -> null
		mode.routeService == RouteService.OSMAND || mode.routeService == RouteService.STRAIGHT -> Kind.ROAD
		else -> null
	}

	private fun isInReach(mode: ApplicationMode, kind: Kind, places: List<LatLon>): Boolean {
		val distance = places.zipWithNext { a, b -> MapUtils.getDistance(a, b) }.sum()
		if (distance < ALREADY_THERE) return false
		if (kind == Kind.TIMETABLE) return distance < MAX_TRANSIT_DISTANCE
		val longest = if (mode.isDerivedRoutingFrom(ApplicationMode.PEDESTRIAN)) MAX_WALK else MAX_TRIP
		return distance / mode.defaultSpeed.coerceAtLeast(0.5f) < longest
	}

	/** Everything that RouteProvider puts into a route of this mode, so that a changed setting gives a new time. */
	private fun roadSettings(mode: ApplicationMode): String {
		val values = StringBuilder()
		fun add(value: Any?) {
			values.append(value).append('|')
		}
		add(mode.routeService)
		add(mode.routingProfile)
		add(mode.derivedProfile)
		add(mode.defaultSpeed)
		add(mode.minSpeed)
		add(mode.maxSpeed)
		add(settings.FAST_ROUTE_MODE.getModeValue(mode))
		add(settings.ROUTE_CALCULATION_METHOD.getModeValue(mode))
		add(settings.ENABLE_TIME_CONDITIONAL_ROUTING.getModeValue(mode))
		if (mode == ApplicationMode.EBIKE) add(settings.EBIKE_SHORTCUTS.get())
		add(app.avoidSpecificRoads.impassableRoadsCoordinates)
		add(app.avoidSpecificRoads.pointsHelper.getSelectedFilesForMode(mode))
		val router = app.getRouter(app.getRoutingConfigForMode(mode), mode)
		if (router != null) for ((key, parameter) in RoutingHelperUtils.getParametersForDerivedProfile(mode, router)) {
			add(if (parameter.type == RoutingParameterType.BOOLEAN)
				settings.getCustomRoutingBooleanProperty(key, parameter.defaultBoolean).getModeValue(mode)
			else settings.getCustomRoutingProperty(key, parameter.defaultString).getModeValue(mode))
		}
		return values.toString()
	}

	// The work

	override fun now() = SystemClock.elapsedRealtime()

	override fun wake(delay: Long) {
		handler.removeCallbacks(tick)
		handler.postDelayed(tick, delay)
	}

	override fun sleep() = handler.removeCallbacks(tick)

	override fun mayRun(work: Trip): Boolean = settings.MAP_ACTIVITY_ENABLED && !OrderSearch.isActive && !AlongSearch.isActive && !OtherRoutes.isSearching
		&& (if (work.planned) isPlanning() else isIdle()) && !isCalculatingRoute()

	override fun start(job: TimeQueue.Job<Trip>, ticket: Int): Boolean {
		progress = null
		timetable = null
		return if (job.work.kind == Kind.TIMETABLE) startTimetable(job, ticket) else startRoad(job, ticket)
	}

	private fun startRoad(job: TimeQueue.Job<Trip>, ticket: Int): Boolean {
		val trip = job.work
		val next = RouteCalculationProgress()
		val params = RouteCalculationParams()
		params.ctx = app
		params.mode = trip.mode
		params.start = Location("", trip.from.latitude, trip.from.longitude)
		params.end = trip.to
		if (trip.stops.isNotEmpty()) params.intermediates = trip.stops.map { it.location }
		params.silent = true
		params.calculationProgress = next
		RoutingHelper.applyApplicationSettings(params, settings, trip.mode)
		val started = app.routingHelper.startSideCalculation(params) { route ->
			val seconds = if (route.isCalculated) route.travelTime else null
			handler.post { queue.finished(ticket, job.key, seconds) }
		}
		if (started) progress = next
		return started
	}

	private fun startTimetable(job: TimeQueue.Job<Trip>, ticket: Int): Boolean {
		timetable = StmTimetable.hold(app, { router, day -> timetableTime(job.work, router, day) }) {
			queue.finished(ticket, job.key, it)
		}
		return true
	}

	/** A calculation that ran out of memory still answers. */
	override fun isLost(ticket: Int) = progress?.let { it.isCancelled && !it.memoryLimitExceeded } ?: false

	override fun stop(ticket: Int) {
		progress?.isCancelled = true
		timetable?.cancel(true)
		progress = null
		timetable = null
	}

	override fun changed() {
		if (!queue.any { it.kind == Kind.TIMETABLE }) StmTimetable.letGo()
	}

	/** The first trip that the route screen would show, on the way only: without the time at the stops. In the background. */
	private fun timetableTime(trip: Trip, loaded: StmRouter, day: LocalDate): Int? {
		val options = trip.options ?: return null
		val chosen = trip.moment ?: return null
		val moment = if (trip.live) momentNow(ZonedDateTime.now(chosen.zone), chosen.arrive) else chosen
		if (moment.date != day) return null
		fun point(place: LatLon) = StmRouter.Point(place.latitude, place.longitude)
		val leave: Int
		val finish: Int
		var stays = 0
		if (trip.stops.isEmpty()) {
			val router = StmRouter(options.walkSpeed, options.buffer, 5, options.startMode.speed(options.walkSpeed),
				options.endMode.speed(options.walkSpeed), moment.arrive, options.vehicleBuffer)
			router.avoid = options.avoid
			// Planning writes in the stops and trips, so take light copies and leave the ones of the planner alone
			router.stops = Array(loaded.stops.size) { index -> loaded.stops[index].let { StmRouter.Stop(it.name, it.point, it.rail) } }
			for (one in loaded.trips) router.trips.add(StmRouter.Trip(one.pattern, one.times, one.estimated))
			val option = router.plan(point(trip.from), point(trip.to), moment.seconds, moment.daily,
				options.startMode != AccessMode.WALK, options.endMode != AccessMode.WALK).firstOrNull() ?: return null
			leave = option.leave
			finish = option.ride.finish
		} else {
			val places = listOf(trip.from) + trip.stops.map { it.location } + trip.to
			val trips = StopTrips.trips(app, places, moment, options) { date ->
				// Trips that need the next day are left out
				require(date == day)
				loaded
			}
			val order = IntArray(trip.stops.size + 1) { it + 1 }
			val stay = IntArray(trip.stops.size + 2) { trip.stops.getOrNull(it - 1)?.stay ?: 0 }
			val steps = StopTrips.plan(trips, order, stay, moment, 1).firstOrNull() ?: return null
			leave = steps.first().leave
			finish = steps.last().arrive
			stays = stay.sum()
		}
		// "18 min" would be misleading when the first bus leaves in the morning
		val wait = if (moment.daily) 0 else if (moment.arrive) moment.seconds - finish else leave - moment.seconds
		return if (wait < MAX_WAIT) finish - leave - stays else null
	}

	private fun momentNow(now: ZonedDateTime, arrive: Boolean) =
		StmPlanner.Moment(now.toLocalDate(), now.toLocalTime().toSecondOfDay(), arrive, false)

	companion object {
		private const val ALREADY_THERE = 100.0
		private const val MAX_TRANSIT_DISTANCE = 80_000.0
		/** Seconds in a straight line at the mode's normal speed. */
		private const val MAX_TRIP = 4 * 3600.0
		private const val MAX_WALK = 2 * 3600.0
		private const val MAX_WAIT = 90 * 60
		private const val EARLIEST_ARRIVAL = 4 * 3600

		private var shared: TravelTimes? = null

		fun of(app: OsmandApplication): TravelTimes = shared ?: TravelTimes(app).also { shared = it }

		/** "12 min" or "1 h 05", short enough for a narrow place. */
		fun short(app: OsmandApplication, seconds: Int): String {
			val hours = seconds / 3600
			val minutes = seconds / 60 % 60
			return when {
				hours == 0 -> OsmAndFormatter.getFormattedDuration(seconds.toLong(), app)
				minutes == 0 -> app.getString(R.string.travel_time_hours, hours)
				else -> app.getString(R.string.travel_time_hours_minutes, hours, minutes)
			}
		}
	}
}
