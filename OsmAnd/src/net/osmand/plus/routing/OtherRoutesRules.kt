package net.osmand.plus.routing

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Which other routes are worth showing beside the first one, and what to say about them. "The same" means closer than
 * [NEAR] to it, not the same road of the map: the other side of a wide street or its sidewalk is no other route.
 * No Android here, see tools/local-map/tests/OtherRoutesTest.kt.
 */
internal object OtherRoutesRules {

	/** Metres in a straight line. */
	const val LONGEST_TRIP = 150_000.0
	/** For modes where every route is a full search of its own. */
	const val LONGEST_SLOW_TRIP = 30_000.0
	const val SHORTEST_TRIP = 500.0
	const val MOST = 2
	private const val MOST_SHARED = 0.8
	private const val MOST_LONGER = 1.5
	private const val NEAR = 40.0
	private const val STEP = 20.0
	private const val SAME_END = 250.0

	/** The line of a route. All that are compared must have the same [first]. */
	class Line(val lat: DoubleArray, val lon: DoubleArray, val seconds: Int, first: Line? = null) {
		private val lat0: Double = first?.lat0 ?: lat[0]
		private val lon0: Double = first?.lon0 ?: lon[0]
		private val scale: Double = cos(Math.toRadians(lat0)) * METRES
		internal val x = DoubleArray(lon.size) { x(lon[it]) }
		internal val y = DoubleArray(lat.size) { y(lat[it]) }

		/** Points every [STEP] metres or less, and the part of the line that each is on. */
		internal val dotX: DoubleArray
		internal val dotY: DoubleArray
		internal val dotPart: IntArray
		val meters: Double

		private val cells = HashMap<Long, MutableList<Int>>()

		init {
			val xs = ArrayList<Double>()
			val ys = ArrayList<Double>()
			val parts = ArrayList<Int>()
			var sum = 0.0
			// Dots at equal distances along the whole line, so that counting them measures it
			var next = STEP / 2
			for (i in 0 until lat.size - 1) {
				val length = hypot(x[i + 1] - x[i], y[i + 1] - y[i])
				while (next <= sum + length && length > 0) {
					val part = (next - sum) / length
					xs.add(x[i] + (x[i + 1] - x[i]) * part)
					ys.add(y[i] + (y[i + 1] - y[i]) * part)
					parts.add(i)
					next += STEP
				}
				sum += length
			}
			meters = sum
			dotX = xs.toDoubleArray()
			dotY = ys.toDoubleArray()
			dotPart = parts.toIntArray()
			for (i in dotX.indices) cells.getOrPut(cell(floor(dotX[i] / NEAR).toLong(), floor(dotY[i] / NEAR).toLong())) { ArrayList(4) }.add(i)
		}

		internal fun x(lon: Double) = (lon - lon0) * scale
		internal fun y(lat: Double) = (lat - lat0) * METRES
		internal fun place(dot: Int) = Pair(lat0 + dotY[dot] / METRES, lon0 + dotX[dot] / scale)

		private fun cell(cx: Long, cy: Long) = cx * 1_000_003L + cy

		internal fun isNear(px: Double, py: Double): Boolean {
			val cx = floor(px / NEAR).toLong()
			val cy = floor(py / NEAR).toLong()
			for (dx in -1L..1L) for (dy in -1L..1L) {
				val dots = cells[cell(cx + dx, cy + dy)] ?: continue
				if (dots.any { hypot(dotX[it] - px, dotY[it] - py) <= NEAR }) return true
			}
			return false
		}
	}

	/** The part of [line], 0 to 1, that runs along [other]. */
	fun shared(line: Line, other: Line): Double =
		if (line.dotX.isEmpty()) 1.0 else line.dotX.indices.count { other.isNear(line.dotX[it], line.dotY[it]) }.toDouble() / line.dotX.size

	enum class Verdict { GOOD, SAME, LONGER, WRONG }

	/** [shown] starts with the first route. */
	fun judge(line: Line, shown: List<Line>): Verdict {
		val first = shown[0]
		if (line.lat.size < 2 || line.seconds <= 0 || apart(line, 0, first, 0) > SAME_END
			|| apart(line, line.lat.size - 1, first, first.lat.size - 1) > SAME_END) return Verdict.WRONG
		// The second test finds the same route with a loop added to it
		if (shown.any { shared(line, it) > MOST_SHARED || shared(it, line) > MOST_SHARED }) return Verdict.SAME
		if (line.seconds > first.seconds * MOST_LONGER || line.meters > first.meters * MOST_LONGER) return Verdict.LONGER
		return Verdict.GOOD
	}

	private fun apart(a: Line, i: Int, b: Line, j: Int) = hypot(a.x[i] - b.x[j], a.y[i] - b.y[j])

	/** The places in [found] worth showing, the best ones when there are too many, by time. */
	fun choose(first: Line, found: List<Line>): List<Int> {
		val shown = arrayListOf(first)
		val chosen = ArrayList<Int>()
		for ((index, line) in found.withIndex()) {
			if (chosen.size == MOST) break
			if (judge(line, shown) != Verdict.GOOD) continue
			shown.add(line)
			chosen.add(index)
		}
		return chosen.sortedBy { found[it].seconds }
	}

	/** Which dots of a line are away from all the others. */
	private fun own(line: Line, others: List<Line>) =
		BooleanArray(line.dotX.size) { dot -> others.none { it.isNear(line.dotX[dot], line.dotY[dot]) } }

	/** Latitude and longitude for a label: the middle of the longest stretch that belongs to this line only. */
	fun labelPlace(line: Line, others: List<Line>): Pair<Double, Double> {
		val own = own(line, others)
		if (own.isEmpty()) return Pair(line.lat[0], line.lon[0])
		var best = 0
		var from = 0
		var middle = own.size / 2
		for (i in 0..own.size) {
			if (i < own.size && own[i]) continue
			if (i - from > best) {
				best = i - from
				middle = from + best / 2
			}
			from = i + 1
		}
		return line.place(middle)
	}

	/** The street that a line follows longest where the others do not. [name] is asked for a part of the line. */
	fun via(line: Line, others: List<Line>, name: (Int) -> String?): String? {
		val own = own(line, others)
		fun longest(test: (Int) -> Boolean): String? {
			val lengths = LinkedHashMap<String, Int>()
			for (i in own.indices) if (test(i)) {
				val street = name(line.dotPart[i])?.takeIf { it.isNotBlank() } ?: continue
				lengths[street] = (lengths[street] ?: 0) + 1
			}
			return lengths.maxByOrNull { it.value }?.key
		}
		return longest { own[it] } ?: longest { true }
	}

	/** The parts of a line in its middle half. Closing those roads gives another route with the same ends. */
	fun middle(line: Line): IntRange {
		val dots = line.dotPart
		if (dots.size < 4) return IntRange.EMPTY
		return dots[dots.size / 4]..dots[dots.size - 1 - dots.size / 4]
	}

	/** As the times are shown: 12:50 and 13:10 are a minute apart. */
	fun minutesMore(seconds: Int, than: Int) = seconds / 60 - than / 60

	/** The line that was tapped, or null. On a shared stretch that is always the [chosen] one. */
	fun tapped(lat: Double, lon: Double, reach: Double, lines: List<Line>, chosen: Int): Int? {
		val apart = lines.map { line ->
			val px = line.x(lon)
			val py = line.y(lat)
			(0 until line.x.size - 1).minOfOrNull { distance(px, py, line.x[it], line.y[it], line.x[it + 1], line.y[it + 1]) } ?: Double.MAX_VALUE
		}
		val nearest = apart.indices.minByOrNull { apart[it] } ?: return null
		if (apart[nearest] > reach) return null
		return if (chosen in apart.indices && abs(apart[chosen] - apart[nearest]) < 1) chosen else nearest
	}

	private fun distance(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
		val length = (bx - ax) * (bx - ax) + (by - ay) * (by - ay)
		val part = if (length == 0.0) 0.0 else (((px - ax) * (bx - ax) + (py - ay) * (by - ay)) / length).coerceIn(0.0, 1.0)
		return hypot(px - ax - part * (bx - ax), py - ay - part * (by - ay))
	}

	private const val METRES = 111_200.0
}
