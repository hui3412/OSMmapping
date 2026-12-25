package net.osmand.plus.stm

import android.annotation.SuppressLint
import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.TabStopSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.mapmenu.MapSheetDialog
import net.osmand.plus.settings.enums.ThemeUsageContext
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import java.time.LocalDate
import kotlin.math.abs

/** All times of a stop, today or tomorrow. Tomorrow is only read when it is opened. */
class StopTimesSheet : BottomSheetDialogFragment() {

	/** Stays while the phone is turned, and is gone with the sheet. */
	internal class Times : ViewModel() {
		class Day(val date: LocalDate, val place: StmBoard.Place?)

		val days = arrayOfNulls<Day>(2)
		val loading = BooleanArray(2)
		var tab = 0
		/** The lines whose times are shown. Null until the first ones are known. */
		var open: HashSet<String>? = null
		var changed: (() -> Unit)? = null
		/** Read in the background. */
		@Volatile var closed = false

		override fun onCleared() {
			closed = true
			changed = null
			days.fill(null)
		}
	}

	private val app get() = requireContext().applicationContext as OsmandApplication
	private val times by lazy { ViewModelProvider(this)[Times::class.java] }
	private var night = false
	private lateinit var stop: MapStop
	private lateinit var content: LinearLayout
	/** Times go by, and at midnight today is another day. */
	private val refresh = Runnable { show(times.tab) }

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		val saved = requireArguments()
		fun list(key: String) = saved.getStringArrayList(key).orEmpty()
		stop = MapStop(StmRouter.Point(saved.getDouble(LAT), saved.getDouble(LON)), list(NAMES), list(CODES).toSet(), list(REFS).toSet())
		if (times.open == null) saved.getString(LINE)?.let { times.open = hashSetOf(it) }
		if (savedInstanceState != null) times.tab = savedInstanceState.getInt(TAB)
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		outState.putInt(TAB, times.tab)
	}

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		night = app.daynightHelper.isNightMode(ThemeUsageContext.OVER_MAP)
		val dialog = MapSheetDialog(requireContext(), night)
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
		return dialog
	}

	override fun onStart() {
		super.onStart()
		times.changed = { render() }
		show(times.tab)
	}

	override fun onStop() {
		times.changed = null
		content.removeCallbacks(refresh)
		super.onStop()
	}

	private fun date(tab: Int) = StopDepartures.now().toLocalDate().plusDays(tab.toLong())

	private fun show(tab: Int) {
		content.removeCallbacks(refresh)
		content.postDelayed(refresh, 30_000)
		times.tab = tab
		val date = date(tab)
		if (times.days[tab]?.date != date && !times.loading[tab]) {
			times.days[tab] = null
			val known = if (tab == 0) StopDepartures.recent(stop)?.takeIf { it.day == date } else null
			if (known != null) times.days[tab] = Times.Day(date, known.place) else load(tab, date)
		}
		render()
	}

	private fun load(tab: Int, date: LocalDate) {
		// Not the sheet itself, it may be another one after turning the phone
		val model = times
		val wanted = stop
		model.loading[tab] = true
		StmTimetable.askDay(app, date, wanted.point, { board ->
			Times.Day(date, board.atStop(wanted, if (tab == 0) 0 else StmBoard.NIGHT_END - DAY))
		}, { !model.closed }) { day ->
			model.loading[tab] = false
			if (!model.closed) {
				model.days[tab] = day
				model.changed?.invoke()
			}
		}
	}

	private fun render() {
		content.removeAllViews()
		val handle = if (night) R.color.text_color_tertiary_dark else R.color.text_color_tertiary_light
		content.addView(View(requireContext()).apply { background = rounded(ColorUtilities.getColor(context, handle), 3) },
			LinearLayout.LayoutParams(dp(36), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(6) })
		content.addView(text(requireArguments().getString(TITLE).orEmpty(), 24f, primary()).apply {
			typeface = medium()
			setPadding(dp(16), dp(8), dp(16), dp(8))
			ViewCompat.setAccessibilityHeading(this, true)
		})
		content.addView(tabs(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { setMargins(dp(16), 0, dp(16), 0) })

		val tab = times.tab
		val day = times.days[tab]
		if (day == null) return message(if (times.loading[tab]) R.string.departures_loading else R.string.nearby_failed)
		// A night belongs to the day before it
		val from = if (tab == 0) StmBoard.seconds(day.date, StopDepartures.now()) else StmBoard.NIGHT_END - DAY
		val lines = day.place?.lines.orEmpty().mapNotNull { line ->
			val list = line.departures.filter { it.time in from until StmBoard.NIGHT_END }
			if (list.isEmpty()) null else line to list
		}
		if (lines.isEmpty()) return message(if (tab == 0) R.string.departures_none_today else R.string.departures_none_tomorrow)
		val open = times.open ?: HashSet<String>().also { set ->
			if (lines.size <= FEW) lines.mapTo(set) { key(it.first) }
			times.open = set
		}
		val card = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.VERTICAL
			background = rounded(ColorUtilities.getListBgColor(context, night), 12)
			clipToOutline = true
		}
		for ((line, list) in lines) {
			if (card.childCount > 0) card.addView(View(requireContext()).apply {
				setBackgroundColor(ColorUtilities.getColor(context, if (night) R.color.divider_color_dark else R.color.divider_color_light))
			}, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(16) })
			card.addView(section(line, list, open, from.takeIf { tab == 0 }, day.date))
		}
		content.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
			.apply { setMargins(dp(16), dp(12), dp(16), 0) })
	}

	private fun message(id: Int) {
		content.addView(text(getString(id), 17f, secondary()).apply { setPadding(dp(16), dp(16), dp(16), 0) })
	}

	private fun tabs() = LinearLayout(requireContext()).apply {
		background = rounded(ColorUtilities.getColor(context,
			if (night) R.color.search_field_background_dark else R.color.search_field_background_light), 10)
		setPadding(dp(2), dp(2), dp(2), dp(2))
		for ((tab, name) in listOf(R.string.departures_today, R.string.departures_tomorrow).withIndex()) {
			addView(text(getString(name), 15f, primary()).apply {
				gravity = Gravity.CENTER
				isSelected = tab == times.tab
				if (isSelected) {
					typeface = medium()
					// Lighter than the field in both themes
					background = rounded(if (night) ColorUtilities.getColor(context, R.color.route_screen_separator_dark)
						else ColorUtilities.getListBgColor(context, night), 8)
				}
				setOnClickListener { if (tab != times.tab) show(tab) }
			}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
		}
	}

	/** A line that opens to all its times. [now] is null for another day, where minutes say nothing. */
	private fun section(line: StmBoard.Line, list: List<StmBoard.Departure>, open: HashSet<String>, now: Int?, day: LocalDate): View {
		val key = key(line)
		val section = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
		val chevron = ImageView(requireContext()).apply { setImageResource(R.drawable.ic_settings_chevron) }
		var table: TextView? = null
		var header: View? = null
		fun update() {
			val shown = key in open
			header?.let { ViewCompat.setStateDescription(it, getString(if (shown) R.string.access_expanded_list else R.string.access_collapsed_list)) }
			chevron.rotation = if (shown) -90f else 90f
			if (shown && table == null) table = hours(line, list, day).also { section.addView(it) }
			table?.visibility = if (shown) View.VISIBLE else View.GONE
		}
		val first = StmBoard.clock(list.first().time)
		val mark = if (list.any { it.estimated }) "≈ " else ""
		val next = if (now == null) mark + first else StmBoard.due(list.first(), now, getString(R.string.nearby_now))
		val span = if (list.size > 1) mark + first + " – " + StmBoard.clock(list.last().time) else if (next.endsWith(first)) "" else first
		section.addView(StmStyle.row(requireContext(), night, line, next, span).apply {
			header = this
			setPadding(dp(16), dp(4), dp(14), dp(4))
			addView(chevron, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(8) })
			setOnClickListener {
				if (!open.remove(key)) open.add(key)
				update()
			}
		})
		update()
		return section
	}

	/** Like the sign at a stop: the hour, then its minutes. A tap opens the run whose time is closest to the finger. */
	@SuppressLint("ClickableViewAccessibility")
	private fun hours(line: StmBoard.Line, list: List<StmBoard.Departure>, day: LocalDate): TextView {
		val result = SpannableStringBuilder()
		fun open(departure: StmBoard.Departure) {
			(activity as? MapActivity)?.let { LineSheet.show(it, day, line, departure) }
		}
		val places = ArrayList<Pair<Int, StmBoard.Departure>>()
		// Wide enough for the hour with large text too
		val column = maxOf(dp(HOUR), AndroidUtils.spToPx(requireContext(), HOUR.toFloat()))
		for ((hour, times) in list.groupBy { it.time / 3600 }) {
			if (result.isNotEmpty()) result.append("\n")
			val start = result.length
			result.append(getString(R.string.departures_hour, hour % 24))
			result.setSpan(ForegroundColorSpan(secondary()), start, result.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
			result.append("\t")
			for ((index, departure) in times.withIndex()) {
				if (index > 0) result.append("   ")
				val at = result.length
				places.add(at to departure)
				result.append("%02d".format(java.util.Locale.US, departure.time / 60 % 60))
				// For TalkBack, which offers each time as a link
				result.setSpan(object : ClickableSpan() {
					override fun onClick(widget: View) = open(departure)
					override fun updateDrawState(paint: TextPaint) = Unit
				}, at, result.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
			}
		}
		result.setSpan(TabStopSpan.Standard(column), 0, result.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
		result.setSpan(LeadingMarginSpan.Standard(0, column), 0, result.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
		return text("", 16f, primary()).apply {
			text = result
			fontFeatureSettings = "tnum"
			setLineSpacing(dp(4).toFloat(), 1f)
			setPadding(dp(16), dp(2), dp(16), dp(10))
			var touched = 0
			setOnTouchListener { _, event ->
				touched = getOffsetForPosition(event.x, event.y)
				false
			}
			setOnClickListener { open(places.minBy { (at, _) -> abs(at + 1 - touched) }.second) }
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
		internal const val TAG = "StopTimesSheet"
		private const val DAY = 86400
		private const val HOUR = 56
		/** So few lines are open from the start. */
		private const val FEW = 2
		private const val LAT = "lat"
		private const val LON = "lon"
		private const val NAMES = "names"
		private const val CODES = "codes"
		private const val REFS = "refs"
		private const val TITLE = "title"
		private const val LINE = "line"
		private const val TAB = "tab"

		private fun key(line: StmBoard.Line) = line.ref + "/" + line.head

		internal fun show(activity: MapActivity, stop: MapStop, title: String, line: StmBoard.Line?) {
			val manager = activity.supportFragmentManager
			if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
			StopTimesSheet().apply {
				arguments = Bundle().apply {
					putDouble(LAT, stop.point.lat)
					putDouble(LON, stop.point.lon)
					putStringArrayList(NAMES, ArrayList(stop.names))
					putStringArrayList(CODES, ArrayList(stop.codes))
					putStringArrayList(REFS, ArrayList(stop.refs))
					putString(TITLE, title)
					if (line != null) putString(LINE, key(line))
				}
			}.show(manager, TAG)
		}
	}
}
