package net.osmand.plus.times

import android.view.View
import android.widget.TextView
import net.osmand.data.LatLon
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.parkwalk.ParkWalk
import net.osmand.plus.routing.OtherRoutes
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.stm.OnBoard
import net.osmand.plus.stm.ScheduledResult
import net.osmand.plus.stm.TripStop
import net.osmand.plus.utils.OsmAndFormatter
import kotlin.math.ceil

/**
 * The travel time under each mode on the route screen. The selected mode shows its real route, the others are calculated
 * one after the other when that is ready. All of them are the time on the way, without the time at stops. A time that
 * is not known stays empty. Use on the main thread.
 */
class ModeTimes {

	private var app: OsmandApplication? = null
	private var modes: List<ApplicationMode> = emptyList()
	private val labels = HashMap<ApplicationMode, TextView>()
	private val shown = HashMap<ApplicationMode, Int>()
	private var resumed = false

	/** Call each time the tabs were made. [tabs] are in the order of [modes]. */
	fun update(app: OsmandApplication, modes: List<ApplicationMode>, tabs: Array<View>) {
		this.app = app
		this.modes = modes.toList()
		labels.clear()
		modes.forEachIndexed { index, mode ->
			val label = tabs[index].findViewById<TextView>(R.id.app_mode_time) ?: return@forEachIndexed
			// Wide enough from the start, so that the tabs do not move when the time comes in
			label.minWidth = ceil(SAMPLES.maxOf { label.paint.measureText(TravelTimes.short(app, it)) }).toInt()
			labels[mode] = label
		}
		update()
	}

	fun resume() {
		resumed = true
		update()
	}

	/** Stops everything. The tabs are made again when the screen comes back. */
	fun pause() {
		resumed = false
		labels.clear()
		app?.let { TravelTimes.of(it).cancel(this) }
	}

	/** The name of the mode and its time, to be read out. */
	fun describe(mode: ApplicationMode): String {
		val seconds = shown[mode]
		val app = app
		return if (seconds == null || app == null) mode.toHumanString() else app.getString(R.string.ltr_or_rtl_combine_via_comma,
			mode.toHumanString(), OsmAndFormatter.getFormattedDuration(seconds.toLong(), app))
	}

	private fun update() {
		val app = app ?: return
		val times = TravelTimes.of(app)
		val selected = app.routingHelper.appMode
		val planning = times.isPlanning()
		val trips = LinkedHashMap<ApplicationMode, TimeQueue.Job<TravelTimes.Trip>>()
		if (planning) {
			val to = app.targetPointsHelper.pointToNavigate?.latLon
			val from: LatLon? = app.targetPointsHelper.pointToStart?.latLon ?: times.position()
			if (from != null && to != null) {
				val stops = TripStop.current(app)
				for (mode in modes) times.trip(mode, from, ParkWalk.endFor(app, mode) ?: to, stops, planned = true)?.let { trips[mode] = it }
			}
		}
		val real = realSeconds(app, selected)
		// Also for later, when another mode is selected. Coming back gives the first route, not the other one that was chosen
		if (real != null && !times.isCalculatingRoute() && (OtherRoutes.of(app).shown()?.chosen ?: 0) == 0) trips[selected]?.let { times.put(it, real) }
		for (mode in modes) show(mode, if (mode == selected && real != null) real else trips[mode]?.let { times.seconds(it) })
		trips.remove(selected)
		if (!resumed) return
		if (trips.isEmpty()) return times.cancel(this)
		// The timetable is loaded once for all modes that need it, so those come together
		val order = trips.keys.toList()
		val first = order.indexOfFirst { trips.getValue(it).work.kind == TravelTimes.Kind.TIMETABLE }
		val jobs = order.sortedBy { mode ->
			if (trips.getValue(mode).work.kind == TravelTimes.Kind.TIMETABLE) first else order.indexOf(mode)
		}.map { trips.getValue(it) }
		times.request(this, jobs, DELAY) { key, seconds ->
			for ((mode, trip) in trips) if (trip.key == key) show(mode, seconds)
		}
	}

	private fun show(mode: ApplicationMode, seconds: Int?) {
		val app = app ?: return
		if (seconds == null) shown.remove(mode) else shown[mode] = seconds
		labels[mode]?.text = if (seconds == null) "" else TravelTimes.short(app, seconds)
	}

	/** Of the route on the screen, or null while there is none. */
	private fun realSeconds(app: OsmandApplication, mode: ApplicationMode): Int? {
		if (OnBoard.startPoint() != null) return null
		val routing = app.routingHelper
		if (!routing.isPublicTransportMode) {
			val route = routing.route
			return if (route.isCalculated && !route.isInitialCalculation && route.appMode == mode) routing.leftTime else null
		}
		val transit = app.transportRoutingHelper
		val route = transit.currentRouteResult ?: transit.routes?.firstOrNull() ?: return null
		if (route is ScheduledResult) return route.finish - route.leave - route.visits.sumOf { it.stay }
		val walk = transit.getWalkingTime(route.segments)
		return route.travelTime.toInt() + if (walk > 0) walk else route.walkTime.toInt()
	}

	private companion object {
		const val DELAY = 300L
		/** Seconds of the widest usual times. */
		val SAMPLES = listOf(48 * 60, 8 * 3600 + 48 * 60)
	}
}
