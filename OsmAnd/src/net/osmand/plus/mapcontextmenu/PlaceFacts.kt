package net.osmand.plus.mapcontextmenu

/** Which facts of a place are useful on the spot, and which go under "More details". No Android in it. */
object PlaceFacts {

	/** Of interest to mappers, or known from the name. Anything not listed here is shown at once. */
	private val DETAILS = setOf(
		"operator", "brand", "population", "ele", "height", "min_height", "est_height", "width", "est_width", "length", "depth",
		"check_date", "survey_date", "start_date", "opening_date", "source", "note", "fixme", "user", "architect", "heritage",
		"material", "structure", "support", "colour", "building_levels", "building", "denotation", "wikidata",
		"official_name", "old_name", "short_name", "int_name", "loc_name", "reg_name", "nat_name", "alt_name",
		"facebook", "instagram", "twitter", "youtube", "vk", "ok", "telegram", "flickr", "pinterest", "tiktok", "linkedin", "fax",
		"travel_topic", "travel_elo")

	/** [key] can have more after a colon, such as the language or, in "contact:facebook", the real key. */
	@JvmStatic
	fun isDetail(key: String): Boolean = key.removePrefix("osm_tag_").removePrefix("contact:").substringBefore(':') in DETAILS
}
