package net.osmand.plus.stm

import java.time.LocalDate

/**
 * All runs of one line on one day, in both directions, taken out of a loaded timetable. It is small and does not keep the
 * timetable, so the next run and the other direction are there at once. No Android here, see
 * tools/local-map/tests/LineRunsTest.kt.
 */
internal class LineRuns private constructor(val day: LocalDate, private val runs: Map<String, List<Run>>, private val stops: Map<Int, Stop>) {

	/** A métro, REM or train line that stops here too. */
	data class Link(val agency: String, val type: String, val ref: String)

	class Stop(val number: Int, val name: String, val point: StmRouter.Point, val links: List<Link>) {
		val shortName = StmBoard.shortName(name)
	}

	class Run(val key: String, val pattern: StmRouter.Pattern, private val times: IntArray, val estimated: Boolean) {
		val last get() = pattern.path.lastIndex
		/** When it leaves, or arrives at the last stop. */
		fun leaves(i: Int) = times[if (i == last) 2 * i else 2 * i + 1]
		fun arrives(i: Int) = times[2 * i]
		fun boards(i: Int) = i < last && pattern.path[i] >= 0
	}

	/** A run at one of its stops. */
	class Call(val run: Run, val position: Int) {
		val time get() = run.leaves(position)
	}

	fun stop(run: Run, position: Int): Stop = stops.getValue(run.pattern.stop(position))
	fun stop(call: Call): Stop = stop(call.run, call.position)

	/** The run that leaves from a stop at this moment. */
	fun find(key: String, stop: Int, time: Int): Call? {
		for (run in runs[key].orEmpty()) for (i in run.pattern.path.indices) {
			if (run.pattern.stop(i) == stop && run.leaves(i) == time) return Call(run, i)
		}
		return null
	}

	/** This and all other runs in the same direction from the same place, in the order of time. */
	fun calls(from: Call): List<Call> {
		val here = stop(from)
		// The platforms of a station share a name
		val same = stops.values.filter { it.shortName == here.shortName && it.point.distance(here.point) < SAME_PLACE }
			.mapTo(HashSet()) { it.number }
		val boards = from.run.boards(from.position)
		return runs.getValue(from.run.key).flatMap { run ->
			if (run === from.run) return@flatMap listOf(from)
			val at = run.pattern.path.indices.filter { run.pattern.stop(it) in same && (!boards || run.boards(it)) }
			val exact = at.firstOrNull { run.pattern.stop(it) == here.number } ?: at.firstOrNull()
			listOfNotNull(exact?.let { Call(run, it) })
		}.sortedBy { it.time }
	}

	/** The next run the other way from the stop closest to this one, or the last one when there is none any more. */
	fun opposite(from: Call): Call? {
		val here = stop(from).point
		val start = stop(from.run, 0).point
		val end = stop(from.run, from.run.last).point
		val others = runs.filterKeys { it != from.run.key }
		fun nearest(pattern: StmRouter.Pattern, point: StmRouter.Point) =
			pattern.path.indices.minBy { stops.getValue(pattern.stop(it)).point.distance(point) }
		val patterns = others.values.flatten().map { it.pattern }.distinct()
		val back = patterns.filter { nearest(it, start) > nearest(it, end) }
			// A line that runs in a circle starts where it ends
			.ifEmpty { if (others.size == 1) patterns else return null }
			.associateWith { nearest(it, here) }
		fun away(pattern: StmRouter.Pattern) = stops.getValue(pattern.stop(back.getValue(pattern))).point.distance(here)
		val closest = back.keys.minOf { away(it) }
		val close = back.filterKeys { away(it) <= closest + SAME_PLACE }
		val calls = others.values.flatten().mapNotNull { run -> close[run.pattern]?.let { Call(run, it) } }
		return calls.filter { it.time >= from.time }.minByOrNull { it.time } ?: calls.maxByOrNull { it.time }
	}

	companion object {
		private const val SAME_PLACE = 250.0
		/** Another name, but right beside the station. */
		private const val BESIDE = 150.0
		private const val STATION = 450.0

		private fun way(key: String) = key.split("/", limit = 3).take(2).joinToString("/")

		/** For [StmRouter.only]: this line, and what can be changed to. */
		fun only(key: String): (StmRouter.Pattern) -> Boolean {
			val way = way(key)
			return { it.type != "bus" || StopMatch.way(it) == way }
		}

		/** The line of this [StmBoard.key]. */
		fun read(board: StmBoard, key: String): LineRuns {
			val way = way(key)
			val all = board.router.stops
			val runs = LinkedHashMap<String, ArrayList<Run>>()
			val rails = LinkedHashSet<StmRouter.Pattern>()
			for (trip in board.router.trips) {
				val pattern = trip.pattern
				if (StopMatch.way(pattern) == way) {
					val name = StmBoard.key(pattern)
					runs.getOrPut(name) { ArrayList() }.add(Run(name, pattern, trip.times, trip.estimated))
				} else if (pattern.type != "bus") rails.add(pattern)
			}
			class Station(val point: StmRouter.Point, val name: String?, val links: LinkedHashSet<Link>)
			val stations = HashMap<Int, Station>()
			for (pattern in rails) for (i in pattern.path.indices) {
				val number = pattern.stop(i)
				stations.getOrPut(number) { Station(all[number].point, StopMatch.station(all[number].name), LinkedHashSet()) }
					.links.add(Link(pattern.agency, pattern.type, if (pattern.agency == "REM") "REM" else pattern.ref))
			}
			val used = runs.values.flatten().map { it.pattern }.distinct().flatMap { pattern -> pattern.path.indices.map { pattern.stop(it) } }.distinct()
			val order = compareBy<Link>({ listOf("subway", "light_rail", "train").indexOf(it.type) }, { it.ref })
			return LineRuns(board.day, runs, used.associateWith { number ->
				val stop = all[number]
				val station = StopMatch.station(stop.name)
				val links = stations.values.filter {
					val away = it.point.distance(stop.point)
					away <= BESIDE || away <= STATION && station != null && it.name == station
				}.flatMap { it.links }.distinct().sortedWith(order)
				Stop(number, stop.name, stop.point, links)
			})
		}
	}
}
