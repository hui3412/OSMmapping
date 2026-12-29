package net.osmand.plus.backtrack

/**
 * Lets no dots through while the user stays in one place. Indoors the position wanders over the neighbours' houses, so it
 * takes proof that the user left; the dots of the way out then follow. No Android in it, so it can be tested on a computer.
 */
class DotGate {

	private var lat = 0.0
	private var lon = 0.0
	private var resting = false
	/** Positions outside the place that may turn out to be the way out. */
	private val waiting = ArrayDeque<Fix>()

	/** The user has been here for a while. */
	fun rest(lat: Double, lon: Double) {
		// The position can also wander off and stay there. That is still the first place.
		if (resting && Geo.distance(lat, lon, this.lat, this.lon) <= LEFT) return
		this.lat = lat
		this.lon = lon
		resting = true
		waiting.clear()
	}

	/** Returns the positions that may become dots now, oldest first. */
	fun next(fix: Fix): List<Fix> {
		if (!resting) return listOf(fix)
		if (fix.time < (waiting.lastOrNull()?.time ?: 0L)) waiting.clear() // The clock was set back
		if (fix.distanceTo(lat, lon) <= StayDetector.RADIUS + fix.accuracy) {
			waiting.clear()
			return emptyList()
		}
		waiting.add(fix)
		while (fix.time - waiting.first().time > WAY_OUT) waiting.removeFirst()
		val far = waiting.takeLast(2).count { it.distanceTo(lat, lon) > LEFT + it.accuracy } == 2
		val walking = waiting.takeLast(3).count { it.speed >= WALKING && it.accuracy <= PRECISE } == 3
		if (!far && !walking) return emptyList()
		val out = waiting.toList()
		reset()
		return out
	}

	fun reset() {
		resting = false
		waiting.clear()
	}

	fun save() = if (resting) "$lat;$lon" else ""

	fun load(text: String) {
		reset()
		val part = text.split(';')
		if (part.size == 2) rest(part[0].toDouble(), part[1].toDouble())
	}

	private companion object {
		/** Metres from the place that no wandering position reaches twice in a row. */
		const val LEFT = 200.0
		const val WALKING = 0.7f
		const val PRECISE = 20f
		const val WAY_OUT = 10 * 60_000L
	}
}

/**
 * The places on the map: one dot where the user stayed, instead of the dots that were made there in that time. Only time
 * counts, so a street that is used often keeps its dots.
 */
class StayDots private constructor(private val visits: List<Visit>, private val gated: Long) {

	private class Visit(var place: Stay, val from: Long, var to: Long)

	/** Whether the dot was made while the user stayed somewhere. */
	fun covers(dot: BacktrackDot): Boolean {
		val index = visits.binarySearchBy(dot.time) { it.from }
		val visit = visits.getOrNull(if (index >= 0) index else -index - 2) ?: return false
		// A short walk belongs to the stay, but its dots are real: DotGate let them through
		val near = if (dot.time < gated) NEAR else NEAR_GATED
		return dot.time <= visit.to && Geo.distance(dot.lat, dot.lon, visit.place.lat, visit.place.lon) <= near
	}

	/** One for each place, with the times of the last visit since then. Newest first. */
	fun places(since: Long): List<Stay> {
		val places = ArrayList<Stay>()
		for (visit in visits.asReversed()) {
			if (visit.to < since) continue
			if (places.none { Geo.distance(it.lat, it.lon, visit.place.lat, visit.place.lon) <= StayDetector.RADIUS }) {
				places.add(visit.place.copy(arrival = visit.from, departure = visit.to))
			}
		}
		return places
	}

	companion object {
		/** A wandering position gets this far. */
		private const val WANDER = 150.0
		private const val NEAR = 200.0
		private const val NEAR_GATED = 110.0
		private const val MAX_GAP = 60 * 60_000L

		/** [stays] are oldest first. [gated] is since when a [DotGate] is used. [dots] returns the ones made between two times. */
		fun of(stays: List<Stay>, gated: Long, dots: (Long, Long) -> List<BacktrackDot>): StayDots {
			val visits = ArrayList<Visit>()
			for (stay in stays) {
				val last = visits.lastOrNull()
				// Did the position only wander off in between?
				if (last != null && stay.arrival - last.to <= MAX_GAP &&
					Geo.distance(last.place.lat, last.place.lon, stay.lat, stay.lon) <= WANDER &&
					dots(last.to, stay.arrival).all { Geo.distance(it.lat, it.lon, last.place.lat, last.place.lon) <= WANDER }) {
					last.to = maxOf(last.to, stay.departure)
					val best = if (stay.duration > last.place.duration) stay else last.place
					last.place = best.copy(open = stay.open)
				} else {
					visits.add(Visit(stay, maxOf(stay.arrival, last?.let { it.to + 1 } ?: 0L), stay.departure))
				}
			}
			return StayDots(visits, gated)
		}
	}
}
