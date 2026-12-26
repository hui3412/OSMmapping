package net.osmand.plus.stm

/**
 * What makes one timetable trip better than another. Everything is in seconds: when it arrives, and on top of that
 * something for the trouble of each ride and of walking. The planners look for the lowest cost, so nobody is sent on a
 * bus for one stop to win nothing, while one that saves a walk is welcome. There are no rules against single kinds of
 * odd trips: they simply cost more. Other planners work the same way, OpenTripPlanner calls it generalized cost.
 * No Android here, see tools/local-map/tests/SensibleTripsTest.java.
 */
internal class TripCost(private val eachRide: Int, private val walkPercent: Int) {

	/** For [seconds] on foot, besides the time itself. */
	fun walk(seconds: Int) = seconds * walkPercent / 100

	/** To get off, with [seconds] on foot from there to the next ride or the end. */
	fun ride(seconds: Int) = eachRide + walk(seconds)

	companion object {
		val NORMAL = TripCost(240, 50)
		/** For whoever would rather wait for a bus than walk. */
		val LESS_WALKING = TripCost(180, 100)

		/** How much worse another way there may be to be shown as a choice. */
		private const val CHOICE = 10 * 60
		/** The same for one that is worse in everything: when it leaves and arrives, its rides and its walking. */
		private const val SIMILAR = 2 * 60
		/** Seconds that a trip may cost more for each second that it leaves later. */
		private const val LATER = 1.4
		/** Seconds on foot that are worth another ride to some. */
		private const val WALK_SAVED = 5 * 60
		/** Seconds on foot that nobody notices. */
		private const val SAME_WALK = 60
		/** Of the seconds that a trip leaves later, one in this many counts: time at home is better than a wait on the way. */
		private const val AT_HOME = 20

		/** The cost, and a little less for a trip that leaves later. */
		fun compared(option: StmRouter.Option) = option.cost - option.leave / AT_HOME

		/** The least that a trip arriving after [time] can have there. */
		fun leastAfter(time: Int) = time - time / AT_HOME

		/**
		 * Trips worth showing. A trip is beaten by one that leaves at the same time or later and costs less. It stays as
		 * another choice when the difference is small, but not when it only is another way to a vehicle that the better one
		 * takes too, without fewer rides or much less walking. [walked] gives the seconds on foot, and
		 * [onFoot] is the time to walk all the way. Trips from [latest] on are only there to beat those before.
		 */
		fun sensible(options: Collection<StmRouter.Option>, latest: Int, onFoot: Int?, arrive: (StmRouter.Option) -> Int, walked: (StmRouter.Option) -> Int): List<StmRouter.Option> {
			val result = ArrayList<StmRouter.Option>()
			val known = HashMap<StmRouter.Trip, ArrayList<StmRouter.Option>>()
			var best = Int.MAX_VALUE
			val sorted = options.sortedWith(compareByDescending<StmRouter.Option> { it.leave }.thenBy { it.cost })
			// Leaving later may take longer, the more so the later it is: maybe nothing better goes then
			var before = Double.MAX_VALUE
			val slow = HashSet<StmRouter.Option>()
			for (option in sorted.asReversed()) {
				val value = option.cost - LATER * option.leave
				if (value - CHOICE > before) slow.add(option)
				before = minOf(before, value)
			}
			for (option in sorted) {
				val rides = rides(option)
				val walking = walked(option)
				// A better one also takes one of these vehicles: this is only another way to it
				val same = generateSequence(option.ride) { it.next }.any { ride ->
					known[ride.trip].orEmpty().any { compared(it) <= compared(option) && rides(it) <= rides && walked(it) < walking + WALK_SAVED }
				}
				// Also when it is not shown itself
				for (ride in generateSequence(option.ride) { it.next }) known.getOrPut(ride.trip) { ArrayList() }.add(option)
				if (same || option in slow || compared(option).toLong() - CHOICE > best) continue
				val arrive = arrive(option)
				if (result.any { it.cost + SIMILAR < option.cost && arrive(it) <= arrive && rides(it) <= rides && walked(it) <= walking + SAME_WALK }) continue
				result.add(option)
				best = minOf(best, compared(option))
			}
			val inTime = result.filter { it.leave < latest }.ifEmpty { listOfNotNull(options.filter { it.leave < latest }.minByOrNull { it.cost }) }
			if (onFoot == null) return inTime
			// When walking is better than everything there is still something to show
			return inTime.filter { arrive(it) - it.leave < onFoot }.ifEmpty { listOfNotNull(inTime.minByOrNull { it.cost - it.leave }) }
		}

		private fun rides(option: StmRouter.Option) = generateSequence(option.ride) { it.next }.count()

		/** Trips with clearly less walking than those of [usual] with the same first ride, and not much later. */
		fun easier(options: Collection<StmRouter.Option>, usual: List<StmRouter.Option>, walked: (StmRouter.Option) -> Int): List<StmRouter.Option> {
			val known = usual.associateBy { it.ride.trip }
			return options.filter { option ->
				val other = known[option.ride.trip] ?: return@filter false
				option.ride.finish <= other.ride.finish + CHOICE && walked(option) <= walked(other) - WALK_SAVED
			}
		}
	}
}
