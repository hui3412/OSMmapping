package net.osmand.plus.stops

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import net.osmand.data.LatLon
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.helpers.AndroidUiHelper
import net.osmand.plus.helpers.TargetPoint
import net.osmand.plus.helpers.WaypointDialogHelper
import net.osmand.plus.routepreparationmenu.AddPointBottomSheetDialog
import net.osmand.plus.routepreparationmenu.MapRouteInfoMenu
import net.osmand.plus.routepreparationmenu.RouteScreenStyle
import net.osmand.plus.routepreparationmenu.WaypointsFragment
import net.osmand.plus.routepreparationmenu.data.PointType
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.stm.ScheduledResult
import net.osmand.plus.stm.StmPlanner
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.OsmAndFormatter
import net.osmand.plus.utils.UiUtilities
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The stops and the destination in the grey From / To group of the route screen, in the order of the trip, with
 * "Add stop" and "Find best order" below. Without stops the normal To row stays, and only "Add stop" is added.
 */
class StopRows(private val menu: MapRouteInfoMenu) {

	/** The destination may move too when looking for the best order. Only for this destination. */
	private var freeEnd: LatLon? = null
	private var dragging = false
	private var scrolled = 0
	private var bestOrder: BestOrder? = null

	/** Follows a change of the stops, the route, the mode or the theme. */
	fun update(mainView: View, night: Boolean) {
		// The rows are in the user's hand, they are built again after that
		if (dragging) return
		val activity = menu.mapActivity ?: return
		val group = mainView.findViewById<LinearLayout>(R.id.stops_container) ?: return
		val app = activity.app
		val destination = app.targetPointsHelper.pointToNavigate
		val following = app.routingHelper.currentGPXRoute != null
		group.removeAllViews()
		AndroidUiHelper.updateVisibility(group, destination != null && !following)
		if (destination == null || following) return
		val stops = app.targetPointsHelper.intermediatePointsNavigation
		val mode = app.routingHelper.appMode
		val view = Builder(activity, group.context, night)
		if (stops.isNotEmpty()) {
			// The destination is one of the rows, so that it can be moved
			AndroidUiHelper.updateVisibility(mainView.findViewById(R.id.ToLayout), false)
			view.places(group, stops + destination)
		}
		// The offline map transit of OsmAnd knows no stops
		val known = !app.routingHelper.isPublicTransportMode || mode == ApplicationMode.TIMETABLE || mode == ApplicationMode.MIXED
		if (!known && stops.isEmpty()) {
			AndroidUiHelper.updateVisibility(group, false)
			return
		}
		val sortable = OrderSearch.kindOf(mode) != null
		val free = freeEnd == destination.latLon
		view.actions(group, known, stops.isNotEmpty(), sortable && (stops.size > 1 || stops.size == 1 && free), free)
		if (sortable && stops.isNotEmpty()) view.endSwitch(group, destination, free)
	}

	fun onPause() {
		bestOrder?.dismiss()
		bestOrder = null
		dragging = false
	}

	private fun apply(activity: MapActivity, order: List<TargetPoint>) {
		activity.app.targetPointsHelper.reorderAllTargetPoints(order, true)
		WaypointDialogHelper.updateControls(activity)
	}

	private fun stayChanged(app: OsmandApplication) {
		StmPlanner.settingChanged(app, "stm_stay")
		menu.updateMenu()
	}

	/** When each stop is reached, or null while that is not known. */
	private fun arrivals(app: OsmandApplication, stops: List<TargetPoint>): List<String>? {
		val routing = app.routingHelper
		if (routing.isPublicTransportMode) {
			val transit = app.transportRoutingHelper
			val visits = ((transit.currentRouteResult ?: transit.routes?.firstOrNull()) as? ScheduledResult)?.visits ?: return null
			return visits.takeIf { list -> list.map { it.location } == stops.map { it.latLon } }?.map { StmPlanner.clock(it.arrive) }
		}
		if (!routing.isRouteCalculated || routing.isFollowingMode) return null
		var stayed = 0
		return stops.mapIndexed { index, stop ->
			val seconds = routing.getLeftTimeNextIntermediate(index)
			if (seconds <= 0) return null
			OsmAndFormatter.getFormattedTimeShort((seconds + stayed).toLong(), true).also { stayed += StopStays.seconds(app.settings, stop.latLon) }
		}
	}

	private inner class Builder(private val activity: MapActivity, private val context: Context, private val night: Boolean) {
		private val app = activity.app
		private val active = ColorUtilities.getActiveColor(context, night)
		private val primary = ColorUtilities.getPrimaryTextColor(context, night)
		private val secondary = ColorUtilities.getSecondaryTextColor(context, night)

		private fun dp(size: Float) = AndroidUtils.dpToPx(context, size)
		/** All rows are equally high, also with large text, which makes moving them simple. */
		private val rowHeight = max(dp(48f), AndroidUtils.spToPx(context, 34f) + dp(10f))

		private fun name(place: TargetPoint) = place.getRoutePointDescription(activity, false)

		private fun ripple(view: View) {
			view.setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
		}

		private fun divider() = View(context).apply {
			setBackgroundColor(ColorUtilities.getColor(context, RouteScreenStyle.getSeparatorColorId(night)))
		}

		private fun addDivider(row: FrameLayout) = row.addView(divider(),
			FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1f), Gravity.TOP).apply { marginStart = dp(52f) })

		private fun label(size: Float, color: Int) = TextView(context).apply {
			textSize = size
			setTextColor(color)
			maxLines = 1
			ellipsize = android.text.TextUtils.TruncateAt.END
			textAlignment = View.TEXT_ALIGNMENT_VIEW_START
		}

		private fun button(@DrawableRes icon: Int, description: String) = ImageView(context).apply {
			setImageDrawable(app.uiUtilities.getPaintedIcon(icon, secondary))
			scaleType = ImageView.ScaleType.CENTER
			contentDescription = description
		}

		fun places(group: LinearLayout, places: List<TargetPoint>) {
			val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
			val scroll = StopScrollView(context).apply {
				isVerticalScrollBarEnabled = true
				overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
				addView(list)
			}
			val arrivals = arrivals(app, places.dropLast(1))
			places.forEachIndexed { index, place ->
				list.addView(row(place, places, index, arrivals?.getOrNull(index), list, scroll),
					LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowHeight))
			}
			val most = if (AndroidUiHelper.isOrientationPortrait(activity)) MAX_ROWS else MAX_ROWS_LANDSCAPE
			// The half row shows that there is more
			val height = if (places.size > most) (rowHeight * (most - 0.5f)).toInt() else rowHeight * places.size
			group.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height))
			scroll.post { scroll.scrollTo(0, scrolled) }
			scroll.onScrolled = { scrolled = it }
		}

		private fun row(place: TargetPoint, places: List<TargetPoint>, index: Int, arrival: String?, list: LinearLayout, scroll: ScrollView): View {
			val last = index == places.lastIndex
			val name = name(place)
			val row = FrameLayout(context)
			val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
			row.addView(line, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
			// The line under From is part of the layout
			if (index > 0) addDivider(row)

			line.addView(ImageView(context).apply {
				setImageDrawable(app.uiUtilities.getIcon(if (last) R.drawable.list_destination else R.drawable.list_intermediate))
			}, LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { marginStart = dp(14f); marginEnd = dp(14f) })

			val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
			texts.addView(label(16f, primary).apply { text = name })
			if (!last) {
				val stay = StopStays.seconds(app.settings, place.latLon)
				val time = if (stay > 0) context.getString(R.string.stops_stay, StopStays.label(context, stay))
					else context.getString(R.string.stops_add_time)
				texts.addView(label(13f, if (stay > 0) secondary else active).apply {
					text = if (arrival == null) time else "$arrival · $time"
				})
			}
			line.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
			ripple(line)
			line.setOnClickListener {
				if (last) AddPointBottomSheetDialog.showInstance(activity, PointType.TARGET) else chooseStay(place)
			}

			val remove = button(R.drawable.ic_action_close, context.getString(R.string.stops_remove, name))
			ripple(remove)
			remove.setOnClickListener {
				app.targetPointsHelper.removeWayPoint(true, if (last) -1 else index)
				WaypointDialogHelper.updateControls(activity)
			}
			line.addView(remove, LinearLayout.LayoutParams(dp(40f), ViewGroup.LayoutParams.MATCH_PARENT))

			val handle = button(R.drawable.ic_action_item_move, context.getString(R.string.stops_move, name))
			line.addView(handle, LinearLayout.LayoutParams(dp(44f), ViewGroup.LayoutParams.MATCH_PARENT))
			drag(handle, row, index, list, scroll, places)
			fun move(to: Int) {
				ViewCompat.addAccessibilityAction(handle, context.getString(if (to < index) R.string.stops_move_up else R.string.stops_move_down)) { _, _ ->
					apply(activity, moved(places, index, to))
					true
				}
			}
			if (index > 0) move(index - 1)
			if (!last) move(index + 1)
			return row
		}

		private fun moved(places: List<TargetPoint>, from: Int, to: Int) = places.toMutableList().apply { add(to, removeAt(from)) }

		@SuppressLint("ClickableViewAccessibility")
		private fun drag(handle: View, row: View, index: Int, list: LinearLayout, scroll: ScrollView, places: List<TargetPoint>) {
			var startY = 0f
			var startScroll = 0
			var target = index
			fun place(y: Float) {
				val moved = (y - startY + scroll.scrollY - startScroll)
					.coerceIn(-index * rowHeight.toFloat(), (places.lastIndex - index) * rowHeight.toFloat())
				row.translationY = moved
				target = index + (moved / rowHeight).roundToInt()
				for (i in 0 until list.childCount) {
					if (i == index) continue
					val shift = when (i) {
						in index + 1..target -> -rowHeight
						in target until index -> rowHeight
						else -> 0
					}
					val other = list.getChildAt(i)
					if (other.tag != shift) {
						other.tag = shift
						other.animate().translationY(shift.toFloat()).setDuration(150).start()
					}
				}
			}
			handle.setOnTouchListener { _, event ->
				when (event.actionMasked) {
					MotionEvent.ACTION_DOWN -> {
						// Otherwise the whole card moves
						handle.parent.requestDisallowInterceptTouchEvent(true)
						dragging = true
						startY = event.rawY
						startScroll = scroll.scrollY
						target = index
						row.setBackgroundColor(ColorUtilities.getCardAndListBackgroundColor(context, night))
						row.translationZ = dp(4f).toFloat()
						true
					}
					MotionEvent.ACTION_MOVE -> {
						if (dragging) {
							val top = IntArray(2).also { scroll.getLocationOnScreen(it) }[1]
							if (event.rawY < top + rowHeight / 2) scroll.scrollBy(0, -rowHeight / 8)
							else if (event.rawY > top + scroll.height - rowHeight / 2) scroll.scrollBy(0, rowHeight / 8)
							place(event.rawY)
						}
						true
					}
					MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
						val drop = dragging && target != index && event.actionMasked == MotionEvent.ACTION_UP
						dragging = false
						if (drop) apply(activity, moved(places, index, target)) else menu.updateMenu()
						true
					}
					else -> true
				}
			}
		}

		/** "Add stop", "Find best order" and the list of all points for everything else. */
		fun actions(group: LinearLayout, add: Boolean, edit: Boolean, order: Boolean, free: Boolean) {
			val row = FrameLayout(context)
			val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
			row.addView(line, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
			addDivider(row)
			if (add) {
				line.addView(ImageView(context).apply {
					setImageDrawable(app.uiUtilities.getPaintedIcon(R.drawable.ic_action_plus, active))
				}, LinearLayout.LayoutParams(dp(24f), dp(24f)).apply { marginStart = dp(14f); marginEnd = dp(14f) })
				val text = label(16f, active).apply {
					setText(R.string.stops_add)
					gravity = Gravity.CENTER_VERTICAL
				}
				line.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
				ripple(line)
				line.setOnClickListener { AddPointBottomSheetDialog.showInstance(activity, PointType.INTERMEDIATE) }
			} else {
				line.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
			}
			group.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f)))
			// With larger text both do not fit in one row
			val ownRow = order && add && context.resources.configuration.fontScale > MAX_ONE_ROW_FONT_SCALE
			if (order) {
				val text = label(16f, active).apply {
					setText(R.string.stops_find_order)
					gravity = if (ownRow) Gravity.CENTER_VERTICAL else Gravity.CENTER
					setPaddingRelative(dp(if (ownRow) 52f else 12f), 0, dp(12f), 0)
				}
				ripple(text)
				text.setOnClickListener { bestOrder = BestOrder(activity, free, night).also { it.show() } }
				if (ownRow) {
					val second = FrameLayout(context)
					second.addView(text, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
					addDivider(second)
					group.addView(second, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f)))
				} else {
					line.addView(text, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
				}
			}
			if (edit) {
				val button = button(R.drawable.ic_action_edit_dark, context.getString(R.string.stops_edit_all))
				ripple(button)
				button.setOnClickListener {
					menu.hide()
					WaypointsFragment.showInstance(activity, true)
				}
				line.addView(button, LinearLayout.LayoutParams(dp(44f), ViewGroup.LayoutParams.MATCH_PARENT))
			}
		}

		fun endSwitch(group: LinearLayout, destination: TargetPoint, free: Boolean) {
			val row = FrameLayout(context)
			row.addView(SwitchCompat(context).apply {
				text = context.getString(R.string.stops_end_at, name(destination))
				textSize = 16f
				maxLines = 1
				ellipsize = android.text.TextUtils.TruncateAt.END
				setTextColor(primary)
				setPadding(dp(52f), 0, dp(12f), 0)
				isChecked = !free
				setOnCheckedChangeListener { _, checked ->
					freeEnd = if (checked) null else destination.latLon
					// After the switch has moved
					postDelayed({ menu.updateMenu() }, 200)
				}
			}, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
			addDivider(row)
			group.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f)))
		}

		private fun chooseStay(place: TargetPoint) {
			val themed = UiUtilities.getThemedContext(activity, night)
			val current = StopStays.seconds(app.settings, place.latLon) / 60
			val choices = (QUICK_STAYS + current).distinct().sorted()
			val labels = choices.map { if (it == 0) themed.getString(R.string.stops_no_stay) else StopStays.label(themed, it * 60) } +
				themed.getString(R.string.stops_custom_time)
			AlertDialog.Builder(themed).setTitle(name(place))
				.setSingleChoiceItems(labels.toTypedArray(), choices.indexOf(current)) { dialog, index ->
					dialog.dismiss()
					val minutes = choices.getOrNull(index)
					if (minutes == null) customStay(themed, place, current) else saveStay(place, minutes)
				}
				.setNegativeButton(R.string.shared_string_cancel, null)
				.show()
		}

		private fun customStay(themed: Context, place: TargetPoint, current: Int) {
			fun picker(last: Int, step: Int, unit: Int, start: Int) = NumberPicker(themed).apply {
				minValue = 0
				maxValue = last
				displayedValues = Array(last + 1) { themed.getString(unit, it * step) }
				descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
				value = start
			}
			val hours = picker(12, 1, R.string.stops_hours, (current / 60).coerceAtMost(12))
			val minutes = picker(11, 5, R.string.stops_minutes, current % 60 / 5)
			val view = LinearLayout(themed).apply {
				gravity = Gravity.CENTER
				addView(hours)
				addView(minutes, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
					.apply { marginStart = dp(24f) })
			}
			AlertDialog.Builder(themed).setTitle(name(place)).setView(view)
				.setPositiveButton(R.string.shared_string_ok) { _, _ -> saveStay(place, hours.value * 60 + minutes.value * 5) }
				.setNegativeButton(R.string.shared_string_cancel, null)
				.show()
		}

		private fun saveStay(place: TargetPoint, minutes: Int) {
			StopStays.set(app.settings, place.latLon, minutes)
			stayChanged(app)
		}
	}

	private companion object {
		/** With more places the list scrolls. */
		const val MAX_ROWS = 4
		const val MAX_ROWS_LANDSCAPE = 2
		const val MAX_ONE_ROW_FONT_SCALE = 1.15f
		val QUICK_STAYS = listOf(0, 15, 30, 60, 120)
	}
}

/** Scrolls inside the card, which would otherwise take every vertical movement for itself. */
@SuppressLint("ViewConstructor")
private class StopScrollView(context: Context) : ScrollView(context) {
	var onScrolled: (Int) -> Unit = {}

	override fun dispatchTouchEvent(event: MotionEvent): Boolean {
		if (event.actionMasked == MotionEvent.ACTION_DOWN && (canScrollVertically(1) || canScrollVertically(-1))) {
			parent.requestDisallowInterceptTouchEvent(true)
		}
		return super.dispatchTouchEvent(event)
	}

	override fun onScrollChanged(left: Int, top: Int, oldLeft: Int, oldTop: Int) {
		super.onScrollChanged(left, top, oldLeft, oldTop)
		onScrolled(top)
	}
}
