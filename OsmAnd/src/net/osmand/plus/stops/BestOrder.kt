package net.osmand.plus.stops

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import net.osmand.data.LatLon
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.helpers.TargetPoint
import net.osmand.plus.helpers.WaypointDialogHelper
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.UiUtilities

/** The popup of "Find best order": progress first, then the order to use or not. Nothing changes before that. */
internal class BestOrder(private val activity: MapActivity, private val freeEnd: Boolean, private val night: Boolean) {

	private val app = activity.app
	private val context: Context = UiUtilities.getThemedContext(activity, night)
	private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
	private var search: OrderSearch? = null
	private var dialog: AlertDialog? = null

	private fun dp(size: Int) = AndroidUtils.dpToPx(context, size.toFloat())

	fun show() {
		val points = app.targetPointsHelper
		val targets = points.intermediatePointsNavigation + listOfNotNull(points.pointToNavigate)
		val here = app.locationProvider.lastStaleKnownLocation?.let { LatLon(it.latitude, it.longitude) }
		// On the way the route starts where you are, not at the start that was chosen before leaving
		val chosen = points.pointToStart?.latLon?.takeUnless { app.routingHelper.isFollowingMode && here != null }
		val start = net.osmand.plus.stm.OnBoard.startPoint() ?: chosen ?: here
		if (start == null) {
			app.showShortToastMessage(R.string.stops_order_no_start)
			return
		}
		if (targets.size - 1 > OrderSearch.MAX_STOPS) {
			app.showShortToastMessage(R.string.stops_too_many, OrderSearch.MAX_STOPS)
			return
		}
		content.setPadding(dp(24), dp(12), dp(24), dp(8))
		val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
		content.addView(progress, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(24)))
		val popup = AlertDialog.Builder(context)
			.setTitle(if (targets.size - 1 <= StopOrder.EXACT_STOPS) R.string.stops_finding else R.string.stops_finding_many)
			.setView(ScrollView(context).apply { addView(content) })
			// Shown when there is something to use
			.setPositiveButton(R.string.stops_use_order, null)
			.setNegativeButton(R.string.shared_string_cancel, null)
			.create()
		dialog = popup
		val next = OrderSearch(app, app.routingHelper.appMode, start, targets, freeEnd, { progress.progress = it }) { done(it) }
		search = next
		popup.setOnDismissListener { next.cancel() }
		popup.setCanceledOnTouchOutside(false)
		popup.show()
		popup.getButton(AlertDialog.BUTTON_POSITIVE).visibility = View.GONE
		next.start()
	}

	/** Also stops the search. */
	fun dismiss() {
		dialog?.dismiss()
	}

	private fun done(outcome: OrderSearch.Outcome) {
		val popup = dialog?.takeIf { it.isShowing } ?: return
		content.removeAllViews()
		val cancel = popup.getButton(AlertDialog.BUTTON_NEGATIVE)
		cancel.setText(R.string.shared_string_close)
		if (outcome !is OrderSearch.Found) {
			popup.setTitle(R.string.stops_find_order)
			content.addView(text(when (outcome) {
				is OrderSearch.Unreachable -> outcome.place?.let { context.getString(R.string.stops_no_way_to, name(it)) }
					?: context.getString(R.string.stops_no_way_from)
				OrderSearch.Impossible -> context.getString(R.string.stops_no_order)
				else -> context.getString(R.string.stops_order_failed)
			}, 16f, false))
			return
		}
		val same = outcome.saved != null && outcome.saved < WORTH_IT
		if (same) {
			popup.setTitle(if (outcome.exact) R.string.stops_already_best else R.string.stops_already_good)
			return content.setPadding(0, 0, 0, 0)
		}
		popup.setTitle(if (outcome.exact) R.string.stops_best_order else R.string.stops_good_order)
		content.addView(text(outcome.saved?.let { context.getString(R.string.stops_saves, StopStays.label(context, it)) }
			?: context.getString(R.string.stops_mine_impossible), 17f, true).apply {
			setTextColor(ColorUtilities.getActiveColor(context, night))
		})
		content.addView(text(context.getString(R.string.stops_total, StopStays.label(context, outcome.seconds)), 15f, false).apply {
			setTextColor(ColorUtilities.getSecondaryTextColor(context, night))
			setPadding(0, 0, 0, dp(12))
		})
		outcome.order.forEachIndexed { index, place -> content.addView(row(index, place, index == outcome.order.lastIndex)) }
		cancel.setText(R.string.stops_keep_mine)
		popup.getButton(AlertDialog.BUTTON_POSITIVE).apply {
			visibility = View.VISIBLE
			setOnClickListener {
				popup.dismiss()
				app.targetPointsHelper.reorderAllTargetPoints(outcome.order, true)
				WaypointDialogHelper.updateControls(activity)
			}
		}
	}

	private fun name(place: TargetPoint) = place.getRoutePointDescription(context, false)

	private fun text(value: String, size: Float, medium: Boolean) = TextView(context).apply {
		text = value
		textSize = size
		setTextColor(ColorUtilities.getPrimaryTextColor(context, night))
		if (medium) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
	}

	private fun row(index: Int, place: TargetPoint, last: Boolean) = LinearLayout(context).apply {
		gravity = Gravity.CENTER_VERTICAL
		minimumHeight = dp(40)
		addView(text("${index + 1}", 16f, true).apply {
			setTextColor(ColorUtilities.getSecondaryTextColor(context, night))
		}, LinearLayout.LayoutParams(dp(28), LinearLayout.LayoutParams.WRAP_CONTENT))
		addView(text(name(place), 16f, false).apply { maxLines = 2 },
			LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
		val stay = StopStays.seconds(app.settings, place.latLon)
		if (stay > 0 && !last) addView(text(StopStays.label(context, stay), 14f, false).apply {
			setTextColor(ColorUtilities.getSecondaryTextColor(context, night))
			setPadding(dp(8), 0, 0, 0)
		})
	}

	private companion object {
		/** Seconds. Less than this is not a better order. */
		const val WORTH_IT = 60
	}
}
