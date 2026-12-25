import net.osmand.osm.MapPoiTypes
import net.osmand.osm.PoiFilter
import net.osmand.osm.PoiType
import net.osmand.plus.search.places.PlaceGroup
import net.osmand.plus.search.places.PlaceGroups

/**
 * Checks the everyday groups against OsmAnd's list of place types. Compile together with PlaceGroups.kt, with OsmAnd-java on
 * the class path, and run PlaceGroupsTestKt OsmAnd-java/src/main/resources/net/osmand/osm/poi_types.xml
 */
fun main(args: Array<String>) {
	val types = MapPoiTypes(args[0]).apply { init() }
	val sections = PlaceGroups.build(types)
	val problems = ArrayList<String>()

	println("Buttons")
	for (id in PlaceGroups.DEFAULT_BUTTONS) {
		val type = PlaceGroups.find(types, id)
		if (type == null) {
			problems.add("button $id has no type")
			continue
		}
		val accepted = type.putTypes(LinkedHashMap())
		val size = (type as? PoiFilter)?.poiTypes?.size ?: 1
		println("  $id: ${type.javaClass.simpleName}, $size, ${accepted.map { "${it.key.keyName}=${it.value ?: "all"}" }}")
		if (size == 0 || accepted.isEmpty()) problems.add("button $id finds nothing")
	}

	// read without the code under test: every type of every category except the one that holds map details
	val expected = types.categories.filter { it.keyName != MapPoiTypes.OTHER_MAP_CATEGORY }.flatMap { it.poiTypes }
		.map { if (it.isReference) it.referenceType else it }
	val shown = HashMap<PoiType, Int>()
	println("Groups")
	for (section in sections) {
		val keys = section.main.map { it.keyName }
		for (key in section.group.main) if (key !in keys) problems.add("${section.group} lists $key, which does not exist")
		if (section.group.main.toSet().size != section.group.main.size) problems.add("${section.group} lists a type twice")
		if (section.group != PlaceGroup.OTHER && types.getPoiTypeByKey(section.group.icon) == null) problems.add("${section.group} has an unknown icon type")
		val all = section.main + section.more.flatMap { it.types }
		if (all.toSet().size != all.size) problems.add("${section.group} shows a type twice")
		if (all.isEmpty()) problems.add("${section.group} is empty")
		all.forEach { shown.merge(it, 1, Int::plus) }
		println("  ${section.group}: ${section.main.size} + " + section.more.joinToString { "${it.name?.keyName ?: "more"} ${it.types.size}" })
	}
	for (type in expected) {
		if (shown.keys.none { it === type || it.keyName == type.keyName }) problems.add("${type.keyName} cannot be reached")
		if (PlaceGroups.find(types, PlaceGroups.id(type)) !is PoiType) problems.add("${type.keyName} cannot be opened")
	}
	val outdoors = PlaceGroup.OUTDOORS.main
	for (key in listOf("drinking_water", "toilets", "viewpoint", "shelter", "camp_site")) {
		if (key !in outdoors) problems.add("$key is not in Outdoors")
	}
	val left = types.getPoiCategoryByName(MapPoiTypes.OTHER_MAP_CATEGORY, true).poiTypes.size
	println("${expected.map { it.keyName }.toSet().size} types, ${shown.size} shown, ${shown.values.count { it > 1 }} in more than one group; " +
			"$left map details without search data left out")
	if (problems.isNotEmpty()) throw IllegalStateException(problems.joinToString("\n", "\n"))
	println("OK")
}
