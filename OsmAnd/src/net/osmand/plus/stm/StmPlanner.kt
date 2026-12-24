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
                   val finalWalk: Int, val leave: Int, val finish: Int, val exitSpeed: Double, val entryMode: AccessMode, val exitMode: AccessMode) : TransportRouteResultSegment() {
	val exitBuffer: Int get() = if (exitMode == AccessMode.WALK) 0 else (finish - arrival - finalWalk).coerceAtLeast(0)
	fun boardingText(): String {
		val following = nextDeparture?.let { "  ·  Next ${if (it.second) "≈" else ""}${StmPlanner.clock(it.first)} (+${StmPlanner.duration(it.first-board)})" }
			?: "  ·  No later match in search window"
		val wait = if (waiting > 0) "◷ ${StmPlanner.duration(waiting)}  ·  " else ""
		return (if (estimated) "Weekly estimate · " else "") + "${wait}Board ${StmPlanner.clock(board)}$following"
	}
}

class ScheduledResult(cfg: TransportRoutingConfiguration, val leave: Int, val finish: Int,
                      val day: LocalDate, val home: Int, private val speed: Double, val alternative: Boolean, val daily: Boolean) : TransportRouteResult(cfg) {
	override fun getWalkSpeed() = speed
	override fun getWalkTime() = getSegments().sumOf { it.walkTime } + (getSegments().last() as ScheduledLeg).finalWalk
	override fun getTravelTime() = finish - leave - getWalkTime()
	override fun getChangeTime(current: TransportRouteResultSegment, next: TransportRouteResultSegment?) = 0
	fun sourceLabel(): String {
		val names = getSegments().filter { (it as ScheduledLeg).estimated }.map { it.route.getOperator() }.distinct()
		val source = if (names.isEmpty()) "Scheduled" else "Weekly estimate · " + names.joinToString(", ")
		return if (alternative) "Alternative · $source" else source
	}
	fun summary(): String {
		val extra = if (home >= 60) "  ·  Leave in ${StmPlanner.duration(home)}" else ""
		return "${StmPlanner.clock(leave)} → ${StmPlanner.clock(finish)}  ·  ${StmPlanner.duration(finish-leave)}$extra"
	}
}

object StmPlanner {
	private val zone = ZoneId.of("America/Toronto")
	private enum class Timing(val label: String) {
		LEAVE("Leave by"), ARRIVE("Arrive by"), DAILY("Most efficient")
	}
	private data class Search(val date: LocalDate, val seconds: Int, val mode: Timing, val live: Boolean) {
		val efficient get() = mode == Timing.DAILY
	}
	@Volatile private var selected: Search? = null
	@JvmStatic fun searchLabel(): String {
		val query = selected ?: return "Leave now · Current time"
		if (query.live) return if (query.mode == Timing.ARRIVE) "Arrive by · Current time" else "Leave now · Current time"
		return if (query.efficient) "Most efficient · ${query.date}"
		else "${query.mode.label} ${clock(query.seconds)} · ${query.date}"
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
			when { t < 0 -> " (−1)"; t >= 86400 -> " (+1)"; else -> "" }
	}
	@JvmStatic fun duration(t: Int): String = when {
		t < 60 -> "<1 min"
		t < 3600 -> "${t/60} min"
		else -> "${t/3600} h ${t/60%60} min"
	}

	@JvmStatic fun routes(app: OsmandApplication, cfg: TransportRoutingConfiguration, start: LatLon, end: LatLon, mixed: Boolean): List<TransportRouteResult> {
		val now = ZonedDateTime.now(zone)
		val saved = selected
		val search = if (saved == null || saved.live)
			Search(now.toLocalDate(), now.toLocalTime().toSecondOfDay(), saved?.mode ?: Timing.LEAVE, true)
		else saved
		val settings = app.settings
		val walkSpeed = settings.STM_WALK_TENTHS.get().coerceIn(10, 100) / 36.0
		val startMode = if (mixed) AccessMode.entries[settings.MIXED_START.get().coerceIn(0,3)] else AccessMode.WALK
		val endMode = if (mixed) AccessMode.entries[settings.MIXED_END.get().coerceIn(0,3)] else AccessMode.WALK
		val router = StmRouter(walkSpeed, settings.STM_BUFFER_MIN.get().coerceIn(0, 30) * 60,
			settings.STM_LIMIT.get(), startMode.speed(walkSpeed), endMode.speed(walkSpeed), search.mode == Timing.ARRIVE,
			settings.MIXED_VEHICLE_BUFFER_MIN.get().coerceIn(0, 30) * 60)
		router.load(app.assets.open("stm.bin"), search.date)
		router.load(app.assets.open("rem.bin"), search.date, "REM")
		router.load(app.assets.open("exo.bin"), search.date, "exo")
		val origin = StmRouter.Point(start.latitude, start.longitude)
		val destination = StmRouter.Point(end.latitude, end.longitude)
		return router.plan(origin, destination, search.seconds, search.efficient,
			startMode != AccessMode.WALK, endMode != AccessMode.WALK).map { option ->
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
					if (first) startMode else AccessMode.WALK, if (leg.next == null) endMode else AccessMode.WALK)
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
				segment.route = line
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
	}

	@JvmStatic @JvmOverloads fun show(activity: MapActivity, mixed: Boolean = false) {
		val app = activity.application as OsmandApplication
		val builder = AlertDialog.Builder(activity).setTitle(if (mixed) "Mixed transport" else "Public transport with timetables")
		val ctx = builder.context
		val now = ZonedDateTime.now(zone)
		val saved = selected
		val manual = saved?.takeUnless { it.live }
		var day = manual?.date ?: now.toLocalDate()
		var seconds = manual?.seconds ?: now.toLocalTime().toSecondOfDay()
		val pad = (18*ctx.resources.displayMetrics.density).toInt()
		val root = LinearLayout(ctx).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(pad,pad/2,pad,pad)
		}
		fun button(value: String) = Button(ctx).apply { text = value; isAllCaps = false }
		val choices = RadioGroup(ctx)
		val modes = Timing.entries.associateWith { mode ->
			RadioButton(ctx).apply {
				id = android.view.View.generateViewId()
				text = mode.label
				choices.addView(this)
			}
		}
		choices.check(modes.getValue(saved?.mode ?: Timing.LEAVE).id)
		fun timing() = modes.entries.first { it.value.isChecked }.key
		val live = androidx.appcompat.widget.SwitchCompat(ctx).apply {
			text = "Current time"
			isChecked = manual == null
		}
		val date = button("")
		val time = button("")
		fun refresh() {
			date.text = "Date · $day"
			time.text = "Time · " + clock(seconds)
			val visible = if (timing() == Timing.DAILY) android.view.View.GONE else android.view.View.VISIBLE
			time.visibility = visible
			live.visibility = visible
		}
		val profile = if (mixed) ApplicationMode.MIXED else ApplicationMode.TIMETABLE
		fun applySearch() {
			val query = Search(day, seconds, timing(), live.isChecked && timing() != Timing.DAILY)
			val previous = selected
			val changed = if (query.live) previous == null || !previous.live || previous.mode != query.mode else previous != query
			selected = query
			val helper = app.routingHelper
			if (helper.appMode != profile) {
				helper.setAppMode(profile)
				helper.onSettingsChanged(true)
			} else if (changed) {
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
				refresh()
			}
			applySearch()
		}
		refresh()
		root.addView(choices)
		root.addView(live)
		root.addView(date)
		root.addView(time)
		if (mixed) {
			for ((label,key) in listOf("Departure" to "mixed_departure", "Arrival" to "mixed_arrival")) {
				val choice = button("")
				val refresh = Runnable { choice.text = "$label · " + TravelSettings.summary(app.settings,key) }
				refresh.run()
				choice.setOnClickListener { TravelSettings.edit(ctx,app.settings,key,refresh) }
				root.addView(choice)
			}
			root.addView(TextView(ctx).apply {
				text = "Top picks balance total time and vehicle time. Alternatives include shorter rides and rides up to 25 min. Walk between stops. Bike 16 km/h · Car 30 km/h · E-bike uses your speed setting. Times and distances are estimates. Check street access and allow time for pickup or parking."
			})
		}
		root.addView(button("Navigation settings").apply {
			setOnClickListener { TravelSettings.show(ctx, app.settings, profile) }
		})
		root.addView(TextView(ctx).apply {
			text = "Montréal time · Arrive by prioritizes the latest departure that meets your deadline. (−1) means the previous day. Walking times are estimates.\n\nPublished dates · no live delays\nSTM buses and métro · Oct 26, 2026 – Mar 21, 2027\nREM through Dec 31, 2026\nexo trains through Jan 3, 2027\nAfter expiry, each network repeats a typical matching weekday. Weekly estimates (≈) may miss holidays, closures and service changes."
		})
		date.setOnClickListener {
			DatePickerDialog(activity, { _, y, m, d ->
				day = LocalDate.of(y,m+1,d)
				live.isChecked = false
				refresh()
				applySearch()
			},day.year,day.monthValue-1,day.dayOfMonth).show()
		}
		time.setOnClickListener {
			TimePickerDialog(activity, { _, h, m ->
				seconds = h*3600+m*60
				live.isChecked = false
				refresh()
				applySearch()
			},seconds/3600,seconds/60%60,true).show()
		}
		builder.setView(ScrollView(ctx).apply { addView(root) })
			.setPositiveButton("Done") { _, _ ->
				if (app.routingHelper.appMode != profile) applySearch()
				if (app.targetPointsHelper.pointToNavigate == null) {
					Toast.makeText(activity, "Choose a destination in Navigation.", Toast.LENGTH_LONG).show()
				}
			}.show()
	}
}
