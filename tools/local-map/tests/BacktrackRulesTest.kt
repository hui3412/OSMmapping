import net.osmand.plus.backtrack.*
import net.osmand.plus.backtrack.ParkingDetector.Travel
import java.util.Random
import java.util.TimeZone

/**
 * Checks the rules for parking, stays, the timeline and the export. Run BacktrackRulesTestKt with the app's compiled
 * classes and the Kotlin library on the class path. It fails with an exception.
 */
private const val LAT = 45.5048
private const val LON = -73.5772
private const val T0 = 1_772_380_800_000L // 2026-03-01T16:00:00Z
private const val MIN = 60_000L
private const val NEEDED = 10 * MIN

private val failures = ArrayList<String>()

private fun check(name: String, ok: Boolean, detail: Any? = "") {
	println((if (ok) "ok    " else "FAIL  ") + name + if (ok) "" else ": $detail")
	if (!ok) failures.add("$name: $detail")
}

/** Moves on a flat map in metres and makes a position every [step]. */
private class Trip(val step: Long = 30_000, val withSpeed: Boolean = true, val accuracy: Float = 8f, val noise: Double = 3.0,
	seed: Long = 1) {
	val fixes = ArrayList<Fix>()
	var time = T0
	var x = 0.0
	var y = 0.0
	private val random = Random(seed)

	fun go(seconds: Int, speed: Double, direction: Double = 0.0) = apply {
		repeat((seconds * 1000L / step).toInt()) {
			time += step
			x += speed * step / 1000 * Math.cos(direction)
			y += speed * step / 1000 * Math.sin(direction)
			fix(speed)
		}
	}

	fun stay(seconds: Int) = go(seconds, 0.0)

	fun skip(seconds: Int, dx: Double = 0.0) = apply {
		time += seconds * 1000L
		x += dx
	}

	fun fix(speed: Double = 0.0, accuracy: Float = this.accuracy, dx: Double = 0.0) = apply {
		fixes.add(Fix(time, lat(y + random.nextGaussian() * noise), lon(x + dx + random.nextGaussian() * noise), accuracy,
			if (withSpeed) speed.toFloat() else -1f))
	}

	/** A drive in town: 40 km/h with stops at lights. */
	fun drive(minutes: Int) = apply {
		repeat(minutes) { index ->
			if (index % 3 == 2) go(30, 0.0).go(30, 11.5) else go(60, 11.5)
		}
	}
}

private fun lat(y: Double) = LAT + y / 111_195
private fun lon(x: Double) = LON + x / (111_195 * Math.cos(Math.toRadians(LAT)))

private fun park(trip: Trip, travel: (Fix) -> Travel = { Travel.UNKNOWN }, restart: Boolean = false): List<ParkedCar> {
	var detector = ParkingDetector()
	return trip.fixes.mapNotNull { fix ->
		if (restart) detector = ParkingDetector().also { it.load(detector.save()); it.car = detector.car }
		detector.next(fix, travel(fix))
	}
}

private fun off(car: ParkedCar?, x: Double) = if (car == null) 1e9 else Geo.distance(car.lat, car.lon, lat(0.0), lon(x))

private fun parking() {
	for (speeds in listOf(true, false)) for (step in listOf(10_000L, 30_000L, 60_000L)) {
		val trip = Trip(step, speeds).drive(12)
		val spot = trip.x
		trip.stay(60).go(600, 1.3).stay(1800)
		val found = park(trip)
		check("park and walk, every ${step / 1000} s, speed $speeds", found.size == 1 && off(found[0], spot) < 30,
			found.map { off(it, spot) })
		check("same after restarts", park(trip, restart = true) == found)
	}
	var trip = Trip().drive(10)
	var spot = trip.x
	trip.go(600, 1.3)
	check("walks off at once", park(trip).let { it.size == 1 && off(it[0], spot) < 50 }, park(trip).map { off(it, spot) })

	trip = Trip().drive(5).stay(150).drive(5).stay(210).drive(5)
	check("red lights and short jams", park(trip).isEmpty())
	trip = Trip().drive(5).go(240, 0.6).go(30, 4.0).go(240, 0.6).go(30, 4.0).go(200, 0.4).drive(3)
	check("slow jam with some rolling", park(trip).isEmpty())
	trip = Trip().drive(5).stay(400).drive(2)
	spot = trip.x
	trip.stay(900)
	check("a long jam is corrected at the end", park(trip).let { it.size == 2 && off(it[1], spot) < 30 }, park(trip).size)

	trip = Trip().drive(15).stay(3000)
	check("transit route active", park(trip, { Travel.NOT_CAR }).isEmpty())
	trip = Trip().drive(10)
	val parkedAt = trip.time
	trip.stay(60).go(1200, 1.3)
	check("transit chosen after parking still saves", park(trip, { if (it.time > parkedAt) Travel.NOT_CAR else Travel.UNKNOWN }).size == 1)
	check("e-bike at 30 km/h", park(Trip().go(1200, 8.3).stay(1200)).isEmpty())
	check("bike with one fast hill", park(Trip().go(600, 5.8).go(30, 11.0).go(600, 5.8).stay(1200)).isEmpty())
	check("walking", park(Trip().go(3000, 1.4).stay(1200)).isEmpty())
	check("running", park(Trip().go(1800, 3.3).stay(1200)).isEmpty())
	check("train at 300 km/h", park(Trip().go(1800, 83.0).stay(1200)).isEmpty())
	check("slow drive in car mode", park(Trip().go(300, 7.0).stay(600), { Travel.CAR }).size == 1)

	// Underground garage: nothing until walking out 25 minutes later, 200 m away
	trip = Trip().drive(8)
	spot = trip.x
	trip.skip(1500, 200.0).go(300, 1.3)
	check("garage without GPS", park(trip).let { it.size == 1 && off(it[0], spot) < 30 }, park(trip).map { off(it, spot) })
	// Car left at a metro station, then 6 km under ground
	trip = Trip().drive(8)
	spot = trip.x
	trip.stay(30).go(60, 1.3).skip(900, 6000.0).go(600, 1.3)
	check("park and ride", park(trip).let { it.size == 1 && off(it[0], spot) < 30 }, park(trip).map { off(it, spot) })
	trip = Trip().drive(4).skip(300, 3500.0).drive(4)
	check("long tunnel", park(trip).isEmpty())
	check("bad network positions while still", park(Trip().stay(300).also { t ->
		repeat(60) { t.time += 30_000; t.fix(accuracy = 140f, dx = if (it % 2 == 0) 900.0 else -900.0) }
	}.stay(900)).isEmpty())

	val detector = ParkingDetector()
	trip = Trip().drive(8)
	trip.fixes.forEach { detector.next(it, Travel.UNKNOWN) }
	check("not yet", detector.idle(trip.time + 3 * MIN) == null)
	check("found when looking, without a new position", detector.idle(trip.time + 9 * MIN) != null)
	trip.fixes.forEach { detector.next(Fix(it.time + 86_400_000, it.lat, it.lon, it.accuracy, it.speed), Travel.UNKNOWN) }
	detector.interrupted(trip.time + 86_400_000 + 60 * MIN)
	check("app ended while driving", detector.idle(trip.time + 86_400_000 + 61 * MIN) == null)

	// Moving the car a little: too short for a normal drive, but it starts at the car
	val short = ParkingDetector()
	trip = Trip().drive(8).stay(600)
	trip.fixes.forEach { short.next(it, Travel.UNKNOWN) }
	val moved = Trip(seed = 5)
	moved.time = trip.time
	moved.x = trip.x
	moved.go(90, 8.0)
	val end = moved.x
	moved.stay(600)
	val again = moved.fixes.mapNotNull { short.next(it, Travel.UNKNOWN) }
	check("moving the car around the block", again.size == 1 && off(again[0], end) < 30, again)
}

/** The positions as the app passes them on. */
private fun trusted(trip: Trip) = JumpFilter().let { filter -> trip.fixes.flatMap { filter.next(it) } }

private fun jumps() {
	val drive = Trip().drive(12).stay(600)
	check("a drive passes", trusted(drive).size == drive.fixes.size)
	for (speeds in listOf(true, false)) for (step in listOf(10_000L, 30_000L, 60_000L, 120_000L)) {
		val trip = Trip(step, speeds).stay(600).drive(12).stay(60).go(600, 1.3).stay(600)
		val passed = trusted(trip)
		check("nothing lost, every ${step / 1000} s, speed $speeds", trip.fixes.size - passed.size <= 1, trip.fixes.size - passed.size)
		check("in order", passed.zipWithNext().all { (a, b) -> a.time < b.time })
	}
	// At home beside the car, with a position from a wrong Wi-Fi address now and then
	for (step in listOf(30_000L, 120_000L)) {
		val home = Trip(step, false, 20f).stay(900)
		repeat(6) { home.time += step; home.fix(dx = 2500.0); home.stay(240) }
		home.stay(900)
		val car = ParkedCar(T0, lat(0.0), lon(30.0), false)
		fun find(fixes: List<Fix>) = ParkingDetector().let { it.car = car; fixes.mapNotNull { fix -> it.next(fix, Travel.UNKNOWN) } }
		check("jumps are left out, every ${step / 1000} s", trusted(home).none { Geo.distance(it.lat, it.lon, lat(0.0), lon(0.0)) > 500 })
		check("jumps do not move the car", find(trusted(home)).isEmpty(), "before: ${find(home.fixes).size}")
	}
	val tunnel = Trip().drive(3).skip(60, 700.0).fix(dx = 3000.0).drive(3)
	check("jump in a tunnel", trusted(tunnel).size == tunnel.fixes.size - 1, "${tunnel.fixes.size} ${trusted(tunnel).size}")
	val coarse = Trip().stay(300).fix(accuracy = 900f, dx = 5000.0).stay(300)
	check("imprecise ones pass", trusted(coarse).size == coarse.fixes.size)
	val clock = Trip().stay(300).also { it.time -= 3_600_000 }.stay(300)
	check("clock set back", trusted(clock).size == clock.fixes.size)
}

private fun transit() {
	fun find(trip: Trip, travel: (Fix) -> Travel = { Travel.UNKNOWN }, prepare: (ParkingDetector) -> Unit = {}): List<ParkedCar> {
		var detector = ParkingDetector().also(prepare)
		return trip.fixes.mapNotNull { fix ->
			detector = ParkingDetector().also { it.load(detector.save()); it.car = detector.car }
			detector.next(fix, travel(fix))
		}
	}
	// The user says where the car is, walks to a stop and takes a bus on a fast road
	val bus = Trip().stay(300).go(900, 1.3).stay(240).drive(15).stay(1200)
	val spot = ParkedCar(T0, lat(0.0), lon(0.0), true)
	check("bus while the car is parked", find(bus) { it.set(spot) }.isEmpty())
	check("without a car it counts", find(bus).size == 1)
	check("driving mode still counts", find(bus, { Travel.CAR }) { it.set(spot) }.size == 1)
	check("a day later it counts", find(bus) { it.set(spot.copy(time = T0 - 86_400_000)) }.size == 1)
	check("after a time without recording it counts", find(bus) { it.set(spot); it.next(Fix(T0 - 60 * MIN, LAT, LON, 8f), Travel.UNKNOWN)
		it.interrupted(T0) }.size == 1)
	check("the car itself still counts", find(Trip().stay(300).drive(10).stay(900)) { it.set(spot) }.size == 1)
	// Parked near a metro station, waited there, came out far away and walked on
	val metro = Trip().stay(900).go(60, 1.3).stay(400).skip(1200, 9000.0).go(1200, 1.3)
	check("metro from the car", find(metro) { it.car = spot }.isEmpty())
	val old = ParkingDetector().also { it.load(";;;0;0;false;false") }
	check("state of an older version", old.next(Fix(T0, LAT, LON, 8f), Travel.UNKNOWN) == null)
}

private fun stays(trip: Trip, needed: Long = NEEDED, restart: Boolean = false, change: (StayDetector, Fix) -> Unit = { _, _ -> }):
	List<Stay> {
	var detector = StayDetector()
	// As the database does: a stay with the same arrival replaces the older one
	val saved = java.util.TreeMap<Long, Stay>()
	for (fix in trip.fixes) {
		if (restart) detector = StayDetector().also { it.load(detector.save()) }
		change(detector, fix)
		for (stay in detector.next(fix, needed)) saved[stay.arrival] = stay
	}
	for (stay in detector.finish(needed)) saved[stay.arrival] = stay
	return saved.values.toList()
}

private fun near(value: Long, expected: Long, slack: Long = MIN) = Math.abs(value - expected) <= slack

private fun visits() {
	val trip = Trip().go(600, 1.3)
	val arrival = trip.time
	trip.stay(3600)
	val departure = trip.time
	trip.go(1200, 1.3).stay(1200)
	val found = stays(trip)
	check("two stays", found.size == 2, found)
	check("times", near(found[0].arrival, arrival, 2 * MIN) && near(found[0].departure, departure, 2 * MIN),
		"${(found[0].arrival - arrival) / 1000} ${(found[0].departure - departure) / 1000}")
	check("same after restarts", stays(trip, restart = true) == found)
	check("needs enough time", stays(Trip().go(600, 1.3).stay(300).go(600, 1.3)).isEmpty())
	check("adjustable time", stays(Trip().go(600, 1.3).stay(300).go(600, 1.3), 3 * MIN).size == 1)
	check("moving all the time", stays(Trip().go(3600, 1.3)).isEmpty() && stays(Trip().drive(60)).isEmpty())

	val jumps = Trip().stay(900).fix(dx = 700.0)
	jumps.stay(900).fix(accuracy = 900f, dx = 5000.0).stay(900)
	check("one wrong position does not end it", stays(jumps).size == 1, stays(jumps).size)
	val twice = Trip().stay(900)
	repeat(2) { twice.time += 30_000; twice.fix(dx = 400.0) }
	twice.stay(1800)
	check("two wrong positions: joined again", stays(twice).size == 1, stays(twice))

	// Three hours inside a building without any position, then out 150 m from the entrance
	val inside = Trip().go(300, 1.3)
	val door = inside.time
	inside.skip(3 * 3600, 150.0).go(600, 1.3)
	val building = stays(inside)
	check("no position indoors", building.size == 1 && near(building[0].arrival, door, 2 * MIN) &&
		near(building[0].departure, door + 180 * MIN, 4 * MIN), building)
	check("metro ride is not a stay", stays(Trip().go(300, 1.3).skip(1500, 9000.0).go(300, 1.3)).isEmpty())
	val ended = Trip().go(300, 1.3)
	val stop = ended.time
	ended.skip(3 * 3600, 4000.0).go(600, 1.3)
	check("recording was off", stays(ended) { detector, fix -> if (fix.time > stop && fix.time < stop + 200 * MIN) detector.interrupted() }
		.isEmpty())
	val night = Trip().stay(1200).skip(10 * 3600).stay(600)
	check("phone off at night, same place", stays(night).size == 1)
	val clock = Trip().stay(1200)
	clock.time -= 3_600_000
	clock.stay(1200)
	check("clock set back", stays(clock).all { it.duration >= 0 })
}

private fun timeline() {
	val trip = Trip().stay(1200).go(1200, 1.3).stay(1200).drive(10).stay(1200)
	val stays = stays(trip)
	val dots = ArrayList<BacktrackDot>()
	for (fix in trip.fixes) if (dots.isEmpty() || Geo.distance(dots.last().lat, dots.last().lon, fix.lat, fix.lon) >= 50)
		dots.add(BacktrackDot(fix.time, fix.lat, fix.lon))
	val items = Timeline.build(stays, dots)
	check("stay, move, stay, move, stay", items.map { it::class.java.simpleName } == listOf("Visit", "Move", "Visit", "Move", "Visit"),
		items.map { it::class.java.simpleName })
	check("distance", Math.abs(Timeline.distance(items) - trip.x) < 200, "${Timeline.distance(items)} ${trip.x}")
	check("in order", items.zipWithNext().all { (a, b) -> a.end <= b.start && a.start <= a.end })
	check("empty day", Timeline.build(emptyList(), emptyList()).isEmpty())
	val gap = Timeline.build(emptyList(), listOf(BacktrackDot(T0, lat(0.0), lon(0.0)), BacktrackDot(T0 + MIN, lat(0.0), lon(300.0)),
		BacktrackDot(T0 + 90 * MIN, lat(0.0), lon(5000.0)), BacktrackDot(T0 + 91 * MIN, lat(0.0), lon(5300.0))))
	check("nothing recorded in between", gap.map { it::class.java.simpleName } == listOf("Move", "Gap", "Move"))

	val library = (0 until 12).map { Stay(T0 + it * 86_400_000L, T0 + it * 86_400_000L + 60 * MIN, lat(it * 3.0), lon(-it * 2.0), false,
		if (it == 5) "McGill library" else null) }
	val home = (0 until 3).map { Stay(T0 + it * 86_400_000L + 1, T0 + it * 86_400_000L + 2, lat(400.0), lon(0.0), false) }
	val places = Timeline.places((library + home).sortedBy { it.arrival })
	check("merged places", places.map { it.visits } == listOf(12, 3) && places[0].name == "McGill library", places.map { it.visits })
	val random = Random(3)
	val many = (0 until 50_000).map { Stay(it.toLong(), it + 1L, lat(random.nextInt(40) * 1000.0 + random.nextGaussian() * 10),
		lon(random.nextInt(40) * 1000.0 + random.nextGaussian() * 10), false) }
	val began = System.nanoTime()
	val merged = Timeline.places(many)
	check("many places", merged.size == 1600 && merged.sumOf { it.visits } == 50_000, merged.size)
	println("      50000 stays in ${(System.nanoTime() - began) / 1_000_000} ms")
}

private class Data(val dots: Int, val stays: List<Stay>, val cars: List<ParkedCar>) : BacktrackSource {
	override fun stays() = stays
	override fun cars() = cars
	override fun dotCount() = dots.toLong()
	override fun dotsAfter(time: Long): List<BacktrackDot> {
		val first = if (time == Long.MIN_VALUE) 0 else ((time - T0) / 30_000 + 1).toInt()
		return (first until minOf(dots, first + 5000)).map { BacktrackDot(T0 + it * 30_000L, 45.5, -73.6) }
	}
}

private fun export() {
	val zone = TimeZone.getTimeZone("America/Toronto")
	val stay = Stay(T0, T0 + 65 * MIN, 45.50481234, -73.5772, true, "Café \"Olimpico\"\n\\")
	val text = StringBuilder()
	// Seven days, over the change to summer time on 8 March 2026
	val done = BacktrackJson(text, zone).write(Data(2 * 60 * 24 * 9, listOf(stay), listOf(ParkedCar(T0, 45.5, -73.6, true))), T0) { true }
	check("finished", done)
	check("local time with offset", "\"arrival\": \"2026-03-01T11:00:00-05:00\"" in text, text.take(900))
	check("name is escaped", "\"Café \\\"Olimpico\\\"\\u000a\\\\\"" in text, text.take(900))
	check("both offsets on the day the clocks change",
		"\"2026-03-08\", \"utc_offset\": \"-05:00\"" in text && "\"2026-03-08\", \"utc_offset\": \"-04:00\"" in text)
	check("all dots", Regex("\\[\"\\d\\d:").findAll(text).count() == 2 * 60 * 24 * 9)
	check("brackets match", text.count { it == '[' } == text.count { it == ']' } && text.count { it == '{' } == text.count { it == '}' })
	java.io.File(System.getProperty("java.io.tmpdir"), "backtrack-test.json").writeText(text.toString())
	restore(text.toString(), stay)
	val empty = StringBuilder()
	check("empty history", BacktrackJson(empty, zone).write(Data(0, emptyList(), emptyList()), T0) { true } && "\"dots_by_day\": [\n]" in empty)
	check("can be stopped", !BacktrackJson(StringBuilder(), zone).write(Data(100_000, emptyList(), emptyList()), T0) { it < 50 })
}

private class Restored : BacktrackReader.Target {
	val stays = ArrayList<Stay>()
	val cars = ArrayList<ParkedCar>()
	val dots = ArrayList<BacktrackDot>()
	override fun add(stay: Stay) { stays.add(stay) }
	override fun add(car: ParkedCar) { cars.add(car) }
	override fun add(dot: BacktrackDot) { dots.add(dot) }
}

/** The exported file, read back. */
private fun restore(text: String, stay: Stay) {
	val back = Restored()
	BacktrackReader(back).read(text.reader().buffered())
	check("stay restored", back.stays == listOf(stay.copy(lat = 45.50481, open = false)), back.stays)
	check("car restored", back.cars == listOf(ParkedCar(T0, 45.5, -73.6, true)), back.cars)
	check("dots restored, also over the change to summer time",
		back.dots == (0 until 2 * 60 * 24 * 9).map { BacktrackDot(T0 + it * 30_000L, 45.5, -73.6) }, back.dots.size)
	fun refused(bad: String) = try {
		BacktrackReader(Restored()).read(bad.reader().buffered())
		false
	} catch (e: java.io.IOException) {
		true
	}
	check("cut off file refused", refused(text.take(text.length / 2)))
	check("last line missing refused", refused(text.trimEnd().dropLast(1)))
	check("other files refused", refused("") && refused("{\n\"type\": \"FeatureCollection\"\n}") && refused("PK\u0003\u0004"))
	check("impossible position refused", refused(text.replace("45.50481", "145.50481")))
	val empty = StringBuilder().also { BacktrackJson(it).write(Data(0, emptyList(), emptyList()), T0) { true } }
	check("empty history read back", !refused(empty.toString()))
}

/** The dots as BacktrackHelper makes them, and what of it the map shows. */
private class Drawn(trip: Trip, held: Boolean = true, limit: Int = 200) {
	val dots = ArrayList<BacktrackDot>()
	private val saved = java.util.TreeMap<Long, Stay>()
	val shown: List<BacktrackDot>
	val places: List<Stay>

	init {
		val detector = StayDetector()
		val filter = JumpFilter()
		var gate = DotGate()
		for (fix in trip.fixes) {
			val done = detector.next(fix, NEEDED)
			for (stay in done) saved[stay.arrival] = stay
			if (held && detector.restingSince.let { it > 0 && fix.time - it >= 3 * MIN }) gate.rest(detector.centerLat, detector.centerLon, fix, limit)
			for (good in filter.next(fix)) for (out in gate.next(good, limit)) {
				if (dots.lastOrNull()?.let { out.distanceTo(it.lat, it.lon) >= maxOf(50.0, out.accuracy.toDouble()) } != false) {
					dots.add(BacktrackDot(out.time, out.lat, out.lon))
				}
			}
		}
		for (stay in detector.finish(NEEDED)) saved[stay.arrival] = stay
		val all = StayDots.of(saved.values.toList()) { from, to -> dots.filter { it.time in from until to } }
		if (!held) dots.removeAll(all.drift(dots, limit).toSet())
		shown = dots.filterNot { all.covers(it) }
		places = all.places(0)
	}
}

/** Indoors: the position wanders up to about 130 m away, for minutes at a time, and says it is quite precise. */
private fun Trip.wander(hours: Int, seed: Long) = apply {
	val random = Random(seed)
	repeat(hours * 6) {
		stay(300 + random.nextInt(300))
		val dx = 60 + random.nextDouble() * 60
		repeat(1 + random.nextInt(6)) { time += step; fix(dx = dx, accuracy = 15f) }
	}
	stay(600)
}

private fun stayDots() {
	for (seed in 1L..20L) {
		val home = Trip().go(900, 1.4).also { it.stay(900) }.wander(8, seed)
		val door = home.x
		fun atHome(dot: BacktrackDot) = Geo.distance(dot.lat, dot.lon, lat(0.0), lon(door)) < 160 && dot.time > T0 + 16 * MIN
		check("no patch at home $seed", Drawn(home).shown.none(::atHome) && Drawn(home).dots.count(::atHome) <= 2, Drawn(home).dots.count(::atHome))
		check("one place $seed", Drawn(home).places.size == 1, Drawn(home).places.size)
		check("an old patch is hidden $seed", Drawn(home, held = false).shown.none(::atHome), Drawn(home, held = false).shown.count(::atHome))
		check("the way home is still there $seed", Drawn(home).shown.count { it.lon < lon(door - 160) } > 10)
	}
	for (speeds in listOf(true, false)) for (speed in listOf(1.3, 5.0, 12.0)) {
		val left = Trip(withSpeed = speeds).stay(3600).go(900, speed)
		val gap = Drawn(left).shown.minOf { Geo.distance(it.lat, it.lon, LAT, LON) }
		check("the way out from the start, $speed m/s, speed $speeds", gap < 110 + 30 * speed, gap)
		check("and all of it", Drawn(left).shown.size >= Drawn(left, held = false).shown.size - 1)
	}
	val block = Trip().stay(3600).go(180, 1.3).go(180, 1.3, Math.PI / 2).go(180, 1.3, Math.PI).go(180, 1.3, -Math.PI / 2).stay(3600)
	val round = Drawn(block)
	check("a walk around large blocks", round.shown.size >= 7 && round.places.size == 1, round.shown.size)
	// The same street, 40 times there and back within a few hours, without a long stop
	val street = Trip().also { trip -> repeat(40) { trip.go(300, 1.4).go(300, 1.4, Math.PI) } }
	val red = Drawn(street)
	val blank = (0..420 step 10).filter { x -> red.shown.none { Geo.distance(it.lat, it.lon, lat(0.0), lon(x.toDouble())) < 50 } }
	check("a street used often stays red, all of it", red.places.isEmpty() && red.shown.size > 250 && blank.isEmpty(), "$blank ${red.shown.size}")
	check("nor at red lights", Drawn(Trip().drive(60)).places.isEmpty())
	val two = Trip().stay(1200).go(600, 1.4).stay(1200).go(600, 1.4, Math.PI).stay(1200)
	check("two places, home once", Drawn(two).places.size == 2, Drawn(two).places.size)
	// Dots of an older version, cleaned up
	for (seconds in listOf(150, 400)) {
		val old = Drawn(Trip().go(900, 1.4).stay(3600).go(seconds, 1.4).go(seconds, 1.4, Math.PI).stay(3600).go(900, 1.4), held = false)
		val home = lon(Trip().go(900, 1.4).x)
		val during = old.shown.filter { it.time in T0 + 20 * MIN..T0 + 100 * MIN }
		check("old dots: out for $seconds s", if (seconds < 200) during.isEmpty() else during.size in 9..15, during.size)
		check("old dots: way there and on", old.shown.count { it.time < T0 + 16 * MIN } >= 12 && old.shown.count { it.time > T0 + 120 * MIN } >= 10,
			old.shown.minOf { Geo.distance(it.lat, it.lon, LAT, home) })
	}
	for (speeds in listOf(true, false)) {
		fun trip() = Trip(withSpeed = speeds).stay(3600)
		fun made(trip: Trip, limit: Int = 200) = Drawn(trip, limit = limit).shown.size
		fun walk(seconds: Int) = trip().go(seconds, 1.2).go(seconds, 1.2, Math.PI).stay(3600)
		check("back within 200 m: nothing, speed $speeds", made(walk(150)) == 0)
		check("farther: the whole way, speed $speeds", made(walk(300)) >= 6, made(walk(300)))
		check("with a smaller limit, speed $speeds", made(walk(150), 100) >= 2, made(walk(150), 100))
		val jump = trip().also { t -> repeat(5) { t.time += 30_000; t.fix(dx = 144.0) } }.stay(3600)
		check("jumped there and back, speed $speeds", made(jump) == 0)
		val arriving = Trip(withSpeed = speeds).stay(3600).go(1200, 1.3).stay(3600)
		val end = lon(arriving.x)
		val last = Drawn(arriving).shown.minOf { Geo.distance(it.lat, it.lon, LAT, end) }
		check("dots up to the new place, speed $speeds", last < 130 && Drawn(arriving).places.size == 2, last)
	}
	check("a slow stroll", Drawn(Trip().go(3600, 0.9)).shown.size > 25, Drawn(Trip().go(3600, 0.9)).shown.size)
	val gate = DotGate().also { it.rest(LAT, LON, Fix(T0, LAT, LON, 8f), 200) }
	check("gate kept over a restart", DotGate().also { it.load(gate.save()) }.next(Fix(T0, LAT, LON, 8f), 200).isEmpty() &&
		DotGate().also { it.load("") }.next(Fix(T0, LAT, LON, 8f), 200).size == 1)
	check("far away after no position for hours", Drawn(Trip().stay(3600).skip(7200, 9000.0).go(600, 1.4)).shown.size >= 9)
}

fun main() {
	stayDots()
	parking()
	jumps()
	transit()
	visits()
	timeline()
	export()
	if (failures.isNotEmpty()) throw AssertionError("Failed: " + failures.joinToString("; "))
	println("All passed")
}
