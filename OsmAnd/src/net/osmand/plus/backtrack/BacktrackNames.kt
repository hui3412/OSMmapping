package net.osmand.plus.backtrack

import net.osmand.data.LatLon
import net.osmand.data.SpecialPointType
import net.osmand.plus.GeocodingLookupService.AddressLookupRequest
import net.osmand.plus.OsmandApplication
import java.util.Locale

/** Names for the places where the user stayed: a favourite nearby, or the address from the offline maps. */
class BacktrackNames(private val app: OsmandApplication, private val helper: BacktrackHelper) {

	// Only used on the main thread
	private var busy = false
	private val waiting = ArrayList<() -> Unit>()
	private val tried = HashSet<Long>()

	/** Looks up missing addresses, a limited number at a time. Call on the main thread; [done] runs there too. */
	fun lookUp(done: () -> Unit) {
		waiting.add(done)
		if (busy) return
		busy = true
		if (app.isApplicationInitializing) return finish()
		val skip = HashSet(tried)
		helper.background {
			var groups: List<Pair<Place, List<Stay>>> = emptyList()
			try {
				val stays = helper.store.namelessStays().filter { it.arrival !in skip }
				groups = Timeline.places(stays).take(LIMIT).map { place ->
					place to stays.filter { Geo.distance(it.lat, it.lon, place.lat, place.lon) <= StayDetector.RADIUS }
				}
			} finally {
				app.runInUIThread { next(groups, 0) }
			}
		}
	}

	private fun next(groups: List<Pair<Place, List<Stay>>>, index: Int) {
		val (place, stays) = groups.getOrNull(index) ?: return finish()
		stays.forEach { tried.add(it.arrival) }
		app.geocodingLookupService.lookupAddress(AddressLookupRequest(LatLon(place.lat, place.lon), { address ->
			if (address.isNullOrBlank()) {
				next(groups, index + 1)
			} else {
				helper.background {
					try {
						helper.store.name(stays, address.trim())
					} finally {
						app.runInUIThread { next(groups, index + 1) }
					}
				}
			}
		}, null))
	}

	private fun finish() {
		busy = false
		val all = ArrayList(waiting)
		waiting.clear()
		all.forEach { it() }
	}

	/** The user's own names win over addresses. Can be used on any thread. */
	fun favourites(): (Double, Double, String?) -> String? {
		val points = app.favoritesHelper.favouritePoints.filter { it.specialPointType != SpecialPointType.PARKING }
		return { lat, lon, address ->
			points.filter { Math.abs(it.latitude - lat) < 0.002 }.map { it to Geo.distance(it.latitude, it.longitude, lat, lon) }
				.filter { it.second <= NEAR }.minByOrNull { it.second }?.first?.getDisplayName(app)?.takeIf { it.isNotBlank() } ?: address
		}
	}

	companion object {
		private const val LIMIT = 40
		private const val NEAR = 60.0

		fun coordinates(lat: Double, lon: Double) = String.format(Locale.US, "%.5f, %.5f", lat, lon)
	}
}
