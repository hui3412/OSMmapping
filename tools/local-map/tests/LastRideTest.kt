import net.osmand.plus.stm.LastRide
import net.osmand.plus.stm.StmBoard
import net.osmand.plus.stm.StmRouter
import net.osmand.plus.stm.StmTrips
import java.io.File
import java.io.FileInputStream
import java.time.LocalDate

/**
 * The warning about the last ride of a line, with the real timetables. Compile together with StmRouter.kt, WeeklyService.kt,
 * StmBoard.kt, StopMatch.kt, StmTrips.kt and LastRide.kt, then run LastRideTestKt OsmAnd/assets. It fails with an exception.
 */
private lateinit var assets: String
private const val DAY = 86400
private const val WALK = 4.7 / 3.6

private fun load(day: LocalDate) = StmRouter(WALK, 120).also { router ->
	for ((file, agency) in listOf("stm" to "STM", "rem" to "REM", "exo" to "exo")) router.load(FileInputStream(File(assets, "$file.bin")), day, agency)
}

private fun clock(t: Int) = "%02d:%02d".format(Math.floorMod(t, DAY) / 3600, Math.floorMod(t, 3600) / 60)

/** Every ride of one line and direction from the middle of its way to its end, in the order of leaving. */
private fun rides(router: StmRouter, agency: String, line: String, head: String): List<StmRouter.Ride> {
	val trips = router.trips.filter { it.pattern.agency == agency && it.pattern.line == line && head in it.pattern.head }
	val path = trips.groupBy { it.pattern }.maxByOrNull { it.value.size }!!.key
	val from = path.stop(path.path.size / 2)
	val to = path.stop(path.path.lastIndex)
	return trips.mapNotNull { trip ->
		val p = trip.pattern
		val a = (0 until p.path.lastIndex).firstOrNull { p.path[it] >= 0 && p.stop(it) == from } ?: return@mapNotNull null
		val b = (a + 1..p.path.lastIndex).firstOrNull { p.drop(it) && p.stop(it) == to } ?: return@mapNotNull null
		StmRouter.Ride(trip, a, b, null, trip.times[2 * b])
	}.sortedBy { it.board }
}

private fun check(router: StmRouter, day: LocalDate, agency: String, line: String, head: String, name: String) {
	val now = day.atTime(18, 0)
	val all = rides(router, agency, line, head).filter { it.board in 0 until StmBoard.NIGHT_END }
	val warned = all.filter { LastRide.find(router, it, day, now) != null }
	println("$day $line $head: " + warned.joinToString { clock(it.board) + " " + LastRide.find(router, it, day, now)!!.text })
	// Last night's belongs to yesterday, the other one to tonight
	val tonight = warned.filter { it.board >= 18 * 3600 }
	check(tonight.size == 1 && LastRide.find(router, tonight[0], day, now)!!.text == "Last $name tonight") { "$line $head" }
	check(tonight[0].board == all.filter { it.board >= 18 * 3600 }.maxOf { it.board })
	check(warned.none { Math.floorMod(it.board, DAY) in 4 * 3600 until 18 * 3600 })
	for (ride in warned - tonight.toSet()) check(LastRide.find(router, ride, day, now)!!.text == "Last $name that night")
}

fun main(args: Array<String>) {
	assets = args[0]
	val wednesday = LocalDate.of(2027, 1, 13)
	for (day in listOf(wednesday, LocalDate.of(2027, 1, 15), LocalDate.of(2027, 1, 16), LocalDate.of(2027, 1, 17))) {
		val router = load(day)
		check(router, day, "STM", "24", "Ouest", "24")
		check(router, day, "STM", "24", "Est", "24")
		check(router, day, "STM", "1", "Angrignon", "métro 1")
		check(router, day, "STM", "4", "Longueuil", "métro 4")
	}
	val router = load(wednesday)

	// At noon there is never a warning, not even for a line that stops then
	for (trip in router.trips) for (i in 0 until trip.pattern.path.lastIndex step 9) if (trip.times[2 * i + 1] in 11 * 3600..14 * 3600) {
		check(LastRide.find(router, StmRouter.Ride(trip, i, trip.pattern.path.lastIndex, null, 0), wednesday, wednesday.atTime(11, 0)) == null)
		break
	}

	// The next train of the REM may be of another branch
	val saturday = load(LocalDate.of(2026, 12, 26))
	fun station(name: String) = { stop: Int -> name in saturday.stops[stop].name }
	val rem = saturday.trips.filter { it.pattern.agency == "REM" }.mapNotNull { trip ->
		val calls = trip.pattern.path.indices.map { trip.pattern.stop(it) }
		val from = calls.indexOfFirst(station("Montpellier"))
		val to = calls.indexOfFirst(station("douard-Montpetit"))
		if (from in 0 until to) StmRouter.Ride(trip, from, to, null, 0) else null
	}.sortedBy { it.board }
	check(rem.map { it.trip.pattern.line }.distinct().size > 1)
	for ((ride, after) in rem.zipWithNext()) if (after.board > ride.board && after.start == ride.start && after.end == ride.end)
		check(saturday.nextDeparture(ride)?.first == after.board) { "REM at ${clock(ride.board)}: ${saturday.nextDeparture(ride)}" }
	check(rem.any { clock(it.board) == "09:23" && clock(saturday.nextDeparture(it)!!.first) == "09:31" })

	// After midnight: the same ride, from the timetable of the day before and of its own day
	val metro = rides(router, "STM", "1", "Angrignon").last { it.board in 23 * 3600 until StmBoard.NIGHT_END }
	val next = load(wednesday.plusDays(1))
	val late = wednesday.plusDays(1).atTime(0, 10)
	println("métro 1 at ${clock(metro.board)}: ${LastRide.find(router, metro, wednesday, late)?.text}")
	check(LastRide.find(router, metro, wednesday, late)!!.text == "Last métro 1 tonight")
	val same = rides(next, "STM", "1", "Angrignon").first { it.board == metro.board - DAY }
	check(LastRide.find(next, same, wednesday.plusDays(1), late)!!.text == "Last métro 1 tonight")
	// Planned for another evening
	check(LastRide.find(router, metro, wednesday, wednesday.minusDays(2).atTime(12, 0))!!.text == "Last métro 1 that night")
	// The first one in the morning is not the last of a night
	val first = rides(next, "STM", "1", "Angrignon").first { it.board > 4 * 3600 }
	check(LastRide.find(next, first, wednesday.plusDays(1), late) == null)

	// All legs from the evening on: true to the timetable whatever the line
	val texts = sortedMapOf<String, Int>()
	var gaps = 0
	var asked = 0
	var took = 0L
	for ((number, trip) in router.trips.withIndex()) if (number % 3 == 0) {
		val p = trip.pattern
		val from = p.path.size / 3
		if (p.path[from] < 0 || !p.drop(p.path.lastIndex) || p.stop(from) == p.stop(p.path.lastIndex)) continue
		val ride = StmRouter.Ride(trip, from, p.path.lastIndex, null, 0)
		if (ride.board !in 18 * 3600 until StmBoard.NIGHT_END) continue
		asked++
		val begun = System.nanoTime()
		val found = LastRide.find(router, ride, wednesday, wednesday.atTime(18, 0))
		took += System.nanoTime() - begun
		val follow = router.nextDeparture(ride)?.first
		if (found == null) check(LastRide.following(router, ride).first!! - ride.board < 5400)
		else {
			check(follow == null || follow - ride.board >= 5400) { "${found.text}, but another at ${clock(follow!!)}" }
			if (found.last) check(follow == null || follow >= StmBoard.NIGHT_END) else gaps++
			texts.merge(found.text, 1, Int::plus)
		}
	}
	println("$asked rides asked, ${took / 1000 / asked} µs each, ${texts.values.sum()} warnings, $gaps because of a gap")
	println(texts.keys.toList().let { all -> all.filter { " to " in it || "only" in it || "REM" in it || "exo" in it }.take(40) + all.take(8) }.joinToString("\n"))

	// A trip with a stop on the way: each leg is looked at
	val points = listOf(StmRouter.Point(45.5041, -73.5747), StmRouter.Point(45.5392, -73.6135), StmRouter.Point(45.4462, -73.6035))
	val trips = StmTrips(points, WALK, 120) { load(wednesday.plusDays(it.toLong())) }
	fun legs(time: Int) = trips.trip(intArrayOf(1, 2), intArrayOf(0, 1800, 0), time)!!.flatMap { step ->
		generateSequence(step.ride) { it.next }.map { ride ->
			"${ride.trip.pattern.ref} ${clock(ride.board)}" to
				LastRide.find(trips.router(step.day), ride, wednesday.plusDays(step.day.toLong()), wednesday.atTime(20, 0))?.text }
	}
	for (time in listOf(12 * 3600, 23 * 3600, 23 * 3600 + 2700, 86400 - 60)) println("With a stop, from ${clock(time)}: ${legs(time)}")
	check(legs(12 * 3600).all { it.second == null })
	check((22 * 3600 until 86400 step 600).any { time -> legs(time).any { it.second != null } })
	println("All good")
}
