package net.osmand.plus.stm

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The vehicle the user is in: a trip of the timetable, the next stop and how late it is. Times are in seconds from
 * midnight of [day]. No Android here, see tools/local-map/tests/OnBoardTest.kt.
 */
internal class OnBoardRide(val trip: StmRouter.Trip, val next: Int, val delay: Int, val day: LocalDate) {

	val pattern get() = trip.pattern
	val lastStop get() = pattern.path.lastIndex
	/** "24" or "REM" */
	val ref get() = ref(pattern)
	val head get() = StmBoard.shortHead(pattern.head)

	init {
		require(next in 1..lastStop)
	}

	/** When it gets to a stop, with the delay. */
	fun arrival(stop: Int) = trip.times[2 * stop] + delay
	fun departure(stop: Int) = trip.times[2 * stop + 1] + delay

	/** The same ride later on, or null when it has reached its last stop. */
	fun at(now: Int): OnBoardRide? {
		val stop = (next..lastStop).firstOrNull { arrival(it) > now } ?: return null
		return if (stop == next) this else OnBoardRide(trip, stop, delay, day)
	}

	/** The same ride for the timetable of another day. */
	fun on(other: LocalDate): OnBoardRide {
		if (other == day) return this
		val shift = ChronoUnit.DAYS.between(other, day).toInt() * 86400
		return OnBoardRide(StmRouter.Trip(pattern, IntArray(trip.times.size) { trip.times[it] + shift }, trip.estimated), next, delay, other)
	}

	/** Goes by a new position when it fits this ride. A vehicle never goes back. */
	fun corrected(line: RideLine, fix: RideFix): OnBoardRide {
		var best: OnBoardRide? = null
		for (spot in line.locate(fix.point, RideLine.limit(fix))) {
			val stop = line.nextStop(spot.along)
			if (stop < next || stop > lastStop) continue
			val late = fix.time - line.scheduled(trip, stop, spot.along)
			if (abs(late - delay) <= MAX_CHANGE && (best == null || abs(late - delay) < abs(best.delay - delay))) {
				best = OnBoardRide(trip, stop, late, day)
			}
		}
		return best ?: this
	}

	companion object {
		private const val MAX_CHANGE = 600
		private val zone = Regex(" ?- ?Zone \\w$")

		/** "Peel", not "Station Peel · 10138" */
		fun stopName(router: StmRouter, pattern: StmRouter.Pattern, stop: Int): String {
			val name = StmBoard.shortName(router.stops[pattern.stop(stop)].name)
			return if (pattern.type == "subway" || pattern.type == "light_rail") name.removePrefix("Station ").replace(zone, "") else name
		}

		fun ref(pattern: StmRouter.Pattern) = if (pattern.agency == "REM") "REM" else pattern.ref
	}
}

/** Where the user was. [time] counts like the timetable. Speed in m/s and bearing in degrees, if known. */
internal class RideFix(val point: StmRouter.Point, val time: Int, val accuracy: Float, val speed: Float? = null, val bearing: Float? = null)

/** The line of a pattern on the map, with its stops along it. Metres. */
internal class RideLine(router: StmRouter, private val pattern: StmRouter.Pattern) {

	class Spot(val along: Double, val off: Double)

	private val x: DoubleArray
	private val y: DoubleArray
	private val along: DoubleArray
	val stopAt = DoubleArray(pattern.path.size)
	val length get() = along.last()

	init {
		val stops = pattern.path.indices.map { router.stops[pattern.stop(it)].point }
		val shape = pattern.shape.size / 2
		val drawn = (0 until shape).map { StmRouter.Point(pattern.shape[2 * it] / 1e6, pattern.shape[2 * it + 1] / 1e6) }
		val fits = shape > 1 && drawn.first().distance(stops.first()) < 400 && drawn.last().distance(stops.last()) < 400
		val points = if (fits) drawn else stops
		x = DoubleArray(points.size) { points[it].lon * X }
		y = DoubleArray(points.size) { points[it].lat * Y }
		along = DoubleArray(points.size)
		for (i in 1 until points.size) along[i] = along[i - 1] + points[i - 1].distance(points[i])
		for (i in 1 until stops.size) {
			if (!fits) {
				stopAt[i] = along[i]
				continue
			}
			// The first good place after the stop before, because a line can pass the same street twice
			val from = stopAt[i - 1]
			val reach = from + 3 * stops[i - 1].distance(stops[i]) + 300
			val spots = locate(stops[i], 200.0).filter { it.along >= from && it.along <= reach }
			val best = spots.minByOrNull { it.off + (it.along - from) / 50 }
			stopAt[i] = best?.along ?: min(from + stops[i - 1].distance(stops[i]), length)
		}
		if (fits) stopAt[stopAt.lastIndex] = max(length, stopAt[stopAt.lastIndex - 1])
	}

	/** Every place where the line passes within [limit], in order. */
	fun locate(point: StmRouter.Point, limit: Double): List<Spot> {
		val result = ArrayList<Spot>(2)
		val px = point.lon * X
		val py = point.lat * Y
		// The closest place of each stretch: the distance falls and then grows again
		var low: Spot? = null
		var falling = true
		var before = Double.MAX_VALUE
		for (i in 1 until x.size) {
			val dx = x[i] - x[i - 1]
			val dy = y[i] - y[i - 1]
			val size = dx * dx + dy * dy
			val part = if (size == 0.0) 0.0 else (((px - x[i - 1]) * dx + (py - y[i - 1]) * dy) / size).coerceIn(0.0, 1.0)
			val ox = px - x[i - 1] - part * dx
			val oy = py - y[i - 1] - part * dy
			val off = sqrt(ox * ox + oy * oy)
			if (off <= before) {
				falling = true
				low = Spot(along[i - 1] + part * (along[i] - along[i - 1]), off)
			} else if (falling) {
				falling = false
				low?.let { add(result, it, limit) }
			}
			before = off
		}
		if (falling) low?.let { add(result, it, limit) }
		return result
	}

	private fun add(result: ArrayList<Spot>, spot: Spot, limit: Double) {
		if (spot.off > limit) return
		val last = result.lastOrNull()
		if (last != null && spot.along - last.along < 40) {
			if (spot.off < last.off) result[result.lastIndex] = spot
		} else {
			result.add(spot)
		}
	}

	/** The first stop that is still ahead, or one past the last stop. */
	fun nextStop(at: Double): Int {
		for (i in 1 until stopAt.size) if (stopAt[i] > at + 15) return i
		return stopAt.size
	}

	/** When the trip should be at a place just before the stop [next]. */
	fun scheduled(trip: StmRouter.Trip, next: Int, at: Double): Int {
		val leave = trip.times[2 * next - 1]
		val span = stopAt[next] - stopAt[next - 1]
		val part = if (span <= 0) 0.0 else ((at - stopAt[next - 1]) / span).coerceIn(0.0, 1.0)
		return leave + (part * (trip.times[2 * next] - leave)).toInt()
	}

	/** Which way the line runs at a place, as a unit vector to the east and north. */
	fun direction(at: Double): Pair<Double, Double> {
		var i = java.util.Arrays.binarySearch(along, at)
		if (i < 0) i = -i - 1
		i = i.coerceIn(1, x.lastIndex)
		while (i < x.lastIndex && along[i] - along[i - 1] < 1) i++
		val size = max(1e-6, along[i] - along[i - 1])
		return (x[i] - x[i - 1]) / size to (y[i] - y[i - 1]) / size
	}

	companion object {
		// Same scale as StmRouter.Point
		private const val X = 78000.0
		private const val Y = 111200.0

		/** Streets are wide and lines are drawn roughly. */
		fun limit(fix: RideFix) = 45.0 + min(fix.accuracy, 60f)
	}
}
