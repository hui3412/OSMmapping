package net.osmand.plus.search.places

import net.osmand.osm.AbstractPoiType
import net.osmand.osm.MapPoiTypes
import net.osmand.osm.PoiType

/**
 * Everyday groups for all place types OsmAnd knows. No Android here, tools/local-map/tests/PlaceGroupsTest.kt checks it.
 *
 * Each group starts with the types people look for most, in this order. The rest of the group comes after them: types that
 * belong to it go under "More", larger sets (crafts, offices, clubs) keep their OsmAnd name. New types find their group by
 * their OsmAnd category, and an unknown category ends up under Other.
 */
enum class PlaceGroup(/** The type whose icon stands for the group. */ val icon: String, main: String) {
	FOOD("restaurant", "restaurant cafe fast_food bar pub bakery ice_cream food_court biergarten supermarket convenience " +
			"greengrocer barbecue"),
	SHOPPING("mall", "supermarket convenience mall department_store clothes shoes bakery greengrocer butcher alcohol books " +
			"electronics mobile_phone hardware doityourself furniture variety_store second_hand gift florist sports outdoor " +
			"toys pet marketplace"),
	TRANSPORT("bus_stop", "bus_stop subway_entrance public_transport_station railway_station tram_stop bus_station taxi " +
			"ferry_terminal aerodrome car_sharing"),
	CAR("fuel", "fuel charging_station parking car_repair car_wash car_rental car_sharing tyres car_parts car " +
			"compressed_air vehicle_inspection rest_area services toll_booth motorcycle_parking motorcycle_repair motorcycle"),
	BIKE("bicycle_parking", "bicycle_repair_station bicycle_parking bicycle_rental bicycle compressed_air charging_station club_bicycle " +
			"cycling_network_node"),
	OUTDOORS("park", "drinking_water toilets viewpoint shelter camp_site picnic_site picnic_table park bench playground dog_park " +
			"garden beach swimming_area nature_reserve water_tap water_point spring fountain firepit barbecue shower " +
			"wilderness_hut alpine_hut caravan_site trailhead information information_guidepost peak waterfall cave_entrance " +
			"bird_hide ranger_station hiking_network_node routes_foot"),
	HEALTH("hospital", "pharmacy hospital clinic doctors dentist optician physiotherapist psychotherapist veterinary " +
			"defibrillator medical_supply hearing_aids"),
	MONEY("bank", "atm bank bureau_de_change money_transfer"),
	SERVICES("post_office", "post_office post_box parcel_locker hairdresser laundry dry_cleaning toilets shower recycling " +
			"library internet_cafe coworking_space copyshop locksmith shoe_repair luggage_locker telephone courthouse townhall " +
			"government embassy police place_of_worship"),
	EDUCATION("school", "school kindergarten childcare college university library language_school music_school driving_school " +
			"dancing_school"),
	CULTURE("museum", "attraction museum gallery artwork monument memorial viewpoint castle historic_ruins archaeological_site " +
			"theatre cinema arts_centre music_venue zoo aquarium theme_park planetarium public_bookcase nightclub casino fountain " +
			"wiki_place"),
	SPORTS("stadium", "sports_centre fitness_centre swimming_pool pitch ice_rink skateboard tennis basketball soccer climbing " +
			"golf_course stadium leisure_track fitness_station ski_resort horse_riding water_park"),
	SLEEP("hotel", "hotel motel hostel guest_house apartment chalet camp_site caravan_site alpine_hut wilderness_hut cabin"),
	EMERGENCY("emergency_phone", "hospital police fire_station emergency_phone defibrillator first_aid_kit pharmacy " +
			"ambulance_station assembly_point life_ring fire_extinguisher fire_hydrant"),
	OTHER("", "");

	val main: List<String> = main.split(' ').filter { it.isNotEmpty() }
}

/** A set of types inside a group. Without a [name] it is simply the rest of the group. */
class PlaceSubgroup(val name: AbstractPoiType?, val types: List<PoiType>)

class PlaceSection(val group: PlaceGroup, val main: List<PoiType>, val more: List<PlaceSubgroup>)

object PlaceGroups {

	private const val PREFIX = "std_"

	/** Buttons shown until the user chooses others, with the id of an existing OsmAnd filter or type. */
	@JvmField
	val DEFAULT_BUTTONS = listOf("drinking_water", "toilets", "cafe_and_restaurant", "shop_food", "fuel", "charging_station", "parking",
		"bicycle_repair_station", "pharmacy", "atm").map { PREFIX + it }

	private class Home(val group: PlaceGroup, val named: Boolean)

	/** Where a category, or one part of it, belongs. Named ones keep their OsmAnd name inside the group. */
	private val homes: Map<String, Home> = HashMap<String, Home>().apply {
		fun rest(group: PlaceGroup, vararg keys: String) = keys.forEach { put(it, Home(group, false)) }
		fun named(group: PlaceGroup, vararg keys: String) = keys.forEach { put(it, Home(group, true)) }
		rest(PlaceGroup.FOOD, "sustenance")
		rest(PlaceGroup.SHOPPING, "shop")
		rest(PlaceGroup.CAR, "transportation")
		named(PlaceGroup.CAR, "transportation/road_obstacle", "transportation/traffic_enforcement")
		rest(PlaceGroup.TRANSPORT, "transportation/public_transport", "transportation/air_transport", "transportation/water_transport")
		named(PlaceGroup.TRANSPORT, "transportation/aerialway_transport")
		rest(PlaceGroup.BIKE, "transportation/bicycle_transport")
		named(PlaceGroup.OUTDOORS, "natural", "routes")
		rest(PlaceGroup.HEALTH, "healthcare")
		rest(PlaceGroup.MONEY, "finance")
		rest(PlaceGroup.SERVICES, "service")
		named(PlaceGroup.SERVICES, "service/craft", "office")
		rest(PlaceGroup.EDUCATION, "education")
		rest(PlaceGroup.CULTURE, "tourism", "osmwiki", "travel")
		named(PlaceGroup.CULTURE, "tourism/attraction", "entertainment", "entertainment/club")
		rest(PlaceGroup.SLEEP, "tourism/accomodation")
		rest(PlaceGroup.SPORTS, "sport")
		named(PlaceGroup.SPORTS, "entertainment/piste")
		rest(PlaceGroup.EMERGENCY, "emergency")
	}

	/**
	 * Types that can be searched. OsmAnd keeps gates, bollards and other map details in a category without places: maps
	 * have no search data for them. Types that only repeat another one in a second category or language are left out too.
	 */
	@JvmStatic
	fun searchable(types: MapPoiTypes): List<PoiType> = types.categories
		.filter { it.keyName != MapPoiTypes.OTHER_MAP_CATEGORY }
		.flatMap { it.poiTypes }
		.filter { !it.isReference && !it.isAdditional && it.baseLangType == null }
		.distinctBy { it.keyName }

	private fun home(type: PoiType): Home? {
		val category = type.category?.keyName ?: return null
		return type.filter?.let { homes[category + "/" + it.keyName] } ?: homes[category]
	}

	/** The group that lists this type first, for its colour. */
	@JvmStatic
	fun groupOf(type: AbstractPoiType): PlaceGroup {
		(type as? PoiType)?.let { home(it) }?.let { if (it.group != PlaceGroup.CULTURE && !it.named) return it.group }
		return PlaceGroup.entries.firstOrNull { type.keyName in it.main }
			?: (type as? PoiType)?.let { home(it) }?.group
			?: homes[type.keyName]?.group ?: PlaceGroup.OTHER
	}

	@JvmStatic
	fun build(types: MapPoiTypes): List<PlaceSection> {
		val all = searchable(types)
		val byKey = all.associateBy { it.keyName }
		val listed = PlaceGroup.entries.flatMapTo(HashSet()) { it.main }
		val rest = PlaceGroup.entries.associateWith { ArrayList<PoiType>() }
		val named = PlaceGroup.entries.associateWith { LinkedHashMap<String, Pair<AbstractPoiType, MutableList<PoiType>>>() }
		for (type in all) {
			val home = home(type)
			if (home != null && !home.named) {
				if (type.keyName !in home.group.main) rest.getValue(home.group).add(type)
			} else if (type.keyName !in listed) {
				val category = type.category
				val part = type.filter?.takeIf { home != null && homes.containsKey(category.keyName + "/" + it.keyName) } ?: category
				named.getValue(home?.group ?: PlaceGroup.OTHER)
					.getOrPut(part.keyName) { Pair(part, ArrayList()) }.second.add(type)
			}
		}
		return PlaceGroup.entries.map { group ->
			val more = ArrayList<PlaceSubgroup>()
			rest.getValue(group).let { if (it.isNotEmpty()) more.add(PlaceSubgroup(null, it)) }
			named.getValue(group).values.mapTo(more) { PlaceSubgroup(it.first, it.second) }
			PlaceSection(group, group.main.mapNotNull { byKey[it] }, more)
		}
	}

	/** The type, or else the OsmAnd group of types, behind a button id. */
	@JvmStatic
	fun find(types: MapPoiTypes, id: String): AbstractPoiType? {
		if (!id.startsWith(PREFIX)) return null
		val key = id.substring(PREFIX.length)
		return types.getPoiTypeByKey(key) ?: types.getAnyPoiTypeByKey(key)
	}

	@JvmStatic
	fun id(type: AbstractPoiType) = PREFIX + type.keyName
}
