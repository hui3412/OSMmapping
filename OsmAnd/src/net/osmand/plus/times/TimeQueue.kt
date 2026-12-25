package net.osmand.plus.times

import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * One trip in one travel mode. The positions are rounded to about ten metres. [variant] holds everything else that
 * changes the answer, such as the settings of the mode or the time to leave.
 */
internal data class TimeKey(val mode: String, val places: List<Int>, val variant: String) {
	companion object {
		fun places(vararg latLon: Double) = latLon.map { (it * 10_000).roundToInt() }
	}
}

/**
 * Keeps travel times, and calculates the missing ones one after the other for whoever is on the screen. Only the [Host]
 * knows how. Use on one thread. No Android here, see tools/local-map/tests/TimeQueueTest.kt.
 */
internal class TimeQueue<W : Any>(private val host: Host<W>) {

	interface Host<W> {
		/** Milliseconds of a clock that only goes forward. */
		fun now(): Long
		/** Calls [run] after this delay, in place of an earlier wish. */
		fun wake(delay: Long)
		fun sleep()
		/** False while something more important is going on. */
		fun mayRun(work: W): Boolean
		/** Starts and answers later with [finished]. False when it is not possible now. */
		fun start(job: Job<W>, ticket: Int): Boolean
		/** True when something else stopped it, so that no answer will come. */
		fun isLost(ticket: Int): Boolean
		fun stop(ticket: Int)
		/** Something has changed: a good moment to free what is no longer needed. */
		fun changed()
	}

	class Job<W>(val key: TimeKey, val work: W)

	private class Saved(val seconds: Int?, val time: Long)
	private class Client<W>(var jobs: List<Job<W>>, var begin: Long, val onTime: (TimeKey, Int?) -> Unit)
	private class Running<W>(val job: Job<W>, val ticket: Int, val since: Long)

	private val saved = LinkedHashMap<TimeKey, Saved>()
	private val clients = LinkedHashMap<Any, Client<W>>()
	private val losses = HashMap<TimeKey, Int>()
	private var running: Running<W>? = null
	private var tickets = 0

	/** The last known time. It may be a few minutes old, but it is better than nothing until the new one is there. */
	fun seconds(key: TimeKey): Int? = saved[key]?.takeIf { host.now() - it.time < SHOWN }?.seconds

	/** False when it should be calculated (again). */
	fun isFresh(key: TimeKey): Boolean {
		val known = saved[key] ?: return false
		return host.now() - known.time < if (known.seconds != null) FRESH else FRESH_UNKNOWN
	}

	/** Remembers a time that was calculated elsewhere. */
	fun put(key: TimeKey, seconds: Int?) {
		saved.remove(key)
		saved[key] = Saved(seconds, host.now())
		if (saved.size > MOST) saved.remove(saved.keys.first())
		losses.remove(key)
	}

	fun any(test: (W) -> Boolean): Boolean = clients.values.any { client -> client.jobs.any { test(it.work) } }

	/**
	 * Replaces the wishes of this client. What is already running goes on when it is still wanted, so this can be called
	 * as often as the screen changes. Work begins after [delay].
	 */
	fun request(client: Any, jobs: List<Job<W>>, delay: Long, onTime: (TimeKey, Int?) -> Unit) {
		val before = clients.remove(client)
		val missing = jobs.filter { !isFresh(it.key) }.distinctBy { it.key }
		if (missing.isNotEmpty()) {
			val known = before?.jobs?.mapTo(HashSet()) { it.key }
			val same = known != null && missing.any { it.key in known }
			clients[client] = Client(missing, if (same) before!!.begin else host.now() + delay, onTime)
		}
		update()
	}

	fun cancel(client: Any) {
		if (clients.remove(client) != null) update()
	}

	/** Call when the [Host.wake] time has come. */
	fun run() {
		val now = host.now()
		running?.let { current ->
			val lost = host.isLost(current.ticket)
			when {
				lost -> {
					running = null
					val times = (losses[current.job.key] ?: 0) + 1
					losses[current.job.key] = times
					if (times >= MOST_LOSSES) answer(current.job.key, null)
				}
				!host.mayRun(current.job.work) -> {
					running = null
					host.stop(current.ticket)
				}
				now - current.since > TOO_LONG -> {
					running = null
					host.stop(current.ticket)
					answer(current.job.key, null)
				}
			}
		}
		next()
	}

	/** The answer to [Host.start]. Null when there is no way. */
	fun finished(ticket: Int, key: TimeKey, seconds: Int?) {
		val current = running?.takeIf { it.ticket == ticket }
		if (current != null) running = null
		// A late answer is still right, but no answer may only mean that it was stopped
		else if (seconds == null) return
		answer(key, seconds)
		if (current != null) next() else update()
	}

	private fun answer(key: TimeKey, seconds: Int?) {
		put(key, seconds)
		val interested = clients.values.filter { client -> client.jobs.any { it.key == key } }
		for (client in interested) client.jobs = client.jobs.filter { it.key != key }
		clients.values.removeAll { it.jobs.isEmpty() }
		for (client in interested) client.onTime(key, seconds)
	}

	/** Stops what nobody waits for any more. */
	private fun update() {
		val current = running
		if (current != null && clients.values.none { client -> client.jobs.any { it.key == current.job.key } }) {
			running = null
			host.stop(current.ticket)
		}
		next()
	}

	private fun next() {
		host.changed()
		if (clients.isEmpty()) return host.sleep()
		if (running != null) return host.wake(CHECK)
		val now = host.now()
		val ready = clients.values.filter { it.begin <= now }
		if (ready.isEmpty()) return host.wake(clients.values.minOf { it.begin } - now)
		// The last one that asked is in front
		for (client in ready.asReversed()) for (job in client.jobs) {
			if (!host.mayRun(job.work)) continue
			val ticket = ++tickets
			if (host.start(job, ticket)) running = Running(job, ticket, now)
			return host.wake(CHECK)
		}
		host.wake(BUSY)
	}

	companion object {
		const val FRESH = 5 * 60_000L
		const val FRESH_UNKNOWN = 2 * 60_000L
		const val SHOWN = 15 * 60_000L
		const val TOO_LONG = 60_000L
		const val CHECK = 300L
		const val BUSY = 700L
		const val MOST_LOSSES = 20
		const val MOST = 200
	}
}

/** Keeps the position of the user from giving a new trip with every step. */
internal class SteadyStart(private val near: Double = 150.0) {
	private val known = ArrayList<Pair<Double, Double>>()

	/** A position that was given before and is close by, or this one. */
	fun of(lat: Double, lon: Double): Pair<Double, Double> {
		val same = known.filter { distance(it, lat, lon) < near }.minByOrNull { distance(it, lat, lon) }
		if (same != null) return same
		if (known.size == MOST) known.removeAt(0)
		return (lat to lon).also { known.add(it) }
	}

	private fun distance(a: Pair<Double, Double>, lat: Double, lon: Double): Double {
		val x = (a.second - lon) * cos(Math.toRadians(lat))
		val y = a.first - lat
		return sqrt(x * x + y * y) * 111_200
	}

	private companion object {
		const val MOST = 10
	}
}
