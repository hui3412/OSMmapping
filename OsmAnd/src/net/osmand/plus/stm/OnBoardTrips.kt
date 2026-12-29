package net.osmand.plus.stm

/**
 * Plans on from a vehicle the user is already in. Every later stop is a chance to get off, and from there everything
 * goes as in [StmTrips]. Staying on needs no walk, no wait and no time to change. No Android here, see
 * tools/local-map/tests/OnBoardTest.kt.
 *
 * [now] is on the day of the timetable [router], see [OnBoardRide.on]. [places] are the stops of the trip and the destination.
 */
internal class OnBoardTrips(
	router: StmRouter,
	private val ride: OnBoardRide,
	places: List<StmRouter.Point>,
	private val now: Int,
	private val transferBuffer: Int,
	private val vehicleBuffer: Int,
	private val endVehicle: Boolean,
	create: (List<StmRouter.Point>, IntRange) -> StmTrips
) {
	private val pattern = ride.pattern
	private val exits = (ride.next..ride.lastStop).filter { pattern.drop(it) }
	private val firstExit = places.size + 1
	private val stops = pattern.path.indices.map { router.stops[pattern.stop(it)] }

	/** The places are numbered as usual: 0 is the vehicle, then the stops of the trip. */
	val trips = create(listOf(stops[ride.next].point) + places + exits.map { stops[it].point }, now..Int.MAX_VALUE)

	/** Sensible ways to go on, the best first by [TripCost], as everywhere else. */
	fun plan(order: IntArray, stays: IntArray, limit: Int): List<List<StmTrips.Step>> {
		val found = ArrayList<List<StmTrips.Step>>()
		for (far in listOf(false, true)) {
			for ((number, exit) in exits.withIndex()) {
				for (first in firstSteps(number, exit, order[0], order.size == 1, far)) finish(first, order, stays)?.let { found.add(it) }
			}
			// A long walk only when nothing else goes there
			if (found.isNotEmpty()) break
		}
		val sorted = found.sortedWith(compareBy<List<StmTrips.Step>> { cost(it) }.thenBy { it.last().arrive }
			.thenBy { it.first().ride!!.to })
		val result = ArrayList<List<StmTrips.Step>>()
		for (trip in sorted) {
			if (cost(trip) > cost(sorted.first()) + MUCH_LATER) break
			// Not earlier is only worth it with fewer changes or less walking
			if (result.any { it.last().arrive <= trip.last().arrive && rides(it) <= rides(trip) && walk(it) <= walk(trip) + 300 }) continue
			result.add(trip)
			if (result.size == limit) break
		}
		return result
	}

	private fun firstSteps(number: Int, exit: Int, to: Int, last: Boolean, far: Boolean): List<StmTrips.Step> {
		val off = ride.arrival(exit)
		val result = ArrayList<StmTrips.Step>(2)
		val vehicle = last && endVehicle
		val walk = trips.exit(stops[exit], to, last)
		if (walk <= (if (far) FAR else if (vehicle) VEHICLE else WALK)) {
			result.add(step(exit, to, null, off + walk + if (vehicle) vehicleBuffer else 0, Math.floorDiv(now, StmTrips.DAY),
				TripCost.NORMAL.ride(if (vehicle) 0 else walk)))
		}
		val onward = trips.forward(firstExit + number, to, last, off + transferBuffer)
		if (onward?.ride != null) result.add(step(exit, to, onward.ride, onward.arrive, onward.day, TripCost.NORMAL.ride(0) + onward.trouble))
		return result
	}

	private fun step(exit: Int, to: Int, onward: StmRouter.Ride?, arrive: Int, day: Int, trouble: Int): StmTrips.Step {
		val shift = day * StmTrips.DAY
		val times = IntArray(ride.trip.times.size) { ride.trip.times[it] + ride.delay - shift }
		val late = kotlin.math.abs(ride.delay) >= 60
		val trip = StmRouter.Trip(pattern, times, ride.trip.estimated || late)
		// It begins at the next stop, or at the one before when that is already the place to get off
		val from = if (exit == ride.next) exit - 1 else ride.next
		return StmTrips.Step(0, to, now, arrive, StmRouter.Ride(trip, from, exit, onward, arrive - shift), day, trouble)
	}

	private fun finish(first: StmTrips.Step, order: IntArray, stays: IntArray): List<StmTrips.Step>? {
		val result = arrayListOf(first)
		for (i in 1 until order.size) {
			val from = order[i - 1]
			result.add(trips.forward(from, order[i], i == order.lastIndex, result.last().arrive + stays[from]) ?: return null)
		}
		return result
	}

	private fun cost(trip: List<StmTrips.Step>) = trip.last().arrive + trip.sumOf { it.trouble }

	private fun legs(step: StmTrips.Step) = generateSequence(step.ride) { it.next }
	private fun rides(trip: List<StmTrips.Step>) = trip.sumOf { legs(it).count() }

	/** Seconds on foot or on the own vehicle. */
	private fun walk(trip: List<StmTrips.Step>): Int = trip.sumOf { step ->
		val rides = legs(step).toList()
		if (rides.isEmpty()) return@sumOf step.arrive - step.leave
		val at = trips.router(step.day).stops
		val changes = rides.zipWithNext { a, b -> trips.walk(at[a.end].point, at[b.start].point) }.sum()
		val access = if (step.from == 0) 0 else trips.access(step.from, at[rides.first().start])
		access + changes + trips.exit(at[rides.last().end], step.to, step === trip.last())
	}

	companion object {
		private const val WALK = 1800
		private const val VEHICLE = 1500
		private const val FAR = 3600
		private const val MUCH_LATER = 1200

		/** The second ride goes back where the first one came from, on the same line. */
		fun turnsBack(router: StmRouter, first: StmRouter.Ride): Boolean {
			val onward = first.next ?: return false
			val a = first.trip.pattern
			val b = onward.trip.pattern
			if (a.agency != b.agency || OnBoardRide.ref(a) != OnBoardRide.ref(b)) return false
			val before = router.stops[a.stop(first.to - 1)].point
			val exit = router.stops[first.end].point
			val enter = router.stops[onward.start].point
			val after = router.stops[b.stop(onward.from + 1)].point
			val x = 78000.0 * 78000
			val y = 111200.0 * 111200
			return (exit.lon - before.lon) * (after.lon - enter.lon) * x + (exit.lat - before.lat) * (after.lat - enter.lat) * y < 0
		}
	}
}
