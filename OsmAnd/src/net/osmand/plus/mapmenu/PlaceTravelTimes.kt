package net.osmand.plus.mapmenu

import net.osmand.data.LatLon
import net.osmand.data.SpecialPointType
import net.osmand.plus.OsmandApplication
import net.osmand.plus.times.TimeQueue
import net.osmand.plus.times.TravelTimes

/** Travel times from here to Home and Work in the current mode, for the menu, always leaving now. Use on the main thread. */
internal class PlaceTravelTimes(private val app: OsmandApplication, private val onTime: (SpecialPointType, Int) -> Unit) {

	private val times = TravelTimes.of(app)

	/** Null: no time can be given. 0: not known, or not yet. */
	fun seconds(type: SpecialPointType): Int? = if (times.isIdle()) trip(type)?.let { times.seconds(it) ?: 0 } else null

	/** Starts what is missing. The short delay leaves the phone alone when the menu is only opened to tap something. */
	fun start() {
		if (!times.isIdle()) return cancel()
		val trips = PLACES.mapNotNull { type -> trip(type)?.let { type to it } }
		times.request(this, trips.map { it.second }, START_DELAY) { key, seconds ->
			if (seconds != null) for ((type, trip) in trips) if (trip.key == key) onTime(type, seconds)
		}
	}

	fun cancel() = times.cancel(this)

	private fun trip(type: SpecialPointType): TimeQueue.Job<TravelTimes.Trip>? {
		val point = app.favoritesHelper.getSpecialPoint(type) ?: return null
		return times.trip(times.currentMode(), times.position() ?: return null, LatLon(point.latitude, point.longitude), leaveNow = true)
	}

	private companion object {
		val PLACES = listOf(SpecialPointType.HOME, SpecialPointType.WORK)
		const val START_DELAY = 400L
	}
}
