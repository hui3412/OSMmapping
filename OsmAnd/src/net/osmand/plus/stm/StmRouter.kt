package net.osmand.plus.stm

import java.io.DataInputStream
import java.io.InputStream
import java.time.LocalDate
import kotlin.math.*

internal class StmRouter(
	val walkingSpeed: Double = 4.7 / 3.6,
	private val bufferSeconds: Int = 120,
	private val limit: Int = 20,
	val departureSpeed: Double = walkingSpeed,
	val arrivalSpeed: Double = walkingSpeed,
	private val arriveBy: Boolean = false,
	private val vehicleBufferSeconds: Int = 0
) {
	data class Point(val lat: Double, val lon: Double) {
		fun distance(p: Point): Double {
			val x = (lon - p.lon) * 78000
			val y = (lat - p.lat) * 111200
			return sqrt(x*x + y*y)
		}
	}
	class Stop(val name: String, val point: Point, var rail: Boolean = false) {
		val links = ArrayList<Pair<Int, Int>>(0)
		val departures = ArrayList<Ride>(0)
		var access = Int.MAX_VALUE
		var exit = Int.MAX_VALUE
	}
	class Pattern(val line: String, val head: String, val path: IntArray, val shape: IntArray, val agency: String) {
		val type = when {
			agency == "exo" -> "train"
			agency == "REM" -> "light_rail"
			line in setOf("1","2","4","5") -> "subway"
			else -> "bus"
		}
		val ref = when (agency) {
			"REM" -> "REM " + line
			"exo" -> "exo " + line
			else -> line
		}
		fun drop(i: Int) = (if (path[i] < 0) path[i].inv() else path[i]) and 65536 == 0
		fun stop(i: Int) = (if (path[i] < 0) path[i].inv() else path[i]) and 65535
	}
	class Trip(val pattern: Pattern, val times: IntArray, val estimated: Boolean) {
		var best: Ride? = null
	}
	class Ride(val trip: Trip, val from: Int, val to: Int, val next: Ride?, val finish: Int) {
		val board get() = trip.times[2*from+1]
		val arrival get() = trip.times[2*to]
		val start get() = trip.pattern.stop(from)
		val end get() = trip.pattern.stop(to)
		/** The number of rides from here on. */
		val legs: Int = 1 + (next?.legs ?: 0)
	}
	class Option(val leave: Int, val ride: Ride) {
		val duration get() = ride.finish - leave
		var otherOptions = false
		fun vehicleSeconds(start: Boolean, end: Boolean): Int {
			val access = if (start) ride.board - leave else 0
			if (!end) return access
			val last = generateSequence(ride) { it.next }.last()
			return access + last.finish - last.arrival
		}
	}
	lateinit var stops: Array<Stop>
	var trips = ArrayList<Trip>()
		private set
	/** Loads only the trips of these patterns, for a look at one place. [stops] is known when it is asked. */
	var only: ((Pattern) -> Boolean)? = null
	/** Left out by plan(). Belongs to this planner, so a shared timetable stays complete. */
	var avoid: AvoidedRides? = null

	/** Uses a timetable that is already in memory. Only for the same day, and not when arriving by a set time. */
	fun share(loaded: StmRouter) {
		stops = loaded.stops
		trips = loaded.trips
	}

	/** Drops what plan() left in the timetable, so that a shared one stays small. */
	fun clearPlan() {
		for (stop in stops) {
			stop.departures.clear()
			stop.departures.trimToSize()
			stop.links.clear()
			stop.links.trimToSize()
		}
		for (trip in trips) trip.best = null
	}

	private fun DataInputStream.text() = String(ByteArray(readInt()).also { readFully(it) }, Charsets.UTF_8)
	private fun DataInputStream.skipAll(count: Int) {
		var remaining = count
		while (remaining > 0) {
			val n = skipBytes(remaining)
			require(n > 0)
			remaining -= n
		}
	}
	private fun checkCancelled() {
		if (Thread.currentThread().isInterrupted) throw InterruptedException()
	}

	fun load(input: InputStream, day: LocalDate, agency: String = "STM") {
		if (agency == "STM") trips.clear()
		DataInputStream(input.buffered(65536)).use { data ->
			val first = LocalDate.parse(data.text())
			val last = LocalDate.parse(data.text())
			if (agency != "STM" && day < first) return
			require(day >= first) { "STM schedules begin on $first." }
			// Map each service day separately so overnight runs keep their original offsets.
			val calendar = (-1..1).associateWith { WeeklyService.lookup(agency, day.plusDays(it.toLong()), last) }
			val offset = if (agency == "STM") 0 else stops.size
			val added = Array(data.readInt()) { Stop(data.text(), Point(data.readDouble(), data.readDouble())) }
			stops = if (offset == 0) added else stops + added
			val patterns = Array(data.readInt()) {
				val line = data.text()
				val head = data.text()
				val path = IntArray(data.readInt()) {
					val local = data.readInt()
					if (local < 0) local-offset else local+offset
				}
				val pattern = Pattern(line, head, path, IntArray(data.readInt()*2) { data.readInt() }, agency)
				if (pattern.type != "bus") for (i in path.indices) stops[pattern.stop(i)].rail = true
				pattern
			}
			val wanted = only?.let { keep -> BooleanArray(patterns.size) { keep(patterns[it]) } }
			repeat(data.readInt()) {
				checkCancelled()
				val days = HashSet<String>()
				repeat(data.readInt()) { days.add(data.text()) }
				val offsets = calendar.filterValues { it in days }.keys
				var remaining = data.readInt()
				if (offsets.isEmpty()) {
					data.skipAll(remaining)
					remaining = 0
				}
				while (remaining > 0) {
					val number = data.readInt()
					val pattern = patterns[number]
					if (wanted != null && !wanted[number]) {
						data.skipAll(2 + pattern.path.size * 4)
						remaining -= 6 + pattern.path.size * 4
						continue
					}
					val times = IntArray(pattern.path.size * 2)
					times[0] = data.readInt()
					for (i in 1..times.lastIndex) times[i] = times[i-1] + data.readUnsignedShort()
					remaining -= 6 + times.size * 2
					for (offset in offsets) {
						val shift = offset * 86400
						if (times.last()+shift >= (if (arriveBy) -21600 else 0) && times.first()+shift < 108000) {
							trips.add(Trip(pattern, if (shift == 0) times else IntArray(times.size) { times[it]+shift }, day.plusDays(offset.toLong()) > last))
						}
					}
				}
			}
		}
	}

	// Straight-line distances with a street detour allowance. Walking speed is in metres per second.
	fun walk(a: Point, b: Point) = ceil(a.distance(b) * 1.25 / walkingSpeed).toInt()
	private fun connect(origin: Point, destination: Point) {
		val sorted = stops.indices.sortedBy { stops[it].point.lat }
		for (i in sorted.indices) {
			val index = sorted[i]
			val stop = stops[index]
			stop.access = ceil(origin.distance(stop.point) * 1.25 / departureSpeed).toInt()
			stop.exit = ceil(stop.point.distance(destination) * 1.25 / arrivalSpeed).toInt()
			stop.departures.clear()
			stop.links.clear()
		}
		for (i in sorted.indices) {
			val a = stops[sorted[i]]
			for (j in i until sorted.size) {
				val b = stops[sorted[j]]
				if (b.point.lat - a.point.lat > 0.0041) break
				val rail = a.rail || b.rail
				if (a.point.distance(b.point) > (if (rail) 450 else 250)) continue
				val seconds = walk(a.point, b.point) + bufferSeconds
				a.links.add(sorted[j] to seconds)
				if (i != j) b.links.add(sorted[i] to seconds)
			}
		}
	}

	// Each stop keeps only departures improving arrival, in reverse time order.
	private fun transfer(stop: Stop, earliest: Int): Ride? {
		val list = stop.departures
		var lo = 0
		var hi = list.size
		while (lo < hi) {
			val mid = (lo+hi) ushr 1
			if (list[mid].board >= earliest) lo = mid+1 else hi = mid
		}
		return if (lo == 0) null else list[lo-1]
	}

	fun plan(origin: Point, destination: Point, leaveBy: Int, efficient: Boolean, varyStart: Boolean = false, varyEnd: Boolean = false): List<Option> {
		connect(origin, destination)
		val entryBuffer = if (varyStart) vehicleBufferSeconds else 0
		val exitBuffer = if (varyEnd) vehicleBufferSeconds else 0
		val earliest = if (arriveBy) -21600 else if (efficient) 0 else leaveBy
		val deadline = if (arriveBy) leaveBy else Int.MAX_VALUE
		// Late in the evening the night after it counts too
		val latest = if (arriveBy || efficient) 86400 else StmBoard.NIGHT_END
		val events = LongArray(trips.sumOf { it.pattern.path.size - 1 })
		var count = 0
		val check = AvoidedRides.Check(avoid)
		for ((id, trip) in trips.withIndex()) {
			trip.best = null
			if (!check.allows(trip.pattern)) continue
			for (i in 0 until trip.pattern.path.lastIndex) {
				val dep = trip.times[2*i+1]
				if (dep in earliest..deadline) events[count++] = (dep.toLong() shl 40) or (id.toLong() shl 16) or i.toLong()
			}
		}
		java.util.Arrays.sort(events, 0, count)
		// One change more must save some minutes to come first
		val rank = compareBy<Option> { EACH_RIDE * it.ride.legs + if (arriveBy) -it.leave else if (efficient) it.duration else it.ride.finish }
			.thenBy { it.duration }.thenBy { it.ride.finish }
			.thenBy { generateSequence(it.ride) { leg -> leg.next }.count() }
			.thenBy { stops[it.ride.start].access }
		val size = limit.coerceIn(5, 100)
		val standard = linkedMapOf<Trip, Option>()
		val longer = linkedMapOf<Trip, Option>()
		val shorter = linkedMapOf<Trip, Option>()
		// Reuse the sorted timetable. Only a changed final leg requires another
		// backwards scan, since the best onward connection depends on the exit.
		fun scan(exitMinutes: Int) {
			for (stop in stops) stop.departures.clear()
			for (trip in trips) trip.best = null
			val exitCap = exitMinutes * 60
			fun keep(pool: MutableMap<Trip, Option>, option: Option) {
				val prev = pool[option.ride.trip]
				if (prev == null || rank.compare(option, prev) < 0) pool[option.ride.trip] = option
			}
			for (k in count-1 downTo 0) {
				if (k % 4096 == 0) checkCancelled()
				val event = events[k]
				val trip = trips[((event ushr 16) and 0xffffffL).toInt()]
				val i = (event and 65535L).toInt()
				val arrival = trip.times[2*i+2]
				val target = stops[trip.pattern.stop(i+1)]
				val best = trip.best
				var finish = best?.finish ?: Int.MAX_VALUE
				var to = best?.to ?: -1
				var next = best?.next
				if (trip.pattern.drop(i+1) && target.exit <= exitCap && arrival+target.exit+exitBuffer <= finish) {
					finish = arrival+target.exit+exitBuffer
					to = i+1
					next = null
				}
				// When it arrives at the same time, a trip with fewer rides is better: not a bus where walking to the
				// next métro platform is enough
				var legs = next?.legs ?: 0
				if (trip.pattern.drop(i+1)) for (link in target.links) {
					val onward = transfer(stops[link.first], arrival+link.second) ?: continue
					// Not turning back here leaves the next best way on. Short rides are looked at when all of it is known.
					if ((onward.finish < finish || onward.finish == finish && onward.legs < legs) &&
						onward.trip !== trip && !turnsBack(trip.pattern, i+1, 3, onward) &&
						!isPointless(target, arrival, onward, walkingSpeed, bufferSeconds)) {
						finish = onward.finish
						legs = onward.legs
						to = i+1
						next = onward
					}
				}
				if (to < 0 || finish > deadline) continue
				val ride = Ride(trip, i, to, next, finish)
				trip.best = ride
				if (trip.pattern.path[i] < 0) continue
				val stop = stops[ride.start]
				if ((stop.departures.lastOrNull()?.finish ?: Int.MAX_VALUE) > finish) stop.departures.add(ride)
				val leave = ride.board - stop.access - entryBuffer
				if (stop.access > (if (varyStart) 1500 else 900) || leave < earliest || leave >= latest) continue
				if (hasTransitReversal(ride) || comesBack(ride, leave + entryBuffer)) continue
				val option = Option(leave, ride)
				if (exitMinutes == 15 && stop.access <= 900) keep(standard, option)
				if (!varyStart && !varyEnd) continue
				val last = if (varyEnd) generateSequence(ride) { it.next }.last() else ride
				val vehicleTime = max(if (varyStart) stop.access else 0, if (varyEnd) stops[last.end].exit else 0)
				if (vehicleTime > 900) keep(longer, option)
				if (vehicleTime <= 420) keep(shorter, option)
			}
		}
		scan(15)
		val balanced = standard.values.sortedWith(rank).take(size)
		if (!varyStart && !varyEnd) return balanced
		if (varyEnd) {
			scan(25)
			scan(7)
		}
		val result = ArrayList<Option>()
		val used = hashSetOf<Trip>()
		val regular = balanced.iterator()
		val far = longer.values.sortedWith(rank)
		val near = shorter.values.sortedWith(rank)
		val extended = far.iterator()
		val nearby = near.iterator()
		fun addNext(pool: Iterator<Option>) {
			while (pool.hasNext()) {
				val candidate = pool.next()
				if (used.add(candidate.ride.trip)) {
					result.add(candidate)
					return
				}
			}
		}
		// Keep only genuine time / vehicle-time trade-offs in the recommendations.
		// Compare the minutes shown on screen so rounding cannot fake an improvement.
		val candidates = (balanced + near.take(2 * size) + far.take(2 * size)).distinct()
		val best = recommendations(candidates, varyStart, varyEnd, rank)
		for (option in best) {
			result.add(option)
			used.add(option.ride.trip)
		}
		val targetCount = (size * 2).coerceAtMost(100)
		while (result.size < targetCount && (extended.hasNext() || nearby.hasNext() || regular.hasNext())) {
			for (pool in listOf(extended, regular, nearby, regular)) {
				if (result.size == targetCount) break
				addNext(pool)
			}
		}
		if (arriveBy) result.subList(best.size, result.size).sortWith(rank)
		for (option in result) option.otherOptions = option !in best
		return result
	}

	internal fun recommendations(pool: List<Option>, start: Boolean, end: Boolean,
			rank: Comparator<Option>): List<Option> {
		val byMinutes = pool.associateWith { it.duration / 60 to it.vehicleSeconds(start, end) / 60 }
		val frontier = pool.filter { option ->
			val (time, vehicle) = byMinutes.getValue(option)
			byMinutes.values.none { (t, v) -> t <= time && v <= vehicle && (t < time || v < vehicle) }
		}.sortedWith(rank)
		val first = (if (arriveBy) pool.minWithOrNull(rank) else frontier.firstOrNull()) ?: return emptyList()
		val (time, vehicle) = byMinutes.getValue(first)
		val second = frontier.firstOrNull {
			val (otherTime, otherVehicle) = byMinutes.getValue(it)
			it.ride.trip !== first.ride.trip && (otherTime < time || otherVehicle < vehicle)
		} ?: frontier.firstOrNull { it.ride.trip !== first.ride.trip && byMinutes[it] == byMinutes[first] }
		return listOfNotNull(first, second)
	}

	// Reject immediate tram-like turnbacks without treating every short feeder as a detour.
	internal fun hasTransitReversal(first: Ride): Boolean {
		var leg = first
		while (true) {
			val onward = leg.next ?: return false
			if (turnsBack(leg.trip.pattern, leg.to, leg.to - leg.from, onward)) return true
			leg = onward
		}
	}

	/**
	 * Whether a later ride of [onward] can be reached on foot in time from [stop], so that all before it is for nothing:
	 * a bus for 135 m to change métro lines, or one stop the wrong way and back.
	 */
	internal fun isPointless(stop: Stop, arrival: Int, onward: Ride, speed: Double, buffer: Int): Boolean {
		var ride = onward.next
		while (ride != null) {
			val start = stops[ride.start]
			val distance = stop.point.distance(start.point)
			if (distance <= (if (stop.rail || start.rail) 450 else 250) &&
				arrival + ceil(distance * 1.25 / speed).toInt() + buffer <= ride.board) return true
			ride = ride.next
		}
		return false
	}

	/** The same for what comes before a ride that starts about as near to the start of the trip as [first]. */
	private fun comesBack(first: Ride, leave: Int): Boolean {
		val near = stops[first.start].access + NOT_MUCH_FURTHER
		var ride = first.next
		while (ride != null) {
			val access = stops[ride.start].access
			if (access <= near && leave + access <= ride.board) return true
			ride = ride.next
		}
		return false
	}

	/** Getting off at [to] after riding [count] stops, and going back with [onward]. */
	internal fun turnsBack(a: Pattern, to: Int, count: Int, onward: Ride): Boolean {
		val b = onward.trip.pattern
		if (a.type == "subway" && b.type == "subway" && a.agency == b.agency && a.line == b.line) {
			// Opposite platforms can have separate IDs. Compare the stations on
			// either side of the transfer, not just the platform at the change.
			val previous = stops[a.stop(to - 1)]
			val following = stops[b.stop(onward.from + 1)]
			if (previous === following || previous.point.distance(following.point) < 180 ||
				previous.name.substringBefore(" · ") == following.name.substringBefore(" · ")) return true
		}
		if (a.type == "bus" && b.type == "bus") {
			val before = stops[a.stop(to-1)].point
			val exit = stops[a.stop(to)].point
			val enter = stops[onward.start].point
			val after = stops[b.stop(onward.from+1)].point
			val dx = (exit.lon-before.lon)*78000
			val dy = (exit.lat-before.lat)*111200
			val dot = dx*(after.lon-enter.lon)*78000 + dy*(after.lat-enter.lat)*111200
			val scale = before.distance(exit)*enter.distance(after)
			val same = a.line == b.line && a.agency == b.agency
			if (same && a.head != b.head && a.head in listOf("Est","Ouest","Nord","Sud")
				&& b.head in listOf("Est","Ouest","Nord","Sud")) return true
			if (scale > 0 && dot < -0.75*scale &&
				(same || (count <= 2 && before.distance(after) < 150))) return true
		}
		return false
	}

	fun nextDeparture(ride: Ride): Pair<Int, Boolean>? {
		var estimated = false
		var best = Int.MAX_VALUE
		for (trip in trips) {
			val p = trip.pattern
			if (p.agency != ride.trip.pattern.agency || p.line != ride.trip.pattern.line || trip.times.last() <= ride.board || trip.times.first() >= best) continue
			for (i in 0 until p.path.lastIndex) {
				if (p.path[i] < 0 || p.stop(i) != ride.start) continue
				val dep = trip.times[2*i+1]
				if (dep > ride.board && dep < best && (i+1..p.path.lastIndex).any { p.drop(it) && p.stop(it) == ride.end }) {
					best = dep
					estimated = trip.estimated
				}
			}
		}
		return if (best == Int.MAX_VALUE) null else best to estimated
	}

	private companion object {
		/** Seconds of walking that a ride is not worth. */
		const val NOT_MUCH_FURTHER = 120
		/** Seconds that one more ride has to save. */
		const val EACH_RIDE = 180
	}
}
