package net.osmand.plus.stm

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Finds out which bus, train or métro the user is in, from the last positions and the timetable. It only makes guesses,
 * the user always confirms one. Has no Android dependencies, see tools/local-map/tests/OnBoardTest.kt.
 */
internal class RideFinder(private val router: StmRouter, private val day: LocalDate) {

	/** A lower [score] is better. */
	class Guess(val ride: OnBoardRide, val score: Double)

	class Line(val agency: String, val type: String, val line: String, val ref: String, val near: Boolean)

	/** [pattern] is the usual way there. */
	class Direction(val head: String, val lastStop: String, val pattern: StmRouter.Pattern)

	private class Course(val line: RideLine, val box: DoubleArray)

	private val trips = LinkedHashMap<StmRouter.Pattern, ArrayList<StmRouter.Trip>>()
	private val courses = HashMap<StmRouter.Pattern, Course>()
	private val fullLines = HashMap<String, StmRouter.Pattern>()

	init {
		for (trip in router.trips) trips.getOrPut(trip.pattern) { ArrayList() }.add(trip)
	}

	fun line(pattern: StmRouter.Pattern) = course(pattern).line

	private fun course(pattern: StmRouter.Pattern) = courses.getOrPut(pattern) {
		val shape = pattern.shape
		val stops = pattern.path.indices.map { router.stops[pattern.stop(it)].point }
		val lats = stops.map { it.lat } + (shape.indices step 2).map { shape[it] / 1e6 }
		val lons = stops.map { it.lon } + (1 until shape.size step 2).map { shape[it] / 1e6 }
		Course(RideLine(router, pattern), doubleArrayOf(lats.min() - MARGIN, lats.max() + MARGIN, lons.min() - MARGIN, lons.max() + MARGIN))
	}

	private fun name(pattern: StmRouter.Pattern, stop: Int) = OnBoardRide.stopName(router, pattern, stop)

	/**
	 * The best guesses, one for each line and direction. [fixes] are the last positions, oldest first, also older ones.
	 * Usually up to three. For the métro both directions of a line, because nothing tells which one it is.
	 */
	fun guess(fixes: List<RideFix>, now: Int): List<Guess> {
		val last = fixes.lastOrNull { it.accuracy <= MAX_ERROR } ?: return emptyList()
		val age = now - last.time
		val guesses = ArrayList<Guess>()
		if (age <= OLD_POSITION) guesses.addAll(byPosition(fixes.filter { it.accuracy <= MAX_ERROR && it.time > last.time - TRACE }, now))
		val open = age <= FRESH && last.accuracy <= 60
		val speed = speed(fixes, last)
		// With a good position while moving it cannot be a tunnel
		if (!open || speed < 3) guesses.addAll(byStation(fixes, last, now, open))
		val seen = HashSet<String>()
		val sorted = guesses.sortedBy { it.score }.filter { seen.add(way(it.ride.pattern)) }
		val result = ArrayList<Guess>()
		for (guess in sorted) {
			val best = sorted.first().score
			if (guess in result || guess.score > best + 3) continue
			if (result.size >= COUNT && !(guess.score < best + 0.3 && guess.ride.pattern.type == "subway")) break
			result.add(guess)
			if (guess.ride.pattern.type != "subway") continue
			// Both directions stay together
			sorted.firstOrNull { it !in result && it.ride.pattern.type == "subway" && it.ride.pattern.line == guess.ride.pattern.line }
				?.let { result.add(it) }
		}
		return result
	}

	/** Short trips and detours of a bus are the same line and direction. */
	private fun way(pattern: StmRouter.Pattern) = when {
		pattern.type == "subway" -> pattern.line + "/" + upTheLine(pattern)
		pattern.agency == "STM" -> pattern.line + "/" + pattern.head.substringBefore(' ')
		else -> StmBoard.key(pattern)
	}

	/** Some métro trains turn back before the end of the line. */
	private fun upTheLine(pattern: StmRouter.Pattern): Boolean {
		val names = fullLine(pattern).let { whole -> whole.path.indices.map { name(whole, it) } }
		return names.indexOf(name(pattern, 0)) < names.indexOf(name(pattern, pattern.path.lastIndex))
	}

	private fun fullLine(pattern: StmRouter.Pattern) = fullLines.getOrPut(pattern.line) {
		trips.keys.filter { it.type == "subway" && it.line == pattern.line }.maxBy { it.path.size }
	}

	private fun speed(fixes: List<RideFix>, last: RideFix): Double {
		last.speed?.let { return it.toDouble() }
		val before = fixes.lastOrNull { it !== last && last.time - it.time in 4..60 } ?: return 0.0
		return before.point.distance(last.point) / (last.time - before.time)
	}

	// Above ground

	private fun byPosition(fixes: List<RideFix>, now: Int): List<Guess> {
		val last = fixes.last()
		val result = ArrayList<Guess>()
		for ((pattern, all) in trips) {
			if (pattern.type == "subway") continue
			val running = all.filter { it.times.first() - EARLY <= last.time && it.times.last() + LATE >= last.time }
			if (running.isEmpty()) continue
			val course = course(pattern)
			val box = course.box
			if (last.point.lat < box[0] || last.point.lat > box[1] || last.point.lon < box[2] || last.point.lon > box[3]) continue
			for (spot in course.line.locate(last.point, RideLine.limit(last))) {
				val stop = course.line.nextStop(spot.along)
				if (stop > pattern.path.lastIndex) continue
				val fit = follow(course.line, fixes, spot) ?: continue
				val trip = running.minBy { lateness(last.time - course.line.scheduled(it, stop, spot.along)) }
				val delay = last.time - course.line.scheduled(trip, stop, spot.along)
				if (delay < -EARLY || delay > LATE) continue
				val ride = OnBoardRide(trip, stop, delay, day).at(now) ?: continue
				result.add(Guess(ride, fit + lateness(delay) / 240.0 + (now - last.time) / 90.0))
			}
		}
		return result
	}

	/** Being early is rarer than being late. */
	private fun lateness(delay: Int) = if (delay < 0) -2 * delay else delay

	/** How well the positions run along the line up to [end], or null when they do not. */
	private fun follow(line: RideLine, fixes: List<RideFix>, end: RideLine.Spot): Double? {
		val last = fixes.last()
		var ahead = end
		var aheadFix = last
		var off = end.off
		var count = 1
		var missed = 0
		var recent = true
		val near = arrayListOf(last to end)
		for (i in fixes.lastIndex - 1 downTo 0) {
			val fix = fixes[i]
			val passed = aheadFix.time - fix.time
			if (passed <= 0) continue
			if (last.time - fix.time > RECENT) recent = false
			val straight = fix.point.distance(aheadFix.point)
			val slack = 25.0 + min(fix.accuracy, 60f)
			val spot = line.locate(fix.point, RideLine.limit(fix))
				.filter { it.along <= ahead.along + slack && ahead.along - it.along <= passed * 35.0 + 100 }
				.minByOrNull { it.off + abs(ahead.along - it.along - straight) / 4 }
			// A street that bends is fine, a much longer way round is not
			if (spot == null || straight > 80 && ahead.along - spot.along !in straight * 0.6..straight * 2.5 + 100) {
				// Before that the user was somewhere else, maybe on foot or on another line
				if (!recent) break
				if (++missed > 1 + fixes.size / 5) return null
				continue
			}
			off += spot.off
			count++
			ahead = spot
			aheadFix = fix
			if (recent) near.add(fix to spot)
		}
		// Averages, because a slow bus moves hardly more than the positions jump about
		val half = near.size / 2
		val late = near.take(half)
		val early = near.takeLast(half)
		val moved = if (half == 0) 0.0 else middle(early).distance(middle(late))
		var unsure = 0.0
		if (moved > max(15.0, 1.2 * min(last.accuracy, 60f))) {
			if (late.sumOf { it.second.along } / half - early.sumOf { it.second.along } / half < moved * 0.5) return null
		} else if (last.bearing != null && (last.speed ?: 0f) > 2.5) {
			val (east, north) = line.direction(end.along)
			val angle = Math.toRadians(last.bearing.toDouble())
			if (east * sin(angle) + north * cos(angle) < 0.3) return null
		} else {
			unsure = 0.4
			// Not certain, but better than nothing
			if (half > 0) unsure -= ((late.sumOf { it.second.along } - early.sumOf { it.second.along }) / half / 15).coerceIn(-1.0, 1.0) * 0.4
		}
		return off / count / 25 + unsure - min(end.along - ahead.along, 2000.0) / 2000 * 1.5
	}

	private fun middle(near: List<Pair<RideFix, RideLine.Spot>>) =
		StmRouter.Point(near.sumOf { it.first.point.lat } / near.size, near.sumOf { it.first.point.lon } / near.size)

	// Under ground

	/** The user went into a station and out of reach. [open] when the last position is a good one from just now. */
	private fun byStation(fixes: List<RideFix>, last: RideFix, now: Int, open: Boolean): List<Guess> {
		if (now - last.time > OLDEST) return emptyList()
		val reach = if (open) 200.0 else 1200.0
		// Not further than the user could have walked since then
		val walked = min(reach, 200 + (now - last.time) * WALK + last.accuracy)
		val result = ArrayList<Guess>()
		for ((pattern, all) in trips) {
			if (pattern.type == "bus") continue
			val rail = if (pattern.type != "subway") 0.7 else if (pattern.path.size < fullLine(pattern).path.size) 0.01 else 0.0
			val stop = (0 until pattern.path.lastIndex).minBy { router.stops[pattern.stop(it)].point.distance(last.point) }
			val away = router.stops[pattern.stop(stop)].point.distance(last.point)
			// Nobody gets on where the line ends, that is the other direction
			if (away > walked || router.stops[pattern.stop(pattern.path.lastIndex)].point.distance(last.point) < away) continue
			val came = cameFrom(pattern, all.first(), stop, fixes, last)
			// On foot to the platform, or already passing through
			val ready = if (came) last.time - 45 else last.time + (max(0.0, away - 60) / WALK).toInt() + 30
			val running = all.filter { it.times[2 * stop + 1] <= now + 20 && it.times.last() > now }
			// The first train after getting there. The user is on board, so one that just left when there is none.
			val trip = running.filter { it.times[2 * stop + 1] >= min(ready, now + 20) }.minByOrNull { it.times[2 * stop + 1] }
				?: running.maxByOrNull { it.times[2 * stop + 1] } ?: continue
			val left = trip.times[2 * stop + 1]
			if (left < last.time - 600) continue
			val ride = OnBoardRide(trip, stop + 1, min(0, now - left), day).at(now) ?: continue
			result.add(Guess(ride, away / 300 + rail + (now - last.time) / 1800.0 + (if (open) 2.0 else 0.0) - if (came) 1.0 else 0.0))
		}
		return result
	}

	/** True when an earlier position was at a station before this one, and the user came too fast to have walked. */
	private fun cameFrom(pattern: StmRouter.Pattern, trip: StmRouter.Trip, stop: Int, fixes: List<RideFix>, last: RideFix): Boolean {
		for (fix in fixes.asReversed()) {
			val passed = last.time - fix.time
			if (passed > 1800) break
			if (passed < 45) continue
			val before = (0 until stop).firstOrNull { router.stops[pattern.stop(it)].point.distance(fix.point) < 200 } ?: continue
			val ride = trip.times[2 * stop] - trip.times[2 * before + 1]
			if (passed <= ride * 1.5 + 120 && passed < fix.point.distance(last.point) / (WALK * 1.4)) return true
		}
		return false
	}

	// Chosen by hand

	private fun runs(trip: StmRouter.Trip, now: Int) = trip.times.first() - 600 <= now && trip.times.last() + LATE >= now

	/** Every line that runs now, those close to [near] first. */
	fun lines(now: Int, near: StmRouter.Point?): List<Line> {
		val found = LinkedHashMap<String, Line>()
		for ((pattern, all) in trips) {
			if (all.none { runs(it, now) }) continue
			val key = pattern.agency + OnBoardRide.ref(pattern)
			if (found[key]?.near == true) continue
			val close = near != null && pattern.path.indices.any { router.stops[pattern.stop(it)].point.distance(near) < 400 }
			if (key !in found || close) found[key] = Line(pattern.agency, pattern.type, pattern.line, OnBoardRide.ref(pattern), close)
		}
		return found.values.sortedWith(compareBy({ !it.near }, { listOf("subway", "light_rail", "train", "bus").indexOf(it.type) },
			{ it.line.toIntOrNull() ?: Int.MAX_VALUE }, { it.line }))
	}

	fun directions(line: Line, now: Int): List<Direction> =
		trips.keys.filter { it.agency == line.agency && OnBoardRide.ref(it) == line.ref && trips.getValue(it).any { trip -> runs(trip, now) } }
			.groupBy { StmBoard.key(it) }.values.map { same ->
				val usual = same.maxBy { it.path.size }
				Direction(StmBoard.shortHead(usual.head), name(usual, usual.path.lastIndex), usual)
			}.sortedBy { it.head }

	fun stops(pattern: StmRouter.Pattern) = pattern.path.indices.map { name(pattern, it) }

	/** The trip that is most likely on its way to the stop [next] now. Null when nothing runs there. */
	fun ride(pattern: StmRouter.Pattern, next: Int, now: Int, fix: RideFix? = null): OnBoardRide? {
		require(next in 1..pattern.path.lastIndex)
		var best: OnBoardRide? = null
		var cost = Int.MAX_VALUE
		val key = StmBoard.key(pattern)
		for ((other, all) in trips) {
			if (StmBoard.key(other) != key) continue
			val stop = if (other === pattern) next else (1..other.path.lastIndex).firstOrNull {
				other.stop(it) == pattern.stop(next) && other.stop(it - 1) == pattern.stop(next - 1)
			} ?: continue
			for (trip in all) {
				val arrive = trip.times[2 * stop]
				val leave = trip.times[2 * stop - 1]
				// It is somewhere between the two stops: as punctual as that allows
				val least = now + min(20, max(1, (arrive - leave) / 3)) - arrive
				val delay = 0.coerceIn(least, max(least, now - leave))
				if (abs(delay) > LONGEST) continue
				val price = lateness(delay) * 2 + if (other === pattern) 0 else 1
				if (price < cost) {
					cost = price
					best = OnBoardRide(trip, stop, delay, day)
				}
			}
		}
		val found = best ?: return null
		if (fix == null || now - fix.time > FRESH || found.pattern.type == "subway") return found
		// Only when the position is on the way to the same stop
		return found.corrected(line(found.pattern), fix).at(now)?.takeIf { it.next == found.next } ?: found
	}

	companion object {
		private const val COUNT = 3
		private const val MARGIN = 0.002
		private const val EARLY = 360
		private const val LATE = 1080
		private const val LONGEST = 2700
		/** Positions of the last seconds tell the direction, those before only help. */
		private const val RECENT = 45
		private const val TRACE = 900
		private const val FRESH = 25
		private const val OLD_POSITION = 300
		private const val OLDEST = 3600
		private const val MAX_ERROR = 150f
		private const val WALK = 1.3
	}
}
