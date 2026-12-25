package net.osmand.plus.backtrack

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One dot of the general backtrack. */
data class BacktrackDot(val time: Long, val lat: Double, val lon: Double)

/** A place where the user stayed for a while. An open one has not been left yet. */
data class Stay(val arrival: Long, val departure: Long, val lat: Double, val lon: Double, val open: Boolean,
	val name: String? = null) {
	val duration get() = departure - arrival
}

/** Where the car, or the bike, was left. [meter] is when the paid time ends, or 0. */
data class ParkedCar(val time: Long, val lat: Double, val lon: Double, val manual: Boolean, val meter: Long = 0,
	val bike: Boolean = false) {
	fun isNear(other: ParkedCar, metres: Double) = Geo.distance(lat, lon, other.lat, other.lon) <= metres
}

/** One position from the phone. Speed is in m/s, or negative when the phone did not say. */
class Fix(val time: Long, val lat: Double, val lon: Double, val accuracy: Float, val speed: Float = -1f) {

	fun distanceTo(lat: Double, lon: Double) = Geo.distance(this.lat, this.lon, lat, lon)
	fun distanceTo(other: Fix) = distanceTo(other.lat, other.lon)
	fun save() = "$time,$lat,$lon,$accuracy,$speed"

	companion object {
		fun load(text: String): Fix {
			val part = text.split(',')
			return Fix(part[0].toLong(), part[1].toDouble(), part[2].toDouble(), part[3].toFloat(), part[4].toFloat())
		}

		fun saveAll(fixes: List<Fix>) = fixes.joinToString("|") { it.save() }
		fun loadAll(text: String) = text.split('|').filter { it.isNotEmpty() }.map { load(it) }
	}
}

object Geo {
	/** Metres between two points. */
	fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
		val a = sin(Math.toRadians(lat2 - lat1) / 2)
		val b = sin(Math.toRadians(lon2 - lon1) / 2)
		val h = a * a + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * b * b
		return 2 * 6371000.0 * asin(sqrt(h.coerceIn(0.0, 1.0)))
	}
}
