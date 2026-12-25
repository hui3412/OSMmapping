import net.osmand.plus.stm.*
import java.io.File
import java.io.FileInputStream
import java.time.LocalDate
import java.util.Random

/**
 * The warning about a change that is easily missed, with the real timetables. Compile together with the classes of stm/ that
 * have no Android, then run TightTransferTestKt OsmAnd/assets. It fails with an exception.
 */
private const val HOUR = 3600
private const val WALK = 4.7 / 3.6
private const val BUFFER = 120

private fun legs(ride: StmRouter.Ride?) = generateSequence(ride) { it.next }.toList()

fun main(args: Array<String>) {
	check(TightTransfer.isRisky(120, 36000, null) && TightTransfer.isRisky(179, 36000, 36000 + 1200))
	check(!TightTransfer.isRisky(120, 36000, 36000 + 1199) && !TightTransfer.isRisky(180, 36000, null))

	val day = LocalDate.of(2027, 1, 13)
	val timetable = StmRouter(WALK, BUFFER, 20)
	for ((file, agency) in listOf("stm" to "STM", "rem" to "REM", "exo" to "exo")) timetable.load(FileInputStream(File(args[0], "$file.bin")), day, agency)
	val random = Random(11)
	fun place() = StmRouter.Point(45.44 + random.nextDouble() * 0.16, -73.75 + random.nextDouble() * 0.2)
	val other = StmRouter(WALK, BUFFER, 5)
	other.share(StmRouter().also { copy ->
		copy.stops = Array(timetable.stops.size) { i -> timetable.stops[i].let { StmRouter.Stop(it.name, it.point, it.rail) } }
		for (one in timetable.trips) copy.trips.add(StmRouter.Trip(one.pattern, one.times, one.estimated))
	})
	var trips = 0
	var changes = 0
	var risky = 0
	var warned = 0
	var exact = 0
	var planning = 0L
	var asking = 0L
	var slowest = 0L
	val examples = ArrayList<String>()
	val costs = ArrayList<Pair<Int, Int>>()
	val avoid = AvoidedRides.read("24,161")
	for (hour in listOf(8, 12, 17, 20, 22)) for (round in 0 until 8) {
		val from = place()
		val to = place()
		val planner = StmRouter(WALK, BUFFER, 20)
		planner.share(timetable)
		planner.avoid = if (round % 3 == 0) avoid else null
		val begin = System.nanoTime()
		val options = planner.plan(from, to, hour * HOUR, round % 4 == 3)
		val planned = System.nanoTime()
		planning += planned - begin
		val finder = TightTransfer.Finder(planner, planner.avoid, { planner.stops[it].exit.takeIf { seconds -> seconds <= 900 } }) { stop, each ->
			for ((next, seconds) in planner.stops[stop].links) each(next, seconds)
		}
		val found = ArrayList<Triple<StmRouter.Ride, StmRouter.Ride, TightTransfer>>()
		for (option in options) {
			trips++
			for ((a, b) in legs(option.ride).zipWithNext()) {
				changes++
				val spare = b.board - a.arrival - planner.walk(planner.stops[a.end].point, planner.stops[b.start].point)
				check(spare >= BUFFER)
				val next = planner.nextDeparture(b)?.first
				if (TightTransfer.isRisky(spare, b.board, next)) risky++
				if (spare < 240 && (next == null || next - b.board >= 1200)) {
					costs.add(spare to (finder.missed(b, next)?.let { it.arrive - b.finish } ?: Int.MAX_VALUE))
				}
				val asked = System.nanoTime()
				val tight = finder.find(b, spare, next)
				asking += System.nanoTime() - asked
				if (tight != null) found.add(Triple(a, b, tight))
			}
		}
		slowest = maxOf(slowest, System.nanoTime() - planned)
		for ((_, ride, tight) in found) {
			warned++
			check(tight.text == "Tight transfer · ${tight.spare / 60} min" && tight.spare in BUFFER until 180)
			val missed = tight.missed
			if (missed == null) {
				check(tight.later == null)
				continue
			}
			check(missed.board > ride.board && missed.arrive >= ride.finish + 1800 && tight.arrive == missed.arrive)
			check(planner.avoid?.allows(missed.ride.pattern) != false)
			// The normal planner from that stop a second after the bus has left. It may walk a little further at first
			other.avoid = planner.avoid
			val best = other.plan(planner.stops[ride.start].point, to, ride.board + 1, false).firstOrNull()
			// and may arrive a little later for one change less
			check(best != null && best.ride.finish <= missed.arrive + 600) { "${best?.ride?.finish} ${missed.arrive}" }
			if (best.ride.finish > missed.arrive - 300) exact++
			if (examples.size < 12) examples.add("${ride.trip.pattern.ref} at ${StmBoard.clock(ride.board)}, arrive ${StmBoard.clock(ride.finish)}: ${tight.text}. ${tight.later}")
		}
		timetable.clearPlan()
	}
	println(examples.joinToString("\n"))
	println("$trips trips with $changes changes: $risky looked at, $warned warnings, $exact as fast as the best way from there")
	println("${planning / 1000000} ms to plan, ${asking / 1000000} ms more for the warnings, at most ${slowest / 1000000} ms for one search")
	// Why the limits in TightTransfer are what they are
	for (spare in listOf(150, 180, 240)) println("Less than $spare s to spare, and later by: " + listOf(15, 20, 25, 30, 35, 40).joinToString {
		"$it min %.1f%%".format(100.0 * costs.count { (left, late) -> left < spare && late >= it * 60 } / trips) })
	check(warned > 0 && warned * 20 <= trips) { "$warned of $trips is not rare" }
	check(asking < planning)

	// With a stop on the way, the arrival is the one at the end of the whole trip
	var later = 0
	repeat(25) {
		val stays = intArrayOf(0, 1200, 0)
		val plan = StmTrips(listOf(place(), place(), place()), WALK, BUFFER) { if (it == 0) timetable else throw IllegalArgumentException() }
		for (trip in plan.leaving(intArrayOf(1, 2), stays, 19 * HOUR, 5)) for (step in trip) for ((a, b) in legs(step.ride).zipWithNext()) {
			val end = trip.last().arrive
			check(plan.rest(trip, step, { stays[it] }, step.arrive) == end)
			val spare = b.board - a.arrival - plan.walk(timetable.stops[a.end].point, timetable.stops[b.start].point)
			val tight = plan.finder(step, step === trip.last()).find(b, spare, timetable.nextDeparture(b)?.first, end) { time ->
				plan.rest(trip, step, { stays[it] }, time)
			} ?: continue
			val arrive = tight.arrive ?: continue
			later++
			check(arrive >= end + 1800)
			if (step === trip.last()) check(arrive == tight.missed!!.arrive)
		}
	}
	println("With a stop: $later warnings with an arrival")
	println("All good")
}
