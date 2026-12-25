import net.osmand.plus.parkwalk.ParkFact
import net.osmand.plus.parkwalk.ParkKind
import net.osmand.plus.parkwalk.ParkRules
import net.osmand.plus.parkwalk.ParkSpot
import net.osmand.plus.parkwalk.PendingWalk

/** Parking near the destination: which ones, in which order, and the walk that is remembered. It fails with an exception. */
private const val LAT = 45.5
private const val LON = -73.57
private const val METRE = 1 / 111_195.0

private fun spot(id: Long, metres: Double, vararg info: Pair<String, String>, kind: ParkKind = ParkKind.CAR, more: Double = 0.0): ParkSpot? =
	ParkRules.spot(kind, id, LAT + metres * METRE, LON + more * METRE, "", mapOf(*info), null, LAT, LON)

fun main() {
	fun facts(vararg info: Pair<String, String>, kind: ParkKind = ParkKind.CAR) = ParkRules.facts(kind, mapOf(*info))
	// Both ways the map writes a value
	check(facts("fee_no" to "no") == listOf(ParkFact.FREE) && facts("fee" to "no") == listOf(ParkFact.FREE))
	check(facts("fee_yes" to "yes", "parking_underground" to "underground") == listOf(ParkFact.PAID, ParkFact.UNDERGROUND))
	check(facts("fee" to "Mo-Fr 09:00-21:00") == listOf(ParkFact.PAID_AT_TIMES) && facts("fee" to "$5") == listOf(ParkFact.PAID))
	check(facts("parking" to "multi-storey") == listOf(ParkFact.GARAGE) && facts("parking_multi_storey" to "multi-storey") == listOf(ParkFact.GARAGE))
	check(facts("access_customers" to "customers") == listOf(ParkFact.CUSTOMERS))
	check(facts().isEmpty() && facts("covered_no" to "no").isEmpty())
	check(facts("fee" to "no", "covered" to "yes", kind = ParkKind.BIKE) == listOf(ParkFact.COVERED))

	for (value in listOf("private", "no", "permit")) check(spot(1, 100.0, "access" to value) == null && spot(1, 100.0, "access_$value" to value) == null)
	check(spot(1, 100.0, "access" to "customers") != null && spot(1, 100.0) != null)
	check(spot(1, 1100.0) == null && spot(1, 900.0) != null && spot(1, 900.0, kind = ParkKind.BIKE) == null)
	check(spot(1, 5.0) == null) { "The destination is itself a parking" }

	val cars = ParkRules.nearest(ParkKind.CAR, listOfNotNull(spot(1, 500.0), spot(2, 100.0), spot(3, 300.0), spot(2, 100.0)))
	check(cars.map { it.id } == listOf(2L, 3L, 1L)) { cars.map { it.id } }
	val racks = ParkRules.nearest(ParkKind.BIKE, listOfNotNull(spot(1, 60.0, "capacity" to "4", kind = ParkKind.BIKE),
		spot(2, 60.0, "capacity" to "6", kind = ParkKind.BIKE, more = 10.0), spot(3, 200.0, kind = ParkKind.BIKE)))
	check(racks.map { it.id to it.places } == listOf(1L to 10, 3L to 0)) { racks.map { it.id to it.places } }

	check(ParkRules.minutes(10) == 1 && ParkRules.minutes(230) == 4)

	val walk = PendingWalk(ParkKind.CAR, 45.501, -73.571, LAT, LON, 240, "address.Rue;x#Chez; moi #1#icon")
	check(PendingWalk.read(walk.save()) == walk) { walk.save() }
	for (bad in listOf(null, "", "CAR;1;2", "BOAT;1;2;3;4;5;x", "CAR;a;2;3;4;5;x")) check(PendingWalk.read(bad) == null)
	check(walk.isParking(45.501, -73.571) && !walk.isParking(LAT, LON) && walk.isDestination(LAT, LON))

	// Another mode goes to the destination, and back in the car the parking is there again
	val none = ParkRules.Move.NONE
	check(ParkRules.onMode(null, walk, null, 45.501, -73.571) == ParkRules.Move.TO_DESTINATION)
	check(ParkRules.onMode(ParkKind.BIKE, walk, null, 45.501, -73.571) == ParkRules.Move.TO_DESTINATION)
	check(ParkRules.onMode(ParkKind.CAR, walk, null, 45.501, -73.571) == none)
	check(ParkRules.onMode(ParkKind.CAR, null, walk, LAT, LON) == ParkRules.Move.TO_PARKING)
	check(ParkRules.onMode(null, null, walk, LAT, LON) == none && ParkRules.onMode(ParkKind.CAR, null, walk, 45.6, LON) == none)
	check(ParkRules.onMode(ParkKind.CAR, null, null, LAT, LON) == none)
	println("Parking passed")
}
