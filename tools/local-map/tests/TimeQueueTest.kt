import net.osmand.plus.times.SteadyStart
import net.osmand.plus.times.TimeKey
import net.osmand.plus.times.TimeQueue

/**
 * Checks the queue and the cache of the travel times with a clock and a router of its own. Compile together with
 * TimeQueue.kt and run TimeQueueTestKt. It fails with an exception.
 */
private class World : TimeQueue.Host<String> {
	val queue = TimeQueue(this)
	var time = 1_000_000L
	var wakeAt = -1L
	/** Something more important is going on. */
	var busy = false
	val started = ArrayList<String>()
	val stopped = ArrayList<Int>()
	var ticket = 0
	var current: TimeQueue.Job<String>? = null
	var lost = false
	var most = 0
	private var active = 0
	val shown = LinkedHashMap<String, Int?>()

	override fun now() = time
	override fun wake(delay: Long) {
		check(delay >= 0)
		wakeAt = time + delay
	}
	override fun sleep() {
		wakeAt = -1
	}
	override fun mayRun(work: String) = !busy
	override fun start(job: TimeQueue.Job<String>, ticket: Int): Boolean {
		check(!busy)
		started.add(job.work)
		this.ticket = ticket
		current = job
		lost = false
		active++
		most = maxOf(most, active)
		return true
	}
	override fun isLost(ticket: Int) = lost.also { if (it) active-- }
	override fun stop(ticket: Int) {
		stopped.add(ticket)
		active--
	}
	override fun changed() = Unit

	fun pass(ms: Long) {
		val end = time + ms
		while (wakeAt in 0..end) {
			time = maxOf(time, wakeAt)
			wakeAt = -1
			queue.run()
		}
		time = end
	}
	fun answer(seconds: Int?) {
		active--
		queue.finished(ticket, current!!.key, seconds)
	}
	fun ask(client: Any, vararg names: String, delay: Long = 400) =
		queue.request(client, names.map { TimeQueue.Job(key(it), it) }, delay) { key, seconds -> shown[key.mode] = seconds }
}

private fun key(name: String) = TimeKey(name, TimeKey.places(45.5, -73.6), "")

fun main() {
	// One after the other, in order, after the delay
	World().run {
		ask("route", "car", "bus", "walk")
		pass(300)
		check(started.isEmpty())
		pass(200)
		check(started == listOf("car"))
		answer(600)
		check(started == listOf("car", "bus") && shown == mapOf<String, Int?>("car" to 600))
		answer(null)
		answer(1800)
		check(shown == mapOf("car" to 600, "bus" to null, "walk" to 1800) && most == 1)
		check(wakeAt == -1L) { "Nothing may run when there is nothing to do" }

		// Everything is known now, also that there is no bus
		ask("route", "car", "bus", "walk")
		pass(10_000)
		check(started.size == 3 && wakeAt == -1L)
		pass(TimeQueue.FRESH_UNKNOWN)
		ask("route", "car", "bus", "walk")
		pass(1000)
		check(started.last() == "bus" && started.size == 4)
		answer(1200)
		// Old times stay until the new one is there
		pass(TimeQueue.FRESH + 1)
		check(queue.seconds(key("car")) == 600 && !queue.isFresh(key("car")))
		pass(TimeQueue.SHOWN)
		check(queue.seconds(key("car")) == null)
	}
	// The screen changes often: what runs goes on, and the wait does not start again
	World().run {
		ask("route", "car", "bus")
		pass(300)
		ask("route", "car", "bus")
		pass(150)
		check(started == listOf("car"))
		ask("route", "car", "bus", "walk")
		check(stopped.isEmpty() && started.size == 1)
		// Another destination or a selected mode
		ask("route", "bus", "walk")
		check(stopped.size == 1 && stopped[0] == ticket - 1 && started.last() == "bus")
		queue.cancel("route")
		check(stopped.size == 2 && wakeAt == -1L)
		pass(60_000)
		check(started.size == 2)
	}
	// The real route goes first, and what it stopped is tried again
	World().run {
		busy = true
		ask("route", "car", "bus")
		pass(5000)
		check(started.isEmpty())
		busy = false
		pass(1000)
		check(started == listOf("car"))
		lost = true
		busy = true
		pass(5000)
		check(started.size == 1 && stopped.isEmpty())
		busy = false
		pass(1000)
		check(started == listOf("car", "car"))
		// A timetable is not stopped by the real route itself
		busy = true
		pass(1000)
		check(stopped == listOf(ticket))
		// It was just ready: the answer counts, but no answer does not
		queue.finished(ticket, key("car"), null)
		check(shown.isEmpty())
		queue.finished(ticket, key("car"), 700)
		check(shown == mapOf<String, Int?>("car" to 700))
		busy = false
		pass(1000)
		check(started.last() == "bus")
	}
	// Never for ever
	World().run {
		ask("route", "walk", "bus")
		pass(TimeQueue.TOO_LONG + 2000)
		check(stopped.size == 1 && shown == mapOf<String, Int?>("walk" to null) && started.last() == "bus")
		repeat(TimeQueue.MOST_LOSSES) {
			lost = true
			pass(TimeQueue.CHECK)
		}
		check(shown.containsKey("bus") && wakeAt == -1L)
	}
	// Two screens: the last one first, and one answer is enough for both
	World().run {
		ask("place", "car", "bus")
		ask("menu", "walk", "bus")
		pass(500)
		check(started == listOf("walk"))
		answer(60)
		check(started.last() == "bus")
		answer(120)
		check(started.last() == "car")
		queue.cancel("menu")
		check(stopped.isEmpty())
		answer(180)
		check(started.size == 3 && shown.size == 3 && wakeAt == -1L)
	}
	// The real time of the selected mode is kept
	World().run {
		queue.put(key("car"), 500)
		ask("route", "car", "bus", delay = 0)
		pass(0)
		check(started == listOf("bus") && queue.seconds(key("car")) == 500)
		repeat(TimeQueue.MOST + 50) { queue.put(key("mode $it"), it) }
		check(queue.seconds(key("car")) == null && queue.seconds(key("mode 249")) == 249)
	}
	// Positions
	check(key("car") == TimeKey("car", TimeKey.places(45.500001, -73.600001), "") && key("car") != TimeKey("car", TimeKey.places(45.501, -73.6), ""))
	check(key("car") != TimeKey("car", TimeKey.places(45.5, -73.6), "avoid tolls"))
	val start = SteadyStart()
	val home = start.of(45.5, -73.6)
	check(start.of(45.5009, -73.6) == home && start.of(45.5, -73.6018) == home)
	val next = start.of(45.503, -73.6)
	check(next != home && start.of(45.5029, -73.6) == next && start.of(45.5001, -73.6) == home)
	println("Travel time queue: all checks passed")
}
