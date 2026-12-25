package net.osmand.plus.backtrack

import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** How often the user has been at a place of the map. No Android in it. */
class Visits(val count: Int, val last: Long, val near: Boolean) {

	enum class Day { TODAY, YESTERDAY, WEEKDAY, DATE }

	companion object {
		/** A stay is this precise: the middle of the positions inside or in front of the building. */
		private const val HERE = 60.0
		private const val NEAR = 150.0
		/** Stays up to this far away are needed, so that visits are put together as in the list of places. */
		const val REACH = NEAR + 2 * StayDetector.RADIUS

		/** From all stays within [REACH]. Null when there was none close enough. */
		fun at(lat: Double, lon: Double, stays: List<Stay>): Visits? {
			val (place, apart) = Timeline.places(stays).map { it to Geo.distance(lat, lon, it.lat, it.lon) }
				.minByOrNull { it.second } ?: return null
			return if (apart > NEAR) null else Visits(place.visits, place.last, apart > HERE)
		}

		/** How to say the day of a visit. */
		fun day(time: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): Day {
			fun date(moment: Long) = Instant.ofEpochMilli(moment).atZone(zone).toLocalDate()
			val ago = ChronoUnit.DAYS.between(date(time), date(now))
			return when {
				ago <= 0 -> Day.TODAY
				ago == 1L -> Day.YESTERDAY
				ago < 7 -> Day.WEEKDAY
				else -> Day.DATE
			}
		}
	}
}
