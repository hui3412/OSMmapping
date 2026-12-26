import net.osmand.plus.stm.StmBoard
import net.osmand.plus.stm.StmRouter
import net.osmand.plus.stm.StmTrips
import net.osmand.plus.stm.WeeklyService
import java.io.File
import java.io.FileInputStream
import java.time.LocalDate

/** What runs after a timetable has ended, above all on holidays, and trips around midnight. Uses the real timetables. */
private const val HOUR = 3600
private const val WALK = 4.7 / 3.6
private val LAST = mapOf("STM" to LocalDate.of(2027, 3, 21), "REM" to LocalDate.of(2026, 12, 31), "exo" to LocalDate.of(2027, 6, 13))

private fun load(day: LocalDate) = StmRouter(WALK, 120).also { router ->
	for ((file, agency) in listOf("stm" to "STM", "rem" to "REM", "exo" to "exo"))
		router.load(FileInputStream(File("OsmAnd/assets", "$file.bin")), day, agency)
}

/** The rides that begin by day, without those of the nights around it. */
private fun rides(router: StmRouter, agency: String) =
	router.trips.filter { it.pattern.agency == agency && it.times.first() in 7 * HOUR until 24 * HOUR }

private fun same(day: LocalDate, router: StmRouter, agency: String, like: LocalDate) {
	val wanted = rides(load(like), agency).map { Triple(it.pattern.ref, it.pattern.head, it.times.toList()) }.toSet()
	val found = rides(router, agency)
	println("$day $agency: ${found.size} rides as on $like")
	check(wanted.isNotEmpty() && found.map { Triple(it.pattern.ref, it.pattern.head, it.times.toList()) }.toSet() == wanted)
}

fun main() {
	val holidays = generateSequence(LocalDate.of(2027, 1, 1)) { it.plusDays(1) }.takeWhile { it.year < 2028 }.filter { WeeklyService.isHoliday(it) }
	check(holidays.map { it.toString().drop(5) }.toList() == listOf("01-01", "03-26", "03-29", "05-24", "06-24", "07-01", "09-06", "10-11", "12-25"))
	check(WeeklyService.isHoliday(LocalDate.of(2028, 4, 14)) && WeeklyService.isHoliday(LocalDate.of(2028, 12, 26)))
	for ((agency, last) in LAST) {
		// Real days stay what they are, holiday or not
		for (day in listOf(LocalDate.of(2026, 12, 25), last)) check(WeeklyService.lookup(agency, day, last) == day.toString())
	}

	// Around New Year, when one timetable ends after the other
	for (day in (25..31).map { LocalDate.of(2026, 12, it) } + (1..5).map { LocalDate.of(2027, 1, it) }) {
		val router = load(day)
		for ((agency, last) in LAST) {
			val found = rides(router, agency)
			check(found.isNotEmpty() && found.all { it.estimated == day > last }) { "$agency on $day" }
			// The night before belongs to the day before
			check(router.trips.none { it.pattern.agency == agency && it.times.first() < 0 && it.estimated != day.minusDays(1) > last })
		}
		if (day == LocalDate.of(2027, 1, 1)) same(day, router, "REM", LocalDate.of(2026, 12, 25))
		if (day == LocalDate.of(2027, 1, 2)) same(day, router, "REM", LocalDate.of(2026, 12, 19))
		if (day == LocalDate.of(2027, 1, 4)) same(day, router, "REM", LocalDate.of(2026, 12, 21))
	}
	val friday = LocalDate.of(2027, 3, 26)
	val holy = load(friday)
	same(friday, holy, "STM", LocalDate.of(2027, 3, 21))
	check(holy.trips.all { it.estimated != (it.pattern.agency == "exo") })
	// When all of them have ended
	val summer = LocalDate.of(2027, 6, 24)
	same(summer, load(summer), "exo", LocalDate.of(2027, 5, 24))
	val monday = LocalDate.of(2027, 6, 14)
	same(monday, load(monday), "exo", LocalDate.of(2027, 6, 7))

	// Just before midnight the night after it counts too. Leaving later may only mean arriving a little earlier, when that has more changes
	val wednesday = LocalDate.of(2027, 1, 13)
	val days = HashMap<Int, StmRouter>()
	val places = listOf(StmRouter.Point(45.5041, -73.5747), StmRouter.Point(45.5392, -73.6135), StmRouter.Point(45.4480, -73.4370),
		StmRouter.Point(45.4462, -73.6035))
	val trips = StmTrips(places, WALK, 120) { days.getOrPut(it) { load(wednesday.plusDays(it.toLong())) } }
	val single = StmRouter(WALK, 120, 20)
	for (from in places.indices) for (to in places.indices) if (from != to) {
		var before = 0
		for (time in 23 * HOUR..26 * HOUR step 300) {
			val arrive = checkNotNull(trips.forward(from, to, false, time)).arrive
			check(arrive >= before - 600) { "$from-$to at $time" }
			before = maxOf(before, arrive)
		}
		single.share(days.getValue(0))
		val late = single.plan(places[from], places[to], 24 * HOUR - 300, false)
		check(late.isNotEmpty() && late.all { it.leave in 24 * HOUR - 300 until StmBoard.NIGHT_END }) { "$from-$to before midnight" }
		println("$from-$to at 23:55: ${late.size} trips, arrives ${StmBoard.clock(late.first().ride.finish)}")
		check(single.plan(places[from], places[to], 0, true).all { it.leave < 24 * HOUR })
		single.clearPlan()
	}
	val evening = trips.leaving(intArrayOf(1, 3), intArrayOf(0, 600, 0, 0), 24 * HOUR - 600, 20)
	check(evening.any { it.first().leave >= 24 * HOUR } && evening.all { it.first().leave < StmBoard.NIGHT_END })
	println("All good")
}
