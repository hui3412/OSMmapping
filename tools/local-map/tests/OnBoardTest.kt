import net.osmand.plus.stm.*
import java.io.File
import java.io.FileInputStream
import java.time.LocalDate
import java.util.Random
import kotlin.math.abs
import kotlin.math.max

/**
 * "I'm on board" with the real timetables: finds the bus, train or métro from simulated positions, and plans on from
 * between two stops. Compile together with StmRouter.kt, WeeklyService.kt, StmBoard.kt, StmTrips.kt, OnBoardRide.kt,
 * RideFinder.kt, OnBoardTrips.kt and GetOffRules.kt, then run OnBoardTestKt OsmAnd/assets. It fails with an exception.
 */
private const val WALK = 4.7 / 3.6
private const val BUFFER = 120
private val day = LocalDate.of(2027, 1, 13)
private val router = StmRouter(WALK, BUFFER)
private lateinit var finder: RideFinder
private lateinit var assets: String

private fun load(router: StmRouter, day: LocalDate) {
	for ((file, agency) in listOf("stm" to "STM", "rem" to "REM", "exo" to "exo")) router.load(FileInputStream(File(assets, "$file.bin")), day, agency)
}

private fun clock(t: Int) = "%02d:%02d:%02d".format(Math.floorMod(t, 86400) / 3600, Math.floorMod(t, 3600) / 60, Math.floorMod(t, 60))
private fun name(p: StmRouter.Pattern, stop: Int) = OnBoardRide.stopName(router, p, stop)
private fun way(p: StmRouter.Pattern) = p.agency + OnBoardRide.ref(p) + "/" +
	if (p.type == "bus") p.head.substringBefore(' ') else StmBoard.shortHead(p.head)

/** Where a vehicle is at [time] when it is [delay] seconds late, moving evenly between its stops. */
private class Vehicle(val trip: StmRouter.Trip, val delay: Int) {
	val pattern = trip.pattern
	val line = finder.line(pattern)
	val shape = if (pattern.shape.size > 2) (0 until pattern.shape.size / 2).map { StmRouter.Point(pattern.shape[2 * it] / 1e6, pattern.shape[2 * it + 1] / 1e6) }
		else pattern.path.indices.map { router.stops[pattern.stop(it)].point }

	fun next(time: Int) = (1..pattern.path.lastIndex).firstOrNull { trip.times[2 * it] + delay > time } ?: pattern.path.lastIndex
	fun at(time: Int): StmRouter.Point {
		val stop = next(time)
		val leave = trip.times[2 * stop - 1] + delay
		val part = ((time - leave).toDouble() / max(1, trip.times[2 * stop] + delay - leave)).coerceIn(0.0, 1.0)
		var left = line.stopAt[stop - 1] + part * (line.stopAt[stop] - line.stopAt[stop - 1])
		for (i in 1 until shape.size) {
			val size = shape[i - 1].distance(shape[i])
			if (left <= size && size > 0) return StmRouter.Point(shape[i - 1].lat + left / size * (shape[i].lat - shape[i - 1].lat),
				shape[i - 1].lon + left / size * (shape[i].lon - shape[i - 1].lon))
			left -= size
		}
		return shape.last()
	}
}

private fun noisy(p: StmRouter.Point, metres: Double, random: Random) =
	StmRouter.Point(p.lat + random.nextGaussian() * metres / 111200, p.lon + random.nextGaussian() * metres / 78000)

/**
 * Positions of the last seconds, and with [history] a few dots of the minutes before. The error of a phone is mostly the
 * same from one second to the next, with a little jitter.
 */
private fun fixes(vehicle: Vehicle, now: Int, seconds: Int, noise: Double, history: Int, random: Random): List<RideFix> {
	val north = random.nextGaussian() * noise / 111200
	val east = random.nextGaussian() * noise / 78000
	return (now - history until now - seconds step 40).map { RideFix(noisy(vehicle.at(it), noise, random), it, 50f) } +
		(now - seconds..now step 2).map { time ->
			val p = vehicle.at(time)
			RideFix(noisy(StmRouter.Point(p.lat + north, p.lon + east), 3.0, random), time, 15f)
		}
}

private fun show(guesses: List<RideFinder.Guess>) = guesses.joinToString { "${it.ride.ref} toward ${it.ride.head}, " +
	"next ${name(it.ride.pattern, it.ride.next)}, ${it.ride.delay} s late (%.2f)".format(it.score) }

private fun surface(title: String, type: (StmRouter.Pattern) -> Boolean, seconds: Int, history: Int, delays: List<Int>, wanted: Double) {
	val random = Random(7)
	val pool = router.trips.filter { type(it.pattern) && it.times.first() in 6 * 3600..23 * 3600 }
	var first = 0
	var found = 0
	var stops = 0
	var most = 0
	val runs = 400
	val begin = System.nanoTime()
	repeat(runs) {
		val delay = delays[it % delays.size]
		val vehicle = Vehicle(pool[random.nextInt(pool.size)], delay)
		val start = vehicle.trip.times.first() + delay
		val end = vehicle.trip.times.last() + delay
		// Not in the first and last moments, when nothing can be known yet
		val now = start + 90 + random.nextInt(max(1, end - start - 150))
		val guesses = finder.guess(fixes(vehicle, now, seconds, 12.0, minOf(history, now - start), random), now)
		most = max(most, guesses.size)
		val at = guesses.indexOfFirst { guess -> way(guess.ride.pattern) == way(vehicle.pattern) }
		if (at == 0) first++
		if (at in 0..2) {
			found++
			val ride = guesses[at].ride
			if (router.stops[ride.pattern.stop(ride.next)].point.distance(router.stops[vehicle.pattern.stop(vehicle.next(now))].point) < 60) stops++
		}
	}
	println("$title: top 3 %.0f%%, first %.0f%%, right next stop %.0f%% of those, ${(System.nanoTime() - begin) / 1000000 / runs} ms each"
		.format(100.0 * found / runs, 100.0 * first / runs, 100.0 * stops / max(1, found)))
	check(found >= wanted * runs) { "$title: only $found of $runs" }
	// The two directions of a métro line stay together, so it can be one more
	check(most <= 4) { "$most guesses" }
}

private fun plan(ride: OnBoardRide, now: Int, vararg places: StmRouter.Point, stays: IntArray = IntArray(places.size + 1),
	timetable: StmRouter = router): Pair<OnBoardTrips, List<List<StmTrips.Step>>> {
	val board = OnBoardTrips(timetable, ride, places.toList(), now, BUFFER, 0, false) { points, within ->
		StmTrips(points, WALK, BUFFER, within = within) { if (it == 0) timetable else throw IllegalArgumentException() }
	}
	return board to board.plan(IntArray(places.size) { it + 1 }, stays, 4)
}

private fun show(title: String, plans: List<List<StmTrips.Step>>) {
	println(title)
	for (trip in plans) println("   ${clock(trip.first().leave)} -> ${clock(trip.last().arrive)}  " + trip.joinToString(" | ") { step ->
		generateSequence(step.ride) { it.next }.joinToString(" > ") {
			"${OnBoardRide.ref(it.trip.pattern)} ${it.trip.pattern.head} ${clock(it.board)} ${name(it.trip.pattern, it.from)} - ${clock(it.arrival)} ${name(it.trip.pattern, it.to)}"
		}.ifEmpty { "walk" }
	})
}

/** Every plan starts in the vehicle, without a walk, and no change is missed. */
private fun verify(ride: OnBoardRide, now: Int, trip: List<StmTrips.Step>) {
	val first = checkNotNull(trip.first().ride)
	check(trip.first().leave == now)
	check(first.trip.pattern === ride.pattern)
	check(first.from == ride.next || first.from == ride.next - 1 && first.to == ride.next)
	check(first.arrival == ride.arrival(first.to)) { "${first.arrival} is not ${ride.arrival(first.to)}" }
	var free = now
	for (step in trip) {
		check(step.leave >= free)
		for ((a, b) in generateSequence(step.ride) { it.next }.zipWithNext()) {
			check(a.arrival + router.walk(router.stops[a.end].point, router.stops[b.start].point) + BUFFER <= b.board) { "missed change" }
		}
		free = step.arrive
	}
}

private fun metro(line: String, head: String) = router.trips.first {
	it.pattern.type == "subway" && it.pattern.line == line && StmBoard.shortHead(it.pattern.head).startsWith(head) }.pattern
private fun station(p: StmRouter.Pattern, name: String) = p.path.indices.first { name(p, it).contains(name) }

private fun guessing() {
	// The example: line 24, five minutes late
	val random = Random(3)
	val bus = router.trips.filter { it.pattern.agency == "STM" && it.pattern.line == "24" && it.pattern.path.size > 30 && it.times.first() > 9 * 3600 }
	for (head in listOf("Est", "Ouest")) for (delay in listOf(300, -120, 720)) {
		val vehicle = Vehicle(bus.first { it.pattern.head == head }, delay)
		val now = vehicle.trip.times[30] + delay + 25
		val guesses = finder.guess(fixes(vehicle, now, 12, 12.0, 0, random), now)
		println("24 $head, $delay s late: ${show(guesses)}")
		val right = guesses.take(3).firstOrNull { way(it.ride.pattern) == way(vehicle.pattern) }
		check(right != null) { "not found" }
		check(abs(right.ride.next - vehicle.next(now)) <= 1 || right.ride.pattern !== vehicle.pattern)
		check(guesses.none { it.ride.pattern.line == "24" && !it.ride.pattern.head.startsWith(head) }) { "wrong direction" }
	}
	val delays = listOf(300, 0, 120, 600, -120, 840)
	val stm = { p: StmRouter.Pattern -> p.agency == "STM" && p.type == "bus" }
	surface("Bus, 12 s of positions", stm, 12, 0, delays, 0.8)
	surface("Bus, 12 s, always 5 min late", stm, 12, 0, listOf(300), 0.8)
	surface("Bus, 12 s, and backtrack dots", stm, 12, 600, delays, 0.9)
	surface("REM", { it.agency == "REM" }, 12, 0, listOf(0, 60, 180, 300), 0.9)
	surface("exo train", { it.agency == "exo" }, 12, 0, listOf(0, 60, 300, 600), 0.9)

	// Standing still says nothing about the direction, but the way there does
	val still = Vehicle(bus.first { it.pattern.head == "Est" }, 0)
	val stop = still.trip.times[30]
	val here = still.at(stop)
	val waiting = (0..12 step 2).map { RideFix(noisy(here, 6.0, random), stop + it, 15f, 0f) }
	println("24 Est standing: ${show(finder.guess(waiting, stop + 12))}")
	val trace = (stop - 400 until stop step 40).map { RideFix(noisy(still.at(it), 12.0, random), it, 50f) } + waiting
	val known = finder.guess(trace, stop + 12)
	println("   with dots: ${show(known)}")
	check(known.any { way(it.ride.pattern) == way(still.pattern) })

	// Nowhere near a line
	check(finder.guess(listOf(RideFix(StmRouter.Point(46.8, -71.2), 36000, 10f)), 36000).isEmpty())
	check(finder.guess(emptyList(), 36000).isEmpty())
}

private fun metros() {
	val green = metro("1", "Angrignon")
	val mcgill = router.stops[green.stop(station(green, "McGill"))].point
	val entrance = StmRouter.Point(mcgill.lat + 0.0006, mcgill.lon)
	for (minutes in listOf(4, 9, 15)) {
		val now = 14 * 3600 + 1000
		val guesses = finder.guess(listOf(RideFix(entrance, now - minutes * 60, 20f)), now)
		println("Last seen at McGill $minutes min ago: ${show(guesses)}")
		// The REM stops there too
		val metro = guesses.take(2)
		check(guesses.size in 2..3 && metro.all { it.ride.pattern.line == "1" && it.ride.pattern.type == "subway" })
		check(metro.map { it.ride.head }.toSet().size == 2) { "both directions" }
		for (guess in metro) {
			val ride = guess.ride
			val from = station(ride.pattern, "McGill")
			// It cannot be further than a train that left right away
			check(ride.next > from && ride.arrival(ride.next) > now)
			check(ride.trip.times[2 * (ride.next - 1)] - ride.trip.times[2 * from] <= minutes * 60)
		}
	}
	// Every station, both ways. Line 4 is too short: often no train is on its way.
	var all = 0
	for (line in listOf("1", "2", "5")) {
		val pattern = router.trips.filter { it.pattern.type == "subway" && it.pattern.line == line }.maxBy { it.pattern.path.size }.pattern
		// Close to the end of a line there may be no train on its way
		for (stop in minOf(3, pattern.path.lastIndex / 2)..pattern.path.lastIndex - minOf(3, pattern.path.lastIndex / 2)) {
			val now = 17 * 3600 + 37 * stop
			val guesses = finder.guess(listOf(RideFix(router.stops[pattern.stop(stop)].point, now - 200, 25f)), now)
			val heads = guesses.filter { it.ride.pattern.type == "subway" && it.ride.pattern.line == line }.map { it.ride.head }.toSet()
			check(heads.size == 2) { "$line ${name(pattern, stop)}: ${show(guesses)}" }
			check(guesses.size <= 6)
			all++
		}
	}
	println("Both directions at all $all métro stations away from the ends")
	// At the end of a line there is only one way to go
	for (head in listOf("Angrignon", "Honor")) {
		val pattern = metro("1", head)
		val now = 17 * 3600 + 300
		val guesses = finder.guess(listOf(RideFix(router.stops[pattern.stop(pattern.path.lastIndex)].point, now - 900, 25f)), now)
		println("End of the line at ${name(pattern, pattern.path.lastIndex)}: ${show(guesses)}")
		check(guesses.any { it.ride.pattern.line == "1" } && guesses.none { it.ride.pattern.line == "1" && it.ride.head.startsWith(head) })
	}
	val berri = router.stops[green.stop(station(green, "Berri"))].point
	println("Berri: ${show(finder.guess(listOf(RideFix(berri, 50000 - 200, 30f)), 50000))}")
	// A position from Wi-Fi on the way says which direction
	val one = router.trips.first { it.pattern === green && it.times.first() > 10 * 3600 }
	val a = station(green, "Papineau")
	val b = station(green, "Peel")
	val passed = one.times[2 * b]
	val known = finder.guess(listOf(RideFix(router.stops[green.stop(a)].point, one.times[2 * a], 20f),
		RideFix(router.stops[green.stop(b)].point, passed, 80f)), passed + 30)
	println("Seen at Papineau, then Peel: ${show(known)}")
	check(known.first().ride.trip === one && known.size >= 2)
	// After midnight, still on yesterday's timetable
	val late = finder.guess(listOf(RideFix(entrance, 86400 + 600, 20f)), 86400 + 900)
	println("After midnight: ${show(late)}")
	check(late.take(2).map { it.ride.head }.toSet() == setOf("Angrignon", late.first { it.ride.head != "Angrignon" }.ride.head))
	// On the street with a good position and at speed: not the métro
	val car = (0..12 step 2).map { RideFix(StmRouter.Point(mcgill.lat, mcgill.lon + it * 10 / 78000.0), 50000 + it, 10f, 10f, 90f) }
	check(finder.guess(car, 50012).none { it.ride.pattern.type == "subway" })
}

private fun byHand() {
	val now = 14 * 3600
	val lines = finder.lines(now, StmRouter.Point(45.5041, -73.5747))
	println("${lines.size} lines at 14:00, first ${lines.take(8).map { it.ref }}")
	check(lines.first().type == "subway" && lines.map { it.agency + it.ref }.toSet().size == lines.size)
	var none = 0
	var checked = 0
	for (line in lines) for (direction in finder.directions(line, now)) {
		val stops = finder.stops(direction.pattern)
		check(stops.size == direction.pattern.path.size)
		for (next in 1 until stops.size step 5) {
			checked++
			val ride = finder.ride(direction.pattern, next, now)
			if (ride == null) { none++; continue }
			check(ride.arrival(ride.next) > now && ride.departure(ride.next - 1) <= now) { "not between the stops" }
			check(ride.pattern.stop(ride.next) == direction.pattern.stop(next))
		}
	}
	println("By hand: a trip for ${checked - none} of $checked stops")
	val angrignon = finder.directions(lines.first { it.ref == "1" }, now).first { it.head == "Angrignon" }
	val peel = finder.stops(angrignon.pattern).indexOf("Peel")
	val ride = checkNotNull(finder.ride(angrignon.pattern, peel, now))
	check(ride.next == peel && abs(ride.delay) <= 300)
	// Moves on by itself, and ends
	check(checkNotNull(ride.at(ride.arrival(peel) + 1)).next == peel + 1)
	check(ride.at(ride.arrival(ride.lastStop)) == null)
	// A bus in traffic: the position moves the delay
	val bus = Vehicle(router.trips.first { it.pattern.line == "24" && it.pattern.path.size > 30 && it.times.first() > 9 * 3600 }, 400)
	val t = bus.trip.times[24] + 400 + 20
	val corrected = OnBoardRide(bus.trip, 11, 200, day).corrected(bus.line, RideFix(bus.at(t), t, 10f))
	check(abs(corrected.delay - 400) < 40 && corrected.next == bus.next(t)) { "${corrected.delay} s, ${corrected.next}" }
}

private fun planning() {
	val pattern = metro("1", "Angrignon")
	val now = 14 * 3600
	val peel = station(pattern, "Peel")
	// Between McGill and Peel
	val ride = checkNotNull(finder.ride(pattern, peel, now))
	fun at(name: String) = router.stops[pattern.stop(station(pattern, name))].point
	fun beside(p: StmRouter.Point) = StmRouter.Point(p.lat + 0.001, p.lon)

	val (_, ahead) = plan(ride, now, beside(at("Verdun")))
	show("Ahead, to Verdun", ahead)
	ahead.forEach { verify(ride, now, it) }
	val direct = ahead.first().first().ride!!
	check(direct.next == null && name(pattern, direct.to).contains("Verdun"))
	check(ahead.first().last().arrive < ride.arrival(direct.to) + 300) { "stays on without waiting" }

	val (_, behind) = plan(ride, now, beside(at("Frontenac")))
	show("Behind, to Frontenac", behind)
	behind.forEach { verify(ride, now, it) }
	val back = behind.first().first().ride!!
	check(back.to == peel && OnBoardTrips.turnsBack(router, back)) { "gets off at the next stop" }
	check(StmBoard.shortHead(back.next!!.trip.pattern.head).startsWith("Honor"))
	check(!OnBoardTrips.turnsBack(router, direct))

	val (_, change) = plan(ride, now, StmRouter.Point(45.4480, -73.4370))
	show("Another line, to Brossard", change)
	change.forEach { verify(ride, now, it) }

	val (_, stops) = plan(ride, now, beside(at("Atwater")), beside(at("Frontenac")), stays = intArrayOf(0, 1800, 0))
	show("A stop at Atwater for 30 min, then Frontenac", stops)
	stops.forEach { verify(ride, now, it) }
	check(stops.first().size == 2 && stops.first()[1].leave >= stops.first()[0].arrive + 1800)

	check(plan(ride, now, StmRouter.Point(46.8139, -71.2080)).second.isEmpty())

	// A late bus: getting off at every stop is compared, and nothing beats the first plan
	val bus = Vehicle(router.trips.first { it.pattern.line == "24" && it.pattern.head == "Ouest" && it.pattern.path.size > 30 && it.times.first() > 10 * 3600 }, 300)
	val t = bus.trip.times[20] + 300 - 20
	val late = OnBoardRide(bus.trip, 10, 300, day)
	val end = router.stops[bus.pattern.stop(25)].point
	val (_, west) = plan(late, t, beside(end))
	show("24 west, 5 min late", west)
	west.forEach { verify(late, t, it) }
	check(west.first().last().arrive <= late.arrival(25) + 180)
	val start = router.stops[bus.pattern.stop(1)].point
	val begin = System.nanoTime()
	val (_, east) = plan(late, t, beside(start))
	show("24 west, but the place is behind (${(System.nanoTime() - begin) / 1000000} ms)", east)
	east.forEach { verify(late, t, it) }

	// The first way offered costs least, as for trips from a street, see TripCost: no walk to win two minutes
	val random = Random(1)
	val pool = router.trips.filter { it.times.first() in 6 * 3600..23 * 3600 && it.pattern.path.size > 5 }
	repeat(40) {
		val trip = pool[random.nextInt(pool.size)]
		val next = 1 + random.nextInt(trip.pattern.path.size - 2)
		val here = router.stops[trip.pattern.stop(next)].point
		val there = StmRouter.Point(here.lat + (random.nextDouble() - 0.5) * 0.07, here.lon + (random.nextDouble() - 0.5) * 0.09)
		val (_, found) = plan(OnBoardRide(trip, next, 0, day), trip.times[2 * next] - 30, there)
		val costs = found.map { way -> way.last().arrive + way.sumOf { it.trouble } }
		check(costs.isEmpty() || costs.first() == costs.min()) { "not the cheapest first: $costs" }
		check(found.all { way -> way.sumOf { it.trouble } >= 240 }) { "a way without its cost" }
	}

	// Found with yesterday's timetable, planned with the one of the new day
	val night = checkNotNull(finder.ride(pattern, peel, 86400 + 600)).on(day.plusDays(1))
	check(night.arrival(peel) in 600..900)
	val tomorrow = StmRouter(WALK, BUFFER)
	load(tomorrow, day.plusDays(1))
	for (place in listOf("Verdun", "Frontenac")) {
		val (_, home) = plan(night, 600, beside(at(place)), timetable = tomorrow)
		show("After midnight, to $place", home)
		verify(night, 600, home.first())
	}
}

private fun reminder() {
	val start = 1_800_000_000L
	val points = (0..4).map { GetOffRules.Stop("S$it", GetOffRules.Point(45.5 + it * 900 / 111200.0, -73.6)) }
	// The next stop comes in a minute, then one every 90 seconds
	val times = LongArray(5) { start + 60 + it * 90 }
	fun rules(underground: Boolean, stops: List<GetOffRules.Stop> = points, at: LongArray = times, first: GetOffRules.Early? = null) = GetOffRules(
		listOf(GetOffRules.Leg(stops, at, 360, underground, aboard = true)), GetOffRules.Early(GetOffRules.Unit.STOPS, 1), start, first)

	fun wait(rules: GetOffRules) = (start..start + 1500 step 5).firstOrNull { rules.onTime(it) != null }
	val metro = checkNotNull(wait(rules(true))) - start
	println("Reminder in the métro after $metro s, the stop before is reached after 330 s")
	check(metro in 325..370)

	val two = rules(true, first = GetOffRules.Early(GetOffRules.Unit.STOPS, 3))
	val alerts = (start..start + 600 step 5).mapNotNull { t -> two.onTime(t)?.let { it.stopsAhead to t - start } }
	println("Two warnings: $alerts")
	check(alerts.map { it.first } == listOf(3, 0))

	// The next stop is the one to get off: the leg begins at the stop before
	val short = checkNotNull(wait(rules(true, points.take(2), longArrayOf(start - 40, start + 50)))) - start
	println("Get off at the next stop: after $short s")
	check(short <= 10)

	// A bus with positions, coming from before the first stop and slower than planned
	val bus = rules(false)
	var said = -1.0
	for (i in 0..400) {
		val metres = -400 + i * 5 * 5.0
		if (metres > 3600) break
		val fix = GetOffRules.Fix(GetOffRules.Point(45.5 + metres / 111200, -73.6), 10f, 5f, start + i * 5)
		if (bus.onFix(fix) != null && said < 0) said = metres
	}
	println("Reminder in the bus at $said m of 3600")
	check(said in 2700.0..2850.0)
}

fun main(args: Array<String>) {
	assets = args.firstOrNull() ?: "OsmAnd/assets"
	load(router, day)
	finder = RideFinder(router, day)
	guessing()
	metros()
	byHand()
	planning()
	reminder()
	println("All good")
}
