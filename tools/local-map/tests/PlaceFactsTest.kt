import net.osmand.plus.mapcontextmenu.PlaceFacts

/** What a place page shows at once. Compile with PlaceFacts.kt and run PlaceFactsTestKt. It fails with an exception. */
fun main() {
	for (key in listOf("opening_hours", "phone", "contact:phone", "website", "email", "cuisine", "wheelchair", "toilets", "fee",
		"capacity", "ref", "payment_type", "internet_access", "drinking_water", "whatsapp", "maxheight")) {
		check(!PlaceFacts.isDetail(key)) { "$key is useful" }
	}
	for (key in listOf("operator", "population", "ele", "check_date", "check_date:opening_hours", "wikidata", "old_name:fr",
		"facebook", "contact:facebook", "height")) {
		check(PlaceFacts.isDetail(key)) { "$key is a detail" }
	}
	println("Fine")
}
