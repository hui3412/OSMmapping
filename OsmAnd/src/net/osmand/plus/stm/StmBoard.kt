package net.osmand.plus.stm

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** The next departures around a place, read from a loaded timetable. Has no Android dependencies. */
internal class StmBoard(val router: StmRouter, val day: LocalDate) {

	/** [stop] is the number of the timetable stop where it leaves. */
	class Departure @JvmOverloads constructor(val time: Int, val estimated: Boolean, val stop: Int = -1)

	class Line(val agency: String, val type: String, val line: String, val ref: String, val head: String,
		val departures: List<Departure>) {
		/** The same as [Companion.key] of its trips. */
		val key get() = agency + "/" + (if (agency == "REM") "" else line) + "/" + head
	}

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
	fun seconds(now: LocalDateTime): Int = seconds(day, now)

	/** Yesterday's timetable is good for the night, so nothing has to be loaded again at midnight. */
	fun covers(now: LocalDateTime): Boolean = covers(day, now)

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
					if (time in now..now + HORIZON) list.add(Departure(time, trip.estimated, stop))
				}
			}
			val lines = found.filter { (key, value) ->
				// Further away, a bus that also stops closer by says nothing new
				value.second.isNotEmpty() && (group.distance <= ALL_LINES || key !in shown)
			}.map { (key, value) ->
				shown.add(key)
				line(value.first, value.second.sortedBy { it.time }.distinctBy { it.time / 60 }.take(perLine))
			}.sortedWith(order)
			if (lines.isNotEmpty()) {
				places.add(Place(group.name, router.stops[group.stops[0]].point, group.distance.toInt(), lines))
			}
			if (places.size == MAX_PLACES) break
		}
		return places
	}

	// REM branches share the track and differ in where they end
	private fun line(pattern: StmRouter.Pattern, departures: List<Departure>) = Line(pattern.agency, pattern.type,
		pattern.line, if (pattern.agency == "REM") "REM" else pattern.ref, shortHead(pattern.head), departures)

	/**
	 * Everything that leaves from a stop of the map from [now] on, or null when it is not clearly one of the timetable.
	 * The lines of the stop itself come first, then those at the same station.
	 */
	fun atStop(stop: MapStop, now: Int): Place? {
		val match = StopMatch.find(router, stop) { index ->
			(callStart[index] until callStart[index + 1]).map { patterns[(calls[it] ushr 32).toInt()] }
		} ?: return null
		val lines = ArrayList<Line>()
		val shown = HashSet<String>()
		for (group in match.groups) {
			val found = LinkedHashMap<String, Triple<StmRouter.Pattern, ArrayList<Departure>, HashSet<StmRouter.Trip>>>()
			for ((index, only) in group) for (c in callStart[index] until callStart[index + 1]) {
				val pattern = patterns[(calls[c] ushr 32).toInt()]
				val key = key(pattern)
				if (key in shown || only != null && StopMatch.way(pattern) !in only) continue
				val position = (calls[c] and 0xffffffffL).toInt()
				val (_, list, trips) = found.getOrPut(key) { Triple(pattern, ArrayList(), HashSet()) }
				for (trip in patternTrips[(calls[c] ushr 32).toInt()]) {
					val time = trip.times[2 * position + 1]
					// A bus may stop twice at one station
					if (time in now until LOADED && trips.add(trip)) list.add(Departure(time, trip.estimated, index))
				}
			}
			shown.addAll(found.keys)
			lines.addAll(found.values.filter { it.second.isNotEmpty() }.map { (pattern, list) ->
				line(pattern, list.sortedBy { it.time }.distinctBy { it.time / 60 })
			}.sortedWith(order))
		}
		val anchor = router.stops[match.anchor]
		return Place(shortName(anchor.name), anchor.point, stop.point.distance(anchor.point).toInt(), lines)
	}

	companion object {
		const val NIGHT_END = 86400 + 4 * 3600
		/** Later departures belong to a day that is not loaded. */
		private const val LOADED = 108000
		private const val RADIUS = 900.0
		private const val MAX_DISTANCE = 3000.0
		private const val ALL_LINES = 300.0
		private const val HORIZON = 8 * 3600
		private const val MAX_PLACES = 25

		private val order = compareBy<Line>({ it.type == "bus" }, { it.line.toIntOrNull() ?: Int.MAX_VALUE }, { it.line }, { it.head })

		fun seconds(day: LocalDate, now: LocalDateTime): Int =
			(ChronoUnit.DAYS.between(day, now.toLocalDate()) * 86400 + now.toLocalTime().toSecondOfDay()).toInt()

		fun covers(day: LocalDate, now: LocalDateTime): Boolean = seconds(day, now) in 0 until NIGHT_END

		private val platform = Regex(" (- )?([Qq]uai|Voie) \\w+$")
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

		internal fun isSoon(departure: Departure, now: Int) = departure.time - now < 3600

		/** "4 min", or the time when it is more than an hour away. */
		fun due(departure: Departure, now: Int, soon: String): String {
			val mark = if (departure.estimated) "≈ " else ""
			val minutes = (departure.time - now) / 60
			return mark + if (minutes < 1) soon else if (isSoon(departure, now)) "$minutes min" else clock(departure.time)
		}

		/** "14:15 · 14:27 · 14:39", what [due] does not say about the same departures. */
		fun times(departures: List<Departure>, now: Int): String =
			departures.drop(if (isSoon(departures[0], now)) 0 else 1)
				.joinToString(" · ") { (if (it.estimated) "≈ " else "") + clock(it.time) }

		fun clock(time: Int): String {
			val t = Math.floorMod(time, 86400)
			return String.format(java.util.Locale.US, "%02d:%02d", t / 3600, t / 60 % 60)
		}
	}
}
