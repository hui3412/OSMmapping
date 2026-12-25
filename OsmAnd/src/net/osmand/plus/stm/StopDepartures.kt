package net.osmand.plus.stm

import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import net.osmand.data.Amenity
import net.osmand.data.TransportStop
import net.osmand.data.TransportStopMatcher
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.mapcontextmenu.MenuBuilder
import net.osmand.plus.transport.TransportStopRoute
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** The next departures on the page of a bus stop or station. */
internal object StopDepartures {

	/** What leaves from a stop for the rest of a loaded day. [place] is null when the stop is not in the timetable. */
	class Found(val day: LocalDate, val place: StmBoard.Place?)

	private const val KEEP = 6
	private val zone = ZoneId.of("America/Toronto")
	private val number = Regex("\\b\\d{5}\\b")

	// Only the times of these stops, a few kilobytes each. The page is there at once after turning the phone.
	private val recent = object : LinkedHashMap<MapStop, Found>(KEEP, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MapStop, Found>?) = size > KEEP
	}
	private var tapped: StmBoard.Place? = null

	fun now(): LocalDateTime = LocalDateTime.now(zone)

	/** Call on the main thread. */
	fun recent(stop: MapStop): Found? = recent[stop]?.takeIf { StmBoard.covers(it.day, now()) }

	/** [wanted] is asked in the background, the answer comes on the main thread. Null means that it failed. */
	fun load(app: OsmandApplication, stop: MapStop, wanted: () -> Boolean, answer: (Found?) -> Unit) {
		StmTimetable.ask(app, { board, now -> Found(board.day, board.atStop(stop, now)) }, { found ->
			if (found != null) recent[stop] = found
			answer(found)
		}, wanted)
	}

	/** A stop of the Nearby sheet is about to open on the map, where it is only a point with a name. */
	fun onTapped(place: StmBoard.Place) {
		tapped = place
	}

	/** Adds the departures when the page is about a stop where the timetable applies. */
	@JvmStatic
	fun build(builder: MenuBuilder, parent: ViewGroup, relayout: Runnable) {
		val stop = stopOf(builder) ?: return
		if (!StopMatch.covers(stop.point.lat, stop.point.lon) || recent(stop)?.let { it.place == null } == true) return
		parent.addView(StopDeparturesView(builder.mapActivity, stop, builder.isNightMode, relayout),
			LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
	}

	private fun stopOf(builder: MenuBuilder): MapStop? {
		val menu = builder.mapContextMenu ?: return null
		val routes = menu.localTransportStopRoutes.orEmpty()
		val stop = menu.getObject() as? TransportStop
		val amenity = stop?.amenity ?: builder.amenity
		if (stop == null && (amenity == null || routes.isEmpty() && !isStop(amenity))) {
			val at = builder.latLon ?: return null
			val place = tapped?.takeIf { menu.getObject() == null } ?: return null
			if (place.point.distance(StmRouter.Point(at.latitude, at.longitude)) > 5) return null
			return MapStop(place.point, listOf(place.name), emptySet(), emptySet())
		}
		val location = stop?.location ?: amenity?.location ?: return null
		val names = (listOfNotNull(amenity?.name, stop?.name) + stopNames(routes)).filter { it.isNotBlank() }.distinct()
		val codes = (names + listOfNotNull(amenity?.getAdditionalInfo("ref"), amenity?.getAdditionalInfo("local_ref")))
			.flatMap { name -> number.findAll(name).map { it.value } }.toSet()
		return MapStop(StmRouter.Point(location.latitude, location.longitude), names, codes,
			routes.mapNotNull { it.route?.ref }.toSet())
	}

	private fun stopNames(routes: List<TransportStopRoute>) =
		routes.mapNotNull { route -> route.stop?.takeIf { !it.isMissingStop }?.name }

	private fun isStop(amenity: Amenity) = amenity.type != null && TransportStopMatcher.isPublicTransportStop(amenity)
}

@SuppressLint("ViewConstructor")
private class StopDeparturesView(private val map: MapActivity, private val stop: MapStop, private val night: Boolean,
	private val relayout: Runnable) : LinearLayout(map) {

	private val app = map.applicationContext as OsmandApplication
	private var found = StopDepartures.recent(stop)
	private var asked = false
	private var showAll = false
	/** Read in the background. */
	@Volatile private var closed = false
	private val refresh = Runnable { refresh() }

	init {
		orientation = VERTICAL
		if (found != null) render() else {
			// Keeps the place, so that what is below hardly moves
			render(context.getString(R.string.nearby_loading))
			minimumHeight = dp(HEADER + ROW + ROW * (stop.refs.size * 2).coerceIn(2, 6))
		}
	}

	override fun onAttachedToWindow() {
		super.onAttachedToWindow()
		// The first look follows when the window is visible
		closed = false
	}

	override fun onDetachedFromWindow() {
		super.onDetachedFromWindow()
		closed = true
		asked = false
		removeCallbacks(refresh)
	}

	override fun onWindowVisibilityChanged(visibility: Int) {
		super.onWindowVisibilityChanged(visibility)
		if (visibility == VISIBLE && isAttachedToWindow) refresh() else removeCallbacks(refresh)
	}

	private fun refresh() {
		removeCallbacks(refresh)
		if (closed) return
		val known = found
		if (known != null && StmBoard.covers(known.day, StopDepartures.now())) {
			if (known.place != null) {
				render()
				postDelayed(refresh, REFRESH)
			}
			return
		}
		if (asked) return
		asked = true
		StopDepartures.load(app, stop, { !closed }) { result ->
			asked = false
			if (!closed) {
				found = result
				minimumHeight = 0
				if (result == null) {
					// Often only short of memory for a moment
					render(context.getString(R.string.nearby_failed))
					postDelayed(refresh, REFRESH)
				} else if (result.place == null) visibility = GONE else {
					visibility = VISIBLE
					render()
					postDelayed(refresh, REFRESH)
				}
				relayout.run()
			}
		}
	}

	private fun render(message: String? = null) {
		removeAllViews()
		addView(text(context.getString(R.string.departures_title), 13f, ColorUtilities.getSecondaryTextColor(context, night)).apply {
			setPadding(dp(16), dp(10), dp(16), dp(2))
			ViewCompat.setAccessibilityHeading(this, true)
		})
		val now = found?.let { StmBoard.seconds(it.day, StopDepartures.now()) } ?: 0
		val rows = found?.place?.lines.orEmpty().mapNotNull { line ->
			val next = line.departures.asSequence().filter { it.time >= now }.take(3).toList()
			if (next.isEmpty()) null else line to next
		}
		val note = message ?: if (rows.isEmpty()) context.getString(R.string.nearby_nothing) else null
		if (note != null) {
			addView(text(note, 15f, ColorUtilities.getSecondaryTextColor(context, night)).apply {
				gravity = Gravity.CENTER_VERTICAL
				minHeight = dp(ROW)
				setPadding(dp(16), 0, dp(16), 0)
			})
		}
		val count = if (showAll || rows.size <= MOST + 1) rows.size else MOST
		for ((line, next) in rows.take(count)) {
			addView(StmStyle.row(context, night, line, next, now).apply {
				setOnClickListener { found?.let { LineSheet.show(map, it.day, line, next[0]) } }
			})
		}
		if (count < rows.size) addView(link(context.getString(R.string.departures_more, rows.size - count)) {
			showAll = true
			render()
			relayout.run()
		})
		if (message == null) addView(link(context.getString(R.string.departures_all)) { open() })
		addView(View(context).apply {
			setBackgroundColor(ColorUtilities.getColor(context, if (night) R.color.divider_color_dark else R.color.divider_color_light))
		}, LayoutParams(LayoutParams.MATCH_PARENT, dp(1)))
	}

	private fun open() {
		StopTimesSheet.show(map, stop, found?.place?.name ?: return, null)
	}

	private fun link(value: String, action: () -> Unit) = text(value, 15f, ColorUtilities.getActiveColor(context, night)).apply {
		gravity = Gravity.CENTER_VERTICAL
		minHeight = dp(ROW)
		setPadding(dp(16), 0, dp(16), 0)
		setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
		setOnClickListener { action() }
	}

	private fun text(value: String, size: Float, color: Int) = TextView(context).apply {
		text = value
		textSize = size
		setTextColor(color)
		ellipsize = TextUtils.TruncateAt.END
	}

	private fun dp(value: Int) = AndroidUtils.dpToPx(context, value.toFloat())

	companion object {
		private const val REFRESH = 30_000L
		private const val HEADER = 32
		private const val ROW = 48
		/** A large station has many lines. The rest is one tap away. */
		private const val MOST = 8
	}
}
