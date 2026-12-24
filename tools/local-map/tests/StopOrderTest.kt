import net.osmand.plus.stops.StopOrder
import java.util.Random

/**
 * Compares the best order with trying every order, for one-way travel times, times that change during the day, and a
 * fixed or free end. Compile together with StopOrder.kt and run StopOrderTestKt. It fails with an exception.
 */
private const val NEVER = StopOrder.NEVER
private const val IMPOSSIBLE = StopOrder.IMPOSSIBLE

private fun orders(places: Int, freeEnd: Boolean): Sequence<IntArray> = sequence {
	val list = IntArray(places - 1) { it + 1 }
	val length = if (freeEnd) places - 1 else places - 2
	suspend fun SequenceScope<IntArray>.permute(at: Int) {
		if (at >= length) {
			yield(list)
			return
		}
		for (i in at until length) {
			list[at] = list[i].also { list[i] = list[at] }
			permute(at + 1)
			list[at] = list[i].also { list[i] = list[at] }
		}
	}
	permute(0)
}

/** Departures every so often, with rides of different length: later never arrives earlier. */
private class Line(random: Random) {
	val every = 60 * (1 + random.nextInt(40))
	val offset = random.nextInt(every)
	val ride = 120 + random.nextInt(3000)
	val closed = random.nextInt(25) == 0
	fun arrival(time: Int) = if (closed) NEVER else offset + Math.floorDiv(time - offset + every - 1, every) * every + ride
	fun departure(deadline: Int) = if (closed) IMPOSSIBLE else offset + Math.floorDiv(deadline - ride - offset, every) * every
}

fun main() {
	val random = Random(42)
	var exact = 0
	var none = 0
	for (round in 0 until 3000) {
		val places = 2 + random.nextInt(6)
		val freeEnd = random.nextBoolean()
		val cost = Array(places) { IntArray(places) { if (random.nextInt(12) == 0) NEVER else 60 + random.nextInt(4000) } }
		val stays = IntArray(places) { random.nextInt(4) * 1800 }
		val solver = StopOrder(places, freeEnd, stays)

		// Times that are the same all day
		val best = orders(places, freeEnd).minOf { order ->
			var from = 0
			var sum = 0L
			for (to in order) {
				sum += if (cost[from][to] == NEVER) 1L shl 40 else cost[from][to].toLong()
				from = to
			}
			sum
		}
		val result = solver.shortest(cost)
		check((result == null) == (best >= 1L shl 40)) { "round $round: reachable" }
		if (result == null) none++ else {
			check(result.exact && result.value.toLong() == best) { "round $round: ${result.value} is not $best" }
			check(result.order.sorted() == (1 until places).toList() && (freeEnd || result.order.last() == places - 1))
		}

		// Timetables, forwards and backwards. Other vehicles run on the last leg.
		val lines = Array(places) { Array(places) { Array(2) { Line(random) } } }
		val arrival = StopOrder.Arrival { from, to, last, time -> lines[from][to][if (last) 1 else 0].arrival(time) }
		val departure = StopOrder.Departure { from, to, last, time -> lines[from][to][if (last) 1 else 0].departure(time) }
		val start = 20000 + random.nextInt(40000)
		val first = orders(places, freeEnd).minOf { solver.finish(it, start, arrival) }
		val forward = solver.earliest(start, null, arrival)
		check((forward?.value ?: NEVER) == first) { "round $round: ${forward?.value} is not $first" }
		if (forward != null) check(solver.finish(forward.order, start, arrival) == first)
		val latest = orders(places, freeEnd).maxOf { solver.start(it, start, departure) }
		val backward = solver.latest(start, null, departure)
		check((backward?.value ?: IMPOSSIBLE) == latest) { "round $round: ${backward?.value} is not $latest" }
		if (backward != null) check(solver.start(backward.order, start, departure) == latest)
		exact++
	}
	println("exact: $exact random problems equal to trying every order, $none of them impossible")

	// The full size: 8 stops and a free end
	val large = Array(10) { IntArray(10) { 60 + random.nextInt(4000) } }
	var before = System.nanoTime()
	val solved = StopOrder(10, true).shortest(large)!!
	println("8 stops, free end: ${(System.nanoTime() - before) / 1000000} ms")
	val all = orders(10, true).minOf { order ->
		var from = 0
		order.sumOf { to -> large[from][to].also { from = to } }
	}
	check(solved.exact && solved.value == all) { "8 stops: ${solved.value} is not $all" }

	// More stops than that: close to the best, never worse than the given order, and not called the best
	var same = 0
	var worst = 0.0
	repeat(20) {
		val cost = Array(11) { IntArray(11) { 300 + random.nextInt(3000) } }
		val mine = IntArray(10) { it + 1 }
		val found = StopOrder(11, false).shortest(cost, mine)!!
		fun length(order: IntArray): Int {
			var from = 0
			return order.sumOf { to -> cost[from][to].also { from = to } }
		}
		val real = orders(11, false).minOf { length(it) }
		check(!found.exact && found.value == length(found.order) && found.value <= length(mine) && found.order.last() == 10)
		if (found.value == real) same++
		worst = maxOf(worst, found.value * 100.0 / real - 100)
	}
	println("9 stops: $same of 20 are the best order, the worst is ${"%.1f".format(worst)} % longer")
	check(worst < 10)
	val many = Array(17) { IntArray(17) { 300 + random.nextInt(3000) } }
	before = System.nanoTime()
	checkNotNull(StopOrder(17, true).shortest(many))
	println("15 stops: ${(System.nanoTime() - before) / 1000000} ms")

	// Names the place that cannot be reached
	val cut = Array(4) { from -> IntArray(4) { to -> if (to == 2 && from != 2) NEVER else 600 } }
	check(StopOrder(4, false).shortest(cut) == null && StopOrder.unreachable(cut, false) == 2)
	check(StopOrder.unreachable(Array(4) { IntArray(4) { 600 } }, true) == null)
	println("All good")
}
