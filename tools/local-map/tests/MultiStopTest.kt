import net.osmand.plus.stm.StmRouter
import net.osmand.plus.stm.StmTrips
import net.osmand.plus.stops.StopOrder
import java.io.File
import java.io.FileInputStream
import java.time.LocalDate

/**
 * Plans trips with stops from the real timetables and checks that the legs follow each other in time. Compile together
 * with StmRouter.kt, WeeklyService.kt, StmTrips.kt and StopOrder.kt, then run MultiStopTestKt OsmAnd/assets
 */
private val MCGILL = StmRouter.Point(45.5041, -73.5747)
private val CONCORDIA = StmRouter.Point(45.4972, -73.5790)
private val BERRI = StmRouter.Point(45.5152, -73.5610)
private val ANGRIGNON = StmRouter.Point(45.4462, -73.6035)
private val JEAN_TALON = StmRouter.Point(45.5392, -73.6135)
private val BROSSARD = StmRouter.Point(45.4480, -73.4370)
private val NOWHERE = StmRouter.Point(46.8139, -71.2080)
private const val WALK = 4.7 / 3.6
private const val BUFFER = 120

private lateinit var assets: String
private val today = LocalDate.of(2027, 1, 13)

private fun clock(t: Int) = "%02d:%02d".format(Math.floorMod(t, 86400) / 3600, Math.floorMod(t, 3600) / 60) +
	if (t >= 86400) " (+${t / 86400})" else ""

private fun load(day: LocalDate, router: StmRouter = StmRouter(WALK, BUFFER)): StmRouter {
	val before = System.nanoTime()
	router.load(FileInputStream(File(assets, "stm.bin")), day)
	router.load(FileInputStream(File(assets, "rem.bin")), day, "REM")
	router.load(FileInputStream(File(assets, "exo.bin")), day, "exo")
	println("$day read in ${(System.nanoTime() - before) / 1000000} ms, ${router.trips.size} trips")
	return router
}

private val loaded = HashMap<Int, StmRouter>()
private fun trips(vararg points: StmRouter.Point) = StmTrips(points.toList(), WALK, BUFFER) { day ->
	loaded.getOrPut(day) { load(today.plusDays(day.toLong())) }
}

private fun verify(plan: StmTrips, trip: List<StmTrips.Step>, order: IntArray, stays: IntArray, points: List<StmRouter.Point>) {
	check(trip.map { it.to } == order.toList())
	var from = 0
	var free = trip.first().leave
	for ((i, step) in trip.withIndex()) {
		check(step.from == from && step.leave >= free) { "leg $i leaves at ${clock(step.leave)}, before ${clock(free)}" }
		var ride = step.ride
		if (ride == null) {
			check(step.arrive == step.leave + plan.walk(points[from], points[step.to]))
		} else {
			val stops = plan.router(step.day).stops
			val shift = step.day * StmTrips.DAY
			check(step.leave + plan.access(from, stops[ride.start]) <= ride.board + shift)
			while (true) {
				check(ride!!.board < ride.arrival)
				val next = ride.next ?: break
				check(ride.arrival + plan.walk(stops[ride.end].point, stops[next.start].point) + BUFFER <= next.board) { "missed change" }
				ride = next
			}
			check(ride!!.arrival + shift + plan.exit(stops[ride.end], step.to, i == trip.lastIndex) == step.arrive)
		}
		free = step.arrive + stays[step.to]
		from = step.to
	}
}

private fun show(title: String, plan: StmTrips, trip: List<StmTrips.Step>, names: List<String>) {
	println(title)
	for (step in trip) {
		val lines = generateSequence(step.ride) { it.next }.joinToString(" > ") {
			it.trip.pattern.ref + " " + clock(it.board + step.day * 86400) + " " + plan.router(step.day).stops[it.start].name
		}
		println("   ${clock(step.leave)} ${names[step.from]} -> ${clock(step.arrive)} ${names[step.to]}   ${lines.ifEmpty { "walk" }}")
	}
}

fun main(args: Array<String>) {
	assets = args.firstOrNull() ?: "OsmAnd/assets"
	val points = listOf(MCGILL, CONCORDIA, BERRI)
	val names = listOf("McGill", "Concordia", "Berri-UQAM")
	val order = intArrayOf(1, 2)
	val stays = intArrayOf(0, 7200, 0)
	val plan = trips(*points.toTypedArray())
	loaded[0] = load(today)

	val leaving = plan.leaving(order, stays, 9 * 3600, 20)
	check(leaving.isNotEmpty())
	leaving.forEach { verify(plan, it, order, stays, points) }
	leaving.zipWithNext { a, b -> check(a.first().leave < b.first().leave && a.last().arrive < b.last().arrive) }
	check(leaving.first().first().leave >= 9 * 3600 && leaving.first().last().arrive >= 11 * 3600)
	show("Leave at 9:00, 2 h at Concordia (${leaving.size} trips)", plan, leaving.first(), names)

	val arriving = plan.arriving(order, stays, 18 * 3600, 20)
	check(arriving.isNotEmpty())
	arriving.forEach { verify(plan, it, order, stays, points); check(it.last().arrive <= 18 * 3600) }
	arriving.zipWithNext { a, b -> check(a.first().leave > b.first().leave) }
	// Nothing that leaves later is on time
	val late = checkNotNull(plan.trip(order, stays, arriving.first().first().leave + 1))
	check(late.last().arrive > 18 * 3600)
	show("Arrive by 18:00", plan, arriving.first(), names)

	// Leaving out rides at other times changes nothing
	fun narrow(within: IntRange) = StmTrips(points, WALK, BUFFER, within = within) { day ->
		loaded.getOrPut(day) { load(today.plusDays(day.toLong())) }
	}
	fun times(list: List<List<StmTrips.Step>>) = list.map { trip -> trip.map { it.leave to it.arrive } }
	check(times(narrow(9 * 3600..Int.MAX_VALUE).leaving(order, stays, 9 * 3600, 20)) == times(leaving))
	check(times(narrow(Int.MIN_VALUE..18 * 3600).arriving(order, stays, 18 * 3600, 20)) == times(arriving))

	val daily = plan.shortest(order, stays, 20)
	daily.forEach { verify(plan, it, order, stays, points) }
	fun cost(trip: List<StmTrips.Step>) = trip.last().arrive - trip.first().leave + trip.sumOf { it.trouble }
	daily.zipWithNext { a, b -> check(cost(a) <= cost(b)) }
	show("Best of the day", plan, daily.first(), names)

	// One leg must be the best one of the normal planner
	val far = listOf(MCGILL, ANGRIGNON, JEAN_TALON, BROSSARD)
	val legs = trips(*far.toTypedArray())
	val single = StmRouter(WALK, BUFFER, 20)
	single.share(loaded.getValue(0))
	for (from in far.indices) for (to in far.indices) {
		if (from == to) continue
		for (hour in listOf(6, 9, 13, 17, 22)) {
			val normal = single.plan(far[from], far[to], hour * 3600, false).minByOrNull { it.cost }?.ride?.finish
			val step = checkNotNull(legs.forward(from, to, false, hour * 3600))
			check(step.ride == null || step.arrive == normal) { "$from-$to at $hour: ${step.arrive} is not $normal" }
			val back = checkNotNull(legs.backward(from, to, false, step.arrive))
			check(back.leave >= step.leave && back.arrive <= step.arrive)
		}
	}
	single.clearPlan()
	println("Single legs arrive at the same time as in the normal planner")

	// Past midnight, into the next service day
	val night = checkNotNull(legs.trip(intArrayOf(1, 2, 3), intArrayOf(0, 3600, 6 * 3600, 0), 22 * 3600))
	verify(legs, night, intArrayOf(1, 2, 3), intArrayOf(0, 3600, 6 * 3600, 0), far)
	check(night.last().arrive > 86400 && night.last().day == 1)
	show("Through the night", legs, night, listOf("McGill", "Angrignon", "Jean-Talon", "Brossard"))

	// Every order, with the real timetable
	val times = intArrayOf(0, 1800, 3600, 0)
	for (freeEnd in listOf(false, true)) {
		val solver = StopOrder(4, freeEnd, times)
		val before = System.nanoTime()
		val best = checkNotNull(solver.earliest(8 * 3600) { from, to, last, time ->
			legs.forward(from, to, last, time)?.arrive ?: StopOrder.NEVER
		})
		println("Order ${best.order.toList()} done at ${clock(best.value)}, ${(System.nanoTime() - before) / 1000000} ms")
		val lists = if (freeEnd) listOf(listOf(1, 2, 3), listOf(1, 3, 2), listOf(2, 1, 3), listOf(2, 3, 1), listOf(3, 1, 2), listOf(3, 2, 1))
			else listOf(listOf(1, 2, 3), listOf(2, 1, 3))
		check(best.value == lists.minOf { list ->
			val trip = checkNotNull(legs.trip(list.toIntArray(), times, 8 * 3600))
			trip.last().arrive + if (freeEnd) times[list.last()] else 0
		})
	}

	// By e-bike to the first station: only from the start, and with time to park
	val mixed = StmTrips(far, WALK, BUFFER, 20 / 3.6, WALK, true, false, 120) { day -> loaded.getValue(day) }
	val ebike = checkNotNull(mixed.trip(intArrayOf(1, 2), intArrayOf(0, 600, 0, 0), 9 * 3600))
	verify(mixed, ebike, intArrayOf(1, 2), intArrayOf(0, 600, 0, 0), far)
	val first = checkNotNull(ebike[0].ride)
	val stop = loaded.getValue(0).stops[first.start]
	check(first.board >= ebike[0].leave + Math.ceil(far[0].distance(stop.point) * 1.25 / (20 / 3.6)).toInt() + 120)
	val second = checkNotNull(ebike[1].ride)
	check(far[1].distance(loaded.getValue(0).stops[second.start].point) * 1.25 / WALK <= 900)

	// Out of reach
	val lost = trips(MCGILL, NOWHERE, BERRI)
	check(lost.trip(order, stays, 9 * 3600) == null && lost.missing(order, stays, 9 * 3600) == 1)

	// Arrive by: an easier ride of one leg does not make the legs before it leave much earlier
	val places = listOf(StmRouter.Point(45.53925, -73.62710), StmRouter.Point(45.51167, -73.62387), StmRouter.Point(45.52659, -73.53909),
		StmRouter.Point(45.55630, -73.63072), StmRouter.Point(45.46624, -73.55970))
	val chained = StmTrips(places, WALK, BUFFER, 25 / 3.6, 16 / 3.6, true, true, 300) { day ->
		loaded.getOrPut(day) { load(today.plusDays(day.toLong())) }
	}
	val four = intArrayOf(1, 2, 3, 4)
	val waits = intArrayOf(0, 1800, 0, 7200, 0)
	val by = 11 * 3600 + 49 * 60
	val chosen = chained.arriving(four, waits, by, 1).first()
	val later = checkNotNull(chained.trip(four, waits, chosen.first().leave + 600))
	check(later.last().arrive > by || later.sumOf { it.trouble } - chosen.sumOf { it.trouble } >= later.first().leave - chosen.first().leave) {
		"leaving at ${clock(later.first().leave)} is in time too, not only ${clock(chosen.first().leave)}"
	}

	// The size of the largest exact search
	val random = java.util.Random(5)
	val many = List(10) { StmRouter.Point(45.46 + random.nextDouble() * 0.1, -73.66 + random.nextDouble() * 0.12) }
	val wide = trips(*many.toTypedArray())
	var scans = 0
	wide.onScan = { scans++ }
	val begin = System.nanoTime()
	val solved = checkNotNull(StopOrder(10, true, IntArray(10) { 900 }).earliest(8 * 3600) { from, to, last, time ->
		wide.forward(from, to, last, time)?.arrive ?: StopOrder.NEVER
	})
	check(solved.exact)
	println("8 stops, free end: ${(System.nanoTime() - begin) / 1000000} ms, $scans passes, done at ${clock(solved.value)}")
	println("All good")
}
