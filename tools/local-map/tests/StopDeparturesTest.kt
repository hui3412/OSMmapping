import net.osmand.plus.stm.MapStop
import net.osmand.plus.stm.StmBoard
import net.osmand.plus.stm.StmRouter
import net.osmand.plus.stm.StopMatch
import java.io.File
import java.io.FileInputStream
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Finds stops of the map in the real timetables and prints what leaves there. Compile together with StmRouter.kt,
 * WeeklyService.kt, StmBoard.kt and StopMatch.kt, then run StopDeparturesTestKt OsmAnd/assets. It fails with an exception.
 */
private lateinit var assets: String
private val day = LocalDate.of(2027, 1, 13)

private fun used(): Long {
	repeat(3) { System.gc() }
	return Runtime.getRuntime().run { totalMemory() - freeMemory() }
}

private fun load(day: LocalDate, near: StmRouter.Point? = null): StmBoard {
	val before = used()
	val start = System.nanoTime()
	val router = StmRouter()
	if (near != null) router.only = StopMatch.around(router, near)
	for ((file, agency) in listOf("stm" to "STM", "rem" to "REM", "exo" to "exo")) router.load(FileInputStream(File(assets, "$file.bin")), day, agency)
	val board = StmBoard(router, day)
	val took = (System.nanoTime() - start) / 1000000
	println("$day ${if (near == null) "all" else "one place"}: $took ms, ${router.trips.size} trips, about ${(used() - before) shr 20} MB")
	return board
}

private fun show(place: StmBoard.Place?, now: Int) {
	if (place == null) return println("   nothing")
	println("   ${place.name}, ${place.distance} m")
	for (line in place.lines) println("     ${line.ref} > ${line.head}: " +
		StmBoard.due(line.departures[0], now, "Now") + "  " + StmBoard.times(line.departures.take(3), now) + "   (${line.departures.size})")
}

private fun stop(lat: Double, lon: Double, vararg names: String, codes: Set<String> = emptySet(), refs: Set<String> = emptySet()) =
	MapStop(StmRouter.Point(lat, lon), names.toList(), codes, refs)

private fun StmBoard.look(title: String, stop: MapStop, now: Int): StmBoard.Place? {
	val start = System.nanoTime()
	val place = atStop(stop, now)
	println("\n$title, ${(System.nanoTime() - start) / 1000000} ms")
	show(place, now)
	place?.lines?.forEach { line ->
		check(line.departures.isNotEmpty() && line.departures.all { it.time in now until 108000 })
		check(line.departures.zipWithNext().all { (a, b) -> a.time < b.time })
	}
	check(place == null || place.lines.map { it.ref + it.head }.let { it.size == it.toSet().size }) { "a line twice" }
	return place
}

private fun StmBoard.Place?.has(ref: String, vararg heads: String) {
	val lines = checkNotNull(this) { "not found" }.lines.filter { it.ref == ref }
	for (head in heads) check(lines.any { head in it.head }) { "$ref to $head is missing" }
}

fun main(args: Array<String>) {
	val some = listOf(StmBoard.Departure(36240, false), StmBoard.Departure(36900, true), StmBoard.Departure(40000, false))
	check(StmBoard.due(some[0], 36000, "Now") == "4 min" && StmBoard.times(some, 36000) == "10:04 · ≈ 10:15 · 11:06")
	check(StmBoard.due(some[0], 30000, "Now") == "10:04" && StmBoard.times(some, 30000) == "≈ 10:15 · 11:06")
	check(StmBoard.due(some[1], 36890, "Now") == "≈ Now")
	assets = args[0]
	val board = load(day)
	val now = 14 * 3600
	val stops = board.router.stops
	check(stops.all { StopMatch.covers(it.point.lat, it.point.lon) }) { "a stop is outside of the area" }

	val berri = stop(45.5152, -73.5612, "Berri-UQAM")
	val metro = board.look("Berri-UQAM", berri, now)
	metro.has("1", "Angrignon", "Honoré-Beaugrand")
	metro.has("2", "Côte-Vertu", "Montmorency")
	metro.has("4", "Longueuil")
	check(metro!!.lines.all { it.type == "subway" }) { "no bus stops at this station" }
	val quick = System.nanoTime()
	repeat(50) { board.atStop(berri, now) }
	println("   50 times: ${(System.nanoTime() - quick) / 1000000} ms")

	val mcgill = board.look("McGill", stop(45.5041, -73.5716, "McGill"), now)
	mcgill.has("1", "Angrignon", "Honoré-Beaugrand")
	mcgill.has("REM", "Brossard", "Deux-Montagnes")
	check(mcgill!!.lines.any { it.type == "bus" })
	board.look("McGill, the REM on the map", stop(45.5027, -73.5724, "McGill"), now).has("1", "Angrignon")
	val bay = board.look("McGill, a bus stop", stop(45.5047, -73.5713, "Station McGill (Union / De Maisonneuve)", codes = setOf("52451")), now)
	bay.has("35", "Ouest")
	bay.has("1", "Angrignon")
	check(bay!!.lines.first().type == "bus")

	board.look("Honoré-Beaugrand", stop(45.5966, -73.5355, "Honoré-Beaugrand"), now).let {
		it.has("1", "Angrignon")
		it.has("187", "Est")
	}
	val sources = stops.first { it.name.startsWith("Station Des Sources quai") }.point
	board.look("Des Sources", stop(sources.lat, sources.lon, "Des Sources"), now).has("REM", "Anse", "Brossard")

	// Two sides of the street, however the map writes the name
	for (stop in listOf(stop(45.52158, -73.57785, "Saint-Denis / Rachel", codes = setOf("61892")), stop(45.52158, -73.57785, "Rachel / St-Denis"),
		stop(45.52205, -73.57850, "rue Saint-Denis / rue Rachel"), stop(45.52158, -73.57789, "Arrêt", refs = setOf("31")))) {
		val place = board.look("Saint-Denis / Rachel as ${stop.names}", stop, now)
		place.has("31", "Nord", "Sud")
		check(place!!.lines.all { it.line == "31" || it.line == "361" })
	}

	board.look("Brossard", stop(45.43800, -73.43070, "Brossard"), now).has("REM", "Bois-Franc", "Deux-Montagnes")
	val central = board.look("Gare Centrale", stop(45.5000, -73.5668, "Gare Centrale"), now)
	central.has("REM", "Brossard")
	val lucien = board.look("Lucien-L'Allier", stop(45.4948, -73.5708, "Gare Lucien-L’Allier"), 16 * 3600)
	lucien.has("2", "Côte-Vertu", "Montmorency")
	check(lucien!!.lines.any { it.agency == "exo" })
	// A train station without a métro
	val far = stops.first { it.name.contains("Candiac") }
	val candiac = board.look(far.name, stop(far.point.lat, far.point.lon, "Candiac"), 6 * 3600)
	check(candiac!!.lines.all { it.agency == "exo" })

	// Not clear, or somewhere else
	check(board.look("Another name", stop(45.52158, -73.57785, "Terminus Longueuil", refs = setOf("8")), now) == null)
	check(board.look("No name", stop(45.52158, -73.57785), now) == null)
	check(board.look("Québec", stop(46.81, -71.21, "McGill"), now) == null)
	check(!StopMatch.covers(46.81, -71.21))

	// Every stop is found again under its own name and code, and mostly from the name alone a bit beside it
	var wrong = 0
	var other = 0
	var opposite = 0
	var single = 0
	val sample = stops.indices.filter { it % 7 == 0 }
	for (index in sample) {
		val stop = stops[index]
		val code = stop.name.substringAfter(" · ", "")
		val exact = board.atStop(stop(stop.point.lat, stop.point.lon, StmBoard.shortName(stop.name), codes = setOf(code)), 0)
		if (exact == null || exact.distance > 5) wrong++
		val beside = board.atStop(stop(stop.point.lat + 0.0001, stop.point.lon, StmBoard.shortName(stop.name).uppercase()), 0)
		if (beside == null || beside.name != StmBoard.shortName(stop.name)) other++
		if (exact != null && !stop.rail && exact.lines.isNotEmpty()) {
			val own = exact.lines.filter { it.type == "bus" && it.line.toInt() < 300 }
			if (own.groupBy { it.line }.any { (_, l) -> l.map { it.head.substringBefore(' ') }.toSet().size > 1 }) opposite++ else single++
		}
	}
	println("\n${sample.size} stops: $wrong not found by code, $other not by name; both directions at $opposite, one at $single")
	check(wrong == 0 && other < sample.size / 100)

	// Tomorrow, read only for this place, is the same as the whole timetable of that day
	println()
	val next = day.plusDays(1)
	val small = load(next, berri.point)
	val whole = load(next)
	fun text(place: StmBoard.Place?) = place!!.lines.map { l -> l.ref + l.head + l.departures.map { it.time } }
	val morning = 4 * 3600
	check(text(small.atStop(berri, morning)) == text(whole.atStop(berri, morning)))
	small.look("Berri-UQAM tomorrow", berri, morning)
	check(small.atStop(berri, morning)!!.lines.first { it.ref == "1" }.departures.first().time < 6 * 3600)
	// The end of today and the night of tomorrow's timetable are the same rides
	val late = 86400 + 1800
	val tonight = board.atStop(berri, late)!!.lines.associate { l -> l.ref + l.head to l.departures.filter { it.time < StmBoard.NIGHT_END }.map { it.time - 86400 } }
	val after = whole.atStop(berri, 1800)!!.lines.associate { l -> l.ref + l.head to l.departures.filter { it.time < 4 * 3600 }.map { it.time } }
	check(tonight.filterValues { it.isNotEmpty() } == after.filterValues { it.isNotEmpty() }) { "the night differs" }

	// After midnight today's is read: yesterday's ends at six, so it misses the lines that start later
	check(StmBoard.covers(day, LocalDateTime.of(2027, 1, 13, 23, 59)) && !StmBoard.covers(day, LocalDateTime.of(2027, 1, 14, 0, 0)))

	// After the calendars end
	val estimated = load(LocalDate.of(2027, 8, 11), berri.point).look("Berri-UQAM in August", berri, now)
	check(estimated!!.lines.all { line -> line.departures.all { it.estimated } })
	println("\nAll good")
}
