package net.osmand.plus.stm

import android.content.Context
import android.view.ViewGroup
import android.widget.LinearLayout
import net.osmand.data.LatLon
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.utils.AndroidUtils
import java.time.LocalDate

/** The lines that fit what is typed in the search, above the results. A tap opens the page of the line. */
class LineSearchRows(context: Context, private val night: Boolean) : LinearLayout(context) {
	private val app = context.applicationContext as OsmandApplication
	private var asked = ""
	/** Numbers that no line has. */
	private val unknown = HashSet<String>()

	init {
		orientation = VERTICAL
	}

	/** An empty [text] takes the rows away. */
	fun show(activity: MapActivity?, text: String) {
		if (text.trim() == asked) return
		asked = text.trim()
		val question = asked
		val search = LineSearch.parse(question)
		val center = activity?.mapView?.let { LatLon(it.latitude, it.longitude) }
		val here = listOfNotNull(app.locationProvider.lastKnownLocation?.let { LatLon(it.latitude, it.longitude) }, center)
			.firstOrNull { StopMatch.covers(it.latitude, it.longitude) }?.let { StmRouter.Point(it.latitude, it.longitude) }
		if (activity == null || search == null || here == null) return removeAllViews()
		// Those for "2" are wrong for "24", which takes a moment to find
		for (i in childCount - 1 downTo 0) if (!search.mayFit(getChildAt(i).tag as StmBoard.Line)) removeViewAt(i)
		val wanted = { asked == question && isAttachedToWindow }
		StmTimetable.ask(app, { board, now -> Triple(board.day, now, search.find(board, here, now)) }, { result ->
			if (wanted()) {
				removeAllViews()
				if (result != null) {
					val (day, now, found) = result
					for (one in found) add(activity, day, one, StmBoard.due(one.departure, now, app.getString(R.string.nearby_now)).takeIf { one.departure.time >= now }.orEmpty())
					if (search.wantsOneLine && !search.isIn(found) && question !in unknown) later(activity, search, question, here, day, 1, wanted)
				}
			}
		}, wanted)
	}

	/** Some lines do not run every day. */
	private fun later(activity: MapActivity, search: LineSearch, question: String, here: StmRouter.Point, today: LocalDate, days: Int, wanted: () -> Boolean) {
		val day = today.plusDays(days.toLong())
		var exists = false
		StmTimetable.askDay(app, day, { _ -> { pattern -> (search.rank(pattern) == 0).also { if (it) exists = true } } },
			{ board -> search.find(board, here, 0).also { if (search.isIn(it)) exists = true } }, wanted) { found ->
			if (!wanted()) return@askDay
			val one = found?.firstOrNull()?.takeIf { search.isIn(listOf(it)) }
			if (one != null) add(activity, day, one, StmPlanner.dayLabel(day) + " " + StmBoard.clock(one.departure.time), 0)
			else if (exists && days < DAYS) later(activity, search, question, here, today, days + 1, wanted)
			else if (found != null && !exists) unknown.add(question)
		}
	}

	private fun add(activity: MapActivity, day: LocalDate, found: LineSearch.Found, next: String, at: Int = -1) {
		val line = found.line.run { StmBoard.Line(agency, type, this.line, ref, found.ends, departures) }
		addView(StmStyle.row(context, night, line, next, found.stop.orEmpty()).apply {
			tag = line
			setBackgroundResource(R.drawable.bg_list_card_round)
			foreground = context.getDrawable(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
			setOnClickListener {
				AndroidUtils.hideSoftKeyboard(activity, this)
				LineSheet.show(activity, day, found.line, found.departure, fromSearch = true)
			}
		}, at, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = AndroidUtils.dpToPx(context, 6f) })
	}

	companion object {
		private const val DAYS = 7
	}
}
