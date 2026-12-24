package net.osmand.plus.stm

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** The next departures around a place, read from a loaded timetable. Has no Android dependencies. */
internal class StmBoard(val router: StmRouter, val day: LocalDate) {

	class Departure(val time: Int, val estimated: Boolean)

	class Line(val agency: String, val type: String, val line: String, val ref: String, val head: String,
		val departures: List<Departure>)

	class Place(val name: String, val point: StmRouter.Point, val distance: Int, val lines: List<Line>)

	/** One line at its nearest stop, for the short list on the map. */
	class Row(val place: Place, val line: Line, val departure: Departure)

	private val patterns = ArrayList<StmRouter.Pattern>()
	private val patternTrips: List<List<StmRouter.Trip>>

	// The calls of stop s are calls[callStart[s]] until calls[callStart[s + 1]]: pattern number and position in it
	private val callStart = IntArray(router.stops.size + 1)
	private val calls: LongArray

	init {
		val grouped = LinkedHashMap<StmRouter.Pattern, ArrayList<StmRouter.Trip>>()
		for (trip in router.trips) grouped.getOrPut(trip.pattern) { ArrayList() }.add(trip)
		patterns.addAll(grouped.keys)
		patternTrips = grouped.values.toList()
		fun eachCall(action: (stop: Int, pattern: Int, position: Int) -> Unit) {
			for ((number, pattern) in patterns.withIndex()) {
				for (i in 0 until pattern.path.lastIndex) if (pattern.path[i] >= 0) action(pattern.stop(i), number, i)
			}
		}
		eachCall { stop, _, _ -> callStart[stop + 1]++ }
		for (i in 1..callStart.lastIndex) callStart[i] += callStart[i - 1]
		calls = LongArray(callStart.last())
		val next = callStart.copyOf()
		eachCall { stop, pattern, i -> calls[next[stop]++] = (pattern.toLong() shl 32) or i.toLong() }
	}

	/** Seconds since the start of the timetable's day. More than 86400 after midnight. */
	fun seconds(now: LocalDateTime): Int =
		(ChronoUnit.DAYS.between(day, now.toLocalDate()) * 86400 + now.toLocalTime().toSecondOfDay()).toInt()

	/** Yesterday's timetable is good for the night, so nothing has to be loaded again at midnight. */
	fun covers(now: LocalDateTime): Boolean = seconds(now) in 0 until NIGHT_END

	/** Null when no stop is close enough. An empty list when nothing leaves any more. */
	fun nearby(from: StmRouter.Point, now: Int, perLine: Int = 4): List<Place>? {
		val near = router.stops.indices.map { it to from.distance(router.stops[it].point) }
			.filter { it.second <= MAX_DISTANCE }.sortedBy { it.second }
		val closest = near.firstOrNull()?.second ?: return null
		val radius = maxOf(RADIUS, closest + 300)

		// Platforms, and both sides of the street, share a name
		class Group(val name: String, val distance: Double, val stops: ArrayList<Int>)
		val groups = ArrayList<Group>()
		for ((index, distance) in near) {
			if (distance > radius) break
			val stop = router.stops[index]
			val name = shortName(stop.name)
			val same = groups.find { it.name == name && router.stops[it.stops[0]].point.distance(stop.point) < 250 }
			if (same != null) same.stops.add(index) else groups.add(Group(name, distance, arrayListOf(index)))
		}

		val places = ArrayList<Place>()
		val shown = HashSet<String>()
		for (group in groups) {
			val found = LinkedHashMap<String, Pair<StmRouter.Pattern, ArrayList<Departure>>>()
			for (stop in group.stops) for (c in callStart[stop] until callStart[stop + 1]) {
				val pattern = patterns[(calls[c] ushr 32).toInt()]
				val position = (calls[c] and 0xffffffffL).toInt()
				val list = found.getOrPut(key(pattern)) { pattern to ArrayList() }.second
				for (trip in patternTrips[(calls[c] ushr 32).toInt()]) {
					val time = trip.times[2 * position + 1]
					if (time in now..now + HORIZON) list.add(Departure(time, trip.estimated))
				}
			}
			val lines = found.filter { (key, value) ->
				// Further away, a bus that also stops closer by says nothing new
				value.second.isNotEmpty() && (group.distance <= ALL_LINES || key !in shown)
			}.map { (key, value) ->
				shown.add(key)
				val pattern = value.first
				// REM branches share the track and differ in where they end
				Line(pattern.agency, pattern.type, pattern.line, if (pattern.agency == "REM") "REM" else pattern.ref,
					shortHead(pattern.head),
					value.second.sortedBy { it.time }.distinctBy { it.time / 60 }.take(perLine))
			}.sortedWith(compareBy({ it.type == "bus" }, { it.line.toIntOrNull() ?: Int.MAX_VALUE }, { it.line }, { it.head }))
			if (lines.isNotEmpty()) {
				places.add(Place(group.name, router.stops[group.stops[0]].point, group.distance.toInt(), lines))
			}
			if (places.size == MAX_PLACES) break
		}
		return places
	}

	companion object {
		private const val NIGHT_END = 86400 + 4 * 3600
		private const val RADIUS = 900.0
		private const val MAX_DISTANCE = 3000.0
		private const val ALL_LINES = 300.0
		private const val HORIZON = 8 * 3600
		private const val MAX_PLACES = 25

		private val platform = Regex(" - (Quai|Voie) \\w+$")
		private val headExtra = Regex("^(A\\d - |Station )| ?- ?Zone \\w$")

		/** Without the stop code and the platform. */
		@JvmStatic
		fun shortName(name: String) = name.substringBefore(" · ").replace(platform, "")

		internal fun shortHead(head: String) = head.replace(headExtra, "")

		/** The same for all trips of one line towards one place. */
		internal fun key(pattern: StmRouter.Pattern) =
			pattern.agency + "/" + (if (pattern.agency == "REM") "" else pattern.line) + "/" + shortHead(pattern.head)

		/** The few lines worth showing on the map: close by, leaving soon, and still possible to catch. */
		fun rows(places: List<Place>, now: Int, count: Int): List<Row> {
			val best = LinkedHashMap<String, Row>()
			for (place in places) for (line in place.lines) {
				val key = line.ref + "/" + line.head
				if (key in best) continue
				val reach = now + (place.distance * 1.25 / 1.9).toInt()
				val departure = line.departures.firstOrNull { it.time >= reach } ?: continue
				best[key] = Row(place, line, departure)
			}
			return best.values.sortedBy {
				it.place.distance + (it.departure.time - now) / 3 - (if (it.line.type == "bus") 0 else 150)
			}.take(count)
		}

		/** "4 min · 14:15", or only the time when it is more than an hour away. */
		fun label(departure: Departure, now: Int, soon: String): String {
			val mark = if (departure.estimated) "≈ " else ""
			val minutes = (departure.time - now) / 60
			return when {
				minutes < 1 -> soon + " · " + mark + clock(departure.time)
				minutes < 60 -> mark + minutes + " min · " + clock(departure.time)
				else -> mark + clock(departure.time)
			}
		}

		fun clock(time: Int): String {
			val t = Math.floorMod(time, 86400)
			return String.format(java.util.Locale.US, "%02d:%02d", t / 3600, t / 60 % 60)
		}
	}
}
