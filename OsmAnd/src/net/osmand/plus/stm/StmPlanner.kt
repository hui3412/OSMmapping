package net.osmand.plus.stm

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.widget.*
import androidx.appcompat.app.AlertDialog
import net.osmand.data.LatLon
import net.osmand.data.TransportRoute
import net.osmand.data.TransportStop
import net.osmand.osm.edit.Node
import net.osmand.osm.edit.Way
import net.osmand.plus.R
import net.osmand.plus.OsmandApplication
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.router.TransportRoutePlanner.TransportRouteResultSegment
import net.osmand.router.TransportRouteResult
import net.osmand.router.TransportRoutingConfiguration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

enum class AccessMode(val label: String, val icon: Int) {
	WALK("Walk", R.drawable.ic_action_pedestrian_dark),
	BIKE("Bike", R.drawable.ic_action_bicycle_dark),
	EBIKE("E-bike", R.drawable.ic_action_local_ebike),
	CAR("Car", R.drawable.ic_action_car_dark);

	fun routingMode() = when (this) {
		WALK -> ApplicationMode.PEDESTRIAN
		BIKE -> ApplicationMode.BICYCLE
		EBIKE -> ApplicationMode.EBIKE
		CAR -> ApplicationMode.CAR
	}

	fun speed(walk: Double): Double = when (this) {
		WALK -> walk
		BIKE -> 16.0 / 3.6
		EBIKE -> ApplicationMode.EBIKE.defaultSpeed.toDouble().coerceIn(5.0/3.6,35.0/3.6)
		CAR -> 30.0 / 3.6
	}
}

class ScheduledLeg(val board: Int, val arrival: Int, val waiting: Int, val nextDeparture: Pair<Int, Boolean>?, val estimated: Boolean,
                   val finalWalk: Int, val leave: Int, val finish: Int, val exitSpeed: Double, val entryMode: AccessMode, val exitMode: AccessMode,
                   /** Seconds of the day at each stop from boarding to getting off. */
                   val stopTimes: IntArray) : TransportRouteResultSegment() {
	/** Stops of the trip since the ride before this one, or since the start. */
	var before: List<StopVisit> = emptyList()
		internal set
	/** "Stay on", when the user is in this vehicle already. */
	var stayOn: String? = null
		internal set
	/** Stops of the trip after the last ride. */
	var after: List<StopVisit> = emptyList()
		internal set
	/** The next departure after a stop. It is not in [nextDeparture], so that nobody expects the user to leave a stop early. */
	internal var following: Pair<Int, Boolean>? = nextDeparture
	internal var lastRide: LastRide? = null
	/** Opens the page of the whole line at this departure. */
	internal var openLine: ((MapActivity) -> Unit)? = null
	/** "Last 24 tonight", when the trip depends on it. */
	val warning: String? get() = lastRide?.text
	/** For a change right before this ride. */
	internal var tight: TightTransfer? = null
	val warnings: List<String> get() = listOfNotNull(tight?.text, warning)
	val exitBuffer: Int get() = if (exitMode == AccessMode.WALK) 0 else (finish - arrival - finalWalk).coerceAtLeast(0)
	fun boardingText(): String {
		stayOn?.let { return it }
		// The wait is the spare time, and the next departure is part of the second line
		tight?.let { return listOfNotNull(warnings.joinToString("  ·  "), it.later).joinToString("\n") }
		val wait = if (waiting > 0) "Wait ${StmPlanner.duration(waiting)}" else "Board"
		val warn = warning?.let { "  ·  $it" } ?: ""
		val next = following?.takeIf { lastRide?.last != false }?.let { "  ·  Next ${if (it.second) "≈ " else ""}${StmPlanner.clock(it.first)}" } ?: ""
		return wait + warn + next
	}
	/** Shown at the end of the row, marked when the timetable is estimated. */
	fun boardingTime(): String = time(board)
	fun arrivalTime(): String = time(arrival)
	/** Any time that follows from this ride. */
	fun time(seconds: Int): String = (if (estimated) "≈ " else "") + StmPlanner.clock(seconds)
}

/** Does not keep the timetable. */
internal fun lineOpener(day: LocalDate, ride: StmRouter.Ride): (MapActivity) -> Unit {
	val pattern = ride.trip.pattern
	val departure = StmBoard.Departure(ride.trip.times[2 * ride.from + 1], ride.trip.estimated, ride.start)
	val line = StmBoard.Line(pattern.agency, pattern.type, pattern.line, pattern.ref, StmBoard.shortHead(pattern.head), listOf(departure))
	return { LineSheet.show(it, day, line, departure) }
}

class ScheduledResult(cfg: TransportRoutingConfiguration, val leave: Int, val finish: Int,
                      val day: LocalDate, val home: Int, private val speed: Double, val alternative: Boolean, val daily: Boolean) : TransportRouteResult(cfg) {
	override fun getWalkSpeed() = speed
	/** What to do in the vehicle the user is in already. */
	internal var advice: String? = null
	/** The stops on the way, in order. */
	val visits: List<StopVisit> get() = getSegments().flatMap { (it as ScheduledLeg).before + it.after }
	override fun getWalkTime() = getSegments().sumOf { it.walkTime } + (getSegments().last() as ScheduledLeg).finalWalk + visits.sumOf { it.walk }
	override fun getWalkDist() = super.getWalkDist() + visits.sumOf { it.walkDist }
	override fun getTravelTime() = finish - leave - getWalkTime()
	override fun getChangeTime(current: TransportRouteResultSegment, next: TransportRouteResultSegment?) = 0
	/** Only what is out of the ordinary: a last ride, another day, an alternative, or an estimated timetable. */
	fun note(): String = listOfNotNull(
		advice,
		getSegments().flatMap { (it as ScheduledLeg).warnings }.distinct().joinToString(" · ").ifEmpty { null },
		StmPlanner.dayLabel(day).takeIf { it != "Today" },
		"Alternative".takeIf { alternative },
		"≈ Estimated times".takeIf { getSegments().any { segment -> (segment as ScheduledLeg).estimated } }
	).joinToString(" · ")
	fun summary(): String {
		val extra = if (home >= 60) "  ·  Leave in ${StmPlanner.duration(home)}" else ""
		return "${StmPlanner.clock(leave)} → ${StmPlanner.clock(finish)}  ·  ${StmPlanner.duration(finish-leave)}$extra"
	}
}

object StmPlanner {
	private val zone = ZoneId.of("America/Toronto")
	private enum class Timing(val label: String) {
		LEAVE("Leave"), ARRIVE("Arrive by"), DAILY("Best of the day")
	}
	private data class Search(val date: LocalDate, val seconds: Int, val mode: Timing, val live: Boolean) {
		val efficient get() = mode == Timing.DAILY
	}
	@Volatile private var selected: Search? = null
	@Volatile private var selectedAt: ZonedDateTime? = null
	private const val OVER_AFTER = 12 * 3600L
	private const val NIGHT_END = 28 * 3600L
	private const val MORNING = 4 * 3600
	/** Seconds to a stop, with a vehicle. */
	private const val FAR_STOP = 1500
	/** On foot. */
	private const val NEAR_STOP = 900

	/** The time the user chose, or null for now. One that was still ahead then but is long past is from an earlier trip. */
	private fun chosen(): Search? {
		val search = selected ?: return null
		if (search.live) return search
		val end = dateTime(search.date, if (search.efficient) NIGHT_END else search.seconds + OVER_AFTER)
		if (selectedAt?.isBefore(end) != true || ZonedDateTime.now(zone).isBefore(end)) return search
		selected = null
		return null
	}

	/** The clock time of timetable seconds. Adding them to midnight as real time is an hour off when the clocks change. */
	internal fun dateTime(day: LocalDate, seconds: Long): ZonedDateTime = day.atStartOfDay().plusSeconds(seconds).atZone(zone)

	/** The chosen time for trips with stops. */
	internal class Moment(val date: LocalDate, val seconds: Int, val arrive: Boolean, val daily: Boolean) {
		val zone get() = StmPlanner.zone
	}
	internal fun moment(): Moment {
		val now = ZonedDateTime.now(zone)
		val saved = chosen()
		return if (saved == null || saved.live) Moment(now.toLocalDate(), now.toLocalTime().toSecondOfDay(), saved?.mode == Timing.ARRIVE, false)
		else Moment(saved.date, saved.seconds, saved.mode == Timing.ARRIVE, saved.efficient)
	}
	/** Forgets a time that was chosen before. */
	internal fun leaveNow() {
		selected = null
	}
	/** False when [moment] was chosen, true when it goes on with the clock. */
	internal fun isLive() = selected?.live ?: true
	@JvmStatic fun searchLabel(): String {
		val query = chosen() ?: return "Leave now"
		if (query.live) return if (query.mode == Timing.ARRIVE) "Arrive by now" else "Leave now"
		return if (query.efficient) "${query.mode.label} · ${dayLabel(query.date)}"
		else "${query.mode.label} ${clock(query.seconds)} · ${dayLabel(query.date)}"
	}

	fun dayLabel(day: LocalDate): String {
		val today = LocalDate.now(zone)
		return when (day) {
			today -> "Today"
			today.plusDays(1) -> "Tomorrow"
			else -> day.format(java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault()))
		}
	}

	fun settingChanged(app: OsmandApplication, key: String) {
		val mode = app.routingHelper.appMode
		if (mode != ApplicationMode.MIXED && mode != ApplicationMode.TIMETABLE) return
		if (mode != ApplicationMode.MIXED && !key.startsWith("stm_")) return
		app.transportRoutingHelper.refreshScheduledRoutes(mode)
		app.osmandMap.mapView.mapActivity?.mapRouteInfoMenu?.updateMenu()
	}

	@JvmStatic fun clock(t: Int): String {
		val local = Math.floorMod(t, 86400)
		return String.format(Locale.US, "%02d:%02d", local/3600, local/60%60) +
			when { t < 0 -> " (−1)"; t >= 86400 -> " (+${t/86400})"; else -> "" }
	}
	@JvmStatic fun duration(t: Int): String = when {
		t < 60 -> "<1 min"
		t < 3600 -> "${t/60} min"
		else -> "${t/3600} h ${t/60%60} min"
	}

	internal fun line(router: StmRouter, pattern: StmRouter.Pattern): TransportRoute {
		val line = TransportRoute()
		line.setId(9000000000L + pattern.hashCode().toLong())
		line.setName(pattern.ref + " → " + pattern.head)
		line.setRef(pattern.ref)
		line.setType(pattern.type)
		line.setOperator(pattern.agency)
		line.setForwardStops(pattern.path.indices.map { index ->
			val id = pattern.stop(index)
			val stop = router.stops[id]
			TransportStop().apply {
				setId(8000000000L + id)
				setName(stop.name)
				setLocation(stop.point.lat, stop.point.lon)
			}
		})
		val way = Way(-1L)
		for (i in pattern.shape.indices step 2) {
			way.addNode(Node(pattern.shape[i]/1e6, pattern.shape[i+1]/1e6, -1L-i))
		}
		if (pattern.shape.isNotEmpty()) line.addWay(way)
		return line
	}

	@JvmStatic fun routes(app: OsmandApplication, cfg: TransportRoutingConfiguration, start: LatLon, end: LatLon, mixed: Boolean): List<TransportRouteResult> {
		val now = ZonedDateTime.now(zone)
		val saved = chosen()
		val search = if (saved == null || saved.live)
			Search(now.toLocalDate(), now.toLocalTime().toSecondOfDay(), saved?.mode ?: Timing.LEAVE, true)
		else saved
		val hidden = java.util.concurrent.atomic.AtomicBoolean()
		var found = plan(app, cfg, start, end, mixed, search, now, hidden)
		// Nothing goes there any more this day or night, so show how to get there in the morning
		if (search.mode == Timing.LEAVE && found != null && found.isEmpty()) {
			found = plan(app, cfg, start, end, mixed, Search(search.date.plusDays(1), MORNING, Timing.LEAVE, false), now, hidden)
		}
		AvoidChoices.hidesAll = found.isNullOrEmpty() && hidden.get()
		return found.orEmpty()
	}

	/** Null when there is no stop near the start or the end. Sets [hidden] when only what the user avoids goes there. */
	private fun plan(app: OsmandApplication, cfg: TransportRoutingConfiguration, start: LatLon, end: LatLon, mixed: Boolean,
		search: Search, now: ZonedDateTime, hidden: java.util.concurrent.atomic.AtomicBoolean): List<TransportRouteResult>? {
		val settings = app.settings
		val walkSpeed = settings.STM_WALK_TENTHS.get().coerceIn(10, 100) / 36.0
		val startMode = if (mixed) AccessMode.entries[settings.MIXED_START.get().coerceIn(0,3)] else AccessMode.WALK
		val endMode = if (mixed) AccessMode.entries[settings.MIXED_END.get().coerceIn(0,3)] else AccessMode.WALK
		val vehicleBuffer = settings.MIXED_VEHICLE_BUFFER_MIN.get().coerceIn(0, 30) * 60
		val router = StmRouter(walkSpeed, settings.STM_BUFFER_MIN.get().coerceIn(0, 30) * 60,
			settings.STM_LIMIT.get(), startMode.speed(walkSpeed), endMode.speed(walkSpeed), search.mode == Timing.ARRIVE,
			vehicleBuffer)
		router.avoid = AvoidedRides.read(settings.STM_AVOID.get())
		// The nearby departures may have today's timetable in memory already
		val loaded = if (search.mode == Timing.ARRIVE) null else StmTimetable.loadedFor(search.date)
		if (loaded != null) router.share(loaded) else StmTimetable.load(app, router, search.date)
		val origin = StmRouter.Point(start.latitude, start.longitude)
		val destination = StmRouter.Point(end.latitude, end.longitude)
		try {
			fun find() = router.plan(origin, destination, search.seconds, search.efficient,
				startMode != AccessMode.WALK, endMode != AccessMode.WALK)
			val options = find()
			val avoid = router.avoid
			if (options.isEmpty() && avoid != null && !hidden.get()) {
				router.avoid = null
				hidden.set(find().isNotEmpty())
			}
			if (options.isEmpty() && (router.stops.none { it.access <= FAR_STOP } || router.stops.none { it.exit <= FAR_STOP })) return null
			val vehicle = endMode != AccessMode.WALK
			val finder = TightTransfer.Finder(router, avoid, { stop ->
				router.stops[stop].exit.takeIf { it <= if (vehicle) FAR_STOP else NEAR_STOP }?.let { if (vehicle) it + vehicleBuffer else it }
			}) { stop, each -> for ((to, seconds) in router.stops[stop].links) each(to, seconds) }
			return options.map { option ->
				val home = if (search.efficient || search.date != now.toLocalDate()) 0 else option.leave-now.toLocalTime().toSecondOfDay()
				val result = ScheduledResult(cfg, option.leave, option.ride.finish, search.date, home, router.walkingSpeed, option.otherOptions, search.efficient)
				var time = option.leave
				var previous = origin
				for (leg in generateSequence(option.ride) { it.next }) {
					val pattern = leg.trip.pattern
					val first = leg === option.ride
					val walk = if (first) router.stops[leg.start].access else router.walk(previous, router.stops[leg.start].point)
					val exit = router.stops[leg.end].exit
					val segment = ScheduledLeg(leg.board, leg.arrival, leg.board-time-walk, router.nextDeparture(leg), leg.trip.estimated,
						exit, option.leave, option.ride.finish, router.arrivalSpeed,
						if (first) startMode else AccessMode.WALK, if (leg.next == null) endMode else AccessMode.WALK,
						IntArray(leg.to - leg.from + 1) { leg.trip.times[2 * (leg.from + it) + if (it == 0) 1 else 0] })
					segment.lastRide = LastRide.find(router, leg, search.date, now.toLocalDateTime())
					if (!first) segment.tight = finder.find(leg, segment.waiting, segment.nextDeparture?.first)
					segment.route = line(router, pattern)
					segment.openLine = lineOpener(search.date, leg)
					segment.start = leg.from
					segment.end = leg.to
					segment.depTime = -1
					segment.walkTime = walk.toDouble()
					segment.walkDist = walk * (if (first) router.departureSpeed else router.walkingSpeed)
					segment.travelTime = (leg.arrival-leg.board).toDouble()
					segment.travelDistApproximate = segment.travelDist
					result.addSegment(segment)
					result.setFinishWalkDist(exit * router.arrivalSpeed)
					time = leg.arrival
					previous = router.stops[leg.end].point
				}
				result.setRouteTime(option.duration.toDouble())
				result
			}
		} finally {
			if (loaded != null) router.clearPlan()
		}
	}

	/** With stops on the way. */
	@JvmStatic fun routes(app: OsmandApplication, cfg: TransportRoutingConfiguration, start: LatLon, end: LatLon, mixed: Boolean,
		stops: List<TripStop>): List<TransportRouteResult> =
		OnBoard.routes(app, cfg, end, mixed, stops)
			?: if (stops.isEmpty()) routes(app, cfg, start, end, mixed) else StopTrips.routes(app, cfg, start, stops, end, mixed)

	@JvmStatic @JvmOverloads fun show(activity: MapActivity, mixed: Boolean = false) {
		val app = activity.application as OsmandApplication
		val night = app.daynightHelper.isNightMode(net.osmand.plus.settings.enums.ThemeUsageContext.OVER_MAP)
		val ctx = net.osmand.plus.utils.UiUtilities.getThemedContext(activity, night)
		val builder = AlertDialog.Builder(ctx).setTitle(if (mixed) "Mixed transport" else "Public transport")
		val now = ZonedDateTime.now(zone)
		val saved = chosen()
		val manual = saved?.takeUnless { it.live }
		var day = manual?.date ?: now.toLocalDate()
		var seconds = manual?.seconds ?: now.toLocalTime().toSecondOfDay()
		val pad = (18*ctx.resources.displayMetrics.density).toInt()
		val root = LinearLayout(ctx).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(pad,pad/2,pad,pad)
		}
		// Plain rows: a grey name on the left, the value on the right
		fun row(name: String): Pair<LinearLayout, TextView> {
			val value = TextView(ctx).apply {
				textSize = 17f
				setTextColor(net.osmand.plus.utils.ColorUtilities.getActiveColor(ctx, night))
			}
			return LinearLayout(ctx).apply {
				gravity = android.view.Gravity.CENTER_VERTICAL
				minimumHeight = pad * 8 / 3
				val ripple = android.util.TypedValue()
				ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
				setBackgroundResource(ripple.resourceId)
				addView(TextView(ctx).apply { text = name; textSize = 17f },
					LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
				addView(value)
			} to value
		}
		val choices = RadioGroup(ctx)
		val modes = Timing.entries.associateWith { mode ->
			RadioButton(ctx).apply {
				id = android.view.View.generateViewId()
				text = mode.label
				textSize = 17f
				minHeight = pad * 8 / 3
				choices.addView(this)
			}
		}
		choices.check(modes.getValue(saved?.mode ?: Timing.LEAVE).id)
		fun timing() = modes.entries.first { it.value.isChecked }.key
		val live = androidx.appcompat.widget.SwitchCompat(ctx).apply {
			text = "Now"
			textSize = 17f
			minHeight = pad * 8 / 3
			isChecked = manual == null
		}
		val (date, dateValue) = row("Date")
		val (time, timeValue) = row("Time")
		fun refresh() {
			dateValue.text = dayLabel(day)
			timeValue.text = clock(seconds)
			val daily = timing() == Timing.DAILY
			fun shown(visible: Boolean) = if (visible) android.view.View.VISIBLE else android.view.View.GONE
			live.visibility = shown(!daily)
			date.visibility = shown(daily || !live.isChecked)
			time.visibility = shown(!daily && !live.isChecked)
		}
		val profile = if (mixed) ApplicationMode.MIXED else ApplicationMode.TIMETABLE
		fun applySearch() {
			val query = Search(day, seconds, timing(), live.isChecked && timing() != Timing.DAILY)
			val previous = selected
			val changed = if (query.live) previous == null || !previous.live || previous.mode != query.mode else previous != query
			selected = query
			selectedAt = ZonedDateTime.now(zone)
			val helper = app.routingHelper
			if (helper.appMode != profile) {
				helper.setAppMode(profile)
				helper.onSettingsChanged(true)
			} else if (changed && !OnBoard.stop(app)) {
				settingChanged(app, "stm_time")
			}
		}
		choices.setOnCheckedChangeListener { _, id ->
			if (id != -1) {
				refresh()
				applySearch()
			}
		}
		live.setOnCheckedChangeListener { _, checked ->
			if (checked) {
				val current = ZonedDateTime.now(zone)
				day = current.toLocalDate()
				seconds = current.toLocalTime().toSecondOfDay()
			}
			refresh()
			applySearch()
		}
		refresh()
		root.addView(choices)
		root.addView(live)
		root.addView(date)
		root.addView(time)
		if (mixed) {
			for ((label,key) in listOf("To the first stop" to "mixed_departure", "From the last stop" to "mixed_arrival")) {
				val (choice, value) = row(label)
				val refresh = Runnable { value.text = TravelSettings.summary(app.settings,key) }
				refresh.run()
				choice.setOnClickListener { TravelSettings.edit(ctx, app.settings, key, night, refresh) }
				root.addView(choice)
			}
		}
		root.addView(AvoidChoices.view(ctx, app, night))
		date.setOnClickListener {
			DatePickerDialog(ctx, { _, y, m, d ->
				day = LocalDate.of(y,m+1,d)
				live.isChecked = false
				refresh()
				applySearch()
			},day.year,day.monthValue-1,day.dayOfMonth).show()
		}
		time.setOnClickListener {
			TimePickerDialog(ctx, { _, h, m ->
				seconds = h*3600+m*60
				live.isChecked = false
				refresh()
				applySearch()
			},seconds/3600,seconds/60%60,true).show()
		}
		builder.setView(ScrollView(ctx).apply { addView(root) })
			.setNeutralButton("More options") { _, _ ->
				net.osmand.plus.settings.fragments.BaseSettingsFragment.showInstance(activity,
					net.osmand.plus.settings.fragments.SettingsScreenType.TRAVEL_SETTINGS)
			}
			.setPositiveButton("Done") { _, _ ->
				if (app.routingHelper.appMode != profile) applySearch()
				if (app.targetPointsHelper.pointToNavigate == null) {
					Toast.makeText(activity, "Choose a destination first.", Toast.LENGTH_LONG).show()
				}
			}.show()
	}
}
