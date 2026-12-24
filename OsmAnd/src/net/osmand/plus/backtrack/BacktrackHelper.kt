package net.osmand.plus.backtrack

import android.content.Intent
import android.location.Location
import android.os.Build
import net.osmand.PlatformUtil
import net.osmand.plus.OsmAndLocationProvider
import net.osmand.plus.OsmandApplication
import net.osmand.shared.gpx.GpxFile
import net.osmand.shared.gpx.primitives.Track
import net.osmand.shared.gpx.primitives.TrkSegment
import net.osmand.shared.gpx.primitives.WptPt
import net.osmand.util.MapUtils
import java.util.concurrent.Executors

/** The general backtrack: keeps the dots, and starts or stops the service that records them. */
class BacktrackHelper private constructor(private val app: OsmandApplication) {

	private val settings = app.settings
	private val store = BacktrackStore(app)
	private val worker = Executors.newSingleThreadExecutor()

	/** Dots to show, oldest first. Replaced as a whole, so it can be read from any thread. */
	@Volatile
	var dots: List<BacktrackDot> = emptyList()
		private set

	@Volatile
	private var last: BacktrackDot? = null

	init {
		reload()
	}

	fun reload() {
		worker.execute {
			val keep = settings.BACKTRACK_KEEP_DAYS.get()
			val now = System.currentTimeMillis()
			if (keep > 0) store.deleteBefore(now - keep * DAY)
			val all = store.since(0)
			last = all.lastOrNull()
			val show = settings.BACKTRACK_SHOW_DAYS.get()
			dots = if (show > 0) all.filter { it.time >= now - show * DAY } else all
			app.osmandMap.refreshMap()
		}
	}

	fun onLocation(location: Location) {
		if (location.hasAccuracy() && location.accuracy > MAX_ERROR) return
		worker.execute {
			val dot = BacktrackDot(System.currentTimeMillis(), location.latitude, location.longitude)
			val previous = last
			val apart = previous?.let { MapUtils.getDistance(it.lat, it.lon, dot.lat, dot.lon) } ?: Double.MAX_VALUE
			// An imprecise fix must not look like a move
			val needed = maxOf(settings.BACKTRACK_DISTANCE.get().toDouble(), location.accuracy.toDouble())
			if (apart >= needed) {
				store.add(dot)
				last = dot
				dots = dots + dot
				app.osmandMap.refreshMap()
			}
		}
	}

	/** Call when the app comes to the front: Android only lets location recording start from there. */
	fun startIfNeeded() {
		if (!settings.BACKTRACK_ON.get() || BacktrackService.running) return
		if (!OsmAndLocationProvider.isLocationPermissionAvailable(app)) return
		try {
			val intent = Intent(app, BacktrackService::class.java)
			if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
		} catch (e: Exception) {
			log.error("Backtrack could not start", e)
		}
	}

	fun restart() {
		app.stopService(Intent(app, BacktrackService::class.java))
		app.runInUIThread({ startIfNeeded() }, 500)
	}

	fun stop() {
		app.stopService(Intent(app, BacktrackService::class.java))
	}

	fun clear() {
		worker.execute {
			store.clear()
			last = null
			dots = emptyList()
			app.osmandMap.refreshMap()
		}
	}

	companion object {
		private val log = PlatformUtil.getLog(BacktrackHelper::class.java)
		private const val DAY = 86_400_000L
		private const val MAX_ERROR = 150f

		@Volatile
		private var instance: BacktrackHelper? = null

		@JvmStatic
		fun get(app: OsmandApplication): BacktrackHelper =
			instance ?: synchronized(this) { instance ?: BacktrackHelper(app).also { instance = it } }

		/** The recorded trip from its end to its start, as one line to follow back. Null when there is nothing to follow. */
		@JvmStatic
		fun reversed(recorded: GpxFile): GpxFile? {
			val points = recorded.tracks.flatMap { it.segments }.flatMap { it.points }.asReversed()
			if (points.size < 2) return null
			val segment = TrkSegment()
			points.forEach { segment.points.add(WptPt(it.lat, it.lon)) }
			val track = Track()
			track.segments.add(segment)
			return GpxFile("Local Map").also { it.tracks.add(track) }
		}
	}
}
