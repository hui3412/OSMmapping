package net.osmand.plus.stops

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import net.osmand.Location
import net.osmand.PlatformUtil
import net.osmand.data.LatLon
import net.osmand.plus.OsmandApplication
import net.osmand.plus.helpers.TargetPoint
import net.osmand.plus.routing.IRouteSettingsListener
import net.osmand.plus.routing.RouteCalculationParams
import net.osmand.plus.routing.RouteCalculationResult
import net.osmand.plus.routing.RouteService
import net.osmand.plus.routing.RoutingHelper
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.stm.StmPlanner
import net.osmand.plus.stm.StmTrips
import net.osmand.plus.stm.StopTrips
import net.osmand.router.RouteCalculationProgress
import net.osmand.util.MapUtils
import java.util.concurrent.atomic.AtomicReference

/**
 * Looks for the best order of the stops in the background. Road routes go through [RoutingHelper.startSideCalculation]
 * and timetables through [StmTrips], so the route on the screen is never touched. Use on the main thread.
 */
internal class OrderSearch(private val app: OsmandApplication, private val mode: ApplicationMode, private val start: LatLon,
	/** The stops and the destination, in the order of the user. */
	private val targets: List<TargetPoint>, private val freeEnd: Boolean,
	private val onProgress: (Int) -> Unit, private val onDone: (Outcome) -> Unit) {

	sealed class Outcome
	class Found(val order: List<TargetPoint>, /** From leaving to arriving, with the stays. */ val seconds: Int,
		/** Compared to the order of the user. Null when that one is not possible. */ val saved: Int?,
		val exact: Boolean) : Outcome()
	/** [place] is null for the start. */
	class Unreachable(val place: TargetPoint?) : Outcome()
	object Impossible : Outcome()
	object Failed : Outcome()

	private val handler = Handler(Looper.getMainLooper())
	private val places = listOf(start) + targets.map { it.latLon }
	private val stays = IntArray(places.size) { if (it == 0) 0 else StopStays.seconds(app.settings, places[it]) }
	private val mine = IntArray(targets.size) { it + 1 }
	private val solver = StopOrder(places.size, freeEnd, stays)
	private var thread: Thread? = null
	@Volatile private var cancelled = false
	@Volatile private var roadProgress: RouteCalculationProgress? = null

	fun start() {
		active = this
		RoadTimes.listen(app)
		thread = Thread({
			val outcome = try {
				if (kindOf(mode) == Kind.TIMETABLE) timetable() else road()
			} catch (e: InterruptedException) {
				return@Thread
			} catch (e: Exception) {
				LOG.error("No best order", e)
				Failed
			} catch (e: OutOfMemoryError) {
				LOG.error("No memory for the best order", e)
				Failed
			}
			handler.post {
				if (active === this) active = null
				if (!cancelled) onDone(outcome)
			}
		}, "BestOrder").apply {
			priority = Thread.NORM_PRIORITY - 1
			start()
		}
	}

	fun cancel() {
		cancelled = true
		if (active === this) active = null
		roadProgress?.isCancelled = true
		thread?.interrupt()
	}

	private fun report(part: Int, all: Int) {
		val percent = (part * 100 / all.coerceAtLeast(1)).coerceAtMost(99)
		handler.post { if (!cancelled) onProgress(percent) }
	}

	private fun targetsOf(order: IntArray) = order.map { targets[it - 1] }
	/** The time at the last place is not part of the trip. */
	private fun staysOf(order: IntArray) = order.dropLast(1).sumOf { stays[it] }

	private fun unreachable(cost: Array<IntArray>): Outcome = when (val place = StopOrder.unreachable(cost, freeEnd)) {
		null -> Impossible
		0 -> Unreachable(null)
		else -> Unreachable(targets[place - 1])
	}

	// Roads

	private fun road(): Outcome {
		val end = places.lastIndex
		val cost = Array(places.size) { IntArray(places.size) { StopOrder.NEVER } }
		val pairs = ArrayList<Pair<Int, Int>>()
		for (from in places.indices) for (to in 1..end) {
			// Nobody leaves from a fixed end, and it is not the first place either
			if (from == to || !freeEnd && (from == end || from == 0 && to == end && end > 1)) continue
			pairs.add(from to to)
		}
		// Too many routes for one phone: the way back takes about as long, until the order depends on it
		val all = targets.size - 1 <= StopOrder.EXACT_STOPS
		val now = if (all) pairs else pairs.filter { (from, to) -> from < to }
		val known = HashSet<Pair<Int, Int>>()
		fun calculate(pair: Pair<Int, Int>) {
			cost[pair.first][pair.second] = roadTime(places[pair.first], places[pair.second])
			known.add(pair)
		}
		now.forEachIndexed { index, pair ->
			report(index, now.size)
			calculate(pair)
		}
		for (pair in pairs) if (pair !in known) cost[pair.first][pair.second] = cost[pair.second][pair.first]
		fun legs(order: IntArray) = order.indices.map { (if (it == 0) 0 else order[it - 1]) to order[it] }
		legs(mine).filter { it !in known }.forEach { calculate(it) }
		var best = solver.shortest(cost, mine)
		// Replaces the guesses in the best order until there are none left
		while (best != null) {
			val guessed = legs(best.order).filter { it !in known }
			if (guessed.isEmpty()) break
			guessed.forEach { calculate(it) }
			best = solver.shortest(cost, mine)
		}
		if (best == null) return unreachable(cost)
		var total = 0L
		for ((from, to) in legs(mine)) total += cost[from][to]
		return Found(targetsOf(best.order), best.value + staysOf(best.order),
			if (total >= StopOrder.NEVER) null else (total - best.value).toInt(), best.exact)
	}

	private fun roadTime(from: LatLon, to: LatLon): Int {
		if (MapUtils.getDistance(from, to) < 10) return 0
		RoadTimes.get(mode, from, to)?.let { return it }
		var tries = 0
		while (true) {
			if (cancelled) throw InterruptedException()
			val progress = RouteCalculationProgress()
			val params = RouteCalculationParams()
			params.ctx = app
			params.mode = mode
			params.start = Location("", from.latitude, from.longitude)
			params.end = to
			params.silent = true
			params.calculationProgress = progress
			RoutingHelper.applyApplicationSettings(params, app.settings, mode)
			val answer = AtomicReference<RouteCalculationResult?>()
			val version = RoadTimes.version
			roadProgress = progress
			if (app.routingHelper.startSideCalculation(params) { answer.set(it) }) {
				// The real navigation goes first and stops this one, then there is no answer. One that ran out of memory still answers
				while (answer.get() == null && (!progress.isCancelled || progress.memoryLimitExceeded)) Thread.sleep(20)
				// It may have ended just before it was stopped
				if (progress.isCancelled) Thread.sleep(50)
			}
			val route = answer.get()
			if (route != null) {
				val seconds = if (route.isCalculated) route.travelTime else StopOrder.NEVER
				if (version == RoadTimes.version && seconds != StopOrder.NEVER) RoadTimes.put(mode, from, to, seconds)
				return seconds
			}
			// A long route may have to finish first
			check(++tries < MAX_TRIES) { "The routing is busy" }
			Thread.sleep(300)
		}
	}

	// Timetables

	private fun timetable(): Outcome {
		val moment = StmPlanner.moment()
		val options = StopTrips.Options(app, mode == ApplicationMode.MIXED)
		val trips = StopTrips.trips(app, places, moment, options)
		// One pass for every place, and another one for the end when it has its own vehicle or can be anywhere
		val passes = targets.size + if (freeEnd && options.endMode != net.osmand.plus.stm.AccessMode.WALK) targets.size else 0
		var pass = 0
		trips.onScan = { report(++pass, passes + 1) }
		report(0, passes)
		val arrival = StopOrder.Arrival { from, to, last, time -> trips.forward(from, to, last, time)?.arrive ?: StopOrder.NEVER }
		val departure = StopOrder.Departure { from, to, last, time -> trips.backward(from, to, last, time)?.leave ?: StopOrder.IMPOSSIBLE }
		if (moment.daily) return daily(trips, moment, arrival)
		val best: StopOrder.Result?
		val saved: Int?
		if (moment.arrive) {
			best = solver.latest(moment.seconds, mine, departure)
			val value = solver.start(mine, moment.seconds, departure)
			saved = if (best == null || value == StopOrder.IMPOSSIBLE) null else best.value - value
		} else {
			best = solver.earliest(moment.seconds, mine, arrival)
			val value = solver.finish(mine, moment.seconds, arrival)
			saved = if (best == null || value == StopOrder.NEVER) null else value - best.value
		}
		if (best == null) return cutOff(moment, arrival, departure)
		return Found(targetsOf(best.order), length(trips, best.order, moment) ?: return Impossible, saved, best.exact)
	}

	/** Seconds from leaving to arriving. A trip on foot has no departures, it can start any time. */
	private fun length(trips: StmTrips, order: IntArray, moment: StmPlanner.Moment): Int? {
		val trip = StopTrips.plan(trips, order, stays, moment, 1).firstOrNull()
			?: trips.trip(order, stays, moment.seconds) ?: return null
		return trip.last().arrive - trip.first().leave
	}

	/** The best departure is not known yet, so this looks for the best order at many times of the day. */
	private fun daily(trips: StmTrips, moment: StmPlanner.Moment, arrival: StopOrder.Arrival): Outcome {
		val orders = LinkedHashMap<List<Int>, IntArray>()
		orders[mine.asList()] = mine
		for (time in 5 * 3600..23 * 3600 step 1800) {
			if (cancelled) throw InterruptedException()
			val order = solver.earliest(time, mine, arrival)?.order ?: continue
			orders[order.asList()] = order
		}
		val lengths = orders.values.mapNotNull { order ->
			length(trips, order, moment)?.let { order to it }
		}
		// The time at the last place counts, otherwise ending at the longest stay would always look best
		fun score(option: Pair<IntArray, Int>) = option.second + if (freeEnd) stays[option.first.last()] else 0
		val best = lengths.minByOrNull { score(it) } ?: return Impossible
		return Found(targetsOf(best.first), best.second, lengths.firstOrNull { it.first === mine }?.let { score(it) - score(best) }, false)
	}

	private fun cutOff(moment: StmPlanner.Moment, arrival: StopOrder.Arrival, departure: StopOrder.Departure): Outcome {
		val cost = Array(places.size) { from -> IntArray(places.size) { to ->
			val last = to == places.lastIndex && !freeEnd
			val possible = from != to && to != 0 && if (moment.arrive)
				departure.at(from, to, last, moment.seconds) != StopOrder.IMPOSSIBLE
			else arrival.at(from, to, last, moment.seconds) != StopOrder.NEVER
			if (possible) 1 else StopOrder.NEVER
		} }
		return unreachable(cost)
	}

	enum class Kind { ROAD, TIMETABLE }

	companion object {
		private val LOG = PlatformUtil.getLog(OrderSearch::class.java)
		private const val MAX_TRIES = 400
		/** More would take too long, and nobody visits that many places in one trip. */
		const val MAX_STOPS = 15
		private var active: OrderSearch? = null

		/** Travel times for the screen wait meanwhile, only one of them can use the routing. Main thread. */
		val isActive get() = active != null

		/** Null when this mode would need another app or the internet, or does not know stops. */
		fun kindOf(mode: ApplicationMode): Kind? = when {
			mode == ApplicationMode.DEFAULT -> null
			mode == ApplicationMode.TIMETABLE || mode == ApplicationMode.MIXED -> Kind.TIMETABLE
			mode.isDerivedRoutingFrom(ApplicationMode.PUBLIC_TRANSPORT) -> null
			mode.routeService == RouteService.OSMAND || mode.routeService == RouteService.STRAIGHT -> Kind.ROAD
			else -> null
		}
	}
}

/** Times that were just calculated, for a second search with another end. Forgotten when the route settings change. */
private object RoadTimes : IRouteSettingsListener {
	private class Saved(val seconds: Int, val at: Long)

	private const val KEEP = 10 * 60_000L
	private val saved = HashMap<Triple<String, LatLon, LatLon>, Saved>()
	private var listening = false
	@Volatile var version = 0
		private set

	fun listen(app: OsmandApplication) {
		if (!listening) app.routingHelper.addRouteSettingsListener(this)
		listening = true
	}

	@Synchronized
	fun get(mode: ApplicationMode, from: LatLon, to: LatLon): Int? = saved[Triple(mode.stringKey, from, to)]
		?.takeIf { SystemClock.elapsedRealtime() - it.at < KEEP }?.seconds

	@Synchronized
	fun put(mode: ApplicationMode, from: LatLon, to: LatLon, seconds: Int) {
		if (saved.size > 2000) saved.clear()
		saved[Triple(mode.stringKey, from, to)] = Saved(seconds, SystemClock.elapsedRealtime())
	}

	@Synchronized
	override fun onRouteSettingsChanged(mode: ApplicationMode?) {
		version++
		saved.clear()
	}
}
