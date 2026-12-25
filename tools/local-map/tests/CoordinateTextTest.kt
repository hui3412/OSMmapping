import net.osmand.plus.search.history.CoordinateText

/** Checks which names in the search history are only coordinates. Compile together with CoordinateText.kt and run CoordinateTextTestKt */
fun main() {
	val coordinates = listOf(
		"45.50884 -73.58781", "\u200E45.50884 -73.58781\u200E", "45.50884° N, 73.58781° W", "45°30.530′ N, 73°35.269′ W",
		"45°30′31.8″ N, 73°35′16.1″ W", "18 T 610312 5040429", "18T 610312 5040429", "18T XR 10312 40429", "87Q8G95V+GV",
		"FN35fm12", "299 844.12, 5 040 429.33")
	val names = listOf("1234 Rue Sherbrooke Ouest, Montréal", "4e Avenue, Laval", "Rue 2050, Québec", "Marché Jean-Talon",
		"Métro Berri-UQAM", "12345 Boul. Gouin", "3575 Av. du Parc", "東京 100-0001", "Parking 1234", "Home", "")
	check(coordinates.all { CoordinateText.isCoordinates(it) }) { "not seen: ${coordinates.filter { !CoordinateText.isCoordinates(it) }}" }
	check(names.none { CoordinateText.isCoordinates(it) }) { "a name: ${names.filter { CoordinateText.isCoordinates(it) }}" }
	println("${coordinates.size} positions and ${names.size} names")
}
