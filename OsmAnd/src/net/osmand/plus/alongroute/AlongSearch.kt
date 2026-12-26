package net.osmand.plus.alongroute

import android.os.Handler
import android.os.Looper
import net.osmand.Location
import net.osmand.PlatformUtil
import net.osmand.ResultMatcher
import net.osmand.data.Amenity
import net.osmand.data.LatLon
import net.osmand.osm.AbstractPoiType
import net.osmand.plus.OsmandApplication
import net.osmand.plus.poi.PoiUIFilter
import net.osmand.plus.routepreparationmenu.OpenNow
import net.osmand.plus.routing.RouteCalculationResult
import net.osmand.plus.routing.RouteService
import net.osmand.plus.search.places.PlaceCatalog
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.stops.StopStays
import net.osmand.util.MapUtils
import java.util.Calendar
import java.util.IdentityHashMap
import kotlin.math.roundToInt

/**
 * Looks for places close to the rest of the route: a kind of place, or a name such as "McDonald’s". The detour is
 * calculated on the roads, from a little before the place to a little after it. Use on the main thread.
 */
internal class AlongSearch(private val app: OsmandApplication, private val placeId: String?, private val text: String,
	/** First with estimated times, which become exact one after the other. Null means it failed. */
	private val onFound: (List<Found>?, done: Boolean) -> Unit) {

	class Found(val name: String, val point: LatLon, val street: String?, /** Seconds from now until there, with the time at stops before it. */ val ahead: Int,
		/** Seconds that this stop adds, without the time there. */ val detour: Int, /** When arriving there. */ val open: OpenNow,
		/** How many of the stops come after it. Counted from the end, as stops get passed. */ val stopsAfter: Int,
		/** False while the times are only estimated from the distance to the route. */ val exact: Boolean)

	private class Spot(val amenity: Amenity, val at: Int, val away: Double)

	private val handler = Handler(Looper.getMainLooper())
	private val routing = app.routingHelper
	private val mode = routing.appMode
	private val route = routing.route
	private val roads = SideRoads(app, mode)
	/** Before the start the route begins at its first point, wherever the phone is. */
	private val location: Location? = if (routing.isFollowingMode) routing.lastProjection ?: routing.lastFixedLocation else null
	private val left = route.getLeftTime(location)
	private val stays = app.targetPointsHelper.intermediatePointsNavigation.map { StopStays.seconds(app.settings, it.latLon) }
	@Volatile private var cancelled = false

	fun start() {
		active = this
		Thread({
			var failed = false
			try {
				search()
			} catch (_: InterruptedException) {
				return@Thread
			} catch (e: Exception) {
				LOG.error("Search along the route", e)
				failed = true
			} catch (e: OutOfMemoryError) {
				LOG.error("Search along the route: not enough memory", e)
				failed = true
			}
			handler.post {
				if (active === this) active = null
				if (failed && !cancelled) onFound(null, true)
			}
		}, "AlongRoute").apply { priority = Thread.NORM_PRIORITY - 1 }.start()
	}

	fun cancel() {
		cancelled = true
		if (active === this) active = null
		roads.cancel()
	}

	private fun report(found: List<Found>, done: Boolean) {
		handler.post { if (!cancelled) onFound(found, done) }
	}

	private fun search() {
		val first = route.currentRoute.coerceAtLeast(0)
		val points = route.immutableAllLocations.drop(first)
		if (points.size < 2) return report(emptyList(), true)
		val times = times(first, points)
		val stops = route.intermediatePointInfos.map { it.routePointOffset - first }.filter { it > 0 }
		val speed = mode.defaultSpeed.toDouble().coerceAtLeast(1.0)

		val spots = spots(points, reach(speed))
		if (cancelled) return
		val now = Calendar.getInstance()
		fun arrival(spot: Spot, ahead: Int) = ahead + stays.take(stops.count { it <= spot.at }).sum()
		fun openAt(spot: Spot, ahead: Int) =
			OpenNow.of(spot.amenity.openingHours, (now.clone() as Calendar).apply { add(Calendar.SECOND, arrival(spot, ahead)) })
		// The roads are not known yet, and take too long for all of them
		val guesses = spots.mapIndexed { i, spot ->
			val aside = (spot.away * ROUNDABOUT / speed).toInt()
			AlongRank.Candidate(i, times[spot.at] + aside, 2 * aside, openAt(spot, times[spot.at] + aside) == OpenNow.CLOSED)
		}
		val shown = AlongRank.pick(guesses, MOST).toMutableList()
		val all = HashMap<Int, Found>()
		fun show(id: Int, ahead: Int, detour: Int, open: OpenNow, exact: Boolean) {
			val spot = spots[id]
			all[id] = Found(name(spot.amenity), spot.amenity.location, spot.amenity.streetName?.ifBlank { null }, arrival(spot, ahead), detour, open,
				stops.count { it > spot.at }, exact)
		}
		for (guess in shown) show(guess.id, guess.ahead, guess.detour, openAt(spots[guess.id], guess.ahead), false)
		fun report(done: Boolean) = report(shown.map { all.getValue(it.id) }, done)
		report(false)
		var from = 0
		while (from < shown.size) {
			val to = minOf(shown.size, if (from == 0) FIRST else MOST)
			val exact = ArrayList<AlongRank.Candidate>()
			for (guess in shown.subList(from, to).toList()) {
				if (cancelled) return
				val (ahead, detour) = detour(points, times, stops, spots[guess.id], speed) ?: continue
				val open = openAt(spots[guess.id], ahead)
				show(guess.id, ahead, detour, open, true)
				exact.add(AlongRank.Candidate(guess.id, ahead, detour, open == OpenNow.CLOSED))
				report(false)
			}
			// Now in the right order, without those that have no way there. The ones above stay where they are
			val rest = shown.drop(to)
			val above = shown.take(from)
			shown.clear()
			shown.addAll(above)
			shown.addAll(AlongRank.pick(exact, exact.size, above))
			from = shown.size
			shown.addAll(rest)
			report(rest.isEmpty())
			if (rest.isEmpty()) return
		}
		report(true)
	}

	/** Seconds until the place, and how many it adds to the trip, both by road. */
	private fun detour(points: List<Location>, times: IntArray, stops: List<Int>, spot: Spot, speed: Double): Pair<Int, Int>? {
		// Never past the next stop, or the detour would leave it out
		val index = stops.count { it <= spot.at }
		val margin = MARGIN_SECONDS * speed + 2 * spot.away
		val from = before(points, spot.at, margin, if (index == 0) 0 else stops[index - 1])
		val to = after(points, spot.at, margin, stops.getOrNull(index) ?: points.lastIndex)
		val place = spot.amenity.location
		val start = if (from == 0) location?.let { LatLon(it.latitude, it.longitude) } ?: at(points[0]) else at(points[from])
		val there = roads.seconds(start, place) ?: return null
		val back = roads.seconds(place, at(points[to])) ?: return null
		return Pair(times[from] + there, (there + back - (times[to] - times[from])).coerceAtLeast(0))
	}

	private fun at(point: Location) = LatLon(point.latitude, point.longitude)

	/** As the navigation counts it, so that both agree on the time of arrival. */
	private fun times(first: Int, points: List<Location>): IntArray {
		val directions = route.immutableAllDirections
		var direction = 0
		val speeds = FloatArray(points.size - 1) { i ->
			while (direction < directions.lastIndex && directions[direction + 1].routePointOffset <= first + i) direction++
			directions.getOrNull(direction)?.averageSpeed ?: mode.defaultSpeed
		}
		return AlongRank.times(FloatArray(points.size - 1) { points[it].distanceTo(points[it + 1]) }, speeds, left)
	}

	private fun before(points: List<Location>, from: Int, metres: Double, limit: Int): Int {
		var i = from
		var way = 0.0
		while (i > limit && way < metres) way += points[i].distanceTo(points[--i])
		return i
	}

	private fun after(points: List<Location>, from: Int, metres: Double, limit: Int): Int {
		var i = from
		var way = 0.0
		while (i < limit && way < metres) way += points[i].distanceTo(points[++i])
		return i
	}

	private fun reach(speed: Double) = (REACH_SECONDS * speed).coerceIn(400.0, 4000.0).roundToInt()

	private fun spots(points: List<Location>, reach: Int): List<Spot> {
		val matches = AlongRank.matcher(text)
		val matcher = object : ResultMatcher<Amenity> {
			override fun publish(amenity: Amenity) = placeId != null || names(amenity).any(matches)
			override fun isCancelled() = cancelled
		}
		// For every step the search notes all squares around it, so on a long route each bend would be too much for the memory
		val kept = ArrayList<Int>()
		var way = Double.MAX_VALUE
		for (i in points.indices) {
			if (i > 0) way += points[i - 1].distanceTo(points[i])
			if (way < reach / 4.0 && i < points.lastIndex) continue
			kept.add(i)
			way = 0.0
		}
		val path = kept.map { points[it] }
		val found = if (placeId != null) PlaceCatalog.filter(app, placeId)?.searchAmenitiesOnThePath(path, reach).orEmpty()
			else app.resourceManager.amenitySearcher.searchAmenitiesOnThePath(path, reach.toDouble(), PoiUIFilter(null as AbstractPoiType?, app, ""), matcher)
		val numbers = IdentityHashMap<Location, Int>()
		path.forEachIndexed { i, point -> numbers[point] = i }
		val result = ArrayList<Spot>()
		// A place can be on the map twice, as a point and as its building
		val known = HashMap<String, ArrayList<LatLon>>()
		for (amenity in found.distinctBy { it.id }) {
			val near = amenity.routePoint ?: continue
			val step = numbers[near.pointA] ?: continue
			val at = (kept[step]..kept[minOf(step + 1, kept.lastIndex)]).minBy {
				MapUtils.getDistance(amenity.location, points[it].latitude, points[it].longitude)
			}
			val same = known.getOrPut(name(amenity)) { ArrayList() }
			if (same.any { MapUtils.getDistance(it, amenity.location) < SAME_PLACE }) continue
			same.add(amenity.location)
			result.add(Spot(amenity, at, near.deviateDistance))
		}
		return result
	}

	private fun names(amenity: Amenity) = listOfNotNull(amenity.name, amenity.getEnName(false), amenity.getAdditionalInfo("brand"),
		amenity.getAdditionalInfo("operator")) + amenity.getOtherNames(false)

	private fun name(amenity: Amenity): String {
		val name = amenity.getName(app.settings.MAP_PREFERRED_LOCALE.get(), app.settings.MAP_TRANSLITERATE_NAMES.get())
		return name.takeIf { !it.isNullOrBlank() } ?: amenity.getAdditionalInfo("brand") ?:
			app.poiTypes.getAnyPoiTypeByKey(amenity.subType)?.translation ?: amenity.subType.orEmpty()
	}

	companion object {
		private val LOG = PlatformUtil.getLog(AlongSearch::class.java)
		/** So many get their detour calculated. */
		private const val MOST = 14
		private const val FIRST = 5
		private const val SAME_PLACE = 120.0
		/** Roads are never straight. */
		private const val ROUNDABOUT = 1.4
		private const val REACH_SECONDS = 240
		/** Far enough before the place to take the right exit. */
		private const val MARGIN_SECONDS = 300
		private var active: AlongSearch? = null

		/** Only one search at a time can use the routing. Main thread. */
		@JvmStatic
		val isActive get() = active != null

		/** On a route by road that OsmAnd calculated itself. */
		@JvmStatic
		fun isPossible(app: OsmandApplication): Boolean {
			val routing = app.routingHelper
			val mode: ApplicationMode = routing.appMode
			val route: RouteCalculationResult = routing.route
			return !routing.isPublicTransportMode && route.isCalculated && mode.routeService == RouteService.OSMAND && routing.finalLocation != null
		}
	}
}
