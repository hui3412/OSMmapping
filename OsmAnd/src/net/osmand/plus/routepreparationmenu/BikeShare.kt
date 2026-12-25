package net.osmand.plus.routepreparationmenu

import net.osmand.router.RouteSegmentResult

/**
 * How much of a bike route is on paths, lanes, quiet streets and busy roads. Has no Android in it, so it can be tested on a computer.
 *
 * The routing part of a map keeps highway, bicycle, cyclestreet, bicycle_road, maxspeed, cycleway and cycleway:both. A lane or
 * track of cycleway:left and cycleway:right is written there as plain cycleway, so its side is not known.
 */
object BikeShare {

	enum class Kind { PATH, LANE, QUIET, BUSY, OTHER }

	class Part(val kind: Kind, val meters: Double, val percent: Int)

	class Split internal constructor(val parts: List<Part>) {
		/** Always the sum of the two rows below it. */
		val bikePercent = parts.filter { it.kind == Kind.PATH || it.kind == Kind.LANE }.sumOf { it.percent }
	}

	private val CYCLEWAYS = setOf("cycleway", "cycleway:both", "cycleway:left", "cycleway:right")
	private val OFF_ROAD = setOf("path", "footway", "pedestrian", "bridleway", "track")
	private val BUSY = setOf("motorway", "trunk", "primary", "secondary", "tertiary")
	private val QUIET = setOf("residential", "living_street", "service", "unclassified")
	/** Faster than this, km/h, is not a quiet street. */
	private const val QUIET_SPEED = 50

	/** Null when most of the route has no kind of road, for example a straight line. */
	@JvmStatic
	fun split(segments: List<RouteSegmentResult>): Split? {
		val meters = DoubleArray(Kind.entries.size)
		var unknown = 0.0
		for (segment in segments) {
			val length = segment.distance.toDouble()
			if (!(length > 0)) continue
			val tags = tags(segment)
			val highway = tags.firstOrNull { it.first == "highway" }?.second
			if ((highway == null || highway == "unmatched") && tags.none { it.first == "route" }) unknown += length
			val speed = if (highway == null) 0f else segment.`object`.getMaximumSpeed(segment.isForwardDirection) * 3.6f
			meters[kind(tags, segment.isForwardDirection, speed).ordinal] += length
		}
		return if (unknown * 2 > meters.sum()) null else split(meters)
	}

	private fun tags(segment: RouteSegmentResult): List<Pair<String, String?>> {
		val road = segment.`object`
		val region = road?.region ?: return emptyList()
		val types = road.types ?: return emptyList()
		return types.filter { it < region.quickGetEncodingRulesSize() }
			.mapNotNull { region.quickGetEncodingRule(it) }.map { it.tag to it.value }
	}

	/** Whole percents that add up to 100. */
	internal fun split(meters: DoubleArray): Split? {
		val total = meters.sum()
		if (total <= 0) return null
		val exact = meters.map { it * 100 / total }
		val percents = exact.map { it.toInt() }.toMutableList()
		val left = 100 - percents.sum()
		exact.indices.sortedByDescending { exact[it] - percents[it] }.take(left).forEach { percents[it]++ }
		return Split(Kind.entries.map { Part(it, meters[it.ordinal], percents[it.ordinal]) })
	}

	/** [forward] is in the direction in which the road is drawn, [speed] the limit in km/h or 0. */
	internal fun kind(tags: List<Pair<String, String?>>, forward: Boolean, speed: Float): Kind {
		fun has(tag: String, vararg values: String) = tags.any { it.first == tag && it.second in values }
		val highway = tags.firstOrNull { it.first == "highway" }?.second?.removeSuffix("_link") ?: return Kind.OTHER
		val walkOnly = has("bicycle", "no", "dismount")
		if (highway == "cycleway") return if (walkOnly) Kind.OTHER else Kind.PATH
		if (highway in OFF_ROAD) return when {
			walkOnly -> Kind.OTHER
			has("bicycle", "designated") -> Kind.PATH
			(highway == "path" || highway == "footway") && has("bicycle", "yes", "permissive") -> Kind.PATH
			highway == "pedestrian" -> Kind.QUIET
			else -> Kind.OTHER
		}
		if (highway !in BUSY && highway !in QUIET) return Kind.OTHER
		// "opposite" is only for bikes that go against the traffic
		val against = forward == has("oneway", "-1", "reverse")
		fun beside(kind: String) = tags.any { it.first in CYCLEWAYS && (it.second == kind || against && it.second == "opposite_$kind") }
		return when {
			beside("track") -> Kind.PATH
			beside("lane") -> Kind.LANE
			has("cyclestreet", "yes") || has("bicycle_road", "yes") -> Kind.QUIET
			highway in BUSY || speed > QUIET_SPEED + 1 -> Kind.BUSY
			else -> Kind.QUIET
		}
	}
}
