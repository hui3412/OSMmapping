package net.osmand.plus.backtrack

/**
 * Lets no dots through while the user stays in one place, where the position wanders over the neighbours' houses. Only when
 * the user is farther away than the limit are there dots again, and then also those of the way from the door.
 * No Android in it, so it can be tested on a computer.
 */
class DotGate {

	private var lat = 0.0
	private var lon = 0.0
	private var resting = false
	/** The positions since the user was last at the place itself: the way out, if it becomes one. */
	private val waiting = ArrayDeque<Fix>()

	/** The user has been here for a few minutes, and [fix] is the newest position. */
	fun rest(lat: Double, lon: Double, fix: Fix, limit: Int) {
		// The position can also jump and stay there. That is still the first place.
		if (resting && Geo.distance(lat, lon, this.lat, this.lon) <= limit) return
		// Someone who walks slowly is always at the edge
		if (fix.distanceTo(lat, lon) > DOOR + fix.accuracy) return
		reset()
		this.lat = lat
		this.lon = lon
		resting = true
	}

	/** Returns the positions that may become dots now, oldest first. [limit] is how far away the user has left, in metres. */
	fun next(fix: Fix, limit: Int): List<Fix> {
		if (!resting) return listOf(fix)
		if (fix.time < (waiting.lastOrNull() ?: fix).time) waiting.clear() // The clock was set back
		if (fix.distanceTo(lat, lon) <= DOOR + fix.accuracy) {
			waiting.clear()
			return emptyList()
		}
		waiting.add(fix)
		while (fix.time - waiting.first().time > WAY_OUT) waiting.removeFirst()
		// One alone may be an error
		if (waiting.size < 2 || waiting.takeLast(2).any { it.distanceTo(lat, lon) <= limit + it.accuracy }) return emptyList()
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
		if (part.size != 2) return
		lat = part[0].toDouble()
		lon = part[1].toDouble()
		resting = true
	}

	private companion object {
		const val DOOR = 50.0
		const val WAY_OUT = 10 * 60_000L
	}
}

/**
 * The places on the map: one dot where the user stayed, instead of the dots that were made there in that time. Only time
 * counts, so a street that is used often keeps its dots.
 */
class StayDots private constructor(private val visits: List<Visit>) {

	private class Visit(var place: Stay, val from: Long, var to: Long)

	/** Whether the dot was made while the user stayed somewhere. */
	fun covers(dot: BacktrackDot): Boolean {
		val index = visits.binarySearchBy(dot.time) { it.from }
		val visit = visits.getOrNull(if (index >= 0) index else -index - 2) ?: return false
		return dot.time <= visit.to && Geo.distance(dot.lat, dot.lon, visit.place.lat, visit.place.lon) <= HERE
	}

	/** Dots from before there was a [DotGate] that it would have held back. [dots] are oldest first. */
	fun drift(dots: List<BacktrackDot>, limit: Int): List<BacktrackDot> {
		val drift = ArrayList<BacktrackDot>()
		var index = 0
		for ((number, visit) in visits.withIndex()) {
			val end = visits.getOrNull(number + 1)?.from ?: Long.MAX_VALUE
			while (index < dots.size && dots[index].time < visit.from + SETTLED) index++
			val waiting = ArrayList<BacktrackDot>()
			fun away(dot: BacktrackDot) = Geo.distance(dot.lat, dot.lon, visit.place.lat, visit.place.lon)
			var left = false
			while (index < dots.size && dots[index].time < end) {
				val dot = dots[index]
				if (dot.time > visit.to && (left || waiting.isEmpty())) break
				index++
				if (away(dot) <= HERE) {
					drift.addAll(waiting)
					drift.add(dot)
					waiting.clear()
					left = false
				} else if (!left) {
					waiting.add(dot)
					if (waiting.size >= 2 && waiting.takeLast(2).all { away(it) > limit }) {
						drift.addAll(waiting.filter { dot.time - it.time > WAY_OUT })
						waiting.clear()
						left = true
					}
				}
			}
			drift.addAll(waiting.filter { it.time <= visit.to })
		}
		return drift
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
		private const val HERE = 60.0
		/** The dots of the arrival stay. */
		private const val SETTLED = 3 * 60_000L
		private const val WAY_OUT = 10 * 60_000L
		private const val MAX_GAP = 60 * 60_000L

		/** [stays] are oldest first. [dots] returns the ones made between two times. */
		fun of(stays: List<Stay>, dots: (Long, Long) -> List<BacktrackDot>): StayDots {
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
			return StayDots(visits)
		}
	}
}
