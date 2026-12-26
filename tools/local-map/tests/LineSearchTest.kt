import net.osmand.plus.stm.LineRuns
import net.osmand.plus.stm.LineSearch
import net.osmand.plus.stm.StmBoard
import net.osmand.plus.stm.StmRouter
import java.io.File
import java.io.FileInputStream
import java.time.LocalDate

/** Types lines in the search. Run LineSearchTestKt OsmAnd/assets. It fails with an exception. */
fun main(args: Array<String>) {
	val day = LocalDate.of(2027, 1, 13)
	val router = StmRouter()
	for ((file, agency) in listOf("stm" to "STM", "rem" to "REM", "exo" to "exo")) router.load(FileInputStream(File(args[0], "$file.bin")), day, agency)
	val board = StmBoard(router, day)
	val here = StmRouter.Point(45.5040, -73.5747) // McGill
	val now = 14 * 3600
	fun find(text: String, from: StmRouter.Point? = here, time: Int = now) = LineSearch.parse(text)?.find(board, from, time).orEmpty()
	fun List<LineSearch.Found>.refs() = map { it.line.ref }

	for (text in listOf("24", "bus 24", "Ligne 24", "24 ouest", "24 west", "2", "métro 2", "orange line", "ligne verte", "REM", "exo", "exo saint-jérôme", "4", "747", "68")) {
		val found = find(text)
		check(found.isNotEmpty()) { "$text finds nothing" }
		println("$text: " + found.joinToString { "${it.line.ref} ${it.line.head} [${it.ends}] ${it.stop} ${StmBoard.clock(it.departure.time)}" })
		for (one in found) {
			val call = LineRuns.read(board, one.line.key).find(one.line.key, one.departure.stop, one.departure.time)
			check(call != null) { "$text: the page of ${one.line.ref} does not open" }
			check(one.departure.time >= now || one.stop == null)
		}
	}
	for (text in listOf("24", "bus 24", "24 ouest", "24 west", "ligne 24")) check(find(text)[0].line.ref == "24")
	check(find("24 ouest").all { it.line.head.startsWith("Ouest") })
	check(find("métro 2").refs() == listOf("2") && find("orange line").refs() == listOf("2") && find("ligne verte").refs() == listOf("1"))
	check(find("exo saint-jérôme").refs() == listOf("exo SJ") && find("rem").refs() == listOf("REM"))
	// Far away and after the last one there is still a line to look at
	check(find("24", StmRouter.Point(45.40, -73.95)).single { it.line.ref == "24" }.stop == null)
	check(find("24", null, 200_000).isNotEmpty())
	for (text in listOf("", "metro", "orange", "24 rue Sherbrooke", "1234 Peel", "pizza", "H3A 1B9", "bus", "0")) check(find(text).isEmpty()) { "\"$text\" is no line" }

	// Every line that runs can be found and opened
	val all = router.trips.map { it.pattern }.filter { it.type == "bus" }.map { it.line }.distinct()
	for (line in all) check(find(line).first().line.line == line) { line }
	// From far away: the next one from the start of the line, also when a variant runs it
	for (line in all) for (time in listOf(5, 8, 12, 17).map { it * 3600 }) {
		val one = find(line, null, time).first().departure
		val next = router.trips.filter { it.pattern.line == line && it.pattern.stop(0) == one.stop && it.pattern.path[0] >= 0 && it.times[1] >= time }
			.minOfOrNull { it.times[1] }
		check(next == null || one.time == next) { "$line at ${StmBoard.clock(time)} shows ${StmBoard.clock(one.time)}, not ${StmBoard.clock(next!!)}" }
	}
	val start = System.nanoTime()
	repeat(20) { find("24") }
	println("${all.size} bus lines, ${(System.nanoTime() - start) / 20_000_000} ms for one search")
}
