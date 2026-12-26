package net.osmand.plus.stops

import android.content.Context
import net.osmand.data.LatLon
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.settings.backend.OsmandSettings
import net.osmand.util.MapUtils

/** How long to stay at each stop. It belongs to the place, so it stays with the stop in any order. */
object StopStays {

	private class Stay(val lat: Double, val lon: Double, val minutes: Int)

	/** The coordinates are rounded when a stop becomes the destination and back. */
	private const val SAME_PLACE = 10.0
	private const val KEPT = 40
	const val MAX_MINUTES = 24 * 60

	private fun read(settings: OsmandSettings): List<Stay> = settings.STOP_STAYS.get().split(';').mapNotNull { item ->
		val parts = item.split(',')
		val lat = parts.getOrNull(0)?.toDoubleOrNull()
		val lon = parts.getOrNull(1)?.toDoubleOrNull()
		val minutes = parts.getOrNull(2)?.toIntOrNull()
		if (lat == null || lon == null || minutes == null) null else Stay(lat, lon, minutes.coerceIn(0, MAX_MINUTES))
	}

	private fun Stay.isAt(place: LatLon) = MapUtils.getDistance(lat, lon, place.latitude, place.longitude) < SAME_PLACE

	@JvmStatic fun seconds(settings: OsmandSettings, place: LatLon): Int =
		(read(settings).lastOrNull { it.isAt(place) }?.minutes ?: 0) * 60

	@JvmStatic fun set(settings: OsmandSettings, place: LatLon, minutes: Int) {
		val saved = read(settings)
		val others = saved.filterNot { it.isAt(place) }
		if (minutes == 0 && others.size == saved.size) return
		val all = if (minutes > 0) others + Stay(place.latitude, place.longitude, minutes) else others
		settings.STOP_STAYS.set(all.takeLast(KEPT).joinToString(";") { "${it.lat},${it.lon},${it.minutes}" })
	}

	/** Seconds at all stops that are still ahead. */
	@JvmStatic fun total(app: OsmandApplication): Int = before(app, Int.MAX_VALUE)

	/** Seconds at the first [count] stops that are still ahead: the time spent there before going on to the next one. */
	@JvmStatic fun before(app: OsmandApplication, count: Int): Int =
		app.targetPointsHelper.intermediatePointsNavigation.take(count).sumOf { seconds(app.settings, it.latLon) }

	/** "45 min", "2 h" or "1 h 30 min" */
	@JvmStatic fun label(context: Context, seconds: Int): String {
		val hours = seconds / 3600
		val minutes = seconds / 60 % 60
		return when {
			hours == 0 -> context.getString(R.string.stops_minutes, minutes)
			minutes == 0 -> context.getString(R.string.stops_hours, hours)
			else -> context.getString(R.string.stops_hours_minutes, hours, minutes)
		}
	}
}
