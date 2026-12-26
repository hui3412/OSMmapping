package net.osmand.plus.stm

import java.text.Normalizer
import java.util.Locale

/**
 * Finds a line by what is typed in the search: "24", "bus 24", "24 ouest", "métro 2", "orange line", "exo" or "REM". No
 * Android here, see tools/local-map/tests/LineSearchTest.kt.
 */
internal class LineSearch private constructor(private val type: String?, private val ref: String?, private val rest: String) {

	/** [ends] is where the line goes. [stop] is the closest one, or null when the line is too far away. [departure] opens the page of the line. */
	class Found(val line: StmBoard.Line, val ends: String, val stop: String?, val departure: StmBoard.Departure)

	/** For [StmRouter.only]: how well a line fits, 0 is best. Null when it does not. */
	fun rank(pattern: StmRouter.Pattern): Int? {
		if (type != null && pattern.type != type) return null
		if (rest.isNotEmpty() && !words(StmBoard.shortHead(pattern.head)).let { if (ref == null) " $rest" in " $it" else it.startsWith(rest) }) return null
		return rank(pattern.type, pattern.line)
	}

	private fun rank(type: String, name: String): Int? {
		val line = words(name)
		return if (ref == null || line == ref) 0 else if (type == "bus" && line.startsWith(ref)) line.length else null
	}

	/** Whether a line that was found for an earlier text may still be one for this. */
	fun mayFit(line: StmBoard.Line) = (type == null || line.type == type) && rank(line.type, line.line) != null

	/** The next departure of each line, the best fit first. [here] is where the user is. */
	fun find(board: StmBoard, here: StmRouter.Point?, now: Int): List<Found> {
		val stops = board.router.stops
		val lines = LinkedHashMap<String, HashMap<StmRouter.Pattern, ArrayList<StmRouter.Trip>>>()
		val ranks = HashMap<StmRouter.Pattern, Int?>()
		for (trip in board.router.trips) {
			val pattern = trip.pattern
			if (ranks.getOrPut(pattern) { rank(pattern) } == null) continue
			lines.getOrPut(StopMatch.way(pattern)) { HashMap() }.getOrPut(pattern) { ArrayList() }.add(trip)
		}
		val order = compareBy<HashMap<StmRouter.Pattern, ArrayList<StmRouter.Trip>>>(
			{ list -> list.keys.minOf { ranks[it] ?: 0 } }, { it.keys.first().type == "bus" }, { it.keys.first().line.toIntOrNull() ?: 0 })
		return lines.values.sortedWith(order).take(if (ref == null) MOST_OF_KIND else MOST).map { patterns ->
			val usual = patterns.maxBy { it.value.size }.key
			val start = usual.stop(0)
			fun boards(pattern: StmRouter.Pattern) = pattern.path.indices.filter { it < pattern.path.lastIndex && pattern.path[it] >= 0 }
			fun away(stop: Int) = here?.distance(stops[stop].point) ?: Double.MAX_VALUE
			val closest = patterns.keys.minOf { pattern -> boards(pattern).minOfOrNull { away(pattern.stop(it)) } ?: Double.MAX_VALUE }
			val near = closest <= NEAR
			val calls = patterns.flatMap { (pattern, trips) ->
				// From far away it is about the start of the line, where its variants begin too
				val at = boards(pattern).filter { if (near) away(pattern.stop(it)) <= closest + BOTH_SIDES else it == 0 && pattern.stop(0) == start }
				at.minByOrNull { away(pattern.stop(it)) }?.let { i ->
					trips.map { StmBoard.Departure(it.times[2 * i + 1], it.estimated, pattern.stop(i)) to pattern }
				}.orEmpty()
			}
			// After the last one its page still shows the line
			val (departure, pattern) = calls.filter { it.first.time >= now }.minByOrNull { it.first.time }
				?: calls.maxByOrNull { it.first.time }
				?: (patterns.getValue(usual)[0].let { StmBoard.Departure(it.times[1], it.estimated, start) } to usual)
			fun name(stop: Int) = StmBoard.shortName(stops[stop].name).replace(station, "").substringBefore(" (")
			val ends = listOf(start, usual.stop(usual.path.lastIndex)).map { name(it) }.distinct().joinToString(" – ")
			// The page is about the direction of the departure
			val head = StmBoard.shortHead(pattern.head)
			Found(StmBoard.Line(pattern.agency, pattern.type, pattern.line, if (pattern.agency == "REM") "REM" else pattern.ref, head, listOf(departure)),
				ends, name(departure.stop).takeIf { near }, departure)
		}
	}

	/** The line itself runs in this timetable, not only others that start with the same number. */
	fun isIn(found: List<Found>) = found.any { ref == null || words(it.line.line) == ref }

	/** A line by number that may only run on other days. */
	val wantsOneLine get() = ref != null

	companion object {
		private const val NEAR = 3000.0
		private const val BOTH_SIDES = 250.0
		private const val MOST = 3
		private const val MOST_OF_KIND = 6

		private val accents = Regex("\\p{M}+")
		private val other = Regex("[^a-z0-9]+")
		private val number = Regex("\\d{1,3}")
		private val station = Regex("^(Station|Gare) ")
		private val fillers = setOf("line", "ligne", "route", "the", "la", "stm")
		private val kinds = mapOf("bus" to "bus", "autobus" to "bus", "metro" to "subway", "subway" to "subway",
			"rem" to "light_rail", "exo" to "train", "train" to "train")
		private val colors = mapOf("green" to "1", "verte" to "1", "vert" to "1", "orange" to "2", "yellow" to "4", "jaune" to "4", "blue" to "5", "bleue" to "5", "bleu" to "5")
		private val directions = mapOf("north" to "nord", "south" to "sud", "east" to "est", "west" to "ouest")

		private fun words(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD).replace(accents, "")
			.lowercase(Locale.ROOT).replace(other, " ").trim()

		/** Null when this does not ask for a line, like an address. */
		fun parse(text: String): LineSearch? {
			var type: String? = null
			var said = false
			val left = ArrayList<String>()
			for (word in words(text).split(" ")) {
				val kind = kinds[word]
				if (kind != null && type == null) type = kind
				else if (word in fillers) said = true
				else if (word.isNotEmpty()) left.add(directions[word] ?: word)
			}
			val first = left.firstOrNull()
			if (first != null && first.matches(number) && (type == null || type == "bus" || type == "subway"))
				return LineSearch(type, first.trimStart('0').ifEmpty { return null }, left.drop(1).joinToString(" "))
			val color = colors[first]
			// "Orange" alone can be anything
			if (color != null && (type == "subway" || type == null && said)) return LineSearch("subway", color, left.drop(1).joinToString(" "))
			// "Métro" alone is a supermarket too
			if (type == "train" || type == "light_rail") return LineSearch(type, null, left.joinToString(" "))
			return if (type == "subway" && said && first == null) LineSearch(type, null, "") else null
		}
	}
}
