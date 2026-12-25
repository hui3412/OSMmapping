import net.osmand.plus.routing.OtherRoutesRules
import net.osmand.plus.routing.OtherRoutesRules.Line
import net.osmand.plus.routing.OtherRoutesRules.Verdict
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/** Checks which other routes are offered, with lines drawn in metres around Montréal. It fails with an exception. */
private const val LAT = 45.5
private const val LON = -73.6
private val scale = cos(Math.toRadians(LAT)) * 111_200

private fun line(seconds: Int, vararg meters: Int, first: Line? = null): Line {
	val places = meters.toList().chunked(2)
	return Line(DoubleArray(places.size) { LAT + places[it][1] / 111_200.0 }, DoubleArray(places.size) { LON + places[it][0] / scale }, seconds, first)
}

private fun same(expected: Any?, actual: Any?, what: String) = check(expected == actual) { "$what: expected $expected but got $actual" }

fun main() {
	val main = line(600, 0, 0, 10_000, 0)
	check(abs(main.meters - 10_000) < 1)
	fun other(seconds: Int, vararg meters: Int) = line(seconds, *meters, first = main)

	// Shared length
	val north = other(700, 0, 0, 3000, 0, 3000, 1000, 7000, 1000, 7000, 0, 10_000, 0)
	check(abs(OtherRoutesRules.shared(north, main) - 0.5) < 0.02) { OtherRoutesRules.shared(north, main) }
	same(Verdict.GOOD, OtherRoutesRules.judge(north, listOf(main)), "another way")
	same(Verdict.SAME, OtherRoutesRules.judge(other(605, 0, 0, 4500, 0, 4500, 200, 5500, 200, 5500, 0, 10_000, 0), listOf(main)), "around one block")
	same(Verdict.SAME, OtherRoutesRules.judge(other(600, 0, 0, 100, 25, 9900, 25, 10_000, 0), listOf(main)), "the other side of the street")
	same(Verdict.GOOD, OtherRoutesRules.judge(other(600, 0, 0, 0, 100, 10_000, 100, 10_000, 0), listOf(main)), "the next street")
	same(Verdict.SAME, OtherRoutesRules.judge(other(890, 0, 0, 5000, 0, 5000, 2000, 5100, 2000, 5100, 0, 10_000, 0), listOf(main)), "a loop added")
	// Length and time
	same(Verdict.LONGER, OtherRoutesRules.judge(other(901, 0, 0, 0, 500, 10_000, 500, 10_000, 0), listOf(main)), "half as long again in time")
	same(Verdict.GOOD, OtherRoutesRules.judge(other(900, 0, 0, 0, 500, 10_000, 500, 10_000, 0), listOf(main)), "just short enough")
	same(Verdict.LONGER, OtherRoutesRules.judge(other(500, 0, 0, 0, 2600, 10_000, 2600, 10_000, 0), listOf(main)), "far more kilometres")
	// Something is wrong with it
	same(Verdict.WRONG, OtherRoutesRules.judge(other(600, 0, 0, 0, 500, 10_000, 500), listOf(main)), "ends elsewhere")
	same(Verdict.WRONG, OtherRoutesRules.judge(other(0, 0, 0, 0, 500, 10_000, 500, 10_000, 0), listOf(main)), "no time")

	// Two at most, none twice, the quickest first
	val south = other(650, 0, 0, 0, -800, 10_000, -800, 10_000, 0)
	val far = other(620, 0, 0, 0, 2000, 10_000, 2000, 10_000, 0)
	same(listOf(3, 1), OtherRoutesRules.choose(main, listOf(main, north, north, south, far)), "the best two")
	same(emptyList<Int>(), OtherRoutesRules.choose(main, listOf(main)), "nothing else")

	// The label is on the part of its own, also when others are near
	val (lat, lon) = OtherRoutesRules.labelPlace(north, listOf(main, south))
	check(hypot((lon - LON) * scale - 5000, (lat - LAT) * 111_200 - 1000) < 30) { "label at $lat $lon" }
	val (mainLat, mainLon) = OtherRoutesRules.labelPlace(main, listOf(main))
	check(hypot((mainLon - LON) * scale - 5000, (mainLat - LAT) * 111_200) < 30) { "a line without a part of its own" }

	// The street that makes the difference
	val streets = listOf("Sherbrooke", null, "Laurier", "", "Sherbrooke")
	same("Laurier", OtherRoutesRules.via(north, listOf(main)) { streets[it] }, "via")
	same("Sherbrooke", OtherRoutesRules.via(north, listOf(main)) { if (it == 2) null else streets[it] }, "no name there")
	same(null, OtherRoutesRules.via(north, listOf(main)) { " " }, "no names at all")

	// The middle half
	val steps = line(600, *IntArray(202) { if (it % 2 == 0) it / 2 * 100 else 0 })
	val middle = OtherRoutesRules.middle(steps)
	check(middle.first in 24..26 && middle.last in 73..75) { middle }
	check(OtherRoutesRules.middle(line(10, 0, 0, 30, 0)).isEmpty())

	// Minutes agree with the times beside them
	same(1, OtherRoutesRules.minutesMore(13 * 60 + 10, 12 * 60 + 50), "minutes")
	same(0, OtherRoutesRules.minutesMore(12 * 60 + 50, 12 * 60), "same minute")
	same(-3, OtherRoutesRules.minutesMore(600, 780), "quicker")

	// Taps
	fun tap(x: Int, y: Int, chosen: Int) = OtherRoutesRules.tapped(LAT + y / 111_200.0, LON + x / scale, 100.0, listOf(main, north), chosen)
	same(1, tap(5000, 1050, 0), "the other line")
	same(0, tap(5000, 50, 1), "back to the first")
	same(0, tap(1000, 20, 0), "where both are")
	same(1, tap(1000, 20, 1), "where both are")
	same(null, tap(5000, 500, 0), "between them")

	// A trip of 150 km must not take long
	val from = System.nanoTime()
	val long = line(6000, *IntArray(30_002) { if (it % 2 == 0) it / 2 * 10 else (it / 2) % 7 })
	val longOther = line(6500, *IntArray(30_002) { if (it % 2 == 0) it / 2 * 10 else minOf(it / 2, 15_000 - it / 2) }, first = long)
	same(Verdict.GOOD, OtherRoutesRules.judge(longOther, listOf(long)), "a long trip")
	check(System.nanoTime() - from < 3e9) { "too slow" }
	println("Other routes: all right")
}
