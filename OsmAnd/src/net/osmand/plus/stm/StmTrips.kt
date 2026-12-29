package net.osmand.plus.stm

import kotlin.math.ceil
import kotlin.math.max

/**
 * Plans trips with stops on the way, leg by leg. [points] holds the start, the stops and the destination, and an order
 * lists the places after the start. Times are seconds from midnight of the first day and go on past 86400 on the next days.
 *
 * One pass over the timetable backwards from a place gives every sensible departure towards it from all other places, so
 * other orders, times and stays cost next to nothing afterwards. The loaded timetables are only read, never changed.
 *
 * The vehicle at the start is used from the start only, the one at the end only on the way to the last place. Between
 * them everything is walked. No Android here, see tools/local-map/tests/MultiStopTest.kt.
 */
internal class StmTrips(
	private val points: List<StmRouter.Point>,
	private val walkSpeed: Double,
	private val transferBuffer: Int,
	private val startSpeed: Double = walkSpeed,
	private val endSpeed: Double = walkSpeed,
	private val startVehicle: Boolean = false,
	private val endVehicle: Boolean = false,
	private val vehicleBuffer: Int = 0,
	/** Only rides in this time matter, which saves work. */
	private val within: IntRange = 0..Int.MAX_VALUE,
	private val avoid: AvoidedRides? = null,
	/** The timetable of the first day plus this many days. Throws when there is none. */
	private val load: (Int) -> StmRouter
) {
	/** One leg: a ride with its transfers, or only a walk when [ride] is null. The times of [ride] count from [day]. */
	class Step(val from: Int, val to: Int, val leave: Int, val arrive: Int, val ride: StmRouter.Ride?, val day: Int,
		/** What its rides and walks cost besides the time, see [TripCost]. */
		val trouble: Int = 0)

	private class Profile(val leave: IntArray, val finish: IntArray, val trouble: IntArray, val rides: Array<StmRouter.Ride>) {
		/** The earliest arrival of this trip and all later ones. A later one may arrive a little earlier, with more changes. */
		val soonest = finish.copyOf().also { for (i in it.size - 2 downTo 0) it[i] = minOf(it[i], it[i + 1]) }
	}

	/** What does not depend on the places. */
	private class Day(val router: StmRouter, val events: LongArray, val linkTo: Array<IntArray>, val linkTime: Array<IntArray>)

	private val days = LinkedHashMap<Int, Day?>()
	private val profiles = HashMap<Triple<Int, Int, Boolean>, Array<Profile?>>()
	/** Called after each pass over a timetable, there is about one for every place. */
	var onScan: () -> Unit = {}

	private fun checkCancelled() {
		if (Thread.currentThread().isInterrupted) throw InterruptedException()
	}

	fun router(day: Int): StmRouter = checkNotNull(day(day)).router

	/** The same trips with nothing left out, from the timetables that are loaded already. */
	fun withEverything() = StmTrips(points, walkSpeed, transferBuffer, startSpeed, endSpeed, startVehicle, endVehicle, vehicleBuffer, within) {
		day(it)?.router ?: throw IllegalArgumentException("No timetable")
	}

	private val finders = HashMap<Triple<Int, Int, Boolean>, TightTransfer.Finder>()

	/** Ways on to where [step] ends, for a missed change. [last] when that is the end of the trip. */
	fun finder(step: Step, last: Boolean) = finders.getOrPut(Triple(step.day, step.to, last)) {
		val data = checkNotNull(day(step.day))
		val vehicle = last && endVehicle
		TightTransfer.Finder(data.router, avoid, { stop ->
			exit(data.router.stops[stop], step.to, last).takeIf { it <= if (vehicle) VEHICLE_ACCESS else WALK_ACCESS }
				?.let { if (vehicle) it + vehicleBuffer else it }
		}) { stop, each -> data.linkTo[stop].forEachIndexed { n, to -> each(to, data.linkTime[stop][n]) } }
	}

	/** When the rest of [trip] arrives if [step] gets to its place at [time]. Null when that is not known. */
	fun rest(trip: List<Step>, step: Step, stays: (Int) -> Int, time: Int): Int? {
		var now = time
		for (i in trip.indexOf(step) + 1..trip.lastIndex) {
			val next = trip[i]
			now = (forward(next.from, next.to, i == trip.lastIndex, now + stays(next.from)) ?: return null).arrive
		}
		return now
	}

	private fun day(day: Int): Day? {
		if (days.containsKey(day)) return days[day]
		// They are large
		if (days.size >= 2) days.remove(days.keys.first())
		val loaded = try {
			prepare(load(day), day)
		} catch (e: IllegalArgumentException) {
			// Before the first day of the timetable
			if (day == 0) throw e
			null
		}
		days[day] = loaded
		return loaded
	}

	private fun prepare(router: StmRouter, day: Int): Day {
		val trips = router.trips
		var count = 0
		for (trip in trips) count += trip.pattern.path.size - 1
		val events = LongArray(count)
		count = 0
		val earliest = max(0L, within.first - day * DAY.toLong())
		val latest = within.last - day * DAY.toLong()
		val check = AvoidedRides.Check(avoid)
		for ((id, trip) in trips.withIndex()) if (check.allows(trip.pattern)) for (i in 0 until trip.pattern.path.lastIndex) {
			val time = trip.times[2 * i + 1]
			if (time in earliest..latest) events[count++] = (time.toLong() shl 40) or (id.toLong() shl 16) or i.toLong()
		}
		java.util.Arrays.sort(events, 0, count)
		checkCancelled()
		// Changes on foot, with the same limits as StmRouter
		val stops = router.stops
		val sorted = stops.indices.sortedBy { stops[it].point.lat }
		val links = Array(stops.size) { ArrayList<Int>(4) }
		for (i in sorted.indices) {
			val a = stops[sorted[i]]
			for (j in i until sorted.size) {
				val b = stops[sorted[j]]
				if (b.point.lat - a.point.lat > 0.0041) break
				if (a.point.distance(b.point) > (if (a.rail || b.rail) 450 else 250)) continue
				links[sorted[i]].add(sorted[j])
				if (i != j) links[sorted[j]].add(sorted[i])
			}
		}
		val to = Array(stops.size) { links[it].toIntArray() }
		val time = Array(stops.size) { from -> IntArray(to[from].size) { walk(stops[from].point, stops[to[from][it]].point) + transferBuffer } }
		return Day(router, events.copyOf(count), to, time)
	}

	private fun seconds(a: StmRouter.Point, b: StmRouter.Point, speed: Double) = ceil(a.distance(b) * 1.25 / speed).toInt()
	fun walk(a: StmRouter.Point, b: StmRouter.Point) = seconds(a, b, walkSpeed)

	/** From the start or a stop to where a ride begins, without the time to park. */
	fun access(from: Int, stop: StmRouter.Stop) = seconds(points[from], stop.point, if (from == 0) startSpeed else walkSpeed)
	/** From where a ride ends to the next place, without the time to park. */
	fun exit(stop: StmRouter.Stop, to: Int, last: Boolean) = seconds(stop.point, points[to], if (last) endSpeed else walkSpeed)

	/** Departures of [day] from every place to [to], none of which is beaten by one that leaves later and costs less, see [TripCost]. */
	private fun profiles(day: Int, to: Int, lastLeg: Boolean): Array<Profile?>? {
		val last = lastLeg && endVehicle
		profiles[Triple(day, to, last)]?.let { return it }
		val data = day(day) ?: return null
		val router = data.router
		val stops = router.stops
		val exitCap = if (last) VEHICLE_ACCESS else WALK_ACCESS
		val exitBuffer = if (last) vehicleBuffer else 0
		val exits = IntArray(stops.size) { exit(stops[it], to, last) }
		// The start only ever comes first
		val origins = points.indices.filter { it != to }
		val access = points.indices.map { from ->
			if (from == to) return@map emptyList()
			val cap = if (from == 0 && startVehicle) VEHICLE_ACCESS else WALK_ACCESS
			stops.indices.mapNotNull { stop -> access(from, stops[stop]).takeIf { it <= cap }?.let { stop to it } }
		}
		val wanted = BooleanArray(stops.size)
		for (near in access) for ((stop, _) in near) wanted[stop] = true
		val boardings = HashMap<Int, ArrayList<StmRouter.Ride>>()
		val departures = arrayOfNulls<ArrayList<StmRouter.Ride>>(stops.size)
		val best = arrayOfNulls<StmRouter.Ride>(router.trips.size)
		for (k in data.events.lastIndex downTo 0) {
			if (k and 4095 == 0) checkCancelled()
			val event = data.events[k]
			val id = ((event ushr 16) and 0xffffffL).toInt()
			val trip = router.trips[id]
			val pattern = trip.pattern
			val i = (event and 65535L).toInt()
			var ride = best[id]
			var cost = ride?.cost ?: Int.MAX_VALUE
			var finish = ride?.finish ?: Int.MAX_VALUE
			var off = ride?.to ?: -1
			var next = ride?.next
			if (pattern.drop(i + 1)) {
				val arrival = trip.times[2 * i + 2]
				val target = pattern.stop(i + 1)
				if (exits[target] <= exitCap) {
					val there = arrival + exits[target] + exitBuffer
					val all = there + TripCost.NORMAL.ride(if (last) 0 else exits[target])
					if (all <= cost) {
						cost = all
						finish = there
						off = i + 1
						next = null
					}
				}
				val links = data.linkTo[target]
				for (n in links.indices) {
					val time = data.linkTime[target][n]
					val onward = after(departures[links[n]] ?: continue, arrival + time) ?: continue
					val all = onward.cost + TripCost.NORMAL.ride(time - transferBuffer)
					if (all < cost) {
						cost = all
						finish = onward.finish
						off = i + 1
						next = onward
					}
				}
			}
			if (off < 0) continue
			ride = StmRouter.Ride(trip, i, off, next, finish, cost)
			best[id] = ride
			if (pattern.path[i] < 0) continue
			val start = ride.start
			val list = departures[start] ?: ArrayList<StmRouter.Ride>().also { departures[start] = it }
			if (list.isEmpty() || list.last().cost > cost) list.add(ride)
			if (wanted[start]) {
				val kept = boardings.getOrPut(start) { ArrayList() }
				if (kept.isEmpty() || kept.last().cost > cost) kept.add(ride)
			}
		}
		val result = arrayOfNulls<Profile>(points.size)
		for (from in origins) {
			val buffer = if (from == 0 && startVehicle) vehicleBuffer else 0
			val walked = from != 0 || !startVehicle
			val options = ArrayList<StmRouter.Option>()
			for ((stop, seconds) in access[from]) for (ride in boardings[stop] ?: continue) {
				val leave = ride.board - seconds - buffer
				if (leave >= 0) options.add(StmRouter.Option(leave, ride, ride.cost + if (walked) TripCost.NORMAL.walk(seconds) else 0))
			}
			options.sortWith(compareByDescending<StmRouter.Option> { it.leave }.thenBy { it.cost })
			val kept = ArrayList<StmRouter.Option>()
			for (option in options) if (kept.isEmpty() || option.cost < kept.last().cost) kept.add(option)
			// The night belongs to both days, a ride at 23:55 may be slower than one at 00:05
			kept.removeAll { it.leave >= StmBoard.NIGHT_END }
			kept.reverse()
			result[from] = Profile(IntArray(kept.size) { kept[it].leave }, IntArray(kept.size) { kept[it].ride.finish },
				IntArray(kept.size) { kept[it].cost - kept[it].ride.finish }, Array(kept.size) { kept[it].ride })
		}
		profiles[Triple(day, to, last)] = result
		onScan()
		return result
	}

	/** The first departure at or after [earliest]. Lists run backwards in time. */
	private fun after(list: ArrayList<StmRouter.Ride>, earliest: Int): StmRouter.Ride? {
		var lo = 0
		var hi = list.size
		while (lo < hi) {
			val mid = (lo + hi) ushr 1
			if (list[mid].board >= earliest) lo = mid + 1 else hi = mid
		}
		return if (lo == 0) null else list[lo - 1]
	}

	/** The best way when leaving at [time] or later. Null when nothing goes there in the next days. */
	fun forward(from: Int, to: Int, last: Boolean, time: Int): Step? {
		val walk = walk(points[from], points[to])
		val close = walk <= SHORT_WALK
		var ride: Step? = null
		val first = Math.floorDiv(time, DAY)
		for (day in first..first + 1) {
			if (close && time + walk <= day * DAY) break
			val profile = profiles(day, to, last)?.get(from) ?: continue
			var at = java.util.Arrays.binarySearch(profile.leave, time - day * DAY)
			if (at < 0) at = -at - 1
			if (at == profile.leave.size) continue
			ride = step(from, to, day, profile, at)
			break
		}
		return if (close && (ride == null || time + walk <= ride.arrive) || ride == null && walk <= LONG_WALK)
			Step(from, to, time, time + walk, null, first, TripCost.NORMAL.walk(walk)) else ride
	}

	private fun step(from: Int, to: Int, day: Int, profile: Profile, at: Int) =
		Step(from, to, profile.leave[at] + day * DAY, profile.finish[at] + day * DAY, profile.rides[at], day, profile.trouble[at])

	/**
	 * Arrives by [deadline] and leaves as late as possible. With [earliest] it may leave earlier, but not before that, when
	 * the ride is so much easier.
	 */
	fun backward(from: Int, to: Int, last: Boolean, deadline: Int, earliest: Int = Int.MAX_VALUE): Step? {
		val walk = walk(points[from], points[to])
		val close = walk <= SHORT_WALK
		var ride: Step? = null
		val first = Math.floorDiv(deadline, DAY)
		for (day in first downTo first - 1) {
			if (close && deadline - walk >= (day + 1) * DAY) break
			val profile = profiles(day, to, last)?.get(from) ?: continue
			var at = java.util.Arrays.binarySearch(profile.soonest, deadline - day * DAY)
			if (at < 0) at = -at - 2
			// Of equal ones the last
			while (at >= 0 && at < profile.soonest.lastIndex && profile.soonest[at + 1] == profile.soonest[at]) at++
			if (at < 0) continue
			var easiest = at
			for (i in at - 1 downTo 0) {
				val most = profile.leave[easiest] - profile.trouble[easiest]
				if (profile.leave[i] <= most || profile.leave[i] + day * DAY < earliest) break
				if (profile.finish[i] + day * DAY <= deadline && profile.leave[i] - profile.trouble[i] > most) easiest = i
			}
			ride = step(from, to, day, profile, easiest)
			break
		}
		return if (close && (ride == null || deadline - walk >= ride.leave) || ride == null && walk <= LONG_WALK)
			Step(from, to, deadline - walk, deadline, null, first, TripCost.NORMAL.walk(walk)) else ride
	}

	/** The whole trip in this order, leaving at [time] or later. */
	fun trip(order: IntArray, stays: IntArray, time: Int): List<Step>? {
		val result = ArrayList<Step>(order.size)
		var now = time
		var from = 0
		for ((i, to) in order.withIndex()) {
			val step = forward(from, to, i == order.lastIndex, now) ?: return null
			result.add(step)
			now = step.arrive + stays[to]
			from = to
		}
		return result
	}

	/** The latest time to leave and be at the end by [deadline]. */
	fun latestStart(order: IntArray, stays: IntArray, deadline: Int): Int? {
		var time = deadline
		for (i in order.indices.reversed()) {
			val last = i == order.lastIndex
			if (!last) time -= stays[order[i]]
			time = (backward(if (i == 0) 0 else order[i - 1], order[i], last, time) ?: return null).leave
		}
		return time
	}

	/**
	 * Arrives by [deadline] without leaving earlier than needed, except for a much easier way. No step leaves before the
	 * same one of [first].
	 */
	private fun inTime(order: IntArray, stays: IntArray, deadline: Int, first: List<Step>? = null): List<Step>? {
		val easy = chain(order, stays, deadline) { first?.get(it)?.leave ?: Int.MIN_VALUE } ?: return null
		if (order.size == 1) return easy
		// An easier ride of one leg can make the legs before it leave much earlier
		val late = chain(order, stays, deadline) { Int.MAX_VALUE } ?: return easy
		return if (late.first().leave > easy.first().leave && !worse(late, easy)) late else easy
	}

	/** [earliest] is that of [backward], for each leg. */
	private fun chain(order: IntArray, stays: IntArray, deadline: Int, earliest: (Int) -> Int): List<Step>? {
		val latest = arrayOfNulls<Step>(order.size)
		val by = IntArray(order.size)
		var time = deadline
		for (i in order.indices.reversed()) {
			val last = i == order.lastIndex
			if (!last) time -= stays[order[i]]
			by[i] = time
			latest[i] = backward(if (i == 0) 0 else order[i - 1], order[i], last, time, earliest(i)) ?: return null
			time = latest[i]!!.leave
		}
		// Now forwards, so that the time to spare is at the end
		val result = arrayListOf(latest[0]!!)
		for (i in 1..order.lastIndex) {
			val from = order[i - 1]
			val step = forward(from, order[i], i == order.lastIndex, result.last().arrive + stays[from])
			result.add(if (step == null || step.arrive > by[i]) latest[i]!! else step)
		}
		return result
	}

	/** The trip that arrives when leaving at [time], without leaving earlier than needed. */
	private fun tight(order: IntArray, stays: IntArray, time: Int): List<Step>? {
		val trip = trip(order, stays, time) ?: return null
		return inTime(order, stays, trip.last().arrive, trip) ?: trip
	}

	/** Leaving later than [before] wins less than its rides and walks cost more. */
	private fun worse(trip: List<Step>, before: List<Step>) = trip.sumOf { it.trouble } - before.sumOf { it.trouble } > trip.first().leave - before.first().leave

	/** Trips leaving from [time] on, each arriving later than the one before. Stops at a trip without any ride. */
	fun leaving(order: IntArray, stays: IntArray, time: Int, limit: Int,
		until: Int = Math.floorDiv(time, DAY) * DAY + StmBoard.NIGHT_END): List<List<Step>> {
		val result = ArrayList<List<Step>>()
		var next = time
		while (result.size < limit) {
			checkCancelled()
			val trip = tight(order, stays, next) ?: break
			if (trip.all { it.ride == null } || result.isNotEmpty() && trip.first().leave >= until) break
			if (result.isEmpty() || trip.last().arrive > result.last().last().arrive || !worse(trip, result.last())) result.add(trip)
			next = trip.first().leave + 1
		}
		return result
	}

	/** Trips that arrive by [deadline], the one leaving last comes first. */
	fun arriving(order: IntArray, stays: IntArray, deadline: Int, limit: Int): List<List<Step>> {
		val result = ArrayList<List<Step>>()
		var next = deadline
		while (result.size < limit) {
			checkCancelled()
			val trip = inTime(order, stays, next) ?: break
			if (trip.all { it.ride == null } || trip.first().leave < -DAY / 4 && result.isNotEmpty()) break
			// One that arrives earlier and leaves later was not taken before, as it is more trouble
			if (result.isEmpty() || trip.first().leave < result.last().first().leave) result.add(trip)
			next = trip.last().arrive - 1
		}
		return result
	}

	/** The trips that cost least, whenever they leave on the first day. */
	fun shortest(order: IntArray, stays: IntArray, limit: Int): List<List<Step>> = leaving(order, stays, 0, Int.MAX_VALUE, DAY)
		.sortedWith(compareBy<List<Step>> { trip -> trip.last().arrive - trip.first().leave + trip.sumOf { it.trouble } }.thenBy { it.last().arrive }).take(limit)

	/** Why there is no trip: the first place that cannot be reached, or null when it is all within walking distance. */
	fun missing(order: IntArray, stays: IntArray, time: Int): Int? {
		var now = time
		var from = 0
		for ((i, to) in order.withIndex()) {
			val step = forward(from, to, i == order.lastIndex, now) ?: return to
			now = step.arrive + stays[to]
			from = to
		}
		return null
	}

	companion object {
		const val DAY = 86400
		private const val WALK_ACCESS = 900
		private const val VEHICLE_ACCESS = 1500
		/** Walked when that is as fast as the next ride. */
		private const val SHORT_WALK = 1800
		/** Walked when nothing goes there. */
		private const val LONG_WALK = 3600
	}
}
