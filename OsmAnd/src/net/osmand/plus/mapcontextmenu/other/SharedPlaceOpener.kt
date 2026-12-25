package net.osmand.plus.mapcontextmenu.other

import net.osmand.data.PointDescription
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.shared.util.PlatformUtil
import kotlin.concurrent.thread

/** Shows what another app shared. The map picks it up when it is resumed. */
object SharedPlaceOpener {

	private const val CLOSE_ZOOM = 16

	@JvmStatic
	fun open(app: OsmandApplication, place: SharedPlace) {
		val settings = app.settings
		when (place) {
			is SharedPlace.Point -> {
				val description = PointDescription(place.lat, place.lon)
				if (place.name != null) description.name = place.name
				val zoom = if (place.zoom in 3..21) place.zoom else maxOf(settings.lastKnownMapZoom, CLOSE_ZOOM)
				settings.setMapLocationToShow(place.lat, place.lon, zoom, description)
			}
			is SharedPlace.Search -> settings.setSearchRequestToShow(place.text)
			is SharedPlace.ShortLink -> follow(app, place)
		}
	}

	private fun follow(app: OsmandApplication, link: SharedPlace.ShortLink) {
		if (!link.canFollow) return searchName(app, link, R.string.shared_link_unknown)
		if (!app.settings.isInternetConnectionAvailable(true)) return searchName(app, link, R.string.shared_link_offline)
		app.showShortToastMessage(R.string.shared_link_opening)
		thread(name = "SharedLink") {
			var place: SharedPlace? = link
			// One short link can lead to another one
			for (step in 1..3) {
				val short = place as? SharedPlace.ShortLink ?: break
				place = if (short.canFollow) PlatformUtil.getNetworkAPI().resolveRedirectUrl(short.url)?.let { SharedPlace.readLink(it) } else null
			}
			val found = place
			app.runInUIThread {
				when (found) {
					is SharedPlace.Point -> open(app, SharedPlace.Point(found.lat, found.lon, found.zoom, link.name ?: found.name))
					is SharedPlace.Search -> open(app, found)
					else -> searchName(app, link, R.string.shared_link_failed)
				}
				showNow(app)
			}
		}
	}

	private fun searchName(app: OsmandApplication, link: SharedPlace.ShortLink, message: Int) {
		app.showToastMessage(message)
		if (link.name != null) app.settings.setSearchRequestToShow(link.name)
	}

	/** Otherwise it is shown when the map is opened again. */
	private fun showNow(app: OsmandApplication) {
		if (app.settings.MAP_ACTIVITY_ENABLED) app.osmandMap.mapView.mapActivity?.readLocationToShow()
	}
}
