package net.osmand.plus.stm

import net.osmand.data.LatLon
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.stops.StopStays
import net.osmand.router.TransportRouteResult
import net.osmand.router.TransportRoutingConfiguration
import java.time.LocalDate
import java.time.ZonedDateTime

/** A stop of a timetable trip, and how many seconds to stay there. */
class TripStop(val location: LatLon, val name: String, val stay: Int) {
	companion object {
		/** The stops of the trip that is set up now. */
		@JvmStatic fun current(app: OsmandApplication): List<TripStop> = app.targetPointsHelper.intermediatePointsNavigation.map {
			TripStop(it.latLon, it.getRoutePointDescription(app, false), StopStays.seconds(app.settings, it.latLon))
		}
	}
}

/** When a stop is reached and left again, in seconds of the day, and the walk that ends there. */
class StopVisit(private val stop: TripStop, val arrive: Int, val walk: Int, val walkDist: Double) {
	val location: LatLon get() = stop.location
	val stay: Int get() = stop.stay
	val leave: Int get() = arrive + stay

	/** The address may have been found after the trip was planned. */
	fun name(app: OsmandApplication): String = app.targetPointsHelper.intermediatePoints
		.firstOrNull { it.latLon == location }?.getRoutePointDescription(app, false) ?: stop.name

	/** "Stop, stay 2 h" */
	fun title(app: OsmandApplication): String =
		if (stay > 0) app.getString(R.string.trip_stop_stay, StopStays.label(app, stay)) else app.getString(R.string.trip_stop)
}

/** Timetable trips with stops on the way, as the same results that trips without stops have. */
internal object StopTrips {

	class Options(app: OsmandApplication, mixed: Boolean) {
		private val settings = app.settings
		val walkSpeed = settings.STM_WALK_TENTHS.get().coerceIn(10, 100) / 36.0
		val buffer = settings.STM_BUFFER_MIN.get().coerceIn(0, 30) * 60
		val vehicleBuffer = settings.MIXED_VEHICLE_BUFFER_MIN.get().coerceIn(0, 30) * 60
		val limit = settings.STM_LIMIT.get().coerceIn(5, 100)
		val startMode = if (mixed) AccessMode.entries[settings.MIXED_START.get().coerceIn(0, 3)] else AccessMode.WALK
		val endMode = if (mixed) AccessMode.entries[settings.MIXED_END.get().coerceIn(0, 3)] else AccessMode.WALK
		val avoid = AvoidedRides.read(settings.STM_AVOID.get())
	}

	fun trips(app: OsmandApplication, places: List<LatLon>, moment: StmPlanner.Moment, options: Options,
		timetable: (LocalDate) -> StmRouter = { StmTimetable.loadedFor(it) ?: StmRouter().also { router -> StmTimetable.load(app, router, it) } }): StmTrips {
		// Nothing that runs before leaving, or after the time to be there, can be part of the trip
		val within = when {
			moment.daily -> 0..Int.MAX_VALUE
			moment.arrive -> Int.MIN_VALUE..moment.seconds
			else -> moment.seconds..Int.MAX_VALUE
		}
		return StmTrips(places.map { StmRouter.Point(it.latitude, it.longitude) }, options.walkSpeed, options.buffer,
			options.startMode.speed(options.walkSpeed), options.endMode.speed(options.walkSpeed),
			options.startMode != AccessMode.WALK, options.endMode != AccessMode.WALK, options.vehicleBuffer, within, options.avoid) { day ->
			timetable(moment.date.plusDays(day.toLong()))
		}
	}

	fun plan(trips: StmTrips, order: IntArray, stays: IntArray, moment: StmPlanner.Moment, limit: Int) = when {
		moment.daily -> trips.shortest(order, stays, limit)
		moment.arrive -> trips.arriving(order, stays, moment.seconds, limit)
		else -> trips.leaving(order, stays, moment.seconds, limit)
	}

	fun routes(app: OsmandApplication, cfg: TransportRoutingConfiguration, start: LatLon, stops: List<TripStop>, end: LatLon,
		mixed: Boolean): List<TransportRouteResult> {
		val moment = StmPlanner.moment()
		val options = Options(app, mixed)
		val trips = trips(app, listOf(start) + stops.map { it.location } + end, moment, options)
		val order = IntArray(stops.size + 1) { it + 1 }
		val stays = IntArray(stops.size + 2) { stops.getOrNull(it - 1)?.stay ?: 0 }
		val found = plan(trips, order, stays, moment, options.limit)
		AvoidChoices.hidesAll = found.isEmpty() && options.avoid != null &&
			plan(trips.withEverything(), order, stays, moment, 1).isNotEmpty()
		if (found.isEmpty() && !AvoidChoices.hidesAll) explain(app, trips, order, stays, moment, stops)
		return found.map { result(cfg, trips, it, stops, moment, options) }
	}

	/** Says why there is nothing to show. */
	private fun explain(app: OsmandApplication, trips: StmTrips, order: IntArray, stays: IntArray, moment: StmPlanner.Moment, stops: List<TripStop>) {
		val begin = when {
			moment.daily -> 8 * 3600
			// The rides before that time are known
			moment.arrive -> 0
			else -> moment.seconds
		}
		val missing = trips.missing(order, stays, begin)
		app.showToastMessage(when {
			missing != null && missing <= stops.size -> app.getString(R.string.stops_no_trip_to, stops[missing - 1].name)
			missing != null -> app.getString(R.string.stops_no_trip_to, app.getString(R.string.stops_your_destination))
			trips.trip(order, stays, begin)?.all { it.ride == null } == true -> app.getString(R.string.stops_all_walk)
			else -> app.getString(R.string.stops_no_trip_then)
		})
	}

	/** [stayOn] when the user is in the first vehicle already. */
	fun result(cfg: TransportRoutingConfiguration, trips: StmTrips, trip: List<StmTrips.Step>, stops: List<TripStop>,
		moment: StmPlanner.Moment, options: Options, stayOn: String? = null): ScheduledResult {
		val leave = trip.first().leave
		val finish = trip.last().arrive
		val now = ZonedDateTime.now(moment.zone)
		val home = if (moment.daily || moment.date != now.toLocalDate()) 0 else leave - now.toLocalTime().toSecondOfDay()
		val result = ScheduledResult(cfg, leave, finish, moment.date, home, options.walkSpeed, false, moment.daily)
		val end = trip.last()
		val endMode = if (end.ride == null) AccessMode.WALK else options.endMode
		val endSpeed = endMode.speed(options.walkSpeed)
		val endWalk = end.ride?.let { ride ->
			trips.exit(trips.router(end.day).stops[generateSequence(ride) { it.next }.last().end], end.to, true)
		} ?: (end.arrive - end.leave)
		var visits = ArrayList<StopVisit>()
		var ready = leave
		var last: ScheduledLeg? = null
		for (step in trip) {
			val lastStep = step === end
			var walk = step.arrive - step.leave
			if (step.ride != null) {
				val router = trips.router(step.day)
				val shift = step.day * StmTrips.DAY
				var previous: StmRouter.Ride? = null
				for (ride in generateSequence(step.ride) { it.next }) {
					val stop = router.stops[ride.start]
					val aboard = stayOn != null && result.segments.isEmpty()
					val atStart = step.from == 0 && previous == null && !aboard
					val access = if (aboard) 0 else previous?.let { trips.walk(router.stops[it.end].point, stop.point) } ?: trips.access(step.from, stop)
					val next = if (aboard) null else router.nextDeparture(ride)?.let { (time, estimated) -> time + shift to estimated }
					val leg = ScheduledLeg(ride.board + shift, ride.arrival + shift, if (aboard) 0 else ride.board + shift - ready - access,
						next.takeIf { visits.isEmpty() }, ride.trip.estimated, endWalk, leave, finish, endSpeed,
						if (atStart) options.startMode else AccessMode.WALK, if (lastStep && ride.next == null) endMode else AccessMode.WALK,
						IntArray(ride.to - ride.from + 1) { ride.trip.times[2 * (ride.from + it) + if (it == 0) 1 else 0] + shift })
					leg.following = next
					if (!aboard) leg.lastRide = LastRide.find(router, ride, moment.date.plusDays(step.day.toLong()), now.toLocalDateTime())
					if (aboard) leg.stayOn = stayOn
					if (previous != null) leg.tight = trips.finder(step, lastStep).find(ride, leg.waiting, next?.let { it.first - shift }, finish) {
						trips.rest(trip, step, { place -> stops[place - 1].stay }, it + shift)
					}
					leg.before = visits
					visits = ArrayList()
					leg.route = StmPlanner.line(router, ride.trip.pattern)
					leg.openLine = lineOpener(moment.date.plusDays(step.day.toLong()), ride)
					leg.start = ride.from
					leg.end = ride.to
					leg.depTime = -1
					leg.walkTime = access.toDouble()
					leg.walkDist = access * (if (atStart) options.startMode.speed(options.walkSpeed) else options.walkSpeed)
					leg.travelTime = (ride.arrival - ride.board).toDouble()
					leg.travelDistApproximate = leg.travelDist
					result.addSegment(leg)
					last = leg
					ready = ride.arrival + shift
					previous = ride
				}
				walk = trips.exit(router.stops[checkNotNull(previous).end], step.to, lastStep)
			}
			if (!lastStep) {
				val visit = StopVisit(stops[step.to - 1], step.arrive, walk, walk * options.walkSpeed)
				visits.add(visit)
				ready = visit.leave
			}
		}
		last?.after = visits
		result.setFinishWalkDist(endWalk * endSpeed)
		result.setRouteTime((finish - leave).toDouble())
		return result
	}
}
