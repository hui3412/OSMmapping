import net.osmand.plus.stm.LineRuns
import net.osmand.plus.stm.StmBoard
import net.osmand.plus.stm.StmRouter
import java.io.File
import java.io.FileInputStream
import java.time.LocalDate

/** Opens departures from the real timetables as a line page would. Run LineRunsTestKt OsmAnd/assets. It fails with an exception. */
private val day = LocalDate.of(2027, 1, 13)

private fun load(assets: String, only: ((StmRouter.Pattern) -> Boolean)? = null): StmBoard {
	val router = StmRouter()
	router.only = only
	for ((file, agency) in listOf("stm" to "STM", "rem" to "REM", "exo" to "exo")) router.load(FileInputStream(File(assets, "$file.bin")), day, agency)
	return StmBoard(router, day)
}

private fun LineRuns.text(call: LineRuns.Call) = "${call.run.key} ${StmBoard.clock(call.time)} ${stop(call).shortName}, stop ${call.position + 1} of ${call.run.last + 1}"

/** Every departure at a place opens its own run, at its own stop. */
private fun check(board: StmBoard, title: String, lat: Double, lon: Double, now: Int) {
	println("\n$title")
	var opened = 0
	for (place in checkNotNull(board.nearby(StmRouter.Point(lat, lon), now)).take(4)) for (line in place.lines) {
		val runs = LineRuns.read(board, line.key)
		for (departure in line.departures) {
			val call = checkNotNull(runs.find(line.key, departure.stop, departure.time)) { "${line.key} ${departure.time} is not found" }
			check(call.run.boards(call.position) && call.time == departure.time && call.run.estimated == departure.estimated)
			check(runs.stop(call).shortName == place.name) { "${runs.stop(call).shortName} is not ${place.name}" }
			val times = call.run.pattern.path.indices.flatMap { listOf(call.run.arrives(it), call.run.leaves(it)) }
			check(times.zipWithNext().all { (a, b) -> a <= b }) { "back in time" }
			val calls = runs.calls(call)
			check(calls.count { it === call } == 1 && calls.zipWithNext().all { (a, b) -> a.time <= b.time })
			// What the row shows as later departures are the next runs
			check(line.departures.all { d -> calls.any { it.time / 60 == d.time / 60 } }) { "${line.key}: a departure is not among the runs" }
			opened++
		}
		val call = runs.find(line.key, line.departures[0].stop, line.departures[0].time)!!
		val back = runs.opposite(call)
		if (back != null) {
			check(back.run.key != line.key)
			check(back.time >= call.time || runs.calls(back).none { it.time >= call.time })
		}
		println("  ${runs.text(call)}   back: ${back?.let { runs.text(it) }}, ${runs.stop(back ?: call).point.distance(runs.stop(call).point).toInt()} m")
	}
	check(opened > 0)
}

fun main(args: Array<String>) {
	val board = load(args[0])
	check(board, "McGill", 45.504, -73.571, 14 * 3600)
	check(board, "McGill after midnight", 45.504, -73.571, 86400 + 1800)
	check(board, "Brossard REM", 45.4475, -73.4365, 14 * 3600)
	check(board, "Angrignon, an end", 45.4463, -73.6036, 14 * 3600)

	fun line(key: String) = LineRuns.read(board, key)
	val green = board.nearby(StmRouter.Point(45.5152, -73.5612), 14 * 3600)!!.flatMap { it.lines }.first { it.agency == "STM" && it.line == "1" }
	val runs = line(green.key)
	val call = runs.find(green.key, green.departures[0].stop, green.departures[0].time)!!
	val links = runs.stop(call).links.map { it.ref }
	println("\nBerri-UQAM from line 1: $links")
	check("2" in links && "4" in links && "1" !in links)
	val back = runs.opposite(call)!!
	check(runs.stop(back).shortName == runs.stop(call).shortName && runs.opposite(back)!!.run.key == green.key)
	val mcgill = (0..call.run.last).map { runs.stop(call.run, it) }.first { "McGill" in it.name }
	println("McGill: ${mcgill.links.map { it.ref }}")
	check(mcgill.links.any { it.ref == "REM" })

	// Only this line read from the file gives the same as the whole timetable
	val bus = board.nearby(StmRouter.Point(45.504, -73.571), 14 * 3600)!!.flatMap { it.lines }.first { it.line == "24" }
	val whole = line(bus.key)
	val small = LineRuns.read(load(args[0], LineRuns.only(bus.key)), bus.key)
	val a = whole.find(bus.key, bus.departures[0].stop, bus.departures[0].time)!!
	val b = small.find(bus.key, bus.departures[0].stop, bus.departures[0].time)!!
	check(whole.calls(a).map { it.time } == small.calls(b).map { it.time })
	check((0..a.run.last).all { whole.stop(a.run, it).links == small.stop(b.run, it).links })
	check(whole.opposite(a)!!.time == small.opposite(b)!!.time)
	println("${whole.text(a)}, ${whole.calls(a).size} runs; badges: " +
		(0..a.run.last).filter { whole.stop(a.run, it).links.isNotEmpty() }.joinToString { i -> whole.stop(a.run, i).shortName + " " + whole.stop(a.run, i).links.map { it.ref } })
	check(small.find(bus.key, bus.departures[0].stop, bus.departures[0].time + 1) == null)
	println("All passed")
}
