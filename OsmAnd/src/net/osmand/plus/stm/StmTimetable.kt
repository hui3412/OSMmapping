package net.osmand.plus.stm

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import net.osmand.PlatformUtil
import net.osmand.plus.OsmandApplication
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** What is near a place right now. [places] is null when there is no stop around. */
internal class NearbyDepartures(val places: List<StmBoard.Place>?, val now: Int, val day: LocalDate)

/**
 * Keeps today's timetable in memory while a transit profile is on. There is only ever one copy: the nearby departures
 * and the route planner read the same one.
 */
internal object StmTimetable : ComponentCallbacks2 {

	private val log = PlatformUtil.getLog(StmTimetable::class.java)
	private val zone = ZoneId.of("America/Toronto")
	private val worker = Executors.newSingleThreadExecutor { task ->
		Thread({
			Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + 2 * Process.THREAD_PRIORITY_LESS_FAVORABLE)
			task.run()
		}, "Timetable")
	}
	private const val WAIT_AFTER_LOW_MEMORY = 120_000L
	private const val KEEP_AFTER_ASK = 120_000L

	@Volatile private var board: StmBoard? = null
	/** Not before this moment, after memory ran low while the app was in use or a load failed. */
	@Volatile private var pausedUntil = 0L
	/** The last [ask]. A stop can be opened in any profile, and its page asks again for the next stop. */
	@Volatile private var askedAt = -KEEP_AFTER_ASK
	private var request: Future<*>? = null
	private val waiting = ArrayList<(NearbyDepartures?) -> Unit>()
	private var listening = false
	private val loading = ReentrantLock()
	/** For the travel times: [release] waits for [letGo]. */
	private var held = false
	private var releaseLater = false

	fun load(app: OsmandApplication, router: StmRouter, day: LocalDate) {
		router.load(app.assets.open("stm.bin"), day)
		router.load(app.assets.open("rem.bin"), day, "REM")
		router.load(app.assets.open("exo.bin"), day, "exo")
	}

	/** The timetable of this day, if it is in memory. In the background this waits for one that is just being loaded, two do not fit. */
	fun loadedFor(day: LocalDate): StmRouter? {
		if (loading.isLocked && !loading.isHeldByCurrentThread && Looper.myLooper() != Looper.getMainLooper()) {
			loading.lockInterruptibly()
			loading.unlock()
		}
		return board?.takeIf { it.day == day }?.router
	}

	/** Finds departures in the background, loading the timetable first if needed. Answers on the UI thread; null means it failed. */
	@Synchronized
	fun nearby(app: OsmandApplication, lat: Double, lon: Double, answer: (NearbyDepartures?) -> Unit) {
		listen(app)
		// One request at a time is enough, a load can take a few seconds
		waiting.add(answer)
		releaseLater = false
		if (waiting.size > 1) return
		request = worker.submit {
			var result: NearbyDepartures? = null
			try {
				val now = LocalDateTime.now(zone)
				val current = board?.takeIf { it.covers(now) } ?: read(app, now.toLocalDate())
				if (current != null) {
					val seconds = current.seconds(now)
					result = NearbyDepartures(current.nearby(StmRouter.Point(lat, lon), seconds), seconds, current.day)
				}
			} catch (_: InterruptedException) {
				return@submit
			} catch (e: Exception) {
				log.error("Nearby departures", e)
				pausedUntil = SystemClock.elapsedRealtime() + WAIT_AFTER_LOW_MEMORY
			} catch (e: OutOfMemoryError) {
				log.error("Nearby departures: not enough memory", e)
				board = null
				pausedUntil = SystemClock.elapsedRealtime() + WAIT_AFTER_LOW_MEMORY
			}
			val answers = synchronized(this) { waiting.toList().also { waiting.clear() } }
			app.runInUIThread { answers.forEach { it(result) } }
		}
	}

	@Synchronized
	private fun listen(app: OsmandApplication) {
		if (listening) return
		listening = true
		app.registerComponentCallbacks(this)
	}

	/**
	 * Runs [work] with the current timetable and the seconds of its day, in the background. Answers on the UI thread; null
	 * means it failed. Nothing is loaded and there is no answer when it is not [wanted] any more once its turn comes.
	 */
	fun <T : Any> ask(app: OsmandApplication, work: (StmBoard, Int) -> T?, answer: (T?) -> Unit, wanted: () -> Boolean = { true }) {
		listen(app)
		askedAt = SystemClock.elapsedRealtime()
		worker.execute {
			if (!wanted()) return@execute
			var result: T? = null
			try {
				val now = LocalDateTime.now(zone)
				val current = board?.takeIf { it.covers(now) } ?: read(app, now.toLocalDate())
				if (current != null) result = work(current, current.seconds(now))
			} catch (_: InterruptedException) {
			} catch (e: Exception) {
				log.error("Timetable", e)
			} catch (e: OutOfMemoryError) {
				log.error("Timetable: not enough memory", e)
				board = null
				pausedUntil = SystemClock.elapsedRealtime() + WAIT_AFTER_LOW_MEMORY
			}
			app.runInUIThread { answer(result) }
		}
	}

	/**
	 * Like [ask], for another day. Reads only the lines around [near], which is small, and keeps nothing of it.
	 */
	fun <T : Any> askDay(app: OsmandApplication, day: LocalDate, near: StmRouter.Point, work: (StmBoard) -> T?,
		wanted: () -> Boolean, answer: (T?) -> Unit) = askDay(app, day, { StopMatch.around(it, near) }, work, wanted, answer)

	/** Like [ask], for one day. Reads only the lines that [only] keeps when that day is not in memory. */
	fun <T : Any> askDay(app: OsmandApplication, day: LocalDate, only: (StmRouter) -> (StmRouter.Pattern) -> Boolean, work: (StmBoard) -> T?,
		wanted: () -> Boolean, answer: (T?) -> Unit) {
		worker.execute {
			if (!wanted()) return@execute
			var result: T? = null
			try {
				val known = board?.takeIf { it.day == day } ?: run {
					val router = StmRouter()
					router.only = only(router)
					load(app, router, day)
					StmBoard(router, day)
				}
				result = work(known)
			} catch (_: InterruptedException) {
			} catch (e: Exception) {
				log.error("Timetable of $day", e)
			} catch (e: OutOfMemoryError) {
				log.error("Timetable of $day: not enough memory", e)
				board = null
				pausedUntil = SystemClock.elapsedRealtime() + WAIT_AFTER_LOW_MEMORY
			}
			app.runInUIThread { answer(result) }
		}
	}

	private fun read(app: OsmandApplication, day: LocalDate): StmBoard? {
		if (SystemClock.elapsedRealtime() < pausedUntil) return null
		return loading.withLock {
			board = null
			val router = StmRouter()
			load(app, router, day)
			val loaded = StmBoard(router, day)
			if (Thread.currentThread().isInterrupted) throw InterruptedException()
			board = loaded
			loaded
		}
	}

	/** Like [release], for a map without departures. A stop that was just opened keeps the timetable a little longer. */
	fun releaseUnused() {
		if (SystemClock.elapsedRealtime() - askedAt >= KEEP_AFTER_ASK) release()
	}

	/** Frees the memory. It loads again when it is needed. */
	@Synchronized
	fun release() {
		if (held) {
			releaseLater = true
			return
		}
		if (board == null && request == null && !releaseLater) return
		releaseLater = false
		request?.cancel(true)
		request = null
		waiting.clear()
		// After a load that was too late to stop
		worker.execute { board = null }
		board = null
	}

	/**
	 * Runs [work] with the timetable of today, which must only be read, in the background. Keeps it in memory until
	 * [letGo], so that it is loaded once for several trips. Answers on the UI thread, but not after the result was
	 * cancelled; null means it failed.
	 */
	@Synchronized
	fun <T : Any> hold(app: OsmandApplication, work: (StmRouter, LocalDate) -> T?, answer: (T?) -> Unit): Future<*> {
		if (!listening) {
			listening = true
			app.registerComponentCallbacks(this)
		}
		if (!held) {
			held = true
			// Nobody else asked for it
			releaseLater = board == null && waiting.isEmpty()
		}
		return worker.submit {
			var result: T? = null
			try {
				val day = LocalDate.now(zone)
				val current = board?.takeIf { it.day == day } ?: read(app, day)
				if (current != null) result = work(current.router, day)
			} catch (_: InterruptedException) {
				return@submit
			} catch (e: Exception) {
				log.error("Timetable", e)
			} catch (e: OutOfMemoryError) {
				log.error("Timetable: not enough memory", e)
				board = null
				pausedUntil = SystemClock.elapsedRealtime() + WAIT_AFTER_LOW_MEMORY
			}
			app.runInUIThread { answer(result) }
		}
	}

	@Synchronized
	fun letGo() {
		if (!held) return
		held = false
		if (releaseLater) release()
	}

	override fun onTrimMemory(level: Int) {
		// Leaving the app for a moment is no reason to load everything again
		if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) freeMemory()
		// In the background nothing loads it, and it has to be there soon after coming back
		else if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) release()
	}

	@Deprecated("Deprecated in Java")
	override fun onLowMemory() = freeMemory()

	private fun freeMemory() {
		if (board != null) pausedUntil = SystemClock.elapsedRealtime() + WAIT_AFTER_LOW_MEMORY
		synchronized(this) { held = false }
		release()
	}

	override fun onConfigurationChanged(newConfig: Configuration) = Unit
}
