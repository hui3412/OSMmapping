package net.osmand.plus.stops

import java.util.Random

/**
 * Finds the best order to visit places. No Android here, see tools/local-map/tests/StopOrderTest.kt.
 *
 * Place 0 is the start and never moves. The last place is the destination: it stays last unless the end is free.
 * Orders list the places after the start, ending with the last one.
 *
 * Travel times can differ by direction and by time of day. What must hold is that leaving later never means arriving
 * earlier, which is true when waiting is allowed. Then only the earliest arrival at each place matters for every set of
 * places already visited, so trying all sets covers all orders.
 */
class StopOrder(private val places: Int, private val freeEnd: Boolean,
	/** Seconds to stay at each place. */
	private val stays: IntArray = IntArray(places)) {

	/** [value] is the time everything is done, or the latest time to leave when going backwards from the end. */
	class Result(val order: IntArray, val value: Int, val exact: Boolean)

	/** Time of arrival when leaving at [time], or [NEVER]. [last] is true on the way to the end of the trip. */
	fun interface Arrival {
		fun at(from: Int, to: Int, last: Boolean, time: Int): Int
	}

	/** Latest time to leave [from] and still be at [to] by [deadline], or [IMPOSSIBLE]. */
	fun interface Departure {
		fun at(from: Int, to: Int, last: Boolean, deadline: Int): Int
	}

	private val end = places - 1
	/** Places that can come in any order. They are the bits of a set, place 1 being the first bit. */
	private val movable = if (freeEnd) places - 1 else places - 2
	private val stops get() = places - 2
	private val all = (1 shl movable.coerceAtMost(30)) - 1

	init {
		require(places >= 2 && stays.size == places)
	}

	/** Leaves at [start] and finishes as early as possible. Null when no order works. */
	fun earliest(start: Int, mine: IntArray? = null, arrival: Arrival): Result? {
		if (stops > EXACT_STOPS) return search(mine) { order ->
			val done = finish(order, start, arrival)
			if (done == NEVER) null else -done.toLong()
		}?.let { Result(it, finish(it, start, arrival), false) }
		if (movable == 0) return finish(intArrayOf(end), start, arrival).takeIf { it != NEVER }?.let { Result(intArrayOf(end), it, true) }
		// By set of visited places and the place reached last: when everything there is done
		val done = Array(all + 1) { IntArray(movable) { NEVER } }
		val before = Array(all + 1) { IntArray(movable) { -1 } }
		for (k in 0 until movable) {
			done[1 shl k][k] = plus(arrival.at(0, k + 1, freeEnd && movable == 1, start), stays[k + 1])
		}
		for (set in 1..all) for (k in 0 until movable) {
			val time = done[set][k]
			if (time == NEVER) continue
			for (next in 0 until movable) {
				if (set and (1 shl next) != 0) continue
				val wider = set or (1 shl next)
				val value = plus(arrival.at(k + 1, next + 1, freeEnd && wider == all, time), stays[next + 1])
				if (value < done[wider][next]) {
					done[wider][next] = value
					before[wider][next] = k
				}
			}
		}
		var best = NEVER
		var last = -1
		for (k in 0 until movable) {
			val time = done[all][k]
			if (time == NEVER) continue
			val value = if (freeEnd) time else arrival.at(k + 1, end, true, time)
			if (value < best) {
				best = value
				last = k
			}
		}
		if (last < 0) return null
		val order = IntArray(places - 1)
		var at = order.lastIndex
		if (!freeEnd) order[at--] = end
		var set = all
		while (last >= 0) {
			order[at--] = last + 1
			val previous = before[set][last]
			set = set and (1 shl last).inv()
			last = previous
		}
		return Result(order, best, true)
	}

	/** Has everything done by [deadline] and leaves as late as possible. Null when no order works. */
	fun latest(deadline: Int, mine: IntArray? = null, departure: Departure): Result? {
		if (stops > EXACT_STOPS) return search(mine) { order ->
			start(order, deadline, departure).takeIf { it != IMPOSSIBLE }?.toLong()
		}?.let { Result(it, start(it, deadline, departure), false) }
		if (movable == 0) return start(intArrayOf(end), deadline, departure).takeIf { it != IMPOSSIBLE }
			?.let { Result(intArrayOf(end), it, true) }
		// By set of places still to visit and the one that comes first: the latest time to be there
		val by = Array(all + 1) { IntArray(movable) { IMPOSSIBLE } }
		val after = Array(all + 1) { IntArray(movable) { -1 } }
		for (set in 1..all) for (k in 0 until movable) {
			if (set and (1 shl k) == 0) continue
			val rest = set and (1 shl k).inv()
			if (rest == 0) {
				val leave = if (freeEnd) deadline else departure.at(k + 1, end, true, deadline)
				by[set][k] = minus(leave, stays[k + 1])
				continue
			}
			for (next in 0 until movable) {
				if (rest and (1 shl next) == 0 || by[rest][next] == IMPOSSIBLE) continue
				val last = freeEnd && rest == (1 shl next)
				val value = minus(departure.at(k + 1, next + 1, last, by[rest][next]), stays[k + 1])
				if (value > by[set][k]) {
					by[set][k] = value
					after[set][k] = next
				}
			}
		}
		var best = IMPOSSIBLE
		var first = -1
		for (k in 0 until movable) {
			if (by[all][k] == IMPOSSIBLE) continue
			val value = departure.at(0, k + 1, freeEnd && movable == 1, by[all][k])
			if (value > best) {
				best = value
				first = k
			}
		}
		if (first < 0) return null
		val order = IntArray(places - 1)
		if (!freeEnd) order[order.lastIndex] = end
		var at = 0
		var set = all
		while (first >= 0) {
			order[at++] = first + 1
			val next = after[set][first]
			set = set and (1 shl first).inv()
			first = next
		}
		return Result(order, best, true)
	}

	/** The shortest order for travel times that do not depend on the time of day. Stays make no difference then. */
	fun shortest(cost: Array<IntArray>, mine: IntArray? = null): Result? =
		StopOrder(places, freeEnd).earliest(0, mine) { from, to, _, time -> plus(cost[from][to], time) }

	/** When everything is done in this order, or [NEVER]. */
	fun finish(order: IntArray, start: Int, arrival: Arrival): Int {
		var time = start
		var from = 0
		for ((i, to) in order.withIndex()) {
			val last = i == order.lastIndex
			time = arrival.at(from, to, last, time)
			if (time == NEVER) return NEVER
			if (!last || freeEnd) time += stays[to]
			from = to
		}
		return time
	}

	/** The latest time to leave in this order, or [IMPOSSIBLE]. */
	fun start(order: IntArray, deadline: Int, departure: Departure): Int {
		var time = deadline
		for (i in order.indices.reversed()) {
			val last = i == order.lastIndex
			if (!last || freeEnd) time -= stays[order[i]]
			time = departure.at(if (i == 0) 0 else order[i - 1], order[i], last, time)
			if (time == IMPOSSIBLE) return IMPOSSIBLE
		}
		return time
	}

	/** Improves an order step by step: moves one to three places together, also reversed, and swaps two. */
	private fun search(mine: IntArray?, score: (IntArray) -> Long?): IntArray? {
		val length = if (freeEnd) places - 1 else places - 2
		val random = Random(7)
		var best: IntArray? = null
		var bestScore: Long? = null
		fun better(a: Long?, b: Long?) = a != null && (b == null || a > b)
		for (round in 0 until ROUNDS) {
			val known = best
			var order = when {
				round == 0 -> mine ?: IntArray(places - 1) { it + 1 }
				known == null || round % 4 == 1 -> IntArray(places - 1) { it + 1 }.also { list ->
					for (i in length - 1 downTo 1) swap(list, i, random.nextInt(i + 1))
				}
				else -> known.copyOf().also { list -> repeat(3) { swap(list, random.nextInt(length), random.nextInt(length)) } }
			}
			var current = score(order)
			var improved = true
			while (improved) {
				improved = false
				var next = order
				var nextScore = current
				fun consider(candidate: IntArray) {
					val value = score(candidate)
					if (better(value, nextScore)) {
						next = candidate
						nextScore = value
					}
				}
				for (i in 0 until length) {
					if (Thread.currentThread().isInterrupted) throw InterruptedException()
					for (j in i + 1 until length) consider(order.copyOf().also { swap(it, i, j) })
					for (size in 1..3) {
						if (i + size > length) break
						val part = order.copyOfRange(i, i + size)
						val rest = order.filterIndexed { index, _ -> index < i || index >= i + size }
						for (to in 0..length - size) {
							val head = rest.subList(0, to)
							val tail = rest.subList(to, rest.size)
							if (to != i) consider((head + part.asList() + tail).toIntArray())
							if (size > 1) consider((head + part.reversed() + tail).toIntArray())
						}
					}
				}
				if (better(nextScore, current)) {
					order = next
					current = nextScore
					improved = true
				}
			}
			if (better(current, bestScore)) {
				best = order
				bestScore = current
			}
		}
		return best
	}

	private fun swap(list: IntArray, a: Int, b: Int) {
		val value = list[a]
		list[a] = list[b]
		list[b] = value
	}

	companion object {
		const val NEVER = Int.MAX_VALUE
		const val IMPOSSIBLE = Int.MIN_VALUE
		/** Up to this many stops, not counting the destination, every order is covered. */
		const val EXACT_STOPS = 8
		private const val ROUNDS = 16

		private fun plus(time: Int, seconds: Int) = if (time == NEVER || seconds == NEVER) NEVER else time + seconds
		private fun minus(time: Int, seconds: Int) = if (time == IMPOSSIBLE) IMPOSSIBLE else time - seconds

		/** A place no other place leads to, or that leads nowhere although the trip has to go on from there. */
		fun unreachable(cost: Array<IntArray>, freeEnd: Boolean): Int? {
			val end = cost.lastIndex
			return (1..end).firstOrNull { to -> cost.indices.all { it == to || cost[it][to] == NEVER } }
				?: (0..end).firstOrNull { from ->
					(from == 0 || !freeEnd && from != end) && (1..end).all { it == from || cost[from][it] == NEVER }
				}
		}
	}
}
