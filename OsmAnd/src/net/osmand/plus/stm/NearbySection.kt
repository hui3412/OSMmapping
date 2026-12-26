package net.osmand.plus.stm

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import net.osmand.Location
import net.osmand.plus.OsmAndLocationProvider
import net.osmand.plus.OsmAndLocationProvider.OsmAndLocationListener
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.batterysaver.BatterySaver
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.util.MapUtils

/**
 * The next departures on the map's bottom card. Its height does not change while departures come and go, because the
 * other map buttons are placed above the card.
 */
@SuppressLint("ViewConstructor")
class NearbySection(context: Context) : LinearLayout(context), OsmAndLocationListener {

	private val app = context.applicationContext as OsmandApplication
	private var activity: MapActivity? = null
	private var night = false
	private var wanted = false
	private var running = false
	private var rowCount = 0
	private var shown: NearbyDepartures? = null
	private var shownAt = 0L
	private var failed = false
	private var askedAt: Location? = null
	private var touchArea: Rect? = null
	private var iconArea: Rect? = null

	private val header = LinearLayout(context)
	private val title = TextView(context)
	private val arrow = ImageView(context)
	private val onBoard = ImageView(context)
	private val rows = LinearLayout(context)
	private val message = TextView(context)
	private val refresh = Runnable { refresh() }

	init {
		orientation = VERTICAL
		visibility = GONE
		setPadding(0, 0, 0, dp(8))
		// A tap beside the rows opens the list too, for a screen reader the title is enough
		importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO

		title.setText(R.string.nearby_departures)
		title.textSize = 13f
		arrow.setImageResource(R.drawable.ic_settings_chevron)
		addView(header.apply {
			gravity = Gravity.CENTER_VERTICAL
			setPadding(dp(16), 0, dp(16), dp(2))
			setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
			setOnClickListener { open() }
			addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
			// As high as the arrow for the layout, so the card stays the same
			addView(onBoard, LayoutParams(dp(TOUCH), dp(TOUCH)).apply {
				topMargin = -dp(TOUCH_AROUND)
				bottomMargin = -dp(TOUCH_AROUND)
				marginEnd = dp(2)
			})
			clipChildren = false
			addView(arrow, LayoutParams(dp(14), dp(14)))
		})

		rows.orientation = VERTICAL
		message.textSize = 15f
		message.gravity = Gravity.CENTER_VERTICAL
		message.minHeight = dp(36)
		message.setPadding(dp(16), 0, dp(16), 0)
		addView(FrameLayout(context).apply {
			addView(rows)
			addView(message, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
		})
		message.setOnClickListener { open() }
		setOnClickListener { open() }

		clipChildren = false
		onBoard.scaleType = ImageView.ScaleType.FIT_CENTER
		onBoard.setPadding(dp(13), dp(13), dp(13), dp(13))
		onBoard.contentDescription = context.getString(R.string.on_board_open)
		onBoard.setOnClickListener { activity?.let { OnBoardSheet.show(it) } }
	}

	/** [enabled] in transit profiles, [onScreen] while the card itself is visible. */
	fun update(enabled: Boolean, onScreen: Boolean, nightMode: Boolean, mapActivity: MapActivity?) {
		activity = mapActivity
		if (!enabled) {
			if (visibility != GONE) visibility = GONE
			clearTouchArea()
			wanted = false
			shown = null
			failed = false
			startOrStop()
			StmTimetable.releaseUnused()
			return
		}
		val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
		val count = if (landscape) 1 else app.settings.NEARBY_ROWS.get().coerceIn(1, 3)
		if (night != nightMode || rowCount != count) {
			night = nightMode
			rowCount = count
			render()
		}
		if (visibility != VISIBLE) visibility = VISIBLE
		val mode = app.settings.applicationMode
		val offered = if (mode == ApplicationMode.TIMETABLE || mode == ApplicationMode.MIXED) VISIBLE else GONE
		if (onBoard.visibility != offered) onBoard.visibility = offered
		wanted = onScreen
		startOrStop()
	}

	/**
	 * The title and the icon are low, so they can be touched a bit above this section and a bit into the first row: the
	 * icon in its whole [TOUCH] square, the title beside it.
	 */
	override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
		super.onLayout(changed, l, t, r, b)
		val icon = if (onBoard.visibility != VISIBLE) null else
			Rect(onBoard.left, onBoard.top, onBoard.right, onBoard.bottom).apply { offset(header.left, header.top) }
		val whole = Rect(header.left, header.top - dp(TOUCH_AROUND), header.right, header.bottom + dp(TOUCH_AROUND) - header.paddingBottom)
		val onCard = Rect(whole).apply { offset(l, t) }
		if (onCard == touchArea && icon == iconArea) return
		touchArea = onCard
		iconArea = icon
		touchDelegate = Areas(whole, icon)
		(parent as? View)?.touchDelegate = Areas(onCard, icon?.let { Rect(it).apply { offset(l, t) } })
	}

	private inner class Areas(whole: Rect, icon: Rect?) : TouchDelegate(whole, header) {
		private val first = icon?.let { TouchDelegate(it, onBoard) }

		override fun onTouchEvent(event: MotionEvent) = first?.onTouchEvent(event) == true || super.onTouchEvent(event)
	}

	/** Before the first row, which would take a touch that is meant for the title above it. */
	override fun onInterceptTouchEvent(event: MotionEvent): Boolean =
		event.actionMasked == MotionEvent.ACTION_DOWN && event.y < header.bottom + dp(TOUCH_AROUND) - header.paddingBottom

	private fun clearTouchArea() {
		if (touchArea == null) return
		touchArea = null
		iconArea = null
		touchDelegate = null
		(parent as? View)?.touchDelegate = null
	}

	override fun onAttachedToWindow() {
		super.onAttachedToWindow()
		startOrStop()
	}

	override fun onDetachedFromWindow() {
		super.onDetachedFromWindow()
		stop()
	}

	override fun onWindowVisibilityChanged(visibility: Int) {
		super.onWindowVisibilityChanged(visibility)
		startOrStop()
	}

	private fun startOrStop() {
		// Also false after the activity has stopped, for example with the screen off
		if (!wanted || !isAttachedToWindow || windowVisibility != VISIBLE) return stop()
		if (running) return
		running = true
		if (SystemClock.elapsedRealtime() - shownAt > OLD && shown != null) {
			shown = null
			render()
		}
		app.locationProvider.addLocationListener(this)
		refresh()
	}

	private fun stop() {
		if (!running) return
		running = false
		app.locationProvider.removeLocationListener(this)
		removeCallbacks(refresh)
	}

	override fun updateLocation(location: Location?) {
		if (location == null) return
		RecentPositions.add(location)
		val before = askedAt
		if (before == null || MapUtils.getDistance(before.latitude, before.longitude, location.latitude, location.longitude) > MOVED) {
			askedAt = location
			post(refresh)
		}
	}

	private fun refresh() {
		removeCallbacks(refresh)
		if (!running) return
		postDelayed(refresh, if (BatterySaver.isOn()) 2 * REFRESH else REFRESH)
		val location = app.locationProvider.lastKnownLocation ?: app.locationProvider.lastStaleKnownLocation
		askedAt = location
		if (location == null) {
			shown = null
			render()
			return
		}
		StmTimetable.nearby(app, location.latitude, location.longitude) { result ->
			if (wanted) {
				shown = result
				shownAt = SystemClock.elapsedRealtime()
				failed = result == null
				render()
			}
		}
	}

	private fun render() {
		val departures = shown
		val places = departures?.places
		val allowed = OsmAndLocationProvider.isLocationPermissionAvailable(app)
		val list = if (places == null) emptyList() else StmBoard.rows(places, departures.now, rowCount)
		val text = when {
			departures == null && !allowed -> R.string.nearby_turn_on_location
			departures == null && askedAt == null -> R.string.nearby_no_location
			departures == null && failed -> R.string.nearby_failed
			departures == null -> R.string.nearby_loading
			places == null -> R.string.nearby_no_stops
			list.isEmpty() -> R.string.nearby_nothing
			else -> 0
		}
		title.setTextColor(ColorUtilities.getSecondaryTextColor(context, night))
		onBoard.setImageDrawable(app.uiUtilities.getPaintedIcon(R.drawable.ic_action_bus_dark, ColorUtilities.getActiveColor(context, night)))
		message.setTextColor(ColorUtilities.getSecondaryTextColor(context, night))
		message.visibility = if (text != 0) VISIBLE else GONE
		if (text != 0) message.setText(text)
		// One line is enough where there is nothing to wait for
		rows.visibility = if (text == R.string.nearby_no_stops || text == R.string.nearby_turn_on_location) GONE else VISIBLE
		rows.removeAllViews()
		for (index in 0 until rowCount) {
			val row = list.getOrNull(index)
			rows.addView(if (row != null) rowView(row, departures!!) else emptyRow(),
				LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
		}
	}

	private fun rowView(row: StmBoard.Row, near: NearbyDepartures): View {
		val now = near.now
		// The first one is the next that can still be caught
		val next = row.line.departures.filter { it.time >= row.departure.time }.take(2)
		return rowView(StmStyle.label(context, night, row.line.agency, row.line.type, row.line.ref), row.line.head, row.place.name,
			StmBoard.due(row.departure, now, context.getString(R.string.nearby_now)), StmBoard.times(next, now)).apply {
			setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
			setOnClickListener { activity?.let { LineSheet.show(it, near.day, row.line, row.departure) } }
		}
	}

	/** Same height as the others, so the card does not move. */
	private fun emptyRow(): View = rowView(StmStyle.label(context, night, "STM", "bus", "0"), "A", "A", "0", "0")
		.apply { visibility = INVISIBLE }

	private fun rowView(badge: View, head: String, stop: String, due: String, time: String): View {
		fun line(value: String, size: Float, color: Int) = TextView(context).apply {
			text = value
			textSize = size
			setTextColor(color)
			maxLines = 1
			ellipsize = TextUtils.TruncateAt.END
		}
		val primary = ColorUtilities.getPrimaryTextColor(context, night)
		return LinearLayout(context).apply {
			gravity = Gravity.CENTER_VERTICAL
			minimumHeight = dp(48)
			setPadding(dp(16), dp(2), dp(16), dp(2))
			addView(FrameLayout(context).apply {
				addView(badge, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
				minimumWidth = dp(44)
			})
			addView(LinearLayout(context).apply {
				orientation = VERTICAL
				setPaddingRelative(dp(10), 0, dp(10), 0)
				addView(line(head, 15f, primary))
				addView(line(stop, 13f, ColorUtilities.getSecondaryTextColor(context, night)))
			}, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
			addView(LinearLayout(context).apply {
				orientation = VERTICAL
				// Both are as wide as the wider one
				addView(StmStyle.due(context, night, due).apply { gravity = Gravity.END })
				addView(line(time, 13f, ColorUtilities.getSecondaryTextColor(context, night)).apply { gravity = Gravity.END })
			})
		}
	}

	private fun open() {
		val map = activity ?: return
		if (!OsmAndLocationProvider.isLocationPermissionAvailable(map)) {
			OsmAndLocationProvider.requestFineLocationPermissionIfNeeded(map)
		} else if (askedAt != null) {
			NearbySheet.show(map)
		}
	}

	private fun dp(value: Int) = AndroidUtils.dpToPx(context, value.toFloat())

	companion object {
		private const val REFRESH = 30_000L
		private const val MOVED = 100.0
		private const val OLD = 120_000L
		private const val TOUCH = 44
		private const val TOUCH_AROUND = 15
	}
}
