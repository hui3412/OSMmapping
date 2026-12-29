package net.osmand.plus.stm

import java.io.Serializable
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Decides when to say "get off here soon". Has no Android dependencies: positions and the time go in, alerts come out.
 *
 * With a position it follows the vehicle along its line. Without one (métro, tunnels) it goes by the timetable, moved
 * by what is known about the trip so far. All times are in seconds since 1970.
 *
 * It can be written to a file, to go on when Android ended the app in between.
 */
class GetOffRules(private val legs: List<Leg>, private val early: Early, private val startedAt: Long,
	private val headsUp: Early? = null) : Serializable {

	enum class Unit { STOPS, MINUTES, METERS }
	class Early(val unit: Unit, val amount: Int) : Serializable
	class Point(val lat: Double, val lon: Double) : Serializable
	class Stop(val name: String, val point: Point) : Serializable

	/** [satellite] is false for positions from Wi-Fi or phone masts, which can be old or wrong underground. */
	class Fix(val point: Point, val accuracy: Float, val speed: Float?, val time: Long, val satellite: Boolean = true) :
		Serializable

	/**
	 * [change] is true when another vehicle follows, false at the last stop. [stopsAhead] is set for the first, gentle
	 * warning; it is 0 when it is time to get ready.
	 */
	class Alert(val stop: String, val change: Boolean, val stopsAhead: Int = 0)

	/**
	 * One vehicle. [stops] go from boarding to getting off, [times] are the scheduled times there if known,
	 * [duration] the ride in seconds, [walkBefore] the way to the first stop, [headway] the wait for the next one
	 * (0 when unknown), [path] the line on the map. [aboard] when the user is in it already, on the way to the first of
	 * the [stops] or past it.
	 */
	class Leg @JvmOverloads constructor(val stops: List<Stop>, val times: LongArray?, val duration: Int, val underground: Boolean,
		val walkBefore: Int = 0, val headway: Int = 0, path: List<Point> = emptyList(),
		val aboard: Boolean = false) : Serializable {

		internal val line: List<Point>
		internal val along: DoubleArray
		internal val stopAt: DoubleArray
		internal val tolerance: Double
		internal val length get() = along.last()

		init {
			require(stops.size >= 2)
			require(times == null || times.size == stops.size)
			val fits = path.size > 2 && distance(path.first(), stops.first().point) < 300 &&
				distance(path.last(), stops.last().point) < 300
			line = if (fits) path else stops.map { it.point }
			tolerance = if (fits) 100.0 else 300.0
			along = DoubleArray(line.size)
			for (i in 1 until line.size) along[i] = along[i - 1] + distance(line[i - 1], line[i])
			stopAt = DoubleArray(stops.size)
			if (fits) {
				for (i in 1 until stops.lastIndex) {
					val reach = stopAt[i - 1] + 3 * distance(stops[i - 1].point, stops[i].point) + 300
					stopAt[i] = locate(stops[i].point, stopAt[i - 1], reach, 500.0) ?: stopAt[i - 1]
				}
				stopAt[stops.lastIndex] = length
			} else {
				for (i in stops.indices) stopAt[i] = along[i]
			}
		}

		/**
		 * Metres along the line of the closest point between [from] and [to], or null when it is further than [limit].
		 * [known] is how far along it was before.
		 */
		internal fun locate(p: Point, from: Double, to: Double, limit: Double, known: Double = from): Double? {
			var best = Double.MAX_VALUE
			var result: Double? = null
			for (i in 1 until line.size) {
				if (along[i] < from || along[i - 1] > to) continue
				val a = line[i - 1]
				val x = Y * cos(Math.toRadians(a.lat))
				val dx = (line[i].lon - a.lon) * x
				val dy = (line[i].lat - a.lat) * Y
				val px = (p.lon - a.lon) * x
				val py = (p.lat - a.lat) * Y
				val size = dx * dx + dy * dy
				val part = if (size == 0.0) 0.0 else ((px * dx + py * dy) / size).coerceIn(0.0, 1.0)
				val off = sqrt((px - part * dx) * (px - part * dx) + (py - part * dy) * (py - part * dy))
				if (off >= limit) continue
				val place = (along[i - 1] + part * (along[i] - along[i - 1])).coerceIn(from, max(from, to))
				// Where the line comes by twice it is the next time, unless another one is clearly closer
				val cost = off + if (place < known) (known - place) / 5 else (place - known) / 50
				if (cost < best) {
					best = cost
					result = place
				}
			}
			return result
		}

		/** Seconds after departure at which the vehicle should be [meters] along the line. */
		internal fun rideTime(meters: Double): Double {
			if (times == null) return if (length <= 0) duration.toDouble() else duration * (meters / length).coerceIn(0.0, 1.0)
			for (i in 1 until stopAt.size) {
				if (meters <= stopAt[i]) {
					val span = stopAt[i] - stopAt[i - 1]
					val part = if (span <= 0) 1.0 else ((meters - stopAt[i - 1]) / span).coerceIn(0.0, 1.0)
					return times[i - 1] - times[0] + part * (times[i] - times[i - 1])
				}
			}
			return (times.last() - times[0]).toDouble()
		}

		internal val rideSeconds get() = times?.let { (it.last() - it[0]).toDouble() } ?: duration.toDouble()
	}

	/** What is known about the user on one leg. */
	private class Track(val leg: Leg, startedAt: Long) : Serializable {
		var riding = leg.aboard
		var progress = 0.0
		var movedAt = if (leg.aboard) leg.times?.get(0) ?: startedAt else 0L
		/** When a position last fitted the line, also while the vehicle stands still. */
		var placedAt = movedAt
			private set
		/** Until a position shows the vehicle on its way, it goes by the timetable. */
		var seenRiding = false
			private set
		var speed = 0.0
		var matched = false
		/** Positions in a row that are not on the line. */
		var misses = 0
			private set
		private var seenAt = 0L
		private var seen = -1.0
		private var seenPoint = leg.stops[0].point
		/** Where it first moved like a vehicle, or -1. It counts as riding when it goes on from there. */
		private var maybe = -1.0
		private var maybeAt = 0L
		private var maybePoint = leg.stops[0].point
		private var progressPoint = leg.stops[0].point
		/** When the user can be at the first stop, going by the last position. No vehicle was boarded before that. */
		var ready: Double? = null
		var atStop = false

		fun add(fix: Fix, before: Fix?) {
			val seconds = if (before == null) 0L else fix.time - before.time
			speed = fix.speed?.toDouble() ?: if (before != null && seconds in 1..120)
				distance(before.point, fix.point) / seconds else 0.0
			val limit = leg.tolerance + min(fix.accuracy, 100f)
			if (riding) {
				val passed = max(0L, fix.time - placedAt)
				var reach = progress + 40.0 * passed + 600
				// Nor can it be far along the line without moving, where the line comes back to the same street
				if (seenRiding && passed <= 60) reach = min(reach, progress + 3 * distance(progressPoint, fix.point) + 100)
				val place = leg.locate(fix.point, max(0.0, progress - 150), reach, limit, progress)
				matched = place != null
				misses = if (matched) 0 else misses + 1
				if (place != null) placedAt = max(placedAt, fix.time)
				if (place != null && place > progress + 10) {
					progress = place
					progressPoint = fix.point
					movedAt = fix.time
					seenRiding = true
				}
				return
			}
			val place = leg.locate(fix.point, 0.0, leg.length, limit,
				if (speed >= VEHICLE_SPEED) max(0.0, seen) else 0.0)
			matched = place != null
			misses = if (matched) 0 else misses + 1
			if (place == null) {
				seen = -1.0
				maybe = -1.0
			} else {
				// Moving fast in the right direction, past the first stop
				val moved = place - seen
				val took = fix.time - seenAt
				// There are no satellites underground, so such a position is from the way to the station
				val possible = (if (leg.underground) !fix.satellite else fix.accuracy <= 60) &&
					// Not when only the other end of a loop is closer now
					moved <= 2 * distance(seenPoint, fix.point) + 50
				if (place < maybe - 50 || fix.time - maybeAt > 60) maybe = -1.0
				val known = fix.speed?.toDouble() ?: 0.0
				if (maybe < 0) {
					if (possible && seen >= 0 && took > 0 && place > min(120.0, leg.length / 3) && moved >= 30 &&
						max(known, moved / took) >= VEHICLE_SPEED) {
						maybe = place
						maybeAt = fix.time
						maybePoint = fix.point
					}
				} else if (possible && fix.time > maybeAt && place - maybe in 10.0..2 * distance(maybePoint, fix.point) + 50 &&
					max(known, (place - maybe) / (fix.time - maybeAt)) >= VEHICLE_SPEED) {
					riding = true
					seenRiding = true
					progress = place
					progressPoint = fix.point
					movedAt = fix.time
					placedAt = fix.time
				}
				if (seen < 0 || abs(moved) >= 30 || riding) {
					seen = place
					seenAt = fix.time
					seenPoint = fix.point
				}
			}
			if (!riding && (fix.satellite || !leg.underground)) {
				val away = distance(fix.point, leg.stops[0].point)
				// On foot close to the stop, probably faster before that
				ready = fix.time + max(0.0, min(away, 400.0) - 50) / 1.5 + max(0.0, away - 400) / 4 +
					if (leg.underground) 40 else 0
				atStop = away <= 250
			}
		}
	}

	private var current = 0
	private var track = Track(legs[0], startedAt)
	private var following: Track? = legs.getOrNull(1)?.let { Track(it, startedAt) }
	private var last: Fix? = null
	/** A position suddenly far away, until the next one shows whether the user really is there. */
	private var doubtful: Fix? = null
	private var previousArrival: Double? = null
	private var lastAlertAt: Long? = null
	private var headsUpGiven = false
	/** The first position from outside the station where an underground ride ends. */
	private var outsideAt: Long? = null
	private var clock = startedAt

	var finished = false
		private set

	val stopName get() = legs[min(current, legs.lastIndex)].stops.last().name
	val changes get() = current < legs.lastIndex

	/** Stops still to go, counting the one to get off at. Null when not known to be on board. */
	val stopsLeft: Int?
		get() = if (finished || current > legs.lastIndex || !track.seenRiding) null
		else {
			// Without positions the vehicle goes on by the timetable
			val leg = track.leg
			val ridden = if (isLost(clock)) clock - arrival() + leg.rideSeconds else null
			leg.stopAt.count { if (ridden == null) it > track.progress + 20 else leg.rideTime(it) > ridden }.coerceAtLeast(1)
		}

	/** True when the position is on a line of this trip, so moving fast there is riding and not driving. */
	fun isOnLine(point: Point, accuracy: Float): Boolean = !finished &&
		legs.any { it.locate(point, 0.0, it.length, it.tolerance + min(accuracy, 100f)) != null }

	/** True when positions should come often because the stop is near. */
	fun isClose(now: Long): Boolean {
		if (finished || current > legs.lastIndex) return false
		val first = if (headsUp != null && !headsUpGiven) notice(track.leg, headsUp) else 0.0
		return arrival() - max(first, notice(track.leg, early)) - now < 240
	}

	/** Call for every new position. Returns an alert when it is time. */
	fun onFix(fix: Fix): Alert? {
		if (finished || fix.accuracy > MAX_ERROR || last.let { it != null && fix.time < it.time }) return null
		val before = last
		if (before != null && before.satellite && !fix.satellite && fix.time - before.time < 20) return null
		val held = doubtful
		doubtful = null
		if (before != null && fix.time - before.time <= 30 && isJump(before, fix) && (held == null || isJump(held, fix))) {
			doubtful = fix
			return onTime(fix.time)
		}
		last = fix
		if (current > legs.lastIndex) {
			if (distance(fix.point, legs.last().stops.last().point) < 60 && fix.time - (lastAlertAt ?: 0) > 30) finished = true
			return onTime(fix.time)
		}
		if (isOutside(fix)) {
			// Twice, because a single position can be wrong
			if (outsideAt == null) outsideAt = fix.time else {
				// Got off already, for example after an earlier train. Nothing to say any more.
				lastAlertAt = fix.time
				advance(fix.time.toDouble())
				if (current > legs.lastIndex) finished = true
			}
			return onTime(fix.time)
		}
		if (fix.satellite) outsideAt = null
		track.add(fix, before)
		val next = following
		// Already on the next vehicle, for example after getting on an earlier one or walking instead of this ride
		if (next != null && (fix.time > arrival() || !track.riding && fix.satellite && !next.leg.underground)) {
			next.add(fix, before)
			if (next.riding) {
				advance(fix.time.toDouble())
				track = next
			}
		}
		return onTime(fix.time)
	}

	/** Too far for the speed the phone says it has. */
	private fun isJump(from: Fix, to: Fix): Boolean {
		val pace = if (from.speed == null || to.speed == null) 40.0 else (2.0 * max(from.speed, to.speed)).coerceIn(12.0, 40.0)
		return distance(from.point, to.point) > pace * (to.time - from.time) + 60 + from.accuracy + to.accuracy
	}

	/** Call every few seconds, also without a position. Returns an alert when it is time. */
	fun onTime(now: Long): Alert? {
		if (finished) return null
		clock = max(clock, now)
		if (now > deadline()) {
			finished = true
			return null
		}
		if (current > legs.lastIndex) {
			if (now - (lastAlertAt ?: now) > AFTER_LAST) finished = true
			return null
		}
		if (!isNear(now, early) && !isTimeUp(now, early)) {
			val first = headsUp
			// Pointless on a ride that is hardly longer than the warning
			if (first == null || headsUpGiven || track.leg.stops.lastIndex <= first.amount ||
				!isNear(now, first) && !isTimeUp(now, first)) return null
			headsUpGiven = true
			// Fewer when the positions were away for a while, or where stops are very far apart
			return Alert(stopName, changes, min(first.amount, stopsLeft ?: first.amount))
		}
		val alert = Alert(stopName, changes)
		lastAlertAt = now
		advance(max(now.toDouble(), arrival()))
		return alert
	}

	private fun advance(arrived: Double) {
		previousArrival = arrived
		headsUpGiven = false
		outsideAt = null
		current++
		if (current <= legs.lastIndex) {
			track = Track(legs[current], startedAt)
			following = legs.getOrNull(current + 1)?.let { Track(it, startedAt) }
		}
	}

	/** Up on the street again near the end of an underground ride, after enough time for it. */
	private fun isOutside(fix: Fix): Boolean {
		val leg = track.leg
		if (!leg.underground || !fix.satellite) return false
		val away = distance(fix.point, leg.stops.last().point)
		if (away > 500 || away > distance(fix.point, leg.stops[0].point) / 2) return false
		val boarded = (if (track.riding) null else ready()) ?: (arrival() - leg.rideSeconds)
		return fix.time >= boarded + leg.rideSeconds / 2
	}

	/** By position: the vehicle has come close enough to the stop. */
	private fun isNear(now: Long, early: Early): Boolean {
		val fix = last ?: return false
		if (now - fix.time > 15) return false
		val leg = track.leg
		val lead = min(track.speed, 30.0) * 8
		if (track.riding && track.matched) {
			// "The next stop is yours": not before the vehicle has left the stop in front of it
			if (early.unit == Unit.STOPS) return leg.length - track.progress <= noticeMeters(leg, early)
			val left = leg.length - track.progress - lead
			return left <= MIN_METERS || when (early.unit) {
				Unit.MINUTES -> leg.rideSeconds - leg.rideTime(track.progress) <= early.amount * 60
				else -> left <= noticeMeters(leg, early)
			}
		}
		// A detour, or a line drawn differently from the street it follows. One such position alone is an error.
		if (track.misses < 2) return false
		val straight = distance(fix.point, leg.stops.last().point) - lead
		val board = leg.times?.get(0)
		return straight <= min(noticeMeters(leg, early), 500.0) && (track.riding ||
			track.speed >= VEHICLE_SPEED && board != null && now >= board - 60 && !track.atStop)
	}

	/** By the timetable, once positions have stopped or no longer move along the line underground. */
	private fun isTimeUp(now: Long, early: Early) = isLost(now) && now >= arrival() - notice(track.leg, early)

	private fun isLost(now: Long): Boolean {
		val leg = track.leg
		return if (leg.underground) leg.aboard && !track.seenRiding || now - max(track.movedAt, startedAt) >= 45
			else now - max(last?.time ?: 0, startedAt) >= 60
	}

	/** When the user can be at the first stop, as far as that is known. */
	private fun ready(): Double? = listOfNotNull(previousArrival?.let { it + track.leg.walkBefore * 0.8 }, track.ready).maxOrNull()

	/** Best guess of when this leg ends. */
	private fun arrival(): Double {
		val leg = track.leg
		if (track.riding) {
			// A bus in traffic is still there. Under ground the positions of a station can stay behind.
			val at = if (leg.underground) track.movedAt else track.placedAt
			return at + leg.rideSeconds - leg.rideTime(track.progress)
		}
		val ready = ready()
		val planned = leg.times?.get(0)?.toDouble() ?: return (ready ?: (startedAt + leg.walkBefore).toDouble()) + leg.rideSeconds
		var shift = 0.0
		if (ready != null) {
			val late = ready - planned
			if (leg.headway > 0) {
				// The first departure after arriving at the stop. An earlier one only counts if the user is surely there.
				shift = ceil(late / leg.headway) * leg.headway
				if (shift < 0 && (leg.headway > 900 || !track.atStop && previousArrival == null)) shift = 0.0
				shift = max(shift, -1800.0)
			} else {
				shift = max(0.0, late)
			}
		}
		return planned + shift + leg.rideSeconds
	}

	private fun noticeMeters(leg: Leg, early: Early): Double = when (early.unit) {
		Unit.METERS -> early.amount.toDouble()
		Unit.MINUTES -> MIN_METERS
		Unit.STOPS -> {
			val from = leg.stopAt[max(0, leg.stopAt.lastIndex - early.amount)]
			// Stops can be very far apart on trains and express buses
			val gap = leg.length - from
			min(gap - min(40.0, gap / 3), 2500.0 * early.amount)
		}
	}

	/** The same as [noticeMeters], in seconds. */
	private fun notice(leg: Leg, early: Early): Double {
		val total = leg.rideSeconds
		val seconds = when (early.unit) {
			Unit.MINUTES -> early.amount * 60.0
			else -> total - leg.rideTime(leg.length - noticeMeters(leg, early))
		}.coerceAtLeast(45.0) + if (leg.underground && early.unit != Unit.STOPS) 30 else 0
		return min(seconds, max(0.0, total - 20))
	}

	private fun deadline(): Double {
		val planned = legs.sumOf { it.rideSeconds + it.walkBefore }
		val end = legs.last().times?.last()
		return if (end == null) startedAt + min(planned * 3 + 3600, 6.0 * 3600)
		else min(max(end.toDouble(), if (current > legs.lastIndex) 0.0 else arrival()), end + 7200.0) + 45 * 60
	}

	companion object {
		private const val Y = 111200.0
		private const val MAX_ERROR = 120f
		private const val MIN_METERS = 250.0
		private const val VEHICLE_SPEED = 4.0
		private const val AFTER_LAST = 180

		private fun distance(a: Point, b: Point): Double {
			val x = (a.lon - b.lon) * Y * cos(Math.toRadians(a.lat))
			val y = (a.lat - b.lat) * Y
			return sqrt(x * x + y * y)
		}
	}
}
