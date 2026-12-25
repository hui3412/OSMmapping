package net.osmand.plus.routepreparationmenu

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.helpers.AndroidUiHelper
import net.osmand.plus.routing.OtherRoutes
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.OsmAndFormatter

/** The routes to choose from, side by side: "24 min · 12 km" above "via Avenue du Parc". */
object OtherRoutesRow {

	@JvmStatic
	fun setup(scroll: HorizontalScrollView, app: OsmandApplication, nightMode: Boolean) {
		val shown = OtherRoutes.of(app).shown()
		AndroidUiHelper.updateVisibility(scroll, shown != null)
		val row = scroll.findViewById<LinearLayout>(R.id.other_routes_tiles)
		row.removeAllViews()
		if (shown == null) return
		shown.choices.forEachIndexed { index, choice ->
			val tile = tile(row, app, choice, index == shown.chosen, nightMode)
			row.addView(tile, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
				if (index > 0) marginStart = AndroidUtils.dpToPx(app, 8f)
			})
			if (index == shown.chosen) scroll.post { scroll.requestChildFocus(row, tile) }
		}
	}

	private fun tile(row: LinearLayout, app: OsmandApplication, choice: OtherRoutes.Choice, chosen: Boolean, nightMode: Boolean): View {
		val context = row.context
		fun dp(size: Int) = AndroidUtils.dpToPx(context, size.toFloat())
		val active = ColorUtilities.getActiveColor(context, nightMode)
		fun text(value: String, size: Float, color: Int) = TextView(context).apply {
			text = value
			textSize = size
			maxLines = 1
			ellipsize = TextUtils.TruncateAt.END
			maxWidth = dp(190)
			textAlignment = View.TEXT_ALIGNMENT_VIEW_START
			setTextColor(color)
		}
		val facts = "${OsmAndFormatter.getFormattedDuration(choice.seconds.toLong(), app)} · ${OsmAndFormatter.getFormattedDistance(choice.meters.toFloat(), app)}"
		val via = choice.via?.let { app.getString(R.string.other_routes_via, it) }
		return LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			gravity = Gravity.CENTER_VERTICAL
			minimumHeight = dp(52)
			minimumWidth = dp(104)
			setPadding(dp(12), dp(6), dp(12), dp(6))
			background = RouteScreenStyle.rounded(context, ColorUtilities.getColor(context, RouteScreenStyle.getFillColorId(nightMode)), 12).apply {
				if (chosen) {
					setColor(ColorUtilities.getColorWithAlpha(active, 0.12f))
					setStroke(dp(2), active)
				}
			}
			addView(text(facts, 15f, if (chosen) active else ColorUtilities.getPrimaryTextColor(context, nightMode)).apply {
				paint.isFakeBoldText = true
			})
			if (via != null) addView(text(via, 13f, ColorUtilities.getSecondaryTextColor(context, nightMode)))
			contentDescription = listOfNotNull(facts, via).joinToString()
			isSelected = chosen
			accessibilityDelegate = object : View.AccessibilityDelegate() {
				override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
					super.onInitializeAccessibilityNodeInfo(host, info)
					info.className = Button::class.java.name
				}
			}
			setOnClickListener { OtherRoutes.of(app).choose(choice) }
		}
	}
}
