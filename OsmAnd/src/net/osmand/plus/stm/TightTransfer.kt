package net.osmand.plus.stm

import kotlin.math.max

/**
 * A change that is easily missed and costs a lot then. No Android here, see tools/local-map/tests/TightTransferTest.kt.
 *
 * Three things have to come together, so that it stays rare:
 * - less than [SPARE] is left after the walk. A bus is easily that late. The planner keeps the user's extra
 *   transfer time (2 min) free anyway, so whoever sets 3 min or more is never warned.
 * - the same connection leaves again only [GAP] later or not at all. Most lines come more often during the day.
 * - the trip really ends [LATE] later. Fewer minutes are a nuisance, but not worth a red line on many trips. Often another line goes there too, then missing this one does not matter.
 */
internal class TightTransfer private constructor(val spare: Int, val missed: Missed?, val arrive: Int?) {

	/** The best way to go on: when it leaves, when it gets to the place this ride leads to, and with which line. */
	class Missed(val board: Int, val arrive: Int, val ride: StmRouter.Trip)

	private var line: String? = null

	/** "Tight transfer · 3 min" */
	val text get() = "Tight transfer · ${spare / 60} min"

	/** "If you miss it: 14:32, arrive 15:05", with the line when it is another one. Null when nothing goes there later. */
	val later: String? get() {
		val next = missed ?: return null
		val time = (if (next.ride.estimated) "≈ " else "") + StmBoard.clock(next.board)
		return "If you miss it: " + (line?.let { "$it at $time" } ?: time) + (arrive?.let { ", arrive ${StmBoard.clock(it)}" } ?: "")
	}

	/**
	 * Looks for the next way on from a stop to one place, by going through the departures in the order of time.
	 * [exit] gives the seconds from a stop to the place, or null when it is too far. [changes] calls back with every stop
	 * where a change is possible and the seconds that takes, and with the stop itself.
	 */
	class Finder(private val router: StmRouter, private val avoid: AvoidedRides?, private val exit: (Int) -> Int?,
		private val changes: (Int, (Int, Int) -> Unit) -> Unit) {

		private val known = HashMap<Pair<StmRouter.Trip, Int>, Missed?>()

		/**
		 * [spare] is what is left before [ride] leaves, [next] when the same connection leaves again. [end] is when the whole
		 * trip arrives, and [onward] gives that for another time at the place of this finder, or null when it is not known.
		 */
		fun find(ride: StmRouter.Ride, spare: Int, next: Int?, end: Int = ride.finish, onward: (Int) -> Int? = { it }): TightTransfer? {
			if (!isRisky(spare, ride.board, next)) return null
			val missed = known.getOrPut(ride.trip to ride.from) { missed(ride, next) }
			val arrive = missed?.let { onward(it.arrive) }
			val late = if (arrive != null) arrive - end else if (missed != null) missed.arrive - ride.finish else Int.MAX_VALUE
			if (late < LATE) return null
			return TightTransfer(spare, missed, arrive).apply {
				val mine = ride.trip.pattern
				val other = missed?.ride?.pattern
				if (other != null && !same(mine, other)) line = if (other.agency == "REM") "REM" else AvoidedRides.name(other.ref)
			}
		}

		/** After [ride] has left without the user. */
		internal fun missed(ride: StmRouter.Ride, next: Int?): Missed? {
			val start = ride.board + 1
			val events = events(ride, start, max(next ?: 0, start) + max(0, ride.finish - ride.board) + 3600)
			val same = if (next == null) null else scan(ride, start, events, true)
			val any = scan(ride, start, events, false)
			// The same line is what the user expects, another one has to be clearly better
			return if (same != null && (any == null || same.arrive - any.arrive < BETTER)) same else any
		}

		private fun events(ride: StmRouter.Ride, from: Int, until: Int): LongArray {
			val check = AvoidedRides.Check(avoid)
			var events = LongArray(1 shl 14)
			var count = 0
			for ((id, trip) in router.trips.withIndex()) {
				val times = trip.times
				if (times.last() < from || times.first() > until || trip === ride.trip || !check.allows(trip.pattern)) continue
				for (i in 0 until trip.pattern.path.lastIndex) {
					val time = times[2 * i + 1]
					if (time !in from..until) continue
					if (count == events.size) events = events.copyOf(2 * count)
					events[count++] = (time.toLong() shl 40) or (id.toLong() shl 16) or i.toLong()
				}
			}
			java.util.Arrays.sort(events, 0, count)
			return events.copyOf(count)
		}

		/** [sameLine]: the first ride is on the line of [ride]. */
		private fun scan(ride: StmRouter.Ride, start: Int, events: LongArray, sameLine: Boolean): Missed? {
			val ready = IntArray(router.stops.size) { Int.MAX_VALUE }
			// Where in events the first ride began, for each stop and each trip
			val first = IntArray(router.stops.size) { NOT_YET }
			val aboard = IntArray(router.trips.size) { NOT_YET }
			if (!sameLine) changes(ride.start) { stop, seconds -> ready[stop] = start + seconds }
			// The user is there already
			ready[ride.start] = start
			var best = Int.MAX_VALUE
			var begin = NOT_YET
			for (k in events.indices) {
				if (k and 4095 == 0 && Thread.currentThread().isInterrupted) throw InterruptedException()
				val event = events[k]
				val time = (event shr 40).toInt()
				if (time >= best) break
				val id = ((event ushr 16) and 0xffffffL).toInt()
				val i = (event and 65535L).toInt()
				val trip = router.trips[id]
				val pattern = trip.pattern
				if (aboard[id] == NOT_YET) {
					if (pattern.path[i] < 0) continue
					val stop = pattern.stop(i)
					if (ready[stop] > time) continue
					if (first[stop] != NOT_YET) aboard[id] = first[stop]
					else if (!sameLine || same(pattern, ride.trip.pattern)) aboard[id] = k
					else continue
				}
				if (!pattern.drop(i + 1)) continue
				val arrival = trip.times[2 * i + 2]
				val target = pattern.stop(i + 1)
				val there = exit(target)
				if (there != null && arrival + there < best) {
					best = arrival + there
					begin = aboard[id]
				}
				changes(target) { stop, seconds ->
					if (arrival + seconds < ready[stop]) {
						ready[stop] = arrival + seconds
						first[stop] = aboard[id]
					}
				}
			}
			if (begin == NOT_YET) return null
			val event = events[begin]
			return Missed((event shr 40).toInt(), best, router.trips[((event ushr 16) and 0xffffffL).toInt()])
		}

		private fun same(a: StmRouter.Pattern, b: StmRouter.Pattern) = a.agency == b.agency && (a.agency == "REM" || a.line == b.line)
	}

	companion object {
		private const val SPARE = 3 * 60
		private const val GAP = 20 * 60
		private const val LATE = 30 * 60
		private const val BETTER = 5 * 60
		private const val NOT_YET = -1

		/** The part that costs nothing to find out. */
		fun isRisky(spare: Int, board: Int, next: Int?) = spare < SPARE && (next == null || next - board >= GAP)
	}
}
