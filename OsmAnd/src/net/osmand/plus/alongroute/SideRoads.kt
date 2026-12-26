package net.osmand.plus.alongroute

import net.osmand.Location
import net.osmand.data.LatLon
import net.osmand.plus.OsmandApplication
import net.osmand.plus.routing.RouteCalculationParams
import net.osmand.plus.routing.RouteCalculationResult
import net.osmand.plus.routing.RoutingHelper
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.router.RouteCalculationProgress
import net.osmand.util.MapUtils
import java.util.concurrent.atomic.AtomicReference

/** Travel times between two places by road, one after the other, without touching the route of the navigation. */
internal class SideRoads(private val app: OsmandApplication, private val mode: ApplicationMode) {
	@Volatile private var cancelled = false
	@Volatile private var progress: RouteCalculationProgress? = null

	fun cancel() {
		cancelled = true
		progress?.isCancelled = true
	}

	/** Null when there is no way. Not on the main thread. */
	fun seconds(from: LatLon, to: LatLon): Int? {
		if (MapUtils.getDistance(from, to) < 10) return 0
		repeat(TRIES) {
			if (cancelled) throw InterruptedException()
			val progress = RouteCalculationProgress()
			val params = RouteCalculationParams()
			params.ctx = app
			params.mode = mode
			params.start = Location("", from.latitude, from.longitude)
			params.end = to
			params.silent = true
			params.shortWay = MapUtils.getDistance(from, to) < SHORT
			params.calculationProgress = progress
			RoutingHelper.applyApplicationSettings(params, app.settings, mode)
			val answer = AtomicReference<RouteCalculationResult?>()
			this.progress = progress
			if (app.routingHelper.startSideCalculation(params) { answer.set(it) }) {
				// The real navigation goes first and stops this one, then there is no answer. One that ran out of memory still answers
				while (answer.get() == null && (!progress.isCancelled || progress.memoryLimitExceeded)) Thread.sleep(20)
				if (progress.isCancelled) Thread.sleep(50)
			}
			answer.get()?.let { return if (it.isCalculated) it.travelTime else null }
			Thread.sleep(300)
		}
		error("The routing is busy")
	}

	private companion object {
		const val TRIES = 100
		const val SHORT = 15_000
	}
}
