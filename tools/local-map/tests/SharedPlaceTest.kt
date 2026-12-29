import net.osmand.plus.mapcontextmenu.other.MapLinks
import net.osmand.plus.mapcontextmenu.other.SharedPlace
import kotlin.math.abs

/** What other apps share: links with coordinates, addresses, short links, and our own text. It fails with an exception. */
private fun point(text: String, lat: Double, lon: Double, name: String? = null) {
	val place = SharedPlace.read(text)
	check(place is SharedPlace.Point && abs(place.lat - lat) < 1e-4 && abs(place.lon - lon) < 1e-4) { "$text: $place ${(place as? SharedPlace.Search)?.text}" }
	check(place.name == name) { "$text: ${place.name}" }
}

private fun search(text: String, wanted: String) {
	val place = SharedPlace.read(text)
	check(place is SharedPlace.Search && place.text == wanted) { "$text: ${(place as? SharedPlace.Search)?.text ?: place}" }
}

private fun short(text: String, name: String?, canFollow: Boolean) {
	val place = SharedPlace.read(text)
	check(place is SharedPlace.ShortLink && place.name == name && place.canFollow == canFollow) { "$text: $place" }
}

fun main() {
	// Google Maps
	point("https://www.google.com/maps/search/?api=1&query=45.5017,-73.5673", 45.5017, -73.5673)
	point("https://www.google.com/maps/search/?api=1&query=45.5017%2C-73.5673", 45.5017, -73.5673)
	point("https://www.google.com/maps/place/Caf%C3%A9+Olimpico/@45.52,-73.60,17z/data=!3m1!4b1!4m6!3m5!1s0x4cc91:0x1!8m2!3d45.5239!4d-73.6005!16s", 45.5239, -73.6005, "Café Olimpico")
	point("https://maps.google.com/?q=45.5017,-73.5673", 45.5017, -73.5673)
	point("https://www.google.com/maps/@45.5017,-73.5673,15z", 45.5017, -73.5673)
	point("https://www.google.com/maps/dir/?api=1&origin=45.4,-73.4&destination=45.5017,-73.5673", 45.5017, -73.5673)
	point("https://www.google.com/maps/dir/?api=1&destination=45.5017,-73.5673&travelmode=transit", 45.5017, -73.5673)
	search("https://www.google.com/maps/dir/?api=1&destination=1000+rue+Sherbrooke,+Montréal", "1000 rue Sherbrooke, Montréal")
	// The destination, not the middle of the map
	point("https://www.google.com/maps/dir/Home/McGill/@45.40,-73.40,12z/data=!4m9!4m8!1m2!1m1!1s0x1:0x2!1m5!1m1!1s0x3:0x4!2m2!1d-73.5772!2d45.5048!3e3", 45.5048, -73.5772, "McGill")
	point("https://www.google.com/maps/dir//45.5017,-73.5673/@45.40,-73.40,12z", 45.5017, -73.5673)
	search("https://www.google.com/maps/dir/A/12+rue+Rachel,+Montréal/@45.40,-73.40,12z", "12 rue Rachel, Montréal")
	// Apple Maps
	point("https://maps.apple.com/?ll=45.5017,-73.5673&q=Place%20Ville%20Marie", 45.5017, -73.5673, "Place Ville Marie")
	point("https://maps.apple.com/place?address=1%20Place&coordinate=45.5017,-73.5673&name=Place%20Ville%20Marie&place-id=I1", 45.5017, -73.5673, "Place Ville Marie")
	point("https://maps.apple.com/?daddr=45.5017,-73.5673&dirflg=r", 45.5017, -73.5673)
	point("https://maps.apple.com/directions?source=45.4,-73.4&destination=45.5017,-73.5673", 45.5017, -73.5673)
	search("https://maps.apple.com/?address=12%20rue%20Rachel,%20Montréal", "12 rue Rachel, Montréal")
	// geo:
	point("geo:45.5017,-73.5673", 45.5017, -73.5673)
	point("geo:0,0?q=45.5017,-73.5673(Chez+Paul)", 45.5017, -73.5673, "Chez Paul")
	point("geo:45.5017,-73.5673?q=12+rue+Rachel,+Montréal", 45.5017, -73.5673, "12 rue Rachel, Montréal")
	search("geo:0,0?q=12+rue+Rachel", "12 rue Rachel")
	search("geo:45.5017,-73.5673?q=pharmacy", "pharmacy")
	search("geo:0,0?q=Marks+%26+Spencer", "Marks & Spencer")
	check(SharedPlace.readLink("geo:0,0") == null && SharedPlace.readLink("geo:45.5,-73.5?z=") !is SharedPlace.Search)
	check(SharedPlace.readLink("https://maps.apple.com/") == null)
	// Texts around the link
	point("Chez Paul\n12 rue Rachel\nhttps://maps.google.com/?q=45.5017,-73.5673", 45.5017, -73.5673, "Chez Paul")
	point("(https://maps.google.com/?q=45.5017,-73.5673).", 45.5017, -73.5673)
	point("Here: geo:0,0?q=45.5017,-73.5673(Chez+Paul).", 45.5017, -73.5673, "Chez Paul")
	point("(geo:0,0?q=45.5017,-73.5673(Chez+Paul))", 45.5017, -73.5673, "Chez Paul")
	short("(https://maps.app.goo.gl/AbCdEf123).", null, true)
	search("12 rue Rachel, Montréal", "12 rue Rachel, Montréal")
	// Short links
	short("Chez Paul\nhttps://maps.app.goo.gl/AbCdEf123", "Chez Paul", true)
	short("https://goo.gl/maps/AbCdEf123", null, true)
	short("https://maps.apple/p/AbCdEf123", null, false)
	// What this app shares can be opened by itself, with and without a name
	for (name in listOf("Café & Thé \"L'Été\" #2", null)) {
		val text = listOfNotNull(name, "Apple Maps: " + MapLinks.apple(45.5017, -73.5673, name), "Google Maps: " + MapLinks.google(45.5017, -73.5673))
		point(text.joinToString("\n"), 45.5017, -73.5673, name)
		point(text.last(), 45.5017, -73.5673)
	}
	check(MapLinks.apple(45.5, -73.5, "") == "https://maps.apple.com/?ll=45.50000,-73.50000&q=45.50000,-73.50000")
	println("Shared places passed")
}
