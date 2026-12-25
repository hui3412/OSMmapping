import net.osmand.plus.stm.*
import java.io.File
import java.io.FileInputStream
import java.time.LocalDate

/**
 * Trips without some lines or vehicles, with the real timetables. Compile together with the classes of stm/ that have no
 * Android, then run AvoidedRidesTestKt OsmAnd/assets. It fails with an exception.
 */
private const val HOUR = 3600
private const val WALK = 4.7 / 3.6
private const val BUFFER = 120
private val MCGILL = StmRouter.Point(45.5041, -73.5747)
private val JEAN_TALON = StmRouter.Point(45.5392, -73.6135)
private val ANGRIGNON = StmRouter.Point(45.4462, -73.6035)
private val BROSSARD = StmRouter.Point(45.4480, -73.4370)
private val MONKLAND = StmRouter.Point(45.4730, -73.6240)
private val VAUDREUIL = StmRouter.Point(45.3990, -74.0520)
private val PLACES = listOf(MCGILL, JEAN_TALON, ANGRIGNON, BROSSARD, MONKLAND, VAUDREUIL)

private fun load(assets: String, day: LocalDate, arrive: Boolean = false) = StmRouter(WALK, BUFFER, 20, arriveBy = arrive).also { router ->
	for ((file, agency) in listOf("stm" to "STM", "rem" to "REM", "exo" to "exo")) router.load(FileInputStream(File(assets, "$file.bin")), day, agency)
}

private fun legs(ride: StmRouter.Ride?) = generateSequence(ride) { it.next }
private fun text(ride: StmRouter.Ride?) = legs(ride).joinToString(">") {
	"${it.trip.pattern.agency} ${it.trip.pattern.ref} ${it.trip.pattern.head} ${it.start} ${it.board} ${it.end} ${it.arrival}" }
private fun texts(options: List<StmRouter.Option>) = options.map { "${it.leave} ${it.ride.finish} ${it.otherOptions} ${text(it.ride)}" }
private fun steps(trips: List<List<StmTrips.Step>>) = trips.map { trip -> trip.map { "${it.leave} ${it.arrive} ${text(it.ride)}" } }

private fun saving() {
	check(AvoidedRides.read("") == null && AvoidedRides.read(null) == null && AvoidedRides().save() == "")
	val some = AvoidedRides().withLine("105", true).withLine("24", true).withLine("exo VH", true).withType("subway", true).withLine("1", true)
	check(some.save() == "subway,1,24,105,exo VH") { some.save() }
	check(AvoidedRides.read(some.save()) == some)
	check(some.sortedLines().map { AvoidedRides.name(it) } == listOf("métro 1", "24", "105", "exo VH"))
	check(some.withType("subway", false).withLine("24", false).withLine("1", false).withLine("105", false).withLine("exo VH", false).isEmpty)
}

fun main(args: Array<String>) {
	saving()
	val day = LocalDate.of(2027, 1, 13)
	val timetable = load(args[0], day)
	val before = timetable.trips.toList()
	val choices = listOf("24", "subway", "bus", "light_rail", "train", "1,2", "subway,light_rail,24,105").map { AvoidedRides.read(it)!! }
	fun planner(from: StmRouter, avoid: AvoidedRides?, arrive: Boolean, mixed: Boolean) =
		StmRouter(WALK, BUFFER, 20, if (mixed) 20 / 3.6 else WALK, WALK, arrive, 120).also { it.share(from); it.avoid = avoid }

	// Direct trips. The answer is the same as from a timetable that never had these rides
	var asked = 0
	var changed = 0
	var turn = 0
	val arriving = load(args[0], day, true)
	for (avoid in choices + AvoidedRides(emptySet(), setOf("no such line"))) {
		for (whole in listOf(timetable, arriving)) {
			val arrive = whole === arriving
			val less = StmRouter(WALK, BUFFER, 20).also { small ->
				small.stops = whole.stops
				small.trips.addAll(whole.trips.filter { avoid.allows(it.pattern) })
			}
			for ((from, to) in listOf(MCGILL to JEAN_TALON, MONKLAND to MCGILL, BROSSARD to MCGILL, VAUDREUIL to MCGILL, ANGRIGNON to JEAN_TALON)) {
				for ((time, daily, mixed) in listOf(Triple(9 * HOUR, false, false), Triple(18 * HOUR, false, true), Triple(0, true, false))) {
					if (arrive && daily) continue
					// All of them take many minutes; seven has no factor in common with the lists
					if (turn++ % 7 != 0) continue
					val all = texts(planner(whole, null, arrive, mixed).plan(from, to, time, daily, mixed))
					val found = planner(whole, avoid, arrive, mixed).plan(from, to, time, daily, mixed)
					for (option in found) check(legs(option.ride).all { avoid.allows(it.trip.pattern) }) { "$avoid: ${text(option.ride)}" }
					check(texts(found) == texts(planner(less, null, arrive, mixed).plan(from, to, time, daily, mixed))) { "$avoid at $time" }
					asked++
					if (texts(found) != all) changed++
					if (avoid.lines == setOf("no such line")) check(texts(found) == all)
				}
			}
			whole.clearPlan()
		}
	}
	println("$asked direct searches, $changed with other trips than without the choices")
	check(changed > asked / 4)
	check(timetable.trips.size == before.size && timetable.trips.zip(before).all { (a, b) -> a === b })

	// Trips with stops
	val order = intArrayOf(1, 2)
	val stays = intArrayOf(0, 1800, 0)
	fun trips(avoid: AvoidedRides?, mixed: Boolean = false) = StmTrips(listOf(MONKLAND, MCGILL, JEAN_TALON), WALK, BUFFER,
		if (mixed) 20 / 3.6 else WALK, WALK, mixed, false, 120, avoid = avoid) { if (it == 0) timetable else throw IllegalArgumentException() }
	val plain = trips(null).leaving(order, stays, 9 * HOUR, 10)
	check(steps(plain) == steps(trips(AvoidedRides(emptySet(), setOf("no such line"))).leaving(order, stays, 9 * HOUR, 10)))
	for ((avoid, mixed) in listOf(choices[0] to true, choices[1] to false, choices[2] to false, choices[6] to true)) {
		val planner = trips(avoid, mixed)
		val lists = listOf(planner.leaving(order, stays, 9 * HOUR, 10), planner.arriving(order, stays, 18 * HOUR, 10), planner.shortest(order, stays, 10))
		for (list in lists) for (trip in list) for (step in trip) check(legs(step.ride).all { avoid.allows(it.trip.pattern) }) { "$avoid" }
		check(lists[0].isEmpty() || lists[0].first().last().arrive >= trips(null, mixed).leaving(order, stays, 9 * HOUR, 1).first().last().arrive)
	}

	// Nothing left, and the reason for it
	val nothing = AvoidedRides(AvoidedRides.TYPES.toSet())
	check(planner(timetable, nothing, false, false).plan(MONKLAND, JEAN_TALON, 9 * HOUR, false).isEmpty())
	timetable.clearPlan()
	val none = trips(nothing)
	check(none.leaving(order, stays, 9 * HOUR, 5).isEmpty())
	check(steps(none.withEverything().leaving(order, stays, 9 * HOUR, 10)) == steps(plain))

	// On board of the métro, which stays possible until the user gets off
	val finder = RideFinder(timetable, day)
	val now = 14 * HOUR
	val pattern = timetable.trips.first { it.pattern.type == "subway" && it.pattern.line == "1" && "Angrignon" in it.pattern.head }.pattern
	val next = pattern.path.indices.first { "Peel" in OnBoardRide.stopName(timetable, pattern, it) }
	val ride = checkNotNull(finder.ride(pattern, next, now))
	for (avoid in choices) {
		val board = OnBoardTrips(timetable, ride, listOf(JEAN_TALON), now, BUFFER, 0, false) { points, within ->
			StmTrips(points, WALK, BUFFER, within = within, avoid = avoid) { if (it == 0) timetable else throw IllegalArgumentException() }
		}
		val found = board.plan(intArrayOf(1), intArrayOf(0, 0), 4)
		println("On board of métro 1, ${avoid.save()}: " + found.joinToString { trip -> legs(trip[0].ride).joinToString(">") { it.trip.pattern.ref } })
		check(found.isNotEmpty() && found.all { trip -> legs(trip[0].ride).drop(1).all { avoid.allows(it.trip.pattern) } })
	}

	// Speed, after everything has run often enough
	fun time(avoid: AvoidedRides?): Long = (1..6).minOf {
		val planner = planner(timetable, avoid, false, false)
		val begin = System.nanoTime()
		planner.plan(MONKLAND, JEAN_TALON, 9 * HOUR, false)
		System.nanoTime() - begin
	}
	val normal = time(null)
	val filtered = time(AvoidedRides.read("24"))
	println("One search takes ${normal / 1000} µs, without the 24 ${filtered / 1000} µs, without the bus ${time(AvoidedRides.read("bus")) / 1000} µs")
	check(filtered < normal * 3 / 2)
	println("All good")
}
