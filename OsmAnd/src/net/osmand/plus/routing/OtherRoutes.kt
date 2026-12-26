package net.osmand.plus.routing

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import net.osmand.PlatformUtil
import net.osmand.data.LatLon
import net.osmand.plus.OsmandApplication
import net.osmand.plus.routing.OtherRoutesRules.Line
import net.osmand.plus.routing.OtherRoutesRules.Verdict
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.stm.OnBoard
import net.osmand.plus.alongroute.AlongSearch
import net.osmand.plus.stops.OrderSearch
import net.osmand.plus.times.TravelTimes
import net.osmand.router.RouteCalculationProgress
import net.osmand.util.MapUtils

/**
 * One or two more routes to choose from while the route screen is open. They are looked for after the real route is
 * shown, on its thread, and any real calculation stops the search. When one is chosen it becomes the route of the
 * navigation. Modes with fast routing get them from one search ([RouteProvider.calculateSeveralRoutes]). For the e-bike,
 * which has no data for that in the maps, the usual search is repeated with the middle of the known routes closed.
 * Use on the main thread.
 */
class OtherRoutes private constructor(private val app: OsmandApplication) {

	class Choice internal constructor(val route: RouteCalculationResult, internal val line: Line, val seconds: Int, val meters: Int,
		/** The street that makes the difference. */ val via: String?, val place: LatLon)

	class Shown(val choices: List<Choice>, val chosen: Int)

	private val routing get() = app.routingHelper
	private val handler = Handler(Looper.getMainLooper())
	private val tick = Runnable { check() }
	private val forget = Runnable { if (!isPlanning()) clear() }

	@Volatile private var choices: List<Choice> = emptyList()
	/** The route that others are looked for, and whether that is over. */
	private var first: RouteCalculationResult? = null
	private var done = false
	private var tries = 0
	private var since = 0L
	private var progress: RouteCalculationProgress? = null
	private var onChange: Runnable? = null

	// For the screens

	/** What to show now, or null when there is nothing to choose. */
	fun shown(): Shown? {
		val all = choices
		if (all.isEmpty() || !isPlanning()) return null
		val chosen = all.indexOfFirst { it.route === routing.route }
		return if (chosen < 0) null else Shown(all, chosen)
	}

	/** True when the route changed. */
	fun choose(choice: Choice): Boolean = choice in choices && choice.route !== routing.route && routing.chooseRoute(choice.route)

	/** The route screen is in front. */
	fun resume(changed: Runnable) {
		onChange = changed
		update()
	}

	fun pause() {
		onChange = null
		stop()
		handler.postDelayed(forget, 3000)
	}

	/** Call when there may be another route. */
	fun update() {
		val route = routing.route
		if (choices.any { it.route === route } && isPlanning() && isOn()) return
		if (!isWanted(route)) return clear()
		if (first !== route) {
			clear()
			first = route
			since = SystemClock.elapsedRealtime()
		}
		if (onChange != null && !done && progress == null) later(START_DELAY)
	}

	// The search

	private fun isPlanning() = routing.isRoutePlanningMode && !routing.isFollowingMode && !routing.isPauseNavigation

	private fun isOn() = app.settings.OTHER_ROUTES.getModeValue(routing.appMode)

	private fun isWanted(route: RouteCalculationResult): Boolean {
		val mode = routing.appMode
		if (!route.isCalculated || route.isInitialCalculation || route.hasMissingMaps() || route.appMode != mode) return false
		if (!isPlanning() || !isOn() || !isPossible(app, mode)) return false
		// This search knows nothing of a stretch that was closed on this trip
		if (routing.roadClosed.closedRoads != null) return false
		if (routing.currentGPXRoute != null || !routing.intermediatePoints.isNullOrEmpty() || OnBoard.startPoint() != null) return false
		val points = route.immutableAllLocations
		val distance = MapUtils.getDistance(points.first().latitude, points.first().longitude, points.last().latitude, points.last().longitude)
		return distance > OtherRoutesRules.SHORTEST_TRIP &&
			distance < if (isFast(app, mode)) OtherRoutesRules.LONGEST_TRIP else OtherRoutesRules.LONGEST_SLOW_TRIP
	}

	private fun later(delay: Long) {
		handler.removeCallbacks(tick)
		handler.postDelayed(tick, delay)
	}

	private fun stop() {
		handler.removeCallbacks(tick)
		progress?.isCancelled = true
		progress = null
		isSearching = false
	}

	private fun clear() {
		stop()
		first = null
		done = false
		tries = 0
		if (choices.isEmpty()) return
		choices = emptyList()
		onChange?.run()
		app.osmandMap?.refreshMap()
	}

	/** No more for this route. */
	private fun giveUp(why: String) {
		LOG.info("No other routes: $why")
		stop()
		done = true
	}

	private fun check() {
		if (onChange == null || done) return
		if (routing.route !== first) return update()
		val now = SystemClock.elapsedRealtime()
		val running = progress
		if (running != null) when {
			running.memoryLimitExceeded || isMemoryLow(LEAST_MEMORY_RUNNING) -> giveUp("low memory")
			now - since > LONGEST_SEARCH -> giveUp("too slow")
			// Something more important stopped it, and leaves the route as it was
			running.isCancelled -> {
				stop()
				if (++tries < MOST_TRIES) later(PAUSE) else giveUp("stopped too often")
			}
			else -> later(CHECK)
		} else when {
			!app.settings.MAP_ACTIVITY_ENABLED || routing.isRouteBeingCalculated || OrderSearch.isActive || AlongSearch.isActive -> later(PAUSE)
			// The times of the other modes come first, unless they take long
			TravelTimes.of(app).isWorking() && now - since < LONGEST_WAIT -> later(PAUSE)
			isMemoryLow(LEAST_MEMORY) -> giveUp("low memory")
			else -> start()
		}
	}

	private fun start() {
		val route = first ?: return
		val next = RouteCalculationProgress()
		val params = routing.copyRouteParams(next) ?: return giveUp("unknown route")
		val location = routing.lastFixedLocation
		val started = routing.startSideWork(next) {
			val found = try {
				search(route, params, location)
			} catch (e: InterruptedException) {
				emptyList()
			} catch (e: Exception) {
				LOG.error("Search for other routes failed", e)
				emptyList()
			} catch (e: OutOfMemoryError) {
				LOG.error("No memory for other routes", e)
				emptyList()
			}
			handler.post { if (progress === next && !next.isCancelled) finish(route, found) }
		}
		if (started) {
			progress = next
			isSearching = true
			since = SystemClock.elapsedRealtime()
			later(CHECK)
		} else later(PAUSE)
	}

	private fun finish(route: RouteCalculationResult, found: List<Choice>) {
		stop()
		done = true
		if (routing.route !== route) return update()
		if (found.size < 2 || !isPlanning()) return
		choices = found
		onChange?.run()
		app.osmandMap?.refreshMap()
	}

	// In the background

	private fun search(route: RouteCalculationResult, params: RouteCalculationParams, location: net.osmand.Location?): List<Choice> {
		val firstLine = line(route, location, null)
		val routes: List<RouteCalculationResult>
		val lines: List<Line>
		if (isFast(app, params.mode)) {
			val found = routing.provider.calculateSeveralRoutes(params, OtherRoutesRules.MOST, ROAD_MEMORY_MB)
				.filter { hasSameEnds(it, route) }.map { it to line(it, location, firstLine) }
			val chosen = OtherRoutesRules.choose(firstLine, found.map { it.second })
			routes = listOf(route) + chosen.map { found[it].first }
			lines = listOf(firstLine) + chosen.map { found[it].second }
		} else {
			val found = searchAround(route, firstLine, params, location).sortedBy { it.second.seconds }
			routes = listOf(route) + found.map { it.first }
			lines = listOf(firstLine) + found.map { it.second }
		}
		val language = app.settings.MAP_PREFERRED_LOCALE.get().lowercase()
		val transliterate = app.settings.MAP_TRANSLITERATE_NAMES.get()
		return routes.mapIndexed { index, one ->
			val line = lines[index]
			val others = lines.filterIndexed { other, _ -> other != index }
			val segments = one.immutableAllSegments
			val via = OtherRoutesRules.via(line, others) { part ->
				segments.getOrNull(part)?.`object`?.let { it.getName(language, transliterate) ?: it.getRef(language, transliterate, true) }
			}
			val (lat, lon) = OtherRoutesRules.labelPlace(line, others)
			Choice(one, line, line.seconds, one.getDistanceToFinish(location), via, LatLon(lat, lon))
		}
	}

	/** Each search finds the best route that does not use the middle of those before it. */
	private fun searchAround(route: RouteCalculationResult, firstLine: Line, params: RouteCalculationParams,
		location: net.osmand.Location?): List<Pair<RouteCalculationResult, Line>> {
		val good = ArrayList<Pair<RouteCalculationResult, Line>>()
		val closed = HashSet<Long>()
		val open = HashSet<Long?>()
		var last = route to firstLine
		for (search in 1..MOST_SEARCHES) {
			val roads = last.first.immutableAllSegments.map { segment -> segment?.`object`?.let { RouteProvider.roadId(it) } }
			val middle = OtherRoutesRules.middle(last.second)
			// What leads to the start and the end of any of them stays open, or a route could end at another street
			roads.filterIndexedTo(open) { index, _ -> index !in middle }
			val more = middle.mapNotNull { roads.getOrNull(it) }.filter { it !in open }
			if (!closed.addAll(more)) break
			params.leftOutRoads = closed
			val next = routing.provider.calculateRouteImpl(params)
			if (params.calculationProgress.isCancelled || !next.isCalculated || !hasSameEnds(next, route)) break
			last = next to line(next, location, firstLine)
			when (OtherRoutesRules.judge(last.second, listOf(firstLine) + good.map { it.second })) {
				Verdict.GOOD -> good.add(last)
				Verdict.SAME -> Unit
				// With more roads closed it only gets longer
				Verdict.LONGER, Verdict.WRONG -> break
			}
			if (good.size == OtherRoutesRules.MOST) break
		}
		return good
	}

	/** A straight line is added to the ends of every route, which would hide that the road ends somewhere else. */
	private fun hasSameEnds(one: RouteCalculationResult, other: RouteCalculationResult): Boolean {
		fun roads(route: RouteCalculationResult) =
			route.immutableAllLocations.filter { it.provider != RouteCalculationResult.FIRST_LAST_LOCATION_PROVIDER }
		val a = roads(one)
		val b = roads(other)
		return a.isNotEmpty() && b.isNotEmpty() && a.first().distanceTo(b.first()) < SAME_END && a.last().distanceTo(b.last()) < SAME_END
	}

	private fun line(route: RouteCalculationResult, location: net.osmand.Location?, first: Line?): Line {
		val points = route.immutableAllLocations
		return Line(DoubleArray(points.size) { points[it].latitude }, DoubleArray(points.size) { points[it].longitude },
			route.getLeftTime(location), first)
	}

	private fun isMemoryLow(least: Long): Boolean {
		val runtime = Runtime.getRuntime()
		if (runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory() < least) return true
		val info = ActivityManager.MemoryInfo()
		(app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(info)
		return info.lowMemory
	}

	companion object {
		private val LOG = PlatformUtil.getLog(OtherRoutes::class.java)
		private const val MB = 1L shl 20
		private const val LEAST_MEMORY = 192 * MB
		private const val LEAST_MEMORY_RUNNING = 64 * MB
		private const val ROAD_MEMORY_MB = 64
		private const val START_DELAY = 600L
		private const val CHECK = 250L
		private const val PAUSE = 700L
		private const val LONGEST_WAIT = 8_000L
		private const val LONGEST_SEARCH = 25_000L
		private const val MOST_TRIES = 5
		private const val MOST_SEARCHES = 3
		/** Metres. */
		private const val SAME_END = 30f

		/** Other calculations beside the navigation wait for this one. */
		@JvmStatic
		var isSearching = false
			private set

		private var shared: OtherRoutes? = null

		@JvmStatic
		fun of(app: OsmandApplication): OtherRoutes = shared ?: OtherRoutes(app).also { shared = it }

		private fun isFast(app: OsmandApplication, mode: ApplicationMode) =
			app.settings.ROUTE_CALCULATION_METHOD.getModeValue(mode).isFastRoutingPossible(mode)

		/** For the car, the bike and modes made from them, and the e-bike. */
		@JvmStatic
		fun isPossible(app: OsmandApplication, mode: ApplicationMode) =
			mode.routeService == RouteService.OSMAND && (mode == ApplicationMode.EBIKE || isFast(app, mode))
	}
}
