package net.osmand.plus.avoidroads

import com.google.android.material.snackbar.Snackbar
import net.osmand.Location
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.avoidroads.ClosedStretch.Exit
import net.osmand.plus.avoidroads.ClosedStretch.Piece
import net.osmand.plus.routing.RouteCalculationResult
import net.osmand.plus.routing.RoutingHelper
import net.osmand.plus.routing.RoutingHelperUtils
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.enums.ThemeUsageContext
import net.osmand.plus.utils.UiUtilities
import net.osmand.router.ClosedRoads
import net.osmand.router.RouteSegmentResult
import net.osmand.util.MapUtils
import kotlin.math.abs

/**
 * "Road closed": one tap goes around the next stretch of the route. The closed stretches are only in memory and end
 * with the trip, unlike the roads of [AvoidRoadsHelper], which the owner chose to avoid for good.
 */
class RoadClosed(private val routing: RoutingHelper) {

	private class Closure(val pieces: List<Piece>, val name: String)

	private val app: OsmandApplication = routing.application
	private var closures: List<Closure> = emptyList()

	/** For the route calculation, a new one after each change; null when nothing is closed. */
	@get:Synchronized
	var closedRoads: ClosedRoads? = null
		private set
	private var waiting: Closure? = null // its route is being calculated
	private var announce = false
	@Volatile
	private var snackbar: Snackbar? = null

	val isAvailable: Boolean
		get() = routing.isFollowingMode && !routing.isPublicTransportMode && routing.isOsmandRouting
				&& routing.isRouteCalculated

	fun close(activity: MapActivity) {
		if (!isAvailable) return
		val calculating = routing.isRouteBeingCalculated
		if (calculating && synchronized(this) { waiting != null }) return // a double tap
		val pieces = findStretch()
		if (pieces.isNullOrEmpty()) {
			app.showToastMessage(R.string.road_closed_nothing_ahead)
			return
		}
		val name = pieces.firstNotNullOfOrNull { it.name } ?: app.getString(R.string.road_closed_road_ahead)
		val closure = Closure(pieces, name)
		if (calculating) routing.stopCalculationImmediately()
		synchronized(this) {
			set(closures + closure)
			waiting = closure
		}
		showUndo(activity, closure)
		recalculate()
	}

	/** Keeps the route on screen until there is a new one, so nothing is lost when there is no other way. */
	private fun recalculate() = routing.recalculateRouteDueToSettingsChange(false)

	private fun showUndo(activity: MapActivity, closure: Closure) {
		val text = app.getString(R.string.road_closed_going_around, closure.name)
		snackbar = Snackbar.make(activity.layout, text, UNDO_TIME)
			.setAction(R.string.shared_string_undo) { undo(closure) }
			.also {
				val bar = activity.findViewById<android.view.View>(R.id.map_bottom_widgets_panel)
				if (bar != null && bar.isShown) it.anchorView = bar // the button stays free for the next stretch
				UiUtilities.setupSnackbar(it, app.daynightHelper.isNightMode(ThemeUsageContext.OVER_MAP))
				it.show()
			}
	}

	private fun undo(closure: Closure) {
		synchronized(this) {
			if (closure !in closures) return
		}
		routing.stopCalculationImmediately()
		synchronized(this) {
			set(closures - closure)
			waiting = null
			announce = true
		}
		recalculate()
	}

	@Synchronized
	fun forget() {
		waiting = null
		announce = false
		if (closures.isEmpty()) return
		set(emptyList())
		dismissUndo()
	}

	private fun set(list: List<Closure>) {
		closures = list
		closedRoads = if (list.isEmpty()) null else ClosedRoads().apply {
			for (closure in list) for (p in closure.pieces) add(p.roadId, p.x1, p.y1, p.x2, p.y2)
		}
	}

	/** True once after a tap here: such a route is always announced, also right after another one. */
	@Synchronized
	fun takeAnnouncement(): Boolean = announce.also { announce = false }

	/**
	 * Called on the routing thread with the result for [roads]. False when the route must not be used: the
	 * old one stays, and what has no way around it is open again.
	 */
	@Synchronized
	fun acceptRoute(roads: ClosedRoads, route: RouteCalculationResult): Boolean {
		if (roads !== closedRoads) return false // undone meanwhile, another calculation follows
		val asked = waiting
		waiting = null
		if (route.isCalculated && !passes(roads, route)) {
			if (asked != null) announce = true
			return true
		}
		val opened = asked ?: closures.last()
		// Later on, any of them can be the reason that there is no way on
		set(if (asked != null) closures - asked else emptyList())
		dismissUndo()
		app.showToastMessage(app.getString(R.string.road_closed_no_way, opened.name))
		return false
	}

	private fun dismissUndo() {
		val bar = snackbar ?: return
		snackbar = null
		app.runInUIThread { bar.dismiss() }
	}

	/** For example a recorded track, which is followed as it is. */
	private fun passes(roads: ClosedRoads, route: RouteCalculationResult): Boolean {
		var first = true
		for (segment in route.originalRoute ?: return false) {
			for ((from, to) in steps(segment)) {
				if (!first && roads.isClosed(segment.getObject(), from, to)) return true
				first = false
			}
		}
		return false
	}

	private fun findStretch(): List<Piece>? {
		val route = routing.route
		val next = route.getCurrentRoute()
		val locations = route.immutableAllLocations
		if (next >= locations.size) return null
		val segments = route.getOriginalRoute((next - 2).coerceIn(0, maxOf(0, route.immutableAllSegments.size - 1))) ?: return null
		val walking = routing.appMode.isDerivedRoutingFrom(ApplicationMode.PEDESTRIAN)
		val cycling = routing.appMode.isDerivedRoutingFrom(ApplicationMode.BICYCLE)
		val pieces = ArrayList<Piece>()
		var current = -1
		var previous: RouteSegmentResult? = null
		for ((index, segment) in segments.withIndex()) {
			val road = segment.getObject()
			val highway = road.highway
			val minor = ClosedStretch.isMinor(highway, walking, cycling)
			val name = nameOf(segment)
			for ((from, to) in steps(segment)) {
				val x1 = road.getPoint31XTile(from)
				val y1 = road.getPoint31YTile(from)
				val x2 = road.getPoint31XTile(to)
				val y2 = road.getPoint31YTile(to)
				if (current < 0 && isAt(locations[next], x2, y2)) current = pieces.size
				val last = index == segments.lastIndex && to == segment.endPointIndex
				pieces.add(Piece(road.id, x1, y1, x2, y2, MapUtils.squareRootDist31(x1, y1, x2, y2),
					exitAt(segment, from, previous, walking, cycling), minor, ClosedStretch.isFast(highway), name, last))
			}
			previous = segment
		}
		if (pieces.isEmpty()) return null
		var from = maxOf(0, current)
		for (stop in routing.intermediatePoints?.toList().orEmpty()) {
			from = ClosedStretch.markStop(pieces, from, MapUtils.get31TileNumberX(stop.longitude), MapUtils.get31TileNumberY(stop.latitude))
		}
		val range = ClosedStretch.choose(pieces, maxOf(0, current), walking) ?: return null
		// The middle of a tiny piece is too close to the road before it, and the others close the stretch as well
		val chosen = pieces.slice(range)
		return chosen.filter { it.length > 3 }.ifEmpty { chosen }
	}

	private fun exitAt(segment: RouteSegmentResult, point: Int, previous: RouteSegmentResult?, walking: Boolean, cycling: Boolean): Exit {
		var exit = Exit.NONE
		for (road in segment.getAttachedRoutes(point)) {
			if (!ClosedStretch.isMinor(road.getObject().highway, walking, cycling)) return Exit.REAL
			exit = Exit.MINOR
		}
		// After a turn onto the middle of a road, its other half is not among the attached roads
		val road = segment.getObject()
		if (point == segment.startPointIndex && previous != null && previous.getObject().id != road.id) {
			val forward = segment.isForwardDirection
			val goesOn = if (forward) point > 0 else point < road.pointsLength - 1
			val allowed = walking || road.oneway == 0
			if (goesOn && allowed) return if (ClosedStretch.isMinor(road.highway, walking, cycling)) Exit.MINOR else Exit.REAL
		}
		return exit
	}

	private fun nameOf(segment: RouteSegmentResult): String? {
		val road = segment.getObject()
		val lang = app.settings.MAP_PREFERRED_LOCALE.get()
		val transliterate = app.settings.MAP_TRANSLITERATE_NAMES.get()
		return RoutingHelperUtils.formatStreetName(road.getName(lang, transliterate),
			road.getRef(lang, transliterate, segment.isForwardDirection), null, "").ifEmpty { null }
	}

	private fun steps(segment: RouteSegmentResult): List<Pair<Int, Int>> {
		val from = segment.startPointIndex
		val to = segment.endPointIndex
		return if (from < to) (from until to).map { it to it + 1 } else (from downTo to + 1).map { it to it - 1 }
	}

	private fun isAt(location: Location, x: Int, y: Int): Boolean {
		val dx = MapUtils.get31TileNumberX(location.longitude) - x
		val dy = MapUtils.get31TileNumberY(location.latitude) - y
		return abs(dx) < SAME_POINT && abs(dy) < SAME_POINT
	}

	private companion object {
		const val UNDO_TIME = 8000
		const val SAME_POINT = 40 // 31 zoom units, about half a metre
	}
}
