package net.osmand.plus.backtrack

import kotlin.math.cos
import kotlin.math.floor

/** One line of a day: a stay, a move, or a time without recording. */
sealed class TimelineItem(val start: Long, val end: Long) {
	class Visit(val stay: Stay) : TimelineItem(stay.arrival, stay.departure)
	class Move(start: Long, end: Long, val distance: Double, val middle: BacktrackDot) : TimelineItem(start, end)
	class Gap(start: Long, end: Long) : TimelineItem(start, end)
}

/** All visits to one place. */
class Place(var lat: Double, var lon: Double) {
	var name: String? = null
	var visits = 0
	var total = 0L
	var last = 0L
}

/** Puts stays and dots together for the timeline. Has no Android in it, so it can be tested on a computer. */
object Timeline {

	/** No dot for this long while moving means that nothing was recorded. */
	private const val MAX_SILENCE = 45 * 60_000L

	/** Both lists oldest first. The dots are those of the day, the stays those that touch it. */
	fun build(stays: List<Stay>, dots: List<BacktrackDot>): List<TimelineItem> {
		val items = ArrayList<TimelineItem>()
		var next = 0
		var before: Stay? = null
		for (stay in stays) {
			val from = next
			while (next < dots.size && dots[next].time < stay.arrival) next++
			addMoves(before, dots.subList(from, next), stay, items)
			while (next < dots.size && dots[next].time <= stay.departure) next++
			items.add(TimelineItem.Visit(stay))
			before = stay
		}
		addMoves(before, dots.subList(next, dots.size), null, items)
		return items
	}

	private fun addMoves(from: Stay?, dots: List<BacktrackDot>, to: Stay?, items: MutableList<TimelineItem>) {
		val points = ArrayList<BacktrackDot>(dots.size + 2)
		if (from != null) points.add(BacktrackDot(from.departure, from.lat, from.lon))
		points.addAll(dots)
		if (to != null) points.add(BacktrackDot(to.arrival, to.lat, to.lon))
		var first = 0
		for (index in 1..points.size) {
			val silence = index < points.size && points[index].time - points[index - 1].time > MAX_SILENCE
			if (index < points.size && !silence) continue
			addMove(points.subList(first, index), items)
			if (silence) items.add(TimelineItem.Gap(points[index - 1].time, points[index].time))
			first = index
		}
	}

	private fun addMove(points: List<BacktrackDot>, items: MutableList<TimelineItem>) {
		if (points.size < 2) return
		val distance = length(points)
		if (distance < 100) return
		items.add(TimelineItem.Move(points.first().time, points.last().time, distance, points[points.size / 2]))
	}

	private fun length(points: List<BacktrackDot>): Double {
		var sum = 0.0
		for (i in 1 until points.size) sum += Geo.distance(points[i - 1].lat, points[i - 1].lon, points[i].lat, points[i].lon)
		return sum
	}

	fun distance(items: List<TimelineItem>) = items.sumOf { (it as? TimelineItem.Move)?.distance ?: 0.0 }

	/** Merges visits to the same place, most visited first. */
	fun places(stays: List<Stay>): List<Place> {
		val cell = 0.0015
		val near = HashMap<Pair<Int, Int>, MutableList<Place>>()
		val places = ArrayList<Place>()
		for (stay in stays) {
			val y = floor(stay.lat / cell).toInt()
			// Degrees of longitude get shorter away from the equator
			val width = cell / maxOf(0.05, cos(Math.toRadians(y * cell)))
			val x = floor(stay.lon / width).toInt()
			var place: Place? = null
			var closest = StayDetector.RADIUS
			for (row in y - 1..y + 1) {
				val rowWidth = cell / maxOf(0.05, cos(Math.toRadians(row * cell)))
				val column = floor(stay.lon / rowWidth).toInt()
				for (col in column - 1..column + 1) {
					for (other in near[row to col] ?: continue) {
						val apart = Geo.distance(stay.lat, stay.lon, other.lat, other.lon)
						if (apart <= closest) {
							closest = apart
							place = other
						}
					}
				}
			}
			if (place == null) {
				place = Place(stay.lat, stay.lon)
				places.add(place)
				near.getOrPut(y to x) { ArrayList() }.add(place)
			}
			place.visits++
			place.total += stay.duration
			if (stay.departure >= place.last) {
				place.last = stay.departure
				if (stay.name != null) place.name = stay.name
			} else if (place.name == null) {
				place.name = stay.name
			}
		}
		return places.sortedWith(compareByDescending<Place> { it.visits }.thenByDescending { it.last })
	}
}
