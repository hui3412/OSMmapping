package net.osmand.plus.stm

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import net.osmand.data.LatLon
import net.osmand.data.PointDescription
import net.osmand.plus.OsmAndLocationProvider
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.mapmenu.MapSheetDialog
import net.osmand.plus.routepreparationmenu.ChooseRouteFragment
import net.osmand.plus.routepreparationmenu.MapRouteInfoMenuFragment
import net.osmand.plus.search.dialogs.QuickSearchDialogFragment
import net.osmand.plus.settings.enums.ThemeUsageContext
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import java.time.LocalDate
import kotlin.math.hypot

/** One run of a line: all its stops with their times, and the line on the map, which stays free above or beside it. */
class LineSheet : BottomSheetDialogFragment() {

	/** Stays while the phone is turned, and is gone with the sheet. */
	internal class Model : ViewModel() {
		var runs: LineRuns? = null
		var call: LineRuns.Call? = null
		/** Where the other direction was opened from, to go back to the same run. */
		var came: Pair<LineRuns.Call, LineRuns.Call>? = null
		var loading = false
		var failed = false
		var before: MapView? = null
		/** The user moved the map or looked at a stop, so it stays there. */
		var moved = false
		var changed: (() -> Unit)? = null
		/** Read in the background. */
		@Volatile var closed = false

		override fun onCleared() {
			closed = true
			changed = null
		}
	}

	internal class MapView(val center: LatLon, val zoom: Int, val zoomPart: Float, val linked: Boolean)

	private val app get() = requireContext().applicationContext as OsmandApplication
	private val map get() = activity as? MapActivity
	private val model by lazy { ViewModelProvider(this)[Model::class.java] }
	private var night = false
	/** At the side of the map instead of below it. */
	private var beside = false
	private var fitted: Any? = null
	private var leaving = false
	private lateinit var content: LinearLayout
	private var due: TextView? = null
	private val refresh = Runnable { refresh() }

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		night = app.daynightHelper.isNightMode(ThemeUsageContext.OVER_MAP)
		beside = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
		val dialog = MapSheetDialog(requireContext(), night)
		val screen = resources.displayMetrics
		dialog.behavior.peekHeight = if (beside) screen.heightPixels else screen.heightPixels / 2
		if (beside) dialog.behavior.maxWidth = minOf(dp(480), (screen.widthPixels * 0.45f).toInt())
		content = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(0, 0, 0, dp(24))
		}
		val scroll = NestedScrollView(requireContext()).apply {
			addView(content)
			isFillViewport = true
			minimumHeight = dialog.behavior.peekHeight
		}
		dialog.setSheet(scroll)
		dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
		if (beside) ((scroll.parent as? View)?.layoutParams as? CoordinatorLayout.LayoutParams)?.apply {
			gravity = Gravity.START or Gravity.TOP
			marginStart = sideInset()
		}
		letMapMove(dialog)
		return dialog
	}

	/** The camera or the buttons of the phone can be at the side where the sheet is. */
	private fun sideInset(): Int {
		val window = map?.window?.decorView?.let { ViewCompat.getRootWindowInsets(it) } ?: return 0
		val insets = window.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
		return if (AndroidUtils.isLayoutRtl(app)) insets.right else insets.left
	}

	/** Beside the sheet the map can be moved and zoomed. A tap there closes the sheet, like everywhere. */
	@SuppressLint("ClickableViewAccessibility")
	private fun letMapMove(dialog: MapSheetDialog) {
		val outside = dialog.findViewById<View>(com.google.android.material.R.id.touch_outside) ?: return
		val slop = ViewConfiguration.get(requireContext()).scaledTouchSlop
		var down: MotionEvent? = null
		var moving = false
		fun send(event: MotionEvent) {
			val view = map?.mapView ?: return
			val target = view.view ?: return
			val from = IntArray(2).also { outside.getLocationOnScreen(it) }
			val to = IntArray(2).also { target.getLocationOnScreen(it) }
			val copy = MotionEvent.obtain(event)
			copy.offsetLocation((from[0] - to[0]).toFloat(), (from[1] - to[1]).toFloat())
			view.onTouchEvent(copy)
			copy.recycle()
		}
		outside.setOnTouchListener { _, event ->
			val first = down
			when (event.actionMasked) {
				MotionEvent.ACTION_DOWN -> {
					first?.recycle()
					down = MotionEvent.obtain(event)
					moving = false
				}
				MotionEvent.ACTION_UP -> if (moving) send(event) else dialog.cancel()
				MotionEvent.ACTION_CANCEL -> if (moving) send(event)
				else -> if (first != null) {
					if (!moving && (event.pointerCount > 1 || hypot(event.x - first.x, event.y - first.y) > slop)) {
						moving = true
						model.moved = true
						// Only now, the map would take a finger that stays for a long press
						send(first)
					}
					if (moving) send(event)
				}
			}
			true
		}
	}

	override fun onStart() {
		super.onStart()
		dialog?.window?.let { WindowCompat.getInsetsController(it, it.decorView).isAppearanceLightStatusBars = !night }
		val map = map ?: return
		if (model.before == null) {
			val view = map.mapView
			model.before = MapView(LatLon(view.latitude, view.longitude), view.zoom, view.zoomFloatPart,
				app.mapViewTrackingUtilities.isMapLinkedToLocation)
		}
		app.mapViewTrackingUtilities.isMapLinkedToLocation = false
		// What this was opened from would cover the map. It comes back afterwards.
		for (tag in BELOW) below(tag)?.dialog?.hide()
		if (requireArguments().getBoolean(SEARCH)) search()?.takeIf { !it.isSearchHidden }?.hide()
		for (tag in SCREENS) map.supportFragmentManager.findFragmentByTag(tag)?.view?.visibility = View.INVISIBLE
		map.contextMenu.setBaseFragmentVisibility(false)
		model.changed = { update() }
		update()
		content.postDelayed(refresh, REFRESH)
	}

	override fun onStop() {
		model.changed = null
		content.removeCallbacks(refresh)
		layer()?.show(null)
		super.onStop()
	}

	override fun onDestroy() {
		// Not when the phone is turned or the app is left
		if (isRemoving && !leaving) map?.let { goBack(it) }
		super.onDestroy()
	}

	private fun goBack(map: MapActivity) {
		if (map.isFinishing || map.isDestroyed) return
		for (tag in BELOW) below(tag)?.dialog?.show()
		showScreens(map)
		if (requireArguments().getBoolean(SEARCH)) search()?.show()
		val before = model.before ?: return
		val page = map.contextMenu.isVisible
		if (page || !model.moved) {
			map.mapView.setLatLon(before.center.latitude, before.center.longitude)
			map.mapView.setZoomWithFloatPart(before.zoom, before.zoomPart)
			app.mapViewTrackingUtilities.isMapLinkedToLocation = before.linked
		}
		if (page) map.contextMenu.setBaseFragmentVisibility(true)
	}

	private fun below(tag: String) = map?.supportFragmentManager?.findFragmentByTag(tag) as? DialogFragment

	private fun search() = below(QuickSearchDialogFragment.TAG) as? QuickSearchDialogFragment

	private fun showScreens(map: MapActivity) {
		for (tag in SCREENS) map.supportFragmentManager.findFragmentByTag(tag)?.view?.visibility = View.VISIBLE
	}

	private fun layer() = map?.mapView?.getLayerByClass(LineLayer::class.java)

	private fun refresh() {
		content.removeCallbacks(refresh)
		content.postDelayed(refresh, REFRESH)
		// Often only short of memory for a moment
		if (model.runs == null && !model.loading) load() else due?.text = dueText()
	}

	private fun update() {
		if (model.runs == null && !model.loading && !model.failed) load()
		render()
		draw()
	}

	private fun load() {
		// Not the sheet itself, it may be another one after turning the phone
		val model = model
		val saved = requireArguments()
		val day = LocalDate.ofEpochDay(saved.getLong(DAY))
		val key = saved.getString(KEY).orEmpty()
		val stop = saved.getInt(STOP)
		val time = saved.getInt(TIME)
		model.loading = true
		StmTimetable.askDay(app, day, { LineRuns.only(key) }, { board -> LineRuns.read(board, key) }, { !model.closed }) { runs ->
			model.loading = false
			if (!model.closed) {
				// Another departure can have been opened meanwhile
				val same = saved.getLong(DAY) == day.toEpochDay() && saved.getString(KEY) == key && saved.getInt(STOP) == stop && saved.getInt(TIME) == time
				model.failed = runs == null
				if (same) {
					model.runs = runs
					model.call = runs?.find(key, stop, time)
				}
				model.changed?.invoke()
			}
		}
	}

	/** Opens another departure in this sheet. */
	private fun open(day: LocalDate, line: StmBoard.Line, departure: StmBoard.Departure) {
		requireArguments().fill(day, line.key, departure.stop, departure.time)
		model.came = null
		model.moved = false
		model.failed = false
		val runs = model.runs?.takeIf { it.day == day }
		model.call = runs?.find(line.key, departure.stop, departure.time)
		model.runs = runs.takeIf { model.call != null }
		fitted = null
		model.changed?.invoke()
	}

	private fun select(call: LineRuns.Call) {
		val runs = model.runs ?: return
		requireArguments().fill(runs.day, call.run.key, runs.stop(call).number, call.time)
		model.call = call
		model.moved = false
		update()
	}

	private fun draw() {
		val runs = model.runs
		val call = model.call
		if (runs == null || call == null) {
			layer()?.show(null)
			return
		}
		val pattern = call.run.pattern
		fun at(point: StmRouter.Point) = LatLon(point.lat, point.lon)
		val stops = pattern.path.indices.map { at(runs.stop(call.run, it).point) }
		val points = if (pattern.shape.isEmpty()) stops else
			(pattern.shape.indices step 2).map { LatLon(pattern.shape[it] / 1e6, pattern.shape[it + 1] / 1e6) }
		layer()?.show(LineLayer.Shown(StmStyle.color(pattern.agency, pattern.type, pattern.ref), points, stops, at(runs.stop(call).point)))
		if (fitted === pattern) return
		fitted = pattern
		if (!model.moved) focus(points + stops)
	}

	/** Moves the map so that all of these are in the part of it that can be seen. */
	private fun focus(points: List<LatLon>, tries: Int = 0) {
		val view = map?.mapView ?: return
		val box = view.rotatedTileBox
		val screen = resources.displayMetrics
		// Right after turning the phone the map still has its old size
		if ((box.pixWidth > box.pixHeight) != (screen.widthPixels > screen.heightPixels) && tries < 20) {
			content.postDelayed({ if (isAdded && !model.moved) focus(points, tries + 1) }, 100)
			return
		}
		val rtl = AndroidUtils.isLayoutRtl(app)
		val top = AndroidUtils.getStatusBarHeight(requireContext())
		val behavior = (dialog as? MapSheetDialog)?.behavior ?: return
		val side = if (beside) behavior.maxWidth + sideInset() else 0
		val width = box.pixWidth - side
		val height = box.pixHeight - top - if (beside) 0 else behavior.peekHeight
		if (width <= 0 || height <= 0) return
		// The function takes a move towards the end of the line of text
		val right = side + width / 2 - if (rtl) box.pixWidth - box.centerPixelX else box.centerPixelX
		view.fitRectToMap(points.minOf { it.longitude }, points.maxOf { it.longitude }, points.maxOf { it.latitude },
			points.minOf { it.latitude }, width, height, top + height / 2 - box.centerPixelY, right)
	}

	private fun showOnMap(stop: LineRuns.Stop) {
		model.moved = true
		if (!beside) (dialog as? MapSheetDialog)?.behavior?.state = BottomSheetBehavior.STATE_COLLAPSED
		val lat = stop.point.lat
		val lon = stop.point.lon
		focus(listOf(LatLon(lat - AROUND_LAT, lon - AROUND_LON), LatLon(lat + AROUND_LAT, lon + AROUND_LON)), MOST_TRIES)
	}

	private fun directions(stop: LineRuns.Stop) {
		val map = map ?: return
		val app = app
		leaving = true
		for (tag in BELOW) below(tag)?.dismissAllowingStateLoss()
		if (requireArguments().getBoolean(SEARCH)) search()?.closeSearch()
		showScreens(map)
		(map.supportFragmentManager.findFragmentByTag(ChooseRouteFragment.TAG) as? ChooseRouteFragment)?.dismiss(true)
		dismissAllowingStateLoss()
		map.contextMenu.close()
		app.targetPointsHelper.navigateToPoint(LatLon(stop.point.lat, stop.point.lon), true, -1,
			PointDescription(PointDescription.POINT_TYPE_LOCATION, stop.shortName))
		app.osmandMap.mapActions.enterRoutePlanningMode(null, null)
		OsmAndLocationProvider.requestFineLocationPermissionIfNeeded(map)
	}

	private fun allTimes(runs: LineRuns, call: LineRuns.Call) {
		val map = map ?: return
		// It is still there below this one
		if (below(StopTimesSheet.TAG) != null) return dismiss()
		val stop = runs.stop(call)
		val code = stop.name.substringAfter(" · ", "")
		val pattern = call.run.pattern
		val line = StmBoard.Line(pattern.agency, pattern.type, pattern.line, ref(pattern), StmBoard.shortHead(pattern.head), emptyList())
		StopTimesSheet.show(map, MapStop(stop.point, listOf(stop.shortName), setOf(code).filter { it.isNotEmpty() }.toSet(), setOf(pattern.line)),
			stop.shortName, line)
	}

	// Like in the list of departures
	private fun ref(pattern: StmRouter.Pattern) = if (pattern.agency == "REM") "REM" else pattern.ref

	private fun render() {
		content.removeAllViews()
		due = null
		val handle = if (night) R.color.text_color_tertiary_dark else R.color.text_color_tertiary_light
		content.addView(View(requireContext()).apply { background = rounded(ColorUtilities.getColor(context, handle), 3) },
			LinearLayout.LayoutParams(dp(36), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(6) })
		val runs = model.runs
		val call = model.call
		if (runs == null || call == null) {
			val text = if (runs != null) R.string.line_gone else if (model.failed) R.string.nearby_failed else R.string.departures_loading
			content.addView(text(getString(text), 17f, secondary()).apply { setPadding(dp(16), dp(16), dp(16), 0) })
			return
		}
		title(runs, call)
		content.addView(steps(runs, call), LinearLayout.LayoutParams(MATCH, dp(48)).apply { setMargins(dp(16), dp(4), dp(16), 0) })
		content.addView(buttons(runs, call), LinearLayout.LayoutParams(MATCH, dp(48)).apply { setMargins(dp(16), dp(2), dp(16), 0) })
		content.addView(stops(runs, call), LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(dp(16), dp(6), dp(16), 0) })
	}

	private fun title(runs: LineRuns, call: LineRuns.Call) {
		val pattern = call.run.pattern
		content.addView(LinearLayout(requireContext()).apply {
			gravity = Gravity.CENTER_VERTICAL
			setPadding(dp(16), dp(6), dp(16), 0)
			addView(StmStyle.label(context, night, pattern.agency, pattern.type, ref(pattern)).apply { textSize = 17f })
			addView(text(StmBoard.shortHead(pattern.head), 20f, primary()).apply {
				typeface = medium()
				maxLines = 2
				ellipsize = TextUtils.TruncateAt.END
				setPaddingRelative(dp(10), 0, dp(10), 0)
				ViewCompat.setAccessibilityHeading(this, true)
			}, LinearLayout.LayoutParams(0, WRAP, 1f))
			addView(StmStyle.due(context, night, dueText()).also { due = it })
		})
		content.addView(text(listOfNotNull(runs.stop(call).shortName, dayText(runs, call)).joinToString(" · "), 15f, secondary()).apply {
			setPadding(dp(16), dp(2), dp(16), 0)
		})
	}

	/** Empty when it is not soon, its time is below. */
	private fun dueText(): String {
		val runs = model.runs ?: return ""
		val call = model.call ?: return ""
		val now = StmBoard.seconds(runs.day, StopDepartures.now())
		val departure = StmBoard.Departure(call.time, call.run.estimated)
		return if (call.time <= now - 60 || !StmBoard.isSoon(departure, now)) "" else StmBoard.due(departure, now, getString(R.string.nearby_now))
	}

	/** Null for today. A night belongs to the day before it. */
	private fun dayText(runs: LineRuns, call: LineRuns.Call): String? {
		val day = runs.day.plusDays(Math.floorDiv(call.time - NIGHT, 86400).toLong())
		val today = StopDepartures.now().minusSeconds(NIGHT.toLong()).toLocalDate()
		return if (day == today) null else if (day == today.plusDays(1)) getString(R.string.departures_tomorrow) else StmPlanner.dayLabel(day)
	}

	private fun clock(run: LineRuns.Run, time: Int) = (if (run.estimated) "≈ " else "") + StmBoard.clock(time)

	/** The run before, this one and the next one, by their time at the stop. */
	private fun steps(runs: LineRuns, call: LineRuns.Call) = LinearLayout(requireContext()).apply {
		background = rounded(ColorUtilities.getColor(context,
			if (night) R.color.search_field_background_dark else R.color.search_field_background_light), 10)
		setPadding(dp(2), dp(2), dp(2), dp(2))
		val calls = runs.calls(call)
		val at = calls.indexOf(call)
		fun part(other: LineRuns.Call?, before: String, after: String, name: Int) = text("", 15f, primary()).apply {
			gravity = Gravity.CENTER
			maxLines = 1
			fontFeatureSettings = "tnum"
			if (other != null) {
				val time = clock(other.run, other.time)
				text = before + time + after
				contentDescription = getString(name, time)
				setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
				setOnClickListener {
					model.came = null
					select(other)
				}
				// A third of a narrow screen: with large letters the time would not show at all
				TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 11, 15, 1, TypedValue.COMPLEX_UNIT_SP)
			}
		}
		addView(part(calls.getOrNull(at - 1), "‹  ", "", R.string.line_previous_run), LinearLayout.LayoutParams(0, MATCH, 1f))
		addView(text(clock(call.run, call.time), 17f, primary()).apply {
			gravity = Gravity.CENTER
			maxLines = 1
			typeface = medium()
			fontFeatureSettings = "tnum"
			background = rounded(if (night) ColorUtilities.getColor(context, R.color.route_screen_separator_dark)
				else ColorUtilities.getListBgColor(context, night), 8)
		}, LinearLayout.LayoutParams(0, MATCH, 1f))
		addView(part(calls.getOrNull(at + 1), "", "  ›", R.string.line_next_run), LinearLayout.LayoutParams(0, MATCH, 1f))
	}

	private fun buttons(runs: LineRuns, call: LineRuns.Call) = LinearLayout(requireContext()).apply {
		val back = model.came?.takeIf { it.first === call }?.second ?: runs.opposite(call)
		if (back != null) {
			val head = StmBoard.shortHead(back.run.pattern.head)
			addView(button(head, R.drawable.ic_action_change_navigation_points) {
				model.came = back to call
				select(back)
			}.apply { contentDescription = getString(R.string.line_other_direction, head) },
				LinearLayout.LayoutParams(0, MATCH, 1f).apply { marginEnd = dp(8) })
		}
		addView(button(getString(R.string.departures_all), R.drawable.ic_action_time) { allTimes(runs, call) }, LinearLayout.LayoutParams(0, MATCH, 1f))
	}

	/** 40 dp to see, 48 dp to touch. */
	private fun button(name: String, icon: Int, click: () -> Unit) = LinearLayout(requireContext()).apply {
		val active = ColorUtilities.getActiveColor(context, night)
		gravity = Gravity.CENTER
		background = InsetDrawable(rounded(ColorUtilities.getListBgColor(context, night), 10), 0, dp(4), 0, dp(4))
		setPadding(dp(10), 0, dp(10), 0)
		contentDescription = name
		addView(ImageView(context).apply { setImageDrawable(app.uiUtilities.getPaintedIcon(icon, active)) }, LinearLayout.LayoutParams(dp(20), dp(20)))
		addView(text(name, 15f, active).apply {
			maxLines = 1
			ellipsize = TextUtils.TruncateAt.END
			setPaddingRelative(dp(6), 0, 0, 0)
		})
		setOnClickListener { click() }
	}

	private fun stops(runs: LineRuns, call: LineRuns.Call): View {
		val run = call.run
		val pattern = run.pattern
		val lineColor = StmStyle.color(pattern.agency, pattern.type, pattern.ref)
		// The night buses are black
		val track = if (night && (lineColor == Color.BLACK || pattern.agency == "exo")) 0xFF8E8E93.toInt() else lineColor
		val card = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.VERTICAL
			background = rounded(ColorUtilities.getListBgColor(context, night), 12)
			clipToOutline = true
		}
		val saved = requireArguments()
		// At the last stop there is nothing else to see
		val folded = if (call.position < 2 || call.position == run.last) 0 else call.position
		val all = saved.getBoolean(EARLIER)
		if (folded > 0) card.addView(row(track, if (all) Dot.FIRST else Dot.FOLDED).apply {
			addView(text(resources.getQuantityString(R.plurals.line_earlier_stops, folded, folded), 15f, secondary()), LinearLayout.LayoutParams(0, WRAP, 1f))
			addView(ImageView(context).apply {
				setImageResource(R.drawable.ic_settings_chevron)
				rotation = if (all) -90f else 90f
			}, LinearLayout.LayoutParams(dp(16), dp(16)))
			ViewCompat.setStateDescription(this, getString(if (all) R.string.access_expanded_list else R.string.access_collapsed_list))
			setOnClickListener {
				saved.putBoolean(EARLIER, !all)
				render()
			}
		})
		for (i in (if (all) 0 else folded)..run.last) {
			val stop = runs.stop(run, i)
			val marked = i == call.position
			val opened = saved.getInt(OPENED, -1) == stop.number
			card.addView(row(track, if (marked) Dot.MARKED else if (i == 0 && folded == 0) Dot.FIRST else if (i == run.last) Dot.LAST else Dot.STOP).apply {
				val limit = if (i > 0 && !pattern.drop(i)) R.string.line_boarding_only else
					if (i < run.last && !run.boards(i)) R.string.line_drop_off_only else 0
				addView(LinearLayout(context).apply {
					orientation = LinearLayout.VERTICAL
					addView(text(stop.shortName, 15f, primary()).apply {
						maxLines = 2
						ellipsize = TextUtils.TruncateAt.END
						if (marked) typeface = medium()
					})
					if (limit != 0) addView(text(getString(limit), 13f, secondary()))
				}, LinearLayout.LayoutParams(0, WRAP, 1f))
				for (link in stop.links.take(LINKS)) addView(StmStyle.label(context, night, link.agency, link.type, link.ref).apply {
					textSize = 13f
					setPadding(dp(5), dp(1), dp(5), dp(1))
				}, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(4) })
				if (stop.links.size > LINKS) addView(text("+${stop.links.size - LINKS}", 13f, secondary()).apply { setPaddingRelative(dp(4), 0, 0, 0) })
				addView(text(clock(run, if (i <= call.position) run.leaves(i) else run.arrives(i)), 15f, primary()).apply {
					if (marked) typeface = medium()
					fontFeatureSettings = "tnum"
					setPaddingRelative(dp(10), 0, 0, 0)
				})
				isSelected = marked
				setOnClickListener {
					saved.putInt(OPENED, if (opened) -1 else stop.number)
					render()
				}
			})
			if (opened) card.addView(row(track, if (i == run.last) Dot.NONE else Dot.LINE).apply {
				addView(link(getString(R.string.line_directions)) { directions(stop) })
				addView(link(getString(R.string.shared_string_show_on_map)) { showOnMap(stop) }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(20) })
			})
		}
		return card
	}

	private fun row(track: Int, dot: Dot) = LinearLayout(requireContext()).apply {
		gravity = Gravity.CENTER_VERTICAL
		minimumHeight = dp(48)
		setPadding(dp(14), 0, dp(16), 0)
		if (dot != Dot.LINE && dot != Dot.NONE)
			setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
		addView(TrackView(context, track, ColorUtilities.getListBgColor(context, night), dot),
			LinearLayout.LayoutParams(dp(18), MATCH).apply { marginEnd = dp(10) })
	}

	private fun link(name: String, click: () -> Unit) = text(name, 15f, ColorUtilities.getActiveColor(requireContext(), night)).apply {
		gravity = Gravity.CENTER_VERTICAL
		minHeight = dp(48)
		setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
		setOnClickListener { click() }
	}

	private enum class Dot { FIRST, STOP, MARKED, LAST, FOLDED, LINE, NONE }

	/** The line along the stops. */
	@SuppressLint("ViewConstructor")
	private class TrackView(context: Context, private val color: Int, private val inside: Int, private val dot: Dot) : View(context) {
		private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

		override fun onDraw(canvas: Canvas) {
			fun dp(value: Float) = AndroidUtils.dpToPxF(context, value)
			if (dot == Dot.NONE) return
			val x = width / 2f
			val y = height / 2f
			paint.color = color
			val half = dp(2.5f)
			if (dot == Dot.FOLDED) {
				for (part in -1..1) canvas.drawCircle(x, y + part * dp(8f), dp(2f), paint)
				return
			}
			canvas.drawRect(x - half, if (dot == Dot.FIRST) y else 0f, x + half, if (dot == Dot.LAST) y else height.toFloat(), paint)
			if (dot == Dot.LINE) return
			canvas.drawCircle(x, y, dp(if (dot == Dot.MARKED) 9f else 5.5f), paint)
			paint.color = inside
			canvas.drawCircle(x, y, dp(if (dot == Dot.MARKED) 4f else 3f), paint)
		}
	}

	private fun text(value: String, size: Float, color: Int) = TextView(requireContext()).apply {
		text = value
		textSize = size
		setTextColor(color)
	}

	private fun medium() = Typeface.create("sans-serif-medium", Typeface.NORMAL)
	private fun primary() = ColorUtilities.getPrimaryTextColor(requireContext(), night)
	private fun secondary() = ColorUtilities.getSecondaryTextColor(requireContext(), night)
	private fun dp(value: Int) = AndroidUtils.dpToPx(requireContext(), value.toFloat())
	private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
		setColor(color)
		cornerRadius = dp(radius).toFloat()
	}

	companion object {
		private const val TAG = "LineSheet"
		private const val REFRESH = 30_000L
		private const val NIGHT = 4 * 3600
		private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
		private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
		/** A large station has more. */
		private const val LINKS = 3
		private const val MOST_TRIES = 20
		/** About 250 m. */
		private const val AROUND_LAT = 0.0022
		private const val AROUND_LON = 0.0032
		/** The route and its steps. */
		private val SCREENS = listOf(MapRouteInfoMenuFragment.TAG, ChooseRouteFragment.TAG)
		private val BELOW = listOf(NearbySheet.TAG, StopTimesSheet.TAG)

		// Kept in the arguments, which come back after the phone was turned or the app was closed by Android
		private const val DAY = "day"
		private const val KEY = "key"
		private const val STOP = "stop"
		private const val TIME = "time"
		private const val OPENED = "opened"
		private const val EARLIER = "earlier"
		private const val SEARCH = "search"

		private fun Bundle.fill(day: LocalDate, key: String, stop: Int, time: Int) {
			putLong(DAY, day.toEpochDay())
			putString(KEY, key)
			putInt(STOP, stop)
			putInt(TIME, time)
		}

		/** [day] is the one of the timetable that [departure] comes from. */
		internal fun show(activity: MapActivity, day: LocalDate, line: StmBoard.Line, departure: StmBoard.Departure, fromSearch: Boolean = false) {
			val manager = activity.supportFragmentManager
			if (manager.isStateSaved) return
			val shown = manager.findFragmentByTag(TAG) as? LineSheet
			if (shown != null) {
				// All times was opened from it, or this is a second tap
				val times = manager.findFragmentByTag(StopTimesSheet.TAG) as? DialogFragment
				if (times?.dialog?.window?.decorView?.isShown == true) {
					shown.open(day, line, departure)
					times.dismiss()
				}
				return
			}
			LineSheet().apply {
				arguments = Bundle().apply { fill(day, line.key, departure.stop, departure.time) }
				// Then the whole line is what counts
				if (fromSearch) requireArguments().run {
					putBoolean(SEARCH, true)
					putBoolean(EARLIER, true)
				}
			}.showNow(manager, TAG)
		}
	}
}
