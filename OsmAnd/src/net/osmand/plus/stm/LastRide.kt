package net.osmand.plus.stm

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * The last departure of a line in an evening or night. It is only about that line and never says that it is the last way
 * home. No Android here, see tools/local-map/tests/LastRideTest.kt.
 *
 * [last] is false when the line still goes later that night, but only after a long gap.
 */
internal class LastRide private constructor(val text: String, val last: Boolean) {

	companion object {
		private const val DAY = 86400
		private const val EVENING = 18 * 3600
		private const val NIGHT_END = 4 * 3600
		private const val GAP = 90 * 60

		/** [day] is the day of the timetable [router]. Null when there is nothing to warn about. */
		fun find(router: StmRouter, ride: StmRouter.Ride, day: LocalDate, now: LocalDateTime): LastRide? {
			val board = ride.board
			val time = Math.floorMod(board, DAY)
			if (time in NIGHT_END until EVENING) return null
			val (through, any) = following(router, ride)
			if (through != null && through - board < GAP) return null

			val pattern = ride.trip.pattern
			val line = when (pattern.type) {
				"subway" -> "métro " + pattern.line
				"light_rail" -> "REM"
				else -> pattern.ref
			}
			// Others of the line may still leave, but end before the place to get off
			val name = if (any != null && any - board < GAP)
				line + " to " + StmBoard.shortName(router.stops[ride.end].name).removePrefix("Station ") else line
			// Nights begin with the evening before
			val night = Math.floorDiv(board - NIGHT_END, DAY)
			if (through != null && through < (night + 1) * DAY + NIGHT_END) return LastRide("Next $name only at ${StmBoard.clock(through)}", false)
			val tonight = day.plusDays(night.toLong()) == now.minusSeconds(NIGHT_END.toLong()).toLocalDate()
			return LastRide("Last $name " + if (tonight) "tonight" else "that night", true)
		}

		/** The next departure from the same stop to the end of the ride, and the next one in the same direction at all. */
		fun following(router: StmRouter, ride: StmRouter.Ride): Pair<Int?, Int?> {
			val mine = ride.trip.pattern
			val ahead = mine.stop(ride.from + 1)
			var through = Int.MAX_VALUE
			var any = Int.MAX_VALUE
			var seen: StmRouter.Pattern? = null
			var calls = emptyList<Pair<Int, Boolean>>()
			for (trip in router.trips) {
				val pattern = trip.pattern
				if (pattern !== seen) {
					seen = pattern
					// All REM trains share the track
					val same = pattern.agency == mine.agency && (pattern.agency == "REM" || pattern.line == mine.line)
					calls = if (!same) emptyList() else (0 until pattern.path.lastIndex).mapNotNull { i ->
						if (pattern.path[i] < 0 || pattern.stop(i) != ride.start) return@mapNotNull null
						val reaches = (i + 1..pattern.path.lastIndex).any { pattern.drop(it) && pattern.stop(it) == ride.end }
						val direction = pattern.head == mine.head || pattern.stop(i + 1) == ahead ||
							pattern.type == "bus" && pattern.head.substringBefore(' ') == mine.head.substringBefore(' ')
						if (reaches || direction) i to reaches else null
					}
				}
				for ((i, reaches) in calls) {
					val time = trip.times[2 * i + 1]
					if (time <= ride.board || trip === ride.trip) continue
					if (time < any) any = time
					if (reaches && time < through) through = time
				}
			}
			return through.takeIf { it != Int.MAX_VALUE } to any.takeIf { it != Int.MAX_VALUE }
		}
	}
}
