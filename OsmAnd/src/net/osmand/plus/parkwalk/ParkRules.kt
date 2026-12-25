package net.osmand.plus.parkwalk

import net.osmand.util.MapUtils
import java.util.Locale
import kotlin.math.roundToInt

/** [type] of the places on the map, looked for within [radius] metres in a straight line. */
enum class ParkKind(val type: String, val radius: Double) { CAR("parking", 1000.0), BIKE("bicycle_parking", 500.0) }

enum class ParkFact { CUSTOMERS, FREE, PAID, PAID_AT_TIMES, UNDERGROUND, GARAGE, COVERED, LOCKERS }

class ParkSpot(val id: Long, val lat: Double, val lon: Double, val name: String, val facts: List<ParkFact>,
	val places: Int, val hours: String?, val metres: Double)

/** Which places to park are worth showing, and the walk from there. No Android, see tools/local-map/tests/ParkRulesTest.kt. */
object ParkRules {

	/** Streets go around the blocks. */
	private const val DETOUR = 1.3
	private const val MOST = 25
	/** Racks at the same corner are one. */
	private const val SAME_CORNER = 25.0
	/** The place itself, when that is a parking lot. */
	private const val HERE = 15.0
	const val SAME_PLACE = 10.0

	private val NO_ENTRY = listOf("private", "no", "permit", "delivery", "agricultural", "residents", "employees")

	/** The map says "fee_no" = "no", or "fee" = "no". */
	private fun Map<String, String>.says(key: String, value: String) = containsKey("${key}_${value.replace('-', '_')}") ||
		this[key]?.split(';')?.any { it.trim() == value } == true

	fun isOpenToAll(info: Map<String, String>) = NO_ENTRY.none { info.says("access", it) }

	fun facts(kind: ParkKind, info: Map<String, String>): List<ParkFact> {
		val facts = ArrayList<ParkFact>()
		if (info.says("access", "customers")) facts.add(ParkFact.CUSTOMERS)
		val fee = info["fee"]?.trim().orEmpty()
		when {
			info.says("fee", "yes") -> facts.add(ParkFact.PAID)
			// Nobody expects to pay at a rack
			info.says("fee", "no") -> if (kind == ParkKind.CAR) facts.add(ParkFact.FREE)
			Regex("""\d:\d\d""").containsMatchIn(fee) -> facts.add(ParkFact.PAID_AT_TIMES)
			fee.isNotEmpty() -> facts.add(ParkFact.PAID)
		}
		when {
			info.says("parking", "underground") -> facts.add(ParkFact.UNDERGROUND)
			info.says("parking", "multi-storey") -> facts.add(ParkFact.GARAGE)
			info.says("bicycle_parking", "lockers") -> facts.add(ParkFact.LOCKERS)
			info.says("covered", "yes") || info.says("parking", "carports") || info.says("parking", "sheds") ||
				info.says("bicycle_parking", "shed") || info.says("bicycle_parking", "building") -> facts.add(ParkFact.COVERED)
		}
		return facts
	}

	/** Null when it is not for everyone, too far from the destination, or the destination itself. */
	fun spot(kind: ParkKind, id: Long, lat: Double, lon: Double, name: String, info: Map<String, String>, hours: String?,
		toLat: Double, toLon: Double): ParkSpot? {
		val straight = MapUtils.getDistance(lat, lon, toLat, toLon)
		if (straight > kind.radius || straight < HERE || !isOpenToAll(info)) return null
		return ParkSpot(id, lat, lon, name, facts(kind, info), info["capacity"]?.trim()?.toIntOrNull() ?: 0, hours, straight * DETOUR)
	}

	/** The shortest walk first. */
	fun nearest(kind: ParkKind, spots: List<ParkSpot>): List<ParkSpot> {
		val kept = ArrayList<ParkSpot>()
		for (spot in spots.distinctBy { it.id }.sortedBy { it.metres }) {
			val same = if (kind == ParkKind.CAR) -1 else kept.indexOfFirst {
				it.facts == spot.facts && MapUtils.getDistance(it.lat, it.lon, spot.lat, spot.lon) < SAME_CORNER
			}
			if (same < 0) kept.add(spot) else kept[same] = kept[same].let {
				// Without a number for each of them the sum would be wrong
				val places = if (it.places > 0 && spot.places > 0) it.places + spot.places else 0
				ParkSpot(it.id, it.lat, it.lon, it.name, it.facts, places, it.hours, it.metres)
			}
		}
		return kept.take(MOST)
	}

	/** At least one minute. */
	fun minutes(seconds: Int) = (seconds / 60.0).roundToInt().coerceAtLeast(1)

	/** What choosing another travel mode does with the end of the trip. */
	enum class Move { NONE, TO_DESTINATION, TO_PARKING }

	/**
	 * A car stays at its parking lot only when going there by car: any other mode goes to the destination itself.
	 * [parked] is the walk that is planned now, [aside] the one that was left out by such a change a moment ago.
	 */
	fun onMode(next: ParkKind?, parked: PendingWalk?, aside: PendingWalk?, endLat: Double, endLon: Double): Move = when {
		parked != null -> if (parked.isParking(endLat, endLon) && parked.kind != next) Move.TO_DESTINATION else Move.NONE
		aside != null && aside.kind == next && aside.isDestination(endLat, endLon) -> Move.TO_PARKING
		else -> Move.NONE
	}
}

/** The walk from the parking to the real destination. [name] is the description of the destination as the app saves it. */
data class PendingWalk(val kind: ParkKind, val parkLat: Double, val parkLon: Double, val lat: Double, val lon: Double,
	val seconds: Int, val name: String) {

	fun isParking(lat: Double, lon: Double) = MapUtils.getDistance(parkLat, parkLon, lat, lon) < ParkRules.SAME_PLACE

	fun isDestination(lat: Double, lon: Double) = MapUtils.getDistance(this.lat, this.lon, lat, lon) < ParkRules.SAME_PLACE

	/** The name is last, because it may contain anything. */
	fun save() = "%s;%.6f;%.6f;%.6f;%.6f;%d;%s".format(Locale.US, kind.name, parkLat, parkLon, lat, lon, seconds, name)

	companion object {
		fun read(saved: String?): PendingWalk? {
			val parts = saved.orEmpty().split(";", limit = 7)
			if (parts.size < 7) return null
			val kind = ParkKind.entries.find { it.name == parts[0] } ?: return null
			val places = parts.subList(1, 5).map { it.toDoubleOrNull() ?: return null }
			return PendingWalk(kind, places[0], places[1], places[2], places[3], parts[5].toIntOrNull() ?: return null, parts[6])
		}
	}
}
