package net.osmand.plus.stm

import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import net.osmand.Location
import net.osmand.plus.OsmAndLocationProvider
import net.osmand.plus.OsmAndLocationProvider.OsmAndLocationListener
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.backtrack.BacktrackDot
import net.osmand.plus.backtrack.BacktrackHelper
import net.osmand.plus.settings.enums.ThemeUsageContext
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.util.MapUtils

/** What a page shows, without the sheet itself: that is another one after turning the phone. */
private typealias Page = OnBoardSheet.() -> Unit

/** "I'm on board": guesses the ride, or lets the user choose it. It always waits for a tap on one. */
class OnBoardSheet : BottomSheetDialogFragment(), OsmAndLocationListener {

	/** Stays while the phone is turned, and is gone with the sheet. */
	internal class Kept : ViewModel() {
		internal var page: (OnBoardSheet.() -> Unit)? = null
		internal var guesses: List<OnBoardRide> = emptyList()
	}

	private val kept by lazy { ViewModelProvider(this)[Kept::class.java] }

	private val app get() = requireContext().applicationContext as OsmandApplication
	private var night = false
	private lateinit var scroll: NestedScrollView
	private lateinit var content: LinearLayout

	/** What the back button returns to. */
	private var back: Page? = null
	private var pageNumber = 0
	private var begun = 0L
	private var collecting = false
	private var searching = false
	private var dots: List<BacktrackDot> = emptyList()
	private val tick = Runnable { tick() }
	/** The next stops of [showGuesses], which change while the sheet is open. */
	private var nextStops: List<Int>? = null
	private val moveOn = Runnable { moveOn() }

	// Only used on the thread of the timetable
	private var finder: RideFinder? = null
	private var finderRouter: StmRouter? = null

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		night = app.daynightHelper.isNightMode(ThemeUsageContext.OVER_MAP)
		val dialog = BottomSheetDialog(requireContext(), theme)
		dialog.behavior.peekHeight = (resources.displayMetrics.heightPixels * 0.62f).toInt()
		dialog.behavior.maxWidth = dp(560)
		content = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(0, 0, 0, dp(24))
		}
		scroll = NestedScrollView(requireContext()).apply {
			addView(content)
			isFillViewport = true
			background = GradientDrawable().apply {
				setColor(ColorUtilities.getActivityBgColor(requireContext(), night))
				val r = dp(20).toFloat()
				cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
			}
		}
		ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
			view.setPadding(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom)
			insets
		}
		dialog.setContentView(scroll)
		dialog.setOnShowListener {
			(scroll.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)
			// Lying down, a part of the height is too little
			if (resources.displayMetrics.run { widthPixels > heightPixels }) dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
		}
		dialog.setOnKeyListener { _, key, event ->
			val action = back
			if (key != KeyEvent.KEYCODE_BACK || action == null) return@setOnKeyListener false
			if (event.action == KeyEvent.ACTION_UP) action()
			true
		}
		val current = OnBoard.current()
		val page = kept.page
		when {
			page != null -> page()
			arguments?.getBoolean(FIX) == true && current != null -> chooseStop(current.pattern, current.next)
			!OsmAndLocationProvider.isLocationPermissionAvailable(app) -> chooseLine(null)
			else -> look()
		}
		return dialog
	}

	override fun onStart() {
		super.onStart()
		if (collecting) {
			app.locationProvider.addLocationListener(this)
			tick()
		}
		moveOn()
	}

	override fun onStop() {
		stopCollecting()
		content.removeCallbacks(tick)
		content.removeCallbacks(moveOn)
		super.onStop()
	}

	/** Runs [work] with the timetable in the background. Null means it is not available. No answer after another page was opened. */
	private fun <T : Any> find(work: (RideFinder, StmRouter, Int) -> T?, answer: (T?) -> Unit) {
		val page = pageNumber
		StmTimetable.ask(app, { board, now ->
			val known = finder.takeIf { finderRouter === board.router } ?: RideFinder(board.router, board.day).also {
				finder = it
				finderRouter = board.router
			}
			work(known, board.router, now)
		}, { result -> if (isAdded && dialog != null && page == pageNumber) answer(result) })
	}

	// Finding the ride

	private fun look() {
		page(R.string.on_board, null)
		kept.page = { look() }
		content.addView(text(getString(R.string.on_board_finding), 17f, secondary()).apply { setPadding(dp(20), dp(16), dp(20), 0) })
		card().addView(link(R.string.on_board_choose) { chooseLine { look() } })
		begun = SystemClock.elapsedRealtime()
		collecting = true
		searching = false
		// Reads the timetable while positions come in
		find({ _, _, _ -> true }) {}
		if (app.settings.BACKTRACK_ON.get()) {
			val history = BacktrackHelper.get(app)
			val ui = app
			history.background {
				val now = System.currentTimeMillis()
				val found = history.store.dots(now - HISTORY, now + 1)
				ui.runInUIThread { dots = found }
			}
		}
		if (isResumed) {
			app.locationProvider.addLocationListener(this)
			tick()
		}
	}

	private fun stopCollecting() {
		app.locationProvider.removeLocationListener(this)
	}

	override fun updateLocation(location: Location?) {
		if (location != null) content.post { RecentPositions.add(location) }
	}

	private fun tick() {
		content.removeCallbacks(tick)
		content.postDelayed(tick, 1000)
		if (!collecting || searching) return
		val passed = SystemClock.elapsedRealtime() - begun
		val now = System.currentTimeMillis()
		val fresh = RecentPositions.all().filter { now - it.time in -5000..20_000 && it.hasAccuracy() && it.accuracy <= 60 }
		val seconds = if (fresh.isEmpty()) 0 else (fresh.last().time - fresh.first().time) / 1000
		val moved = if (fresh.isEmpty()) 0.0 else MapUtils.getDistance(fresh.first().latitude, fresh.first().longitude,
			fresh.last().latitude, fresh.last().longitude)
		val enough = fresh.size >= 4 && seconds >= 8 && moved >= 40
		// Under ground no position comes at all
		if (enough || fresh.isEmpty() && passed >= 6000 || passed >= 15_000) search()
	}

	private fun search() {
		searching = true
		val seen = RecentPositions.all().ifEmpty {
			listOfNotNull(app.locationProvider.lastKnownLocation ?: app.locationProvider.lastStaleKnownLocation)
		}
		val history = dots
		val clock = System.currentTimeMillis()
		find({ finder, _, now ->
			val fixes = seen.mapNotNull { OnBoard.fix(it, now) } + history.map {
				RideFix(StmRouter.Point(it.lat, it.lon), now - ((clock - it.time) / 1000).toInt(), 60f)
			}
			finder.guess(fixes.sortedBy { it.time }, now).map { it.ride }
		}) { found ->
			if (collecting) {
				collecting = false
				stopCollecting()
				content.removeCallbacks(tick)
				kept.guesses = found ?: emptyList()
				if (found == null) failed() else showGuesses()
			}
		}
	}

	private fun failed() {
		page(R.string.on_board, null)
		content.addView(text(getString(R.string.on_board_failed), 17f, secondary()).apply { setPadding(dp(20), dp(16), dp(20), 0) })
	}

	private fun ridesNow() = kept.guesses.mapNotNull { it.at(OnBoard.seconds(it.day)) }

	private fun moveOn() {
		content.removeCallbacks(moveOn)
		val shown = nextStops ?: return
		if (ridesNow().map { it.next } != shown) showGuesses() else content.postDelayed(moveOn, 5000)
	}

	private fun showGuesses() {
		page(R.string.on_board, null)
		kept.page = { showGuesses() }
		val rides = ridesNow()
		nextStops = rides.map { it.next }
		content.postDelayed(moveOn, 5000)
		content.addView(text(getString(if (rides.isEmpty()) R.string.on_board_not_found else R.string.on_board_which), 15f, secondary())
			.apply { setPadding(dp(20), dp(2), dp(20), 0) })
		if (rides.isNotEmpty()) rides(rides) { confirm(it) }
		val more = card()
		if (rides.isNotEmpty()) more.addView(link(R.string.on_board_fix) {
			if (rides.size == 1) chooseStop(rides[0].pattern, rides[0].next) { showGuesses() } else chooseWrong(rides)
		})
		more.addView(link(R.string.on_board_choose) { chooseLine { showGuesses() } })
	}

	private fun chooseWrong(rides: List<OnBoardRide>) {
		page(R.string.on_board_line) { showGuesses() }
		kept.page = { chooseWrong(rides) }
		rides(rides) { ride -> chooseStop(ride.pattern, ride.next) { chooseWrong(rides) } }
	}

	private fun rides(rides: List<OnBoardRide>, action: (OnBoardRide) -> Unit) {
		val card = card()
		for (ride in rides) {
			val pattern = ride.pattern
			val row = row(badge(pattern.agency, pattern.type, ride.ref), getString(R.string.on_board_toward, ride.head), "") { action(ride) }
			card.addView(row)
			val next = row.findViewWithTag<TextView>(DETAIL)
			find({ _, router, _ -> OnBoardRide.stopName(router, pattern, ride.next) }) { name ->
				if (name != null) next.text = getString(R.string.on_board_next, name)
			}
		}
	}

	private fun confirm(ride: OnBoardRide) {
		find({ finder, router, _ -> OnBoard.prepare(finder, router, ride) }) { ready ->
			val map = activity as? MapActivity
			if (ready != null && map != null) {
				dismissAllowingStateLoss()
				OnBoard.start(map, ready)
			}
		}
	}

	// Choosing it

	private fun chooseLine(before: Page?) {
		collecting = false
		stopCollecting()
		page(R.string.on_board_line, before)
		kept.page = { chooseLine(before) }
		val location = app.locationProvider.lastKnownLocation ?: app.locationProvider.lastStaleKnownLocation
		find({ finder, _, now -> finder.lines(now, location?.let { StmRouter.Point(it.latitude, it.longitude) }) }) { lines ->
			if (lines == null) return@find failed()
			val again: Page = { chooseLine(before) }
			val field = EditText(requireContext()).apply {
				setHint(R.string.on_board_line_hint)
				inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
				isSingleLine = true
				textSize = 17f
				setTextColor(primary())
				setHintTextColor(secondary())
				setPadding(dp(14), 0, dp(14), 0)
				background = rounded(ColorUtilities.getListBgColor(context, night), 12)
			}
			content.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44))
				.apply { setMargins(dp(16), dp(12), dp(16), 0) })
			val rows = ArrayList<Pair<String, View>>()
			val groups = ArrayList<Triple<View, View, List<View>>>()
			for ((title, group) in listOf(R.string.on_board_near to lines.filter { it.near }, R.string.on_board_all to lines.filter { !it.near })) {
				if (group.isEmpty()) continue
				val name = text(getString(title), 13f, secondary()).apply { setPadding(dp(20), dp(16), dp(20), 0) }
				content.addView(name)
				val card = card(4)
				val views = group.map { line ->
					row(badge(line.agency, line.type, line.ref), typeName(line), null) { chooseDirection(line, again) }.also {
						card.addView(it)
						rows.add(line.ref to it)
					}
				}
				groups.add(Triple(name, card, views))
			}
			field.doAfterTextChanged { typed ->
				val wanted = typed.toString().trim()
				for ((ref, view) in rows) view.visibility = if (ref.contains(wanted, true)) View.VISIBLE else View.GONE
				for ((name, card, views) in groups) {
					val shown = if (views.any { it.visibility == View.VISIBLE }) View.VISIBLE else View.GONE
					name.visibility = shown
					card.visibility = shown
				}
			}
		}
	}

	private fun typeName(line: RideFinder.Line) = when {
		line.type == "subway" -> "Métro"
		line.type == "bus" -> "Bus"
		line.agency == "REM" -> "REM"
		else -> "Train"
	}

	private fun chooseDirection(line: RideFinder.Line, before: Page) {
		page(R.string.on_board_direction, before)
		kept.page = { chooseDirection(line, before) }
		find({ finder, _, now -> finder.directions(line, now) }) { directions ->
			if (directions == null) return@find failed()
			val card = card()
			for (direction in directions) {
				val end = if (direction.head == direction.lastStop) null else getString(R.string.on_board_ends, direction.lastStop)
				card.addView(row(badge(line.agency, line.type, line.ref), getString(R.string.on_board_toward, direction.head), end) {
					chooseStop(direction.pattern, null) { chooseDirection(line, before) }
				})
			}
		}
	}

	/** [seen] when the user picks the last stop instead of the next one. */
	private fun chooseStop(pattern: StmRouter.Pattern, next: Int?, seen: Boolean = false, before: Page? = null) {
		page(if (next == null) R.string.on_board_stop else R.string.on_board_fix_title, before)
		kept.page = { chooseStop(pattern, next, seen, before) }
		content.addView(LinearLayout(requireContext()).apply {
			background = rounded(ColorUtilities.getListBgColor(context, night), 12)
			clipToOutline = true
			for ((title, last) in listOf(R.string.on_board_stop_next to false, R.string.on_board_stop_seen to true)) {
				addView(text(getString(title), 15f, if (last == seen) Color.WHITE else primary()).apply {
					gravity = Gravity.CENTER
					minHeight = dp(44)
					isSelected = last == seen
					if (last == seen) background = rounded(ColorUtilities.getActiveColor(context, night), 12)
					setOnClickListener { if (last != seen) chooseStop(pattern, next, last, before) }
				}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
			}
		}, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
			.apply { setMargins(dp(16), dp(12), dp(16), 0) })
		find({ finder, _, _ -> finder.stops(pattern) }) { stops ->
			if (stops == null) return@find failed()
			val card = card()
			var marked: View? = null
			val shift = if (seen) 1 else 0
			for (following in 1..stops.lastIndex) {
				val here = following == next
				val row = text(stops[following - shift], 17f, if (here) ColorUtilities.getActiveColor(requireContext(), night) else primary()).apply {
					minHeight = dp(48)
					gravity = Gravity.CENTER_VERTICAL
					setPadding(dp(16), dp(4), dp(16), dp(4))
					if (here) typeface = medium()
					setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
					setOnClickListener { choose(pattern, following) }
				}
				card.addView(row)
				if (here) marked = row
			}
			marked?.let { row -> scroll.post { scroll.scrollTo(0, (card.top + row.top - dp(180)).coerceAtLeast(0)) } }
		}
	}

	private fun choose(pattern: StmRouter.Pattern, next: Int) {
		val location = app.locationProvider.lastKnownLocation
		find({ finder, _, now -> listOfNotNull(finder.ride(pattern, next, now, location?.let { OnBoard.fix(it, now) })) }) { found ->
			when {
				found == null -> failed()
				found.isEmpty() -> app.showShortToastMessage(R.string.on_board_no_trip)
				else -> confirm(found[0])
			}
		}
	}

	// Looks

	private fun page(title: Int, before: Page?) {
		back = before
		nextStops = null
		content.removeCallbacks(moveOn)
		pageNumber++
		content.removeAllViews()
		scroll.scrollTo(0, 0)
		val handle = if (night) R.color.text_color_tertiary_dark else R.color.text_color_tertiary_light
		content.addView(View(requireContext()).apply { background = rounded(ColorUtilities.getColor(context, handle), 3) },
			LinearLayout.LayoutParams(dp(36), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(6) })
		content.addView(LinearLayout(requireContext()).apply {
			gravity = Gravity.CENTER_VERTICAL
			setPadding(if (before == null) dp(20) else dp(4), dp(6), dp(20), 0)
			if (before != null) addView(ImageView(context).apply {
				setImageDrawable(app.uiUtilities.getPaintedIcon(AndroidUtils.getNavigationIconResId(context),
					ColorUtilities.getActiveColor(context, night)))
				scaleType = ImageView.ScaleType.CENTER
				contentDescription = getString(R.string.shared_string_back)
				setOnClickListener { before() }
			}, LinearLayout.LayoutParams(dp(48), dp(44)))
			addView(text(getString(title), 24f, primary()).apply {
				typeface = medium()
				gravity = Gravity.CENTER_VERTICAL
				minHeight = dp(44)
				ViewCompat.setAccessibilityHeading(this, true)
			})
		})
	}

	private fun card(top: Int = 12): LinearLayout {
		val card = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.VERTICAL
			background = rounded(ColorUtilities.getListBgColor(context, night), 12)
			clipToOutline = true
		}
		content.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
			.apply { setMargins(dp(16), dp(top), dp(16), 0) })
		return card
	}

	private fun badge(agency: String, type: String, ref: String): View = StmStyle.label(requireContext(), night, agency, type, ref)

	private fun row(badge: View, title: String, detail: String?, action: () -> Unit) = LinearLayout(requireContext()).apply {
		gravity = Gravity.CENTER_VERTICAL
		minimumHeight = dp(if (detail == null) 48 else 60)
		setPadding(dp(16), dp(6), dp(14), dp(6))
		setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
		addView(FrameLayout(context).apply {
			minimumWidth = dp(44)
			addView(badge, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
				Gravity.CENTER_VERTICAL))
		})
		addView(LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			setPaddingRelative(dp(12), 0, dp(10), 0)
			addView(text(title, 17f, primary()))
			if (detail != null) addView(text(detail, 15f, secondary()).apply { tag = DETAIL })
		}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
		addView(ImageView(context).apply { setImageResource(R.drawable.ic_settings_chevron) }, LinearLayout.LayoutParams(dp(16), dp(16)))
		setOnClickListener { action() }
	}

	private fun link(title: Int, action: () -> Unit) = text(getString(title), 17f, ColorUtilities.getActiveColor(requireContext(), night)).apply {
		minHeight = dp(48)
		gravity = Gravity.CENTER_VERTICAL
		setPadding(dp(16), dp(4), dp(16), dp(4))
		setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
		setOnClickListener { action() }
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
		private const val TAG = "OnBoardSheet"
		private const val DETAIL = "detail"
		private const val FIX = "fix"
		private const val HISTORY = 3600_000L

		/** [fix] to change the stop of the ride that was confirmed. */
		fun show(activity: MapActivity, fix: Boolean = false) {
			val manager = activity.supportFragmentManager
			if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
			OnBoardSheet().apply { arguments = Bundle().apply { putBoolean(FIX, fix) } }.show(manager, TAG)
		}
	}
}
