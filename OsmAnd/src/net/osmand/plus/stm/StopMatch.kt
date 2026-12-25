package net.osmand.plus.stm

import java.text.Normalizer
import java.util.Locale

/**
 * A stop or station as the map knows it. [names] are its possible names, [codes] the numbers on its sign and [refs] the
 * lines that the map has there.
 */
internal data class MapStop(val point: StmRouter.Point, val names: List<String>, val codes: Set<String>, val refs: Set<String>)

/**
 * Finds a stop of the map in the timetable, which has other ids and slightly different names and places. No Android here,
 * see tools/local-map/tests/StopDeparturesTest.kt.
 *
 * [groups] hold the numbers of timetable stops: first the stop itself with the other platform or side of the street, then
 * the rest of its station. With each comes the lines wanted there, or null for all.
 */
internal class StopMatch private constructor(val anchor: Int, val groups: List<List<Pair<Int, Set<String>?>>>) {

	/** The name as streets of a corner, or the name of a station. */
	private class Name(raw: String) {
		private val short = StmBoard.shortName(raw).replace(zone, "")
		private val inside = short.substringAfter("(", "").substringBefore(")")
		private val outside = short.substringBefore("(").trim()
		val plain = words(short)
		/** Each corner as the set of its streets. */
		val corners = listOf(outside, inside).filter { '/' in it }.map { streets(it) }
		/** "Station Honoré-Beaugrand / Terminus Nord" is no corner. */
		private val place = if ('/' in outside && words(outside).startsWith("station ")) outside.substringBefore('/').trim() else outside
		/** "Station Crémazie Nord (Crémazie / Berri)" and "Gare Crémazie" are at the same station. */
		val station = place.takeIf { '/' !in it }?.let { name ->
			val clean = if (inside.isEmpty()) name else name.replace(side, "")
			words(clean).replace(kind, "").ifEmpty { null }
		}
		val saysStation = '/' !in place && marked.containsMatchIn(words(place))

		private fun streets(corner: String) = corner.split('/').map { words(it) }.filter { it.isNotEmpty() }.toSet()
	}

	companion object {
		private const val CODE = 300.0
		private const val CORNER = 150.0
		private const val STATION = 450.0
		private const val BOTH_SIDES = 250.0
		private const val OPPOSITE = 120.0
		private const val HERE = 30.0
		private const val SAME_SPOT = 15.0
		/** More than any distance above added up, for a timetable of only this place. */
		private const val AROUND = 1000.0

		private val zone = Regex(" ?- ?Zone \\w$")
		private val side = Regex(" (Nord|Sud|Est|Ouest)$")
		private val kind = Regex("^((station|gare|metro|terminus|rem|de) )+")
		private val marked = Regex("^(station|gare|metro|terminus|rem) ")
		private val accents = Regex("\\p{M}+")
		private val other = Regex("[^a-z0-9]+")
		private val street = setOf("rue", "avenue", "av", "ave", "boulevard", "boul", "blvd", "chemin", "ch")
		private val short = mapOf("st" to "saint", "ste" to "sainte", "mt" to "mont")

		private fun words(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD).replace(accents, "")
			.lowercase(Locale.ROOT).split(other).filter { it.isNotEmpty() && it !in street }.joinToString(" ") { short[it] ?: it }

		/** One line of one company. */
		fun way(pattern: StmRouter.Pattern) = pattern.agency + "/" + (if (pattern.agency == "REM") "" else pattern.line)

		/** The same for all stops of one station, or null when the [name] is not one of a station. */
		fun station(name: String): String? = Name(name).run { station.takeIf { saysStation } }

		/** The part of the timetable's area where a stop can be. */
		fun covers(lat: Double, lon: Double) = lat in 45.2..45.9 && lon in -74.4..-73.1

		/** For [StmRouter.only]: the lines that stop close to a place. */
		fun around(router: StmRouter, point: StmRouter.Point): (StmRouter.Pattern) -> Boolean {
			var known: Array<StmRouter.Stop>? = null
			var close = BooleanArray(0)
			return { pattern ->
				val stops = router.stops
				if (known !== stops) {
					known = stops
					close = BooleanArray(stops.size) { stops[it].point.distance(point) <= AROUND }
				}
				pattern.path.indices.any { close[pattern.stop(it)] }
			}
		}

		/** [patterns] are the ones that can be boarded at a stop. Null when it is not clear which stop it is. */
		fun find(router: StmRouter, stop: MapStop, patterns: (Int) -> List<StmRouter.Pattern>): StopMatch? {
			val stops = router.stops
			val near = stops.indices.map { it to stops[it].point.distance(stop.point) }.filter { it.second <= STATION }.sortedBy { it.second }
			if (near.isEmpty()) return null
			val names = near.associate { it.first to Name(stops[it.first].name) }
			val asked = stop.names.filter { it.isNotBlank() }.map { Name(it) }

			val byCode = near.firstOrNull { (index, distance) ->
				distance <= CODE && stops[index].name.substringAfter(" · ", "").let { it.isNotEmpty() && it in stop.codes }
			}
			fun line(index: Int) = patterns(index).any { it.line in stop.refs || it.ref in stop.refs }
			fun sameName(index: Int) = asked.any { it.plain == names.getValue(index).plain }
			val byName = byCode ?: near.filter { (index, distance) ->
					distance <= CORNER && asked.any { a -> a.corners.any { it in names.getValue(index).corners } }
				}.let { list ->
					// The stops of both streets of a corner have the same name, only turned around
					list.firstOrNull { line(it.first) } ?: list.firstOrNull { sameName(it.first) && it.second <= list[0].second + SAME_SPOT } ?: list.firstOrNull()
				}
				?: near.firstOrNull { sameName(it.first) }
				?: near.filter { (index, _) ->
					val name = names.getValue(index)
					name.saysStation && asked.any { it.station != null && it.station == name.station }
				}.let { list ->
					// A bus stop can have the name of its station
					list.firstOrNull { (index, distance) -> distance <= HERE && !stops[index].rail && line(index) }
						?: list.firstOrNull { stops[it.first].rail } ?: list.firstOrNull()
				}
			// The same place and the same line, only the name is another
			val found = byName ?: near.firstOrNull { (index, distance) -> distance <= HERE && line(index) } ?: return null

			val anchor = found.first
			val name = names.getValue(anchor)
			val center = stops[anchor].point
			fun within(index: Int, distance: Double) = stops[index].point.distance(center) <= distance
			val station = name.station?.takeIf { name.saysStation }
			val members = near.map { it.first }.filter { station != null && names.getValue(it).let { n -> n.saysStation && n.station == station } }
			val rails = members.filter { stops[it].rail }.map { it to null }
			if (stops[anchor].rail) {
				return StopMatch(anchor, listOf(rails, members.filter { !stops[it].rail }.map { it to null }))
			}
			val own = ArrayList<Pair<Int, Set<String>?>>()
			for ((index, _) in near) if (!stops[index].rail && names.getValue(index).plain == name.plain && within(index, BOTH_SIDES)) own.add(index to null)
			// The stop across the street can have another name
			val here = own.flatMap { patterns(it.first) }
			for ((way, list) in here.groupBy { way(it) }) {
				val direction = list.map { it.head.substringBefore(' ') }.toSet()
				if (direction.size > 1) continue
				val across = near.map { it.first }.filter { index ->
					!stops[index].rail && own.none { it.first == index } && within(index, OPPOSITE) &&
						sameStreet(name, names.getValue(index)) &&
						patterns(index).any { way(it) == way && it.head.substringBefore(' ') !in direction }
				}.minByOrNull { stops[it].point.distance(center) } ?: continue
				own.add(across to setOf(way))
			}
			return StopMatch(anchor, listOf(own, rails))
		}

		private fun sameStreet(a: Name, b: Name) = a.station != null && a.saysStation && b.saysStation && a.station == b.station ||
			a.corners.any { mine -> b.corners.any { theirs -> mine.any { it in theirs } } }
	}
}
