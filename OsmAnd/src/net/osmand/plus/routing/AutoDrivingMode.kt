package net.osmand.plus.routing

import android.os.SystemClock
import net.osmand.Location
import net.osmand.binary.RouteDataObject
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.stm.GetOffReminder
import net.osmand.plus.stm.GetOffRules

/**
 * Switches from "Browse map" to "Driving" when the phone moves at driving speed along a road, so that speed limit and
 * stop sign warnings work without choosing a profile. Goes back after a longer stop, but only if it switched itself.
 */
internal class AutoDrivingMode(private val app: OsmandApplication) {

	private val settings = app.settings
	private val decision = AutoDrivingDecision()

	fun update(location: Location?) {
		if (location == null) return
		if (!settings.AUTO_DRIVING.get()) {
			// From now on the mode is the user's own choice
			if (settings.AUTO_DRIVING_ACTIVE.get()) settings.AUTO_DRIVING_ACTIVE.set(false)
			return
		}
		val routing = app.routingHelper
		if (routing.isFollowingMode || routing.isRoutePlanningMode || routing.isRouteCalculated) {
			decision.onTrip(SystemClock.elapsedRealtime())
			return
		}
		val mode = settings.applicationMode
		val browsing = mode == ApplicationMode.DEFAULT
		val switched = settings.AUTO_DRIVING_ACTIVE.get()
		if (switched && mode != ApplicationMode.CAR) {
			// Changed by hand on the way: leave it alone until the trip is over
			settings.AUTO_DRIVING_ACTIVE.set(false)
			decision.declined()
		}
		if (!browsing && !switched) return
		val fast = location.hasSpeed() && location.speed * 3.6f > settings.AUTO_DRIVING_SPEED.get()
		val onRoad = fast && browsing && !isRiding(location) &&
			isCarRoad(app.locationProvider.getLastKnownRouteSegment(location))
		when (decision.next(SystemClock.elapsedRealtime(), browsing, fast, onRoad,
			settings.AUTO_DRIVING_SECONDS.get() * 1000L, settings.AUTO_DRIVING_RETURN_MIN.get() * 60_000L)) {
			AutoDrivingDecision.Change.DRIVE -> if (ApplicationMode.CAR in ApplicationMode.values(app)) {
				switch(ApplicationMode.CAR, true, R.string.auto_driving_on)
			}
			AutoDrivingDecision.Change.BROWSE -> switch(ApplicationMode.DEFAULT, false, R.string.auto_driving_off)
			null -> Unit
		}
	}

	private fun switch(mode: ApplicationMode, active: Boolean, message: Int) = app.runInUIThread {
		settings.AUTO_DRIVING_ACTIVE.set(active)
		settings.setApplicationMode(mode)
		app.showShortToastMessage(message)
	}

	/** A bus runs on car roads too: the get-off reminder knows where its line goes. */
	private fun isRiding(location: Location) = GetOffReminder.rules?.isOnLine(
		GetOffRules.Point(location.latitude, location.longitude), if (location.hasAccuracy()) location.accuracy else 0f) == true

	private fun isCarRoad(road: RouteDataObject?): Boolean {
		val type = road?.highway ?: return false
		return type.removeSuffix("_link") in carRoads
	}

	private companion object {
		val carRoads = setOf("motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential",
			"living_street", "service", "road")
	}
}

/** The timing rules, apart from the app so they can be tested. */
internal class AutoDrivingDecision {
	enum class Change { DRIVE, BROWSE }

	private var fastSince = 0L
	private var lastFast = 0L
	/** The last time it was fast on a road. */
	private var lastGood = 0L
	private var waitForStop = false

	fun declined() {
		waitForStop = true
		fastSince = 0L
	}

	/** A route is in use: the stop time starts when it ends, not at the last fast position before it. */
	fun onTrip(now: Long) {
		lastFast = now
		fastSince = 0L
	}

	fun next(now: Long, browsing: Boolean, fast: Boolean, onRoad: Boolean, needed: Long, stopTime: Long): Change? {
		// Driving at the first position: the app was closed since it switched, so that trip is over
		if (lastFast == 0L) lastFast = if (browsing) now else now - stopTime
		if (fast) lastFast = now
		if (now - lastFast > TRIP_OVER) waitForStop = false
		if (!browsing) {
			fastSince = 0L
			// A stop time of 0 means: stay in driving mode
			return if (stopTime > 0 && now - lastFast >= stopTime) Change.BROWSE.also { lastFast = now } else null
		}
		if (!fast || !onRoad || waitForStop) {
			// One slow or lost reading should not start the count again, but a train that crosses a road should
			if (now - lastGood > 5000 || waitForStop) fastSince = 0L
			return null
		}
		// Nor does a time without any position count, for example in a tunnel
		if (fastSince == 0L || now - lastGood > 10_000) fastSince = now
		lastGood = now
		if (now - fastSince < needed) return null
		fastSince = 0L
		return Change.DRIVE
	}

	private companion object {
		const val TRIP_OVER = 180_000L
	}
}
