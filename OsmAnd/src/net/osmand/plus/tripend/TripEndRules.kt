package net.osmand.plus.tripend

/** When navigation ends by itself. No Android here, see tools/local-map/tests/TripEndRulesTest.kt. Times in milliseconds. */
internal object TripEndRules {

	const val MINUTE = 60_000L
	const val HOUR = 60 * MINUTE

	/** Metres. Less than this is standing still: positions jump around indoors. */
	const val MOVED = 200

	/** What the trip is like now. [stay]: the longest planned stay at a stop. [transitEnd]: by the timetable, 0 without one. */
	data class Trip(val arrived: Boolean, val paused: Boolean, val open: Boolean, val stay: Long, val transitEnd: Long)

	/** How long it may stand still. */
	private fun limit(trip: Trip) = when {
		trip.paused -> 4 * HOUR
		trip.arrived -> 15 * MINUTE
		trip.open -> 3 * HOUR
		else -> HOUR
	} + if (trip.arrived) 0 else trip.stay

	/** Whether to end a trip that has not moved for [still]. */
	fun isOver(trip: Trip, still: Long, now: Long) = still >= limit(trip) && now >= trip.transitEnd + HOUR

	/** Until when a trip goes on after Android ended the app. */
	fun keptUntil(trip: Trip, now: Long) = maxOf(now + if (trip.paused) 4 * HOUR else HOUR, if (trip.transitEnd > 0) trip.transitEnd + HOUR else 0)

	/** A route that was only looked at goes away when the app was not used for this long. */
	const val PLAN = 4 * HOUR

	/**
	 * Whether the trip of the last run of the app is over at the start of a new one.
	 * [seen]: when it was last known to go on, [until]: see [keptUntil], both 0 if unknown.
	 * [closed]: when the owner last closed the app for good, 0 if never.
	 */
	fun isOverAtStart(seen: Long, until: Long, closed: Long, now: Long): Boolean =
		now > until || now < seen - HOUR || closed > 0 && closed >= seen - MINUTE
}
