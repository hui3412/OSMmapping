package net.osmand.plus.routepreparationmenu

import android.view.View
import android.widget.TextView
import net.osmand.PlatformUtil
import net.osmand.data.Amenity
import net.osmand.data.FavouritePoint
import net.osmand.data.LatLon
import net.osmand.data.PointDescription
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.helpers.AmenityExtensionsHelper
import net.osmand.plus.helpers.TargetPoint
import net.osmand.plus.parkwalk.ParkWalk
import net.osmand.plus.stm.ScheduledResult
import net.osmand.plus.stm.StmPlanner
import net.osmand.plus.utils.OsmAndFormatter
import net.osmand.util.MapUtils
import java.time.ZoneId
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.Executors

/**
 * "Closes 21:00 · you arrive 21:10" on the route screen. The hours come from the maps on the phone, by the position and
 * name of the destination. So it does not matter where the destination was chosen. With a parking near it, the
 * question is about the place itself, after the walk.
 */
object DestinationHours {

	private class Found(val key: String, val hours: String?, val time: Long)

	private val LOG = PlatformUtil.getLog(DestinationHours::class.java)
	private const val KEEP = 10 * 60_000L
	/** The coordinates of a destination are rounded a little. */
	private const val SAME_PLACE = 5.0

	private val worker = Executors.newSingleThreadExecutor { Thread(it, "DestinationHours").apply { isDaemon = true } }
	/** Both only used on the main thread. */
	private var found: Found? = null
	private val waiting = HashMap<String, MutableList<(String?) -> Unit>>()

	/** For a car, bike or walking route, [seconds] from now. [changed] runs when the line appears later. */
	@JvmStatic
	fun show(view: TextView, seconds: Int, changed: Runnable) {
		val app = view.context.applicationContext as OsmandApplication
		val walk = ParkWalk.atEnd(app)?.seconds ?: 0
		show(view, System.currentTimeMillis() + (seconds + walk) * 1000L, TimeZone.getDefault(), changed) {
			OsmAndFormatter.getFormattedTimeShort(it.timeInMillis / 1000, false)
		}
	}

	/** For a trip with a timetable. */
	@JvmStatic
	fun show(view: TextView, trip: ScheduledResult, changed: Runnable) {
		val zone = ZoneId.of("America/Toronto")
		val arrival = trip.day.atStartOfDay(zone).plusSeconds(trip.finish.toLong())
		show(view, arrival.toInstant().toEpochMilli(), TimeZone.getTimeZone(zone), changed) {
			StmPlanner.clock(it.get(Calendar.HOUR_OF_DAY) * 3600 + it.get(Calendar.MINUTE) * 60)
		}
	}

	private fun show(view: TextView, arrival: Long, zone: TimeZone, changed: Runnable, clock: (Calendar) -> String) {
		val app = view.context.applicationContext as OsmandApplication
		view.visibility = View.GONE
		// A card can show another trip before the hours are found
		view.tag = arrival
		var later = false
		find(app) { hours ->
			if (view.tag != arrival) return@find
			val time = Calendar.getInstance(zone).apply { timeInMillis = arrival }
			val warning = ArrivalCheck.check(hours, Calendar.getInstance(zone), time) ?: return@find
			val closes = warning.closes
			view.text = if (closes == null) app.getString(R.string.arrival_closed)
				else app.getString(R.string.arrival_closes, clock(closes), clock(time))
			view.visibility = View.VISIBLE
			if (later) changed.run()
		}
		later = true
	}

	private fun find(app: OsmandApplication, done: (String?) -> Unit) {
		val walk = ParkWalk.atEnd(app)
		val target = if (walk == null) app.targetPointsHelper.pointToNavigate else LatLon(walk.lat, walk.lon).let {
			TargetPoint(it, PointDescription.deserializeFromString(walk.name, it))
		}
		// While the app starts the maps are not ready
		if (target == null || app.isApplicationInitializing) return
		val key = "${target.latitude},${target.longitude},${target.onlyName}"
		found?.takeIf { it.key == key && System.currentTimeMillis() - it.time < KEEP }?.let { return done(it.hours) }
		waiting[key]?.let {
			it.add(done)
			return
		}
		waiting[key] = mutableListOf(done)
		val favourite = favourite(app, target)
		worker.execute {
			val hours = try {
				lookUp(app, target, favourite)
			} catch (e: Exception) {
				LOG.error("No opening hours", e)
				null
			}
			app.runInUIThread {
				found = Found(key, hours, System.currentTimeMillis())
				waiting.remove(key)?.forEach { it(hours) }
			}
		}
	}

	private fun favourite(app: OsmandApplication, target: TargetPoint): FavouritePoint? {
		val here = app.favoritesHelper.favouritePoints.filter {
			MapUtils.getDistance(target.latLon, it.latitude, it.longitude) < SAME_PLACE
		}
		return here.firstOrNull { it.name == target.onlyName || it.getDisplayName(app) == target.onlyName } ?: here.firstOrNull()
	}

	private fun lookUp(app: OsmandApplication, target: TargetPoint, favourite: FavouritePoint?): String? {
		val helper = AmenityExtensionsHelper(app)
		if (favourite != null) {
			// The favourite can have any name, but it remembers the place it was made from
			val place = helper.findAmenityByIdentity(favourite.amenityOriginName, favourite.latitude, favourite.longitude,
				favourite.amenityExtensions)
			val hours = if (place != null) place.openingHours
				else helper.getUpdatedAmenityExtensions(favourite.amenityExtensions, null)[Amenity.OPENING_HOURS]
			if (place != null || !hours.isNullOrEmpty()) return hours
		}
		val name = target.onlyName.trim()
		val type = target.originalPointDescription
		if (name.isEmpty() || type == null || type.isLocation || type.isAddress || type.isMyLocation || type.isParking) return null
		val place = helper.findAmenity(name, target.latitude, target.longitude) ?: return null
		// The search also takes a place whose name is only the end of this one
		return if (type.isPoi || isNamed(app, place, name)) place.openingHours else null
	}

	private fun isNamed(app: OsmandApplication, place: Amenity, name: String): Boolean {
		val settings = app.settings
		val full = Amenity.getPoiStringWithoutType(place, settings.MAP_PREFERRED_LOCALE.get(), settings.MAP_TRANSLITERATE_NAMES.get())
		return (place.getNamesMap(true).values + full).any { it.equals(name, true) }
	}
}
