import net.osmand.binary.BinaryMapIndexReader
import net.osmand.data.LatLon
import net.osmand.plus.routepreparationmenu.BikeShare
import net.osmand.plus.routepreparationmenu.BikeShare.Kind
import net.osmand.router.RoutePlannerFrontEnd
import net.osmand.router.RoutingConfiguration
import net.osmand.router.RoutingConfiguration.RoutingMemoryLimits
import java.io.File
import java.io.RandomAccessFile

/** Bike paths, lanes and streets. It fails with an exception. The folder is the one of OsmAnd's test maps. */
private fun expect(want: Kind, vararg tags: String, forward: Boolean = true, speed: Float = 0f) {
	val got = BikeShare.kind(tags.map { it.substringBefore('=') to it.substringAfter('=') }, forward, speed)
	check(got == want) { "${tags.toList()}: $got, not $want" }
}

fun main(args: Array<String>) {
	expect(Kind.PATH, "highway=cycleway")
	expect(Kind.OTHER, "highway=cycleway", "bicycle=dismount")
	expect(Kind.PATH, "bicycle=designated", "highway=path")
	expect(Kind.PATH, "highway=footway", "bicycle=yes")
	expect(Kind.OTHER, "highway=footway")
	expect(Kind.OTHER, "highway=path")
	expect(Kind.QUIET, "highway=pedestrian")
	expect(Kind.PATH, "highway=secondary", "cycleway=track")
	expect(Kind.PATH, "highway=residential", "cycleway:right=track")
	expect(Kind.LANE, "highway=primary_link", "cycleway=lane")
	expect(Kind.LANE, "highway=tertiary", "cycleway:both=lane")
	expect(Kind.LANE, "highway=tertiary", "cycleway=opposite", "cycleway=lane")
	// Only for those who go against the traffic
	expect(Kind.LANE, "highway=residential", "oneway=yes", "cycleway=opposite_lane", forward = false)
	expect(Kind.QUIET, "highway=residential", "oneway=yes", "cycleway=opposite_lane")
	expect(Kind.LANE, "highway=residential", "oneway=-1", "cycleway=opposite_lane")
	// None of these is a lane
	for (value in listOf("no", "none", "separate", "shared_lane", "share_busway", "opposite", "crossing", "asl", "sidepath", "both"))
		expect(Kind.BUSY, "highway=secondary", "cycleway=$value")
	expect(Kind.BUSY, "highway=secondary", "bicycle=designated", "cycleway:right:lane=exclusive")
	expect(Kind.QUIET, "highway=residential", "bicycle=designated")
	expect(Kind.QUIET, "highway=tertiary", "cyclestreet=yes")
	expect(Kind.QUIET, "highway=unclassified", speed = 50f)
	expect(Kind.BUSY, "highway=unclassified", speed = 70f)
	expect(Kind.OTHER, "highway=road")
	expect(Kind.OTHER, "highway=unmatched")
	expect(Kind.OTHER, "route=ferry")
	expect(Kind.OTHER)

	val thirds = BikeShare.split(doubleArrayOf(1.0, 1.0, 1.0, 0.0, 0.0))!!
	check(thirds.parts.sumOf { it.percent } == 100 && thirds.bikePercent == thirds.parts[0].percent + thirds.parts[1].percent)
	check(BikeShare.split(DoubleArray(5)) == null && BikeShare.split(emptyList()) == null)

	// A real route: the tags must be there
	val map = args.firstOrNull()?.let { File(it, "Routing_test_66.obf") }
	if (map == null || !map.exists()) return println("Bike share passed, without a real route")
	val reader = BinaryMapIndexReader(RandomAccessFile(map, "r"), map)
	RoutePlannerFrontEnd.CALCULATE_MISSING_MAPS = false
	val planner = RoutePlannerFrontEnd()
	val config = RoutingConfiguration.getDefault().build("bicycle",
		RoutingMemoryLimits(RoutingConfiguration.DEFAULT_MEMORY_LIMIT * 3, RoutingConfiguration.DEFAULT_NATIVE_MEMORY_LIMIT))
	val context = planner.buildRoutingContext(config, null, arrayOf(reader), RoutePlannerFrontEnd.RouteCalculationMode.NORMAL)
	val route = planner.searchRoute(context, LatLon(50.82680, 4.38265), LatLon(50.83849, 4.36870), null).detailed
	val tags = route.flatMap { s -> s.`object`.types.map { s.`object`.region.quickGetEncodingRule(it) } }.map { it.tag + "=" + it.value }
	val split = BikeShare.split(route)!!
	val text = split.parts.joinToString { "${it.kind} ${it.meters.toInt()} m ${it.percent}%" }
	println("$text; " + tags.filter { "cycle" in it }.groupingBy { it }.eachCount())
	check(tags.any { it.startsWith("highway=") } && tags.any { it.startsWith("cycleway") }) { tags.distinct() }
	check(split.parts.sumOf { it.meters } > 1000 && split.parts.last().percent < 50) { text }
	println("Bike share passed")
}
