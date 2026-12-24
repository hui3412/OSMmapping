package net.osmand.plus.mapmenu

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import net.osmand.Location
import net.osmand.PlatformUtil
import net.osmand.data.LatLon
import net.osmand.data.SpecialPointType
import net.osmand.plus.OsmandApplication
import net.osmand.plus.routing.RouteCalculationParams
import net.osmand.plus.routing.RouteService
import net.osmand.plus.routing.RoutingHelper
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.stm.AccessMode
import net.osmand.plus.stm.StmRouter
import net.osmand.plus.stm.StmTimetable
import net.osmand.router.RouteCalculationProgress
import net.osmand.util.MapUtils
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.roundToInt

/**
 * Travel times from here to Home and Work in the current mode, for the menu. Works beside the navigation: road routes
 * go through [RoutingHelper.startSideCalculation] and timetables through a router of their own, so the active route,
 * its settings and its listeners are never touched. Use on the main thread.
 */
internal class PlaceTravelTimes(private val app: OsmandApplication, private val onTime: (SpecialPointType, Int) -> Unit) {

	private enum class Kind { ROAD, TIMETABLE }

	private class Run(val mode: ApplicationMode, val kind: Kind, val from: LatLon,
		val waiting: MutableList<Pair<SpecialPointType, LatLon>>) {
		var progress: RouteCalculationProgress? = null
		var thread: Thread? = null
	}

	private class Saved(val from: LatLon, val time: Long, val seconds: Int?)

	private val settings = app.settings
	private val handler = Handler(Looper.getMainLooper())
	private var run: Run? = null

	/** Null: no time can be given. 0: not known, or not yet. */
	fun seconds(type: SpecialPointType): Int? {
		val mode = currentMode()
		val kind = kindOf(mode) ?: return null
		val from = position() ?: return null
		val to = place(type) ?: return null
		if (!isInReach(mode, kind, from, to)) return null
		return saved(mode, from, to)?.seconds ?: 0
	}

	/** Starts what is missing. The short delay leaves the phone alone when the menu is only opened to tap something. */
	fun start() {
		cancel()
		val mode = currentMode()
		val kind = kindOf(mode) ?: return
		val from = position() ?: return
		val waiting = PLACES.mapNotNull { type -> place(type)?.let { type to it } }
			.filter { isInReach(mode, kind, from, it.second) && saved(mode, from, it.second) == null }
		if (waiting.isEmpty()) return
		val next = Run(mode, kind, from, waiting.toMutableList())
		run = next
		handler.postDelayed({
			if (run === next && kindOf(mode) != null) {
				if (kind == Kind.ROAD) nextRoad(next) else timetable(next)
			}
		}, START_DELAY)
	}

	fun cancel() {
		run?.progress?.isCancelled = true
		run?.thread?.interrupt()
		run = null
		handler.removeCallbacksAndMessages(null)
	}

	private fun nextRoad(current: Run) {
		val (type, to) = current.waiting.removeFirstOrNull() ?: return
		val progress = RouteCalculationProgress()
		val params = RouteCalculationParams()
		params.ctx = app
		params.mode = current.mode
		params.start = Location("", current.from.latitude, current.from.longitude)
		params.end = to
		params.silent = true
		params.calculationProgress = progress
		RoutingHelper.applyApplicationSettings(params, settings, current.mode)
		current.progress = progress
		app.routingHelper.startSideCalculation(params) { route ->
			val seconds = if (route.isCalculated) route.routingTime.roundToInt() else null
			handler.post {
				if (run === current) {
					finished(current, type, to, seconds)
					nextRoad(current)
				}
			}
		}
	}

	/** The timetables are large, so they are read once for both places. */
	private fun timetable(current: Run) {
		val places = current.waiting.toList()
		current.thread = Thread({
			val times = try {
				timetableTimes(current, places.map { it.second })
			} catch (e: InterruptedException) {
				return@Thread
			} catch (e: Exception) {
				LOG.error("No timetable time", e)
				places.map { null }
			} catch (e: OutOfMemoryError) {
				LOG.error("No memory for a timetable time", e)
				places.map { null }
			}
			handler.post {
				if (run === current) {
					places.forEachIndexed { index, (type, to) -> finished(current, type, to, times[index]) }
				}
			}
		}, "PlaceTravelTimes").apply {
			priority = Thread.MIN_PRIORITY
			start()
		}
	}

	/** Same choices as StmPlanner.routes(), always leaving now. */
	private fun timetableTimes(current: Run, places: List<LatLon>): List<Int?> {
		val mixed = current.mode == ApplicationMode.MIXED
		val walkSpeed = settings.STM_WALK_TENTHS.get().coerceIn(10, 100) / 36.0
		val startMode = if (mixed) AccessMode.entries[settings.MIXED_START.get().coerceIn(0, 3)] else AccessMode.WALK
		val endMode = if (mixed) AccessMode.entries[settings.MIXED_END.get().coerceIn(0, 3)] else AccessMode.WALK
		val now = ZonedDateTime.now(ZoneId.of("America/Toronto"))
		val seconds = now.toLocalTime().toSecondOfDay()
		val router = StmRouter(walkSpeed, settings.STM_BUFFER_MIN.get().coerceIn(0, 30) * 60, 5,
			startMode.speed(walkSpeed), endMode.speed(walkSpeed), false,
			settings.MIXED_VEHICLE_BUFFER_MIN.get().coerceIn(0, 30) * 60)
		val loaded = StmTimetable.loadedFor(now.toLocalDate())
		if (loaded != null) {
			// Planning writes in the stops and trips, so take light copies and leave the ones of the planner alone
			router.stops = Array(loaded.stops.size) { index -> loaded.stops[index].let { StmRouter.Stop(it.name, it.point, it.rail) } }
			for (trip in loaded.trips) router.trips.add(StmRouter.Trip(trip.pattern, trip.times, trip.estimated))
		} else {
			StmTimetable.load(app, router, now.toLocalDate())
		}
		val origin = StmRouter.Point(current.from.latitude, current.from.longitude)
		return places.map { to ->
			router.plan(origin, StmRouter.Point(to.latitude, to.longitude), seconds, false,
				startMode != AccessMode.WALK, endMode != AccessMode.WALK).firstOrNull()
				// "18 min" would be misleading when the first bus leaves in the morning
				?.takeIf { it.leave - seconds < MAX_WAIT }?.duration
		}
	}

	private fun finished(current: Run, type: SpecialPointType, to: LatLon, seconds: Int?) {
		cache[current.mode.stringKey to to] = Saved(current.from, SystemClock.elapsedRealtime(), seconds)
		if (seconds != null && seconds > 0) onTime(type, seconds)
	}

	private fun saved(mode: ApplicationMode, from: LatLon, to: LatLon): Saved? = cache[mode.stringKey to to]?.takeIf {
		SystemClock.elapsedRealtime() - it.time < (if (it.seconds != null) KEEP else KEEP_UNKNOWN) &&
			MapUtils.getDistance(from, it.from) < SAME_PLACE
	}

	/** The mode Directions would use: in "Browse map" that is the one of the last trip. */
	private fun currentMode(): ApplicationMode {
		val selected = settings.applicationMode
		if (selected != ApplicationMode.DEFAULT) return selected
		val standard = settings.DEFAULT_APPLICATION_MODE.get()
		if (standard != ApplicationMode.DEFAULT) return standard
		return settings.LAST_ROUTING_APPLICATION_MODE?.takeIf { it != ApplicationMode.DEFAULT }
			?: ApplicationMode.values(app).firstOrNull { it != ApplicationMode.DEFAULT } ?: selected
	}

	/** Null when nothing may be calculated now, or this mode would need another app or the internet. */
	private fun kindOf(mode: ApplicationMode): Kind? {
		val routing = app.routingHelper
		if (app.isApplicationInitializing || routing.isFollowingMode || routing.isPauseNavigation
			|| routing.isRoutePlanningMode || routing.isRouteBeingCalculated
			|| app.transportRoutingHelper.isRouteBeingCalculated) return null
		return when {
			mode == ApplicationMode.DEFAULT -> null
			mode == ApplicationMode.TIMETABLE || mode == ApplicationMode.MIXED -> Kind.TIMETABLE
			mode.isDerivedRoutingFrom(ApplicationMode.PUBLIC_TRANSPORT) -> null
			mode.routeService == RouteService.OSMAND || mode.routeService == RouteService.STRAIGHT -> Kind.ROAD
			else -> null
		}
	}

	private fun isInReach(mode: ApplicationMode, kind: Kind, from: LatLon, to: LatLon): Boolean {
		val distance = MapUtils.getDistance(from, to)
		if (distance < ALREADY_THERE) return false
		return if (kind == Kind.TIMETABLE) distance < MAX_TRANSIT_DISTANCE
		else distance / mode.defaultSpeed.coerceAtLeast(0.5f) < MAX_TRIP
	}

	private fun place(type: SpecialPointType) =
		app.favoritesHelper.getSpecialPoint(type)?.let { LatLon(it.latitude, it.longitude) }

	private fun position() = app.locationProvider.lastStaleKnownLocation?.let { LatLon(it.latitude, it.longitude) }

	private companion object {
		val LOG = PlatformUtil.getLog(PlaceTravelTimes::class.java)
		val PLACES = listOf(SpecialPointType.HOME, SpecialPointType.WORK)
		const val START_DELAY = 400L
		const val KEEP = 5 * 60_000L
		const val KEEP_UNKNOWN = 60_000L
		const val SAME_PLACE = 150.0
		const val ALREADY_THERE = 100.0
		const val MAX_TRANSIT_DISTANCE = 80_000.0
		/** Seconds in a straight line at the mode's normal speed. */
		const val MAX_TRIP = 4 * 3600.0
		const val MAX_WAIT = 90 * 60

		/** By mode and destination. */
		val cache = HashMap<Pair<String, LatLon>, Saved>()
	}
}
