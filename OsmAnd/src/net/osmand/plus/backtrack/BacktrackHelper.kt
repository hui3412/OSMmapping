package net.osmand.plus.backtrack

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.core.content.ContextCompat
import net.osmand.PlatformUtil
import net.osmand.data.QuadRect
import net.osmand.plus.OsmandApplication
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.stm.AccessMode
import net.osmand.plus.stm.GetOffReminder
import net.osmand.plus.stm.OnBoard
import net.osmand.plus.weeklybackup.WeeklyBackup
import net.osmand.shared.gpx.GpxFile
import net.osmand.shared.gpx.primitives.Track
import net.osmand.shared.gpx.primitives.TrkSegment
import net.osmand.shared.gpx.primitives.WptPt
import net.osmand.util.MapUtils
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** What the map shows now: a selection of dots in an area a bit larger than the screen. */
class ShownDots(val area: QuadRect, val zoom: Int, val version: Int, val dots: List<BacktrackDot>, val stays: List<Stay>)

/** One day shown on the map instead of the usual dots. */
class ShownDay(val from: Long, val to: Long)

/**
 * The general backtrack: takes the positions, keeps dots, stays and the parked car, and starts or stops the service that
 * records them. Everything that reads or writes the history runs on one thread of its own.
 */
class BacktrackHelper private constructor(private val app: OsmandApplication) {

	private val settings = app.settings
	val store = BacktrackStore(app) {
		// The weekly copies from before may be the only whole ones left
		WeeklyBackup.get(app).keepHistories()
		BacktrackService.showDamaged(app)
	}
	val names = BacktrackNames(app, this)

	private val thread = HandlerThread("Backtrack", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
	val looper get() = thread.looper!!
	private val worker = Handler(looper)

	// Only used on the worker thread
	private val stays = StayDetector()
	private val parking = ParkingDetector()
	private val jumps = JumpFilter()
	private val gate = DotGate()
	private var drawnStay = 0L
	private var lastDot: BacktrackDot? = null
	/** The last one of the dots and of those held back. */
	private var lastOfAll: BacktrackDot? = null
	private var lastFix: Fix? = null
	private var lastSaved = 0L
	private var lastCleaned = 0L

	/** Where the car is now, if known. */
	@Volatile
	var car: ParkedCar? = null
		private set

	/** Where the bike is, if the user saved it. */
	@Volatile
	var bike: ParkedCar? = null
		private set

	private val meters = MeterAlarms(app, store)
	val link = ParkingLink(app, this)

	/** The day chosen in the timeline, or null for the usual dots. */
	@Volatile
	var day: ShownDay? = null
		private set

	/** Called on the main thread when [day] changes. */
	var onDayChanged: (() -> Unit)? = null

	@Volatile
	private var shown: ShownDots? = null
	private val version = AtomicInteger()
	private val loading = AtomicBoolean()

	init {
		background {
			store.state(STAYS)?.let { stays.load(it) }
			store.state(PARKING)?.let { parking.load(it) }
			store.state(PLACE)?.let { gate.load(it) }
			if (store.state(TIDIED) == null) tidy()
			lastDot = store.lastDot()
			lastOfAll = lastDot
			car = store.parked(false)
			bike = store.parked(true)
			parking.car = car
			// Android forgets alarms when the phone is turned off
			meters.plan(false, car)
			meters.plan(true, bike)
			clean()
			changed()
		}
		app.runInUIThread { app.favoritesHelper.addListener(link) }
	}

	/** Runs on the thread of the history. An error there, e.g. a full disk, must not end the app. */
	fun background(action: () -> Unit) {
		worker.post { guarded(action) }
	}

	private fun guarded(action: () -> Unit) {
		try {
			action()
		} catch (e: Exception) {
			log.error("Backtrack", e)
		}
	}

	private fun changed() {
		version.incrementAndGet()
		app.osmandMap?.refreshMap()
	}

	/** Call after a setting changed. */
	fun reload() = background {
		clean()
		changed()
	}

	/** Takes the dots out of the way that were only made because the position wandered while the user stayed somewhere. */
	private fun tidy() {
		val dots = store.dots(0, Long.MAX_VALUE)
		val drift = StayDots.of(store.stays()) { from, to -> store.dots(from, to) }.drift(dots, settings.BACKTRACK_IGNORE.get())
		store.putAside(drift, mapOf(TIDIED to "1"))
		log.info("Backtrack: ${drift.size} of ${dots.size} dots put aside")
	}

	private fun clean() {
		lastCleaned = System.currentTimeMillis()
		val days = settings.BACKTRACK_KEEP_DAYS.get()
		if (days > 0) store.deleteBefore(lastCleaned - days * DateUtils.DAY_IN_MILLIS)
	}

	// Recording

	/** The service calls this on the thread of the history. Returns whether the phone rests in one place. */
	fun onLocation(location: Location): Boolean {
		guarded { onFix(location) }
		val fix = lastFix ?: return false
		return stays.restingSince.let { it > 0 && fix.time - it > STILL_AFTER }
	}

	private fun onFix(location: Location) {
		// The time of the position by our own clock: a delayed one is older, and some phones have a wrong GPS time
		val age = (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000
		if (age < -5000 || age > MAX_AGE) return
		val error = if (location.hasAccuracy()) location.accuracy else 50f
		val fix = Fix(System.currentTimeMillis() - age, location.latitude, location.longitude, error,
			if (location.hasSpeed()) location.speed else -1f)
		lastFix?.let {
			// GPS, network and other apps can report the same moment. Keep the better one.
			val passed = fix.time - it.time
			if (passed in -60_000L..0L || passed in 1L..MIN_GAP && fix.accuracy > it.accuracy * 0.7f) return
		}
		lastFix = fix
		// The stays have their own rule for positions that are wrong
		val done = stays.next(fix, stayTime())
		val limit = settings.BACKTRACK_IGNORE.get()
		if (stays.restingSince.let { it > 0 && fix.time - it >= SETTLED }) gate.rest(stays.centerLat, stays.centerLon, fix, limit)
		// The dot of a new place is drawn at once
		val arrived = done.lastOrNull()?.takeIf { it.open && it.arrival != drawnStay }
		val find = settings.BACKTRACK_PARKING.get()
		// Turned on again later, half a drive would look like one that has just ended
		if (!find) parking.forget()
		parking.interval = settings.BACKTRACK_INTERVAL_SEC.get() * 1000L
		var parked: ParkedCar? = null
		for (good in jumps.next(fix)) {
			if (good.accuracy <= MAX_ERROR) gate.next(good, limit).forEach { addDot(it) }
			if (find) parked = parking.next(good, travel()) ?: parked
		}
		addHeldBack(fix)
		if (parked != null) park(parked)
		// Writing every position would keep the disk busy
		if (done.any { !it.open } || arrived != null || parked != null || Math.abs(fix.time - lastSaved) >= SAVE_EVERY) save(done, fix.time)
		if (Math.abs(fix.time - lastCleaned) > DateUtils.DAY_IN_MILLIS) clean()
	}

	private fun addDot(fix: Fix) {
		val previous = lastDot
		val apart = previous?.let { fix.distanceTo(it.lat, it.lon) } ?: Double.MAX_VALUE
		// An imprecise position must not look like a move
		if (apart < maxOf(settings.BACKTRACK_DISTANCE.get().toDouble(), fix.accuracy.toDouble())) return
		val dot = BacktrackDot(fix.time, fix.lat, fix.lon)
		store.add(dot)
		lastDot = dot
		lastOfAll = dot
		changed()
	}

	/** What did not become a dot is kept apart, for "Show every dot". */
	private fun addHeldBack(fix: Fix) {
		val previous = lastOfAll
		if (fix.accuracy > MAX_ERROR || previous?.time == fix.time) return
		val apart = previous?.let { fix.distanceTo(it.lat, it.lon) } ?: Double.MAX_VALUE
		if (apart < maxOf(settings.BACKTRACK_DISTANCE.get().toDouble(), fix.accuracy.toDouble())) return
		val dot = BacktrackDot(fix.time, fix.lat, fix.lon)
		store.addDrift(dot)
		lastOfAll = dot
		if (settings.BACKTRACK_SHOW_ALL.get()) changed()
	}

	private fun stayTime() = settings.BACKTRACK_STAY_MIN.get() * DateUtils.MINUTE_IN_MILLIS

	private fun save(done: List<Stay>, time: Long) {
		lastSaved = time
		done.forEach { store.save(it) }
		store.saveState(mapOf(STAYS to stays.save(), PARKING to parking.save(), PLACE to gate.save()))
		done.lastOrNull()?.let {
			val drawn = if (it.open) it.arrival else 0L
			if (drawn != drawnStay) {
				drawnStay = drawn
				changed()
			}
		}
	}

	private fun travel(): ParkingDetector.Travel {
		// The get-off reminder and "I'm on board" follow a bus or train, whatever the travel mode is
		if ((GetOffReminder.rules != null || OnBoard.current() != null) && !startsByCar(app.routingHelper.appMode)) return ParkingDetector.Travel.NOT_CAR
		val routing = app.routingHelper
		if (routing != null && (routing.isFollowingMode || routing.isRouteCalculated) && isNotCar(routing.appMode) &&
			!startsByCar(routing.appMode)) {
			return ParkingDetector.Travel.NOT_CAR
		}
		val mode = settings.applicationMode
		return when {
			startsByCar(mode) -> ParkingDetector.Travel.UNKNOWN
			isNotCar(mode) -> ParkingDetector.Travel.NOT_CAR
			// Chosen by the app because of the speed, so it proves nothing
			settings.AUTO_DRIVING_ACTIVE.get() -> ParkingDetector.Travel.UNKNOWN
			mode.isDerivedRoutingFrom(ApplicationMode.CAR) -> ParkingDetector.Travel.CAR
			else -> ParkingDetector.Travel.UNKNOWN
		}
	}

	/** A mixed trip that starts with a drive to the station, until the car is parked there. */
	private fun startsByCar(mode: ApplicationMode) = mode == ApplicationMode.MIXED &&
		settings.MIXED_START.get() == AccessMode.CAR.ordinal &&
		System.currentTimeMillis() - (car?.time ?: 0L) > 3 * DateUtils.HOUR_IN_MILLIS

	private fun isNotCar(mode: ApplicationMode) = notCars.any { mode == it || mode.isDerivedRoutingFrom(it) }

	/** The service started, maybe long after Android ended the app. */
	fun onServiceStarted() = background {
		stays.interrupted()
		parking.interrupted(System.currentTimeMillis())
	}

	fun onServiceStopped() = background {
		// Turned off: the stay ends here. Otherwise it goes on when the service is back.
		val done = if (settings.BACKTRACK_ON.get()) emptyList() else {
			parking.idle(System.currentTimeMillis())?.let { park(it) }
			parking.forget()
			stays.finish(stayTime())
		}
		save(done, System.currentTimeMillis())
	}

	/** Call when the app comes to the front: Android only lets location recording start from there. */
	fun startIfNeeded() {
		lookForCar(null)
		link.sync()
		listenForRestart()
		if (isMissing() && canRecord(app)) start()
	}

	private fun isMissing() = settings.BACKTRACK_ON.get() && !BacktrackService.running

	private fun start(): Boolean {
		try {
			val intent = Intent(app, BacktrackService::class.java)
			if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
			return true
		} catch (e: Exception) {
			log.error("Backtrack could not start", e)
			return false
		}
	}

	/** The phone or the app was restarted, and the app is not open. The parking meter was planned again already. */
	fun startAfterRestart() {
		if (isMissing() && !(canRecord(app) && canStartInBackground(app) && start())) BacktrackService.showPaused(app)
	}

	/** Otherwise the phone would start the whole app each time it is turned on, for nothing. */
	private fun listenForRestart() = background {
		val receiver = ComponentName(app, BacktrackRestartReceiver::class.java)
		val now = System.currentTimeMillis()
		val metered = listOfNotNull(car, bike).any { it.meter > now }
		val state = if (settings.BACKTRACK_ON.get() || metered) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
			else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
		val packages = app.packageManager
		if (packages.getComponentEnabledSetting(receiver) != state) {
			packages.setComponentEnabledSetting(receiver, state, PackageManager.DONT_KILL_APP)
		}
	}

	fun stop() {
		listenForRestart()
		// The service ends the stay when it stops. Without it, the stay would go on forever.
		if (!BacktrackService.running) onServiceStopped()
		app.stopService(Intent(app, BacktrackService::class.java))
		BacktrackService.hidePaused(app)
	}

	fun clear(done: () -> Unit) = background {
		stays.load(StayDetector().save())
		parking.load(ParkingDetector().save())
		parking.car = null
		jumps.reset()
		gate.reset()
		drawnStay = 0L
		car = null
		bike = null
		meters.plan(false, null)
		meters.plan(true, null)
		lastDot = null
		lastOfAll = null
		lastFix = null
		BacktrackExport.deleteFiles(app)
		store.clear()
		store.saveState(mapOf(ParkingLink.JOINED to "1", TIDIED to "1"))
		app.runInUIThread {
			link.onHistoryCleared()
			showDay(null)
			done()
		}
		changed()
	}

	/** Brings back a history file. [done] gets the number of new entries, or null when that didn't work. */
	fun restore(open: () -> InputStream?, done: (Int?) -> Unit) = background {
		var added: Int? = null
		try {
			val input = open() ?: throw IOException("Cannot open the file")
			added = input.bufferedReader().use { file -> store.restore { BacktrackReader(it).read(file) } }
			// The file may be from an older version
			if (added != 0) tidy()
			lastDot = store.lastDot()
			changed()
		} finally {
			app.runInUIThread { done(added) }
		}
	}

	// Parked car and bike

	/** Indoors there may be no new position after a drive, so also decide when the user looks. */
	fun lookForCar(done: (() -> Unit)?) {
		// When recording has been off, the end of the drive may be missing
		val recording = BacktrackService.running && settings.BACKTRACK_PARKING.get()
		background {
			if (recording) parking.idle(System.currentTimeMillis())?.let { park(it) }
			if (done != null) app.runInUIThread(done)
		}
	}

	/** Whether the car on the map is this one of OsmAnd's "Parking position". */
	fun isCarAt(lat: Double, lon: Double) = car?.let { Geo.distance(it.lat, it.lon, lat, lon) <= 20 } == true

	fun parked(bike: Boolean) = if (bike) this.bike else car

	private fun park(spot: ParkedCar) = keep(MeterRules.kept(parked(spot.bike), spot, System.currentTimeMillis()))

	private fun keep(spot: ParkedCar) {
		store.park(spot)
		show(spot.bike, spot)
	}

	/** The spot is in the database already. */
	private fun show(bike: Boolean, spot: ParkedCar?) {
		if (bike) this.bike = spot else {
			car = spot
			parking.car = spot
			app.runInUIThread { link.sync() }
		}
		meters.plan(bike, spot)
		listenForRestart()
		app.osmandMap?.refreshMap()
	}

	fun parkHere(lat: Double, lon: Double, bike: Boolean, done: () -> Unit) = background {
		park(ParkedCar(System.currentTimeMillis(), lat, lon, true, bike = bike))
		// The drive that just ended must not save it a second time
		if (!bike) parking.set(car)
		app.runInUIThread(done)
	}

	/** The car was saved in OsmAnd's "Parking position". */
	fun adopt(spot: ParkedCar) = background {
		keep(spot)
		parking.set(spot)
	}

	fun unpark(bike: Boolean, done: () -> Unit) = background {
		store.unpark(bike)
		if (!bike) parking.set(null)
		show(bike, null)
		app.runInUIThread(done)
	}

	/** Sets when the paid time of [spot] ends, or 0 for no meter. */
	fun setMeter(spot: ParkedCar, end: Long, done: () -> Unit) = background {
		// Not when it was forgotten or saved elsewhere in the meantime
		val now = parked(spot.bike)
		if (now != null && now.time == spot.time) {
			val changed = now.copy(meter = end)
			store.setMeter(changed)
			show(spot.bike, changed)
		}
		app.runInUIThread(done)
	}

	fun checkMeter(bike: Boolean) = background { parked(bike)?.let { meters.check(it) } }

	// Showing

	fun showDay(value: ShownDay?) {
		day = value
		version.incrementAndGet()
		onDayChanged?.invoke()
		app.osmandMap?.refreshMap()
	}

	/** The dots for this part of the map. Returns what is there already, and refreshes the map when there is more. */
	fun shown(bounds: QuadRect, zoom: Int): ShownDots? {
		val view = limited(bounds.left, bounds.top, bounds.right, bounds.bottom)
		val now = shown
		val fits = now != null && now.zoom == zoom && now.version == version.get() && now.area.left <= view.left &&
			now.area.right >= view.right && now.area.top >= view.top && now.area.bottom <= view.bottom
		if (!fits && loading.compareAndSet(false, true)) {
			worker.post {
				guarded {
					shown = load(view, zoom)
					app.osmandMap?.refreshMap()
				}
				loading.set(false)
			}
		}
		return now
	}

	private fun limited(left: Double, top: Double, right: Double, bottom: Double) =
		QuadRect(maxOf(left, -179.99), minOf(top, 85.0), minOf(right, 179.99), maxOf(bottom, -85.0))

	private fun load(view: QuadRect, zoom: Int): ShownDots {
		val version = version.get()
		val day = day
		val across = (view.right - view.left) / 2
		val up = (view.top - view.bottom) / 2
		val area = limited(view.left - across, view.top + up, view.right + across, view.bottom - up)
		val days = settings.BACKTRACK_SHOW_DAYS.get()
		val since = if (days > 0) System.currentTimeMillis() - days * DateUtils.DAY_IN_MILLIS else 0L
		val dots = if (day != null) store.dots(day.from, day.to).asReversed()
			else store.dotsIn(area.left, area.top, area.right, area.bottom, zoom, since)
		if (settings.BACKTRACK_SHOW_ALL.get()) {
			val held = if (day != null) store.drift(day.from, day.to) else store.driftIn(area.left, area.top, area.right, area.bottom, since)
			return ShownDots(area, zoom, version, thin((dots + held).sortedByDescending { it.time }, area, zoom), emptyList())
		}
		// A place outside the area can still have wandering dots in it
		val stays = if (day != null) store.stays(day.from, day.to)
			else store.staysIn(area.left - NEAR, area.top + NEAR, area.right + NEAR, area.bottom - NEAR).filter { it.departure >= since }
		val places = StayDots.of(stays) { from, to -> store.dots(from, to) }
		return ShownDots(area, zoom, version, thin(dots.filterNot { places.covers(it) }, area, zoom), places.places(since = 0))
	}

	/** Leaves out dots that would cover a newer one. */
	private fun thin(dots: List<BacktrackDot>, area: QuadRect, zoom: Int): List<BacktrackDot> {
		val shift = (31 - zoom - BacktrackStore.DETAIL).coerceAtLeast(0)
		val taken = HashSet<Long>()
		val result = ArrayList<BacktrackDot>()
		for (dot in dots) {
			if (dot.lat > area.top || dot.lat < area.bottom || dot.lon < area.left || dot.lon > area.right) continue
			val x = (MapUtils.get31TileNumberX(dot.lon) shr shift).toLong()
			val y = (MapUtils.get31TileNumberY(dot.lat) shr shift).toLong()
			if (taken.add((x shl 32) or y)) result.add(dot)
			if (result.size >= MAX_DOTS) break
		}
		return result
	}

	companion object {
		private val log = PlatformUtil.getLog(BacktrackHelper::class.java)
		private const val STAYS = "stays"
		private const val PARKING = "parking"
		private const val PLACE = "dot_place"
		private const val TIDIED = "dots_tidied"
		private const val MAX_ERROR = 150f
		private const val MAX_AGE = 10 * DateUtils.MINUTE_IN_MILLIS
		private const val MIN_GAP = 5000L
		/** Longer than a red light. */
		private const val SETTLED = 3 * DateUtils.MINUTE_IN_MILLIS
		private const val SAVE_EVERY = DateUtils.MINUTE_IN_MILLIS
		/** Longer than it takes to decide that the car was parked. */
		private const val STILL_AFTER = 7 * DateUtils.MINUTE_IN_MILLIS
		private const val MAX_DOTS = 4000
		/** Degrees, about a kilometre. */
		private const val NEAR = 0.01

		private val notCars = listOf(ApplicationMode.PUBLIC_TRANSPORT, ApplicationMode.BICYCLE, ApplicationMode.EBIKE,
			ApplicationMode.TRAIN, ApplicationMode.BOAT, ApplicationMode.AIRCRAFT)

		@Volatile
		private var instance: BacktrackHelper? = null

		@JvmStatic
		fun get(app: OsmandApplication): BacktrackHelper =
			instance ?: synchronized(this) { instance ?: BacktrackHelper(app).also { instance = it } }

		/** Approximate location is off by kilometres, so it is no use here. */
		fun canRecord(app: OsmandApplication) = net.osmand.plus.OsmAndLocationProvider.hasFineLocationPermission(app)

		/** Since Android 11 a recording started while the app is closed gets no positions without "Allow all the time". */
		fun canStartInBackground(app: OsmandApplication) = Build.VERSION.SDK_INT < 30 || ContextCompat.checkSelfPermission(app,
			Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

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
