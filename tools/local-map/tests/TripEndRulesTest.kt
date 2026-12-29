import net.osmand.plus.tripend.TripEndRules
import net.osmand.plus.tripend.TripEndRules.HOUR
import net.osmand.plus.tripend.TripEndRules.MINUTE
import net.osmand.plus.tripend.TripEndRules.Trip

/** When navigation ends by itself. Fails with an exception. */
fun main() {
	val now = 500_000 * HOUR
	val trip = Trip(arrived = false, paused = false, open = false, stay = 0, transitEnd = 0)
	fun over(trip: Trip, still: Long) = TripEndRules.isOver(trip, still, now)

	check(!over(trip, 0) && !over(trip, 59 * MINUTE)) { "A trip in the background goes on" }
	check(over(trip, HOUR)) { "An hour in one place" }
	check(!over(trip.copy(open = true), 2 * HOUR) && over(trip.copy(open = true), 3 * HOUR)) { "Longer with the map open" }
	check(!over(trip.copy(paused = true), 3 * HOUR) && over(trip.copy(paused = true), 4 * HOUR)) { "A pause" }
	check(over(trip.copy(arrived = true), 15 * MINUTE) && !over(trip.copy(arrived = true), 14 * MINUTE)) { "After the arrival" }
	check(!over(trip.copy(stay = 2 * HOUR), 170 * MINUTE) && over(trip.copy(stay = 2 * HOUR), 3 * HOUR)) { "A planned stay" }
	check(!over(trip.copy(transitEnd = now + 5 * HOUR), 3 * HOUR)) { "A bus that leaves later" }
	check(over(trip.copy(transitEnd = now - HOUR), HOUR)) { "A bus trip that is over" }

	fun start(until: Long, closed: Long = 0, seen: Long = now) = { later: Long -> TripEndRules.isOverAtStart(seen, until, closed, seen + later) }
	val kept = TripEndRules.keptUntil(trip, now)
	check(!start(kept)(MINUTE) && !start(kept)(59 * MINUTE)) { "Goes on after a crash" }
	check(start(kept)(61 * MINUTE) && start(kept)(24 * HOUR)) { "Not the next day" }
	check(start(kept, closed = now + 5000)(MINUTE)) { "The app was closed" }
	check(start(kept, closed = now - 30_000)(MINUTE)) { "Closed just before the last note" }
	check(!start(kept, closed = now - 24 * HOUR)(MINUTE)) { "Closed another day, then the phone was turned off" }
	check(!start(TripEndRules.keptUntil(trip.copy(paused = true), now))(3 * HOUR)) { "Paused" }
	check(!start(TripEndRules.keptUntil(trip.copy(transitEnd = now + 5 * HOUR), now))(5 * HOUR)) { "A bus later today" }
	check(TripEndRules.isOverAtStart(0, 0, 0, now)) { "From an older version" }
	check(start(kept)(-2 * HOUR)) { "The clock was set back" }
}
