package net.osmand.plus.avoidroads

import net.osmand.util.MapUtils

/**
 * Chooses which part of the route "Road closed" goes around. No Android here; checks in
 * tools/local-map/tests/RoadClosedTest.kt.
 */
object ClosedStretch {

	/** Roads that lead away from the route where a piece starts. */
	enum class Exit { NONE, MINOR, REAL }

	/**
	 * The route between two neighbouring points of the map, in the order of travel.
	 * [minor]: a driveway, path or the like, so other minor roads are real choices there.
	 * [stop]: a stop or the destination is on it; such a piece must stay open.
	 */
	class Piece(
		val roadId: Long, val x1: Int, val y1: Int, val x2: Int, val y2: Int,
		val length: Double, val exit: Exit, val minor: Boolean, val fast: Boolean,
		val name: String?, var stop: Boolean
	)

	/**
	 * From the next junction where one can leave the route to the next such junction after it. [current] is
	 * the piece you are on; it stays open, or there would be no way on. Null when nothing is left before the next stop.
	 */
	fun choose(pieces: List<Piece>, current: Int, walking: Boolean): IntRange? {
		val from = current + 1
		var end = from
		while (end < pieces.size && !pieces[end].stop) end++
		// a stop on the current piece comes before anything that could be closed
		if (from >= end || pieces[current].stop) return null
		// Driveways do not count, unless there is nothing else. Without any junction the only way is back.
		val start = (from until end).firstOrNull { isJunction(pieces, it, false) }
			?: (from until end).firstOrNull { isJunction(pieces, it, true) }
			?: from
		val minorCounts = !isJunction(pieces, start, false)
		var length = 0.0
		for (i in start until end) {
			val enough = if (pieces[i].fast) FAST_LENGTH else if (walking) WALK_LENGTH else ROAD_LENGTH
			if (i > start && length >= enough && isJunction(pieces, i, minorCounts)) return start until i
			length += pieces[i].length
		}
		return start until end
	}

	/** Marks the piece that comes closest to the stop, looking from [from] on. Returns its index. */
	fun markStop(pieces: List<Piece>, from: Int, x: Int, y: Int): Int {
		var best = from
		var least = Double.MAX_VALUE
		for (i in from until pieces.size) {
			val p = pieces[i]
			val point = MapUtils.getProjectionPoint31(x, y, p.x1, p.y1, p.x2, p.y2)
			val distance = MapUtils.squareRootDist31(x, y, point.x.toInt(), point.y.toInt())
			if (distance < least) {
				best = i
				least = distance
			} else if (least < STOP_NEAR && distance > STOP_NEAR * 4) {
				break // the route may come by again later
			}
		}
		if (best < pieces.size) pieces[best].stop = true
		return best
	}

	private fun isJunction(pieces: List<Piece>, i: Int, minorCounts: Boolean): Boolean = when (pieces[i].exit) {
		Exit.REAL -> true
		Exit.MINOR -> minorCounts || pieces[i].minor || pieces[i - 1].minor
		Exit.NONE -> false
	}

	fun isMinor(highway: String?, walking: Boolean, cycling: Boolean): Boolean = when (highway) {
		null, "service", "track" -> true
		"footway", "path", "steps", "pedestrian", "bridleway", "corridor" -> !walking
		"cycleway" -> !walking && !cycling
		else -> false
	}

	fun isFast(highway: String?): Boolean = highway == "motorway" || highway == "trunk"

	private const val STOP_NEAR = 50.0
	private const val WALK_LENGTH = 30.0
	private const val ROAD_LENGTH = 60.0
	/** The lanes of one interchange leave and join close to each other. */
	private const val FAST_LENGTH = 300.0
}
