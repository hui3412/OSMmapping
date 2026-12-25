package net.osmand.plus.routepreparationmenu

import android.graphics.Rect
import android.view.Gravity
import android.view.TouchDelegate
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.OsmAndFormatter
import net.osmand.plus.utils.UiUtilities

/** "70% on bike paths" under the time of a bike route. Tapping shows the other parts below it. */
object BikeShareRow {

	/** The card is made again each time something changes. */
	private var open = false

	/** [changed] runs when the size changes after a tap. */
	@JvmStatic
	fun show(box: LinearLayout, night: Boolean, changed: Runnable) {
		val app = box.context.applicationContext as OsmandApplication
		val mode = app.routingHelper.appMode
		val bike = mode == ApplicationMode.EBIKE || mode.isDerivedRoutingFrom(ApplicationMode.BICYCLE)
		val route = app.routingHelper.route
		// Like the time, only what is still ahead
		val passed = route.immutableAllLocations.size - route.routeLocations.size
		val segments = if (bike && passed < route.immutableAllSegments.size) route.getOriginalRoute(passed) else null
		val split = segments?.let { BikeShare.split(it) }
		box.removeAllViews()
		box.visibility = if (split == null) View.GONE else View.VISIBLE
		if (split == null) return

		val title = text(box, app.getString(R.string.bike_share, split.bikePercent), night)
		val icons = UiUtilities(app)
		val rows = LinearLayout(box.context).apply { orientation = LinearLayout.VERTICAL }
		for (part in split.parts) {
			// "Other" would only raise questions when there is none
			if (part.kind == BikeShare.Kind.OTHER && part.percent == 0) continue
			val row = LinearLayout(box.context)
			row.addView(text(box, app.getString(name(part.kind)), night), LinearLayout.LayoutParams(0, WRAP, 1f))
			val length = OsmAndFormatter.getFormattedDistance(part.meters.toFloat(), app)
			row.addView(text(box, app.getString(R.string.bike_share_part, length, part.percent), night))
			rows.addView(row, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = AndroidUtils.dpToPx(app, 2f) })
		}
		fun update() {
			rows.visibility = if (open) View.VISIBLE else View.GONE
			val arrow = icons.getIcon(if (open) R.drawable.ic_action_arrow_up_16 else R.drawable.ic_action_arrow_down_16,
				ColorUtilities.getSecondaryIconColorId(night))
			title.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, arrow, null)
		}
		title.compoundDrawablePadding = AndroidUtils.dpToPx(app, 4f)
		title.gravity = Gravity.CENTER_VERTICAL
		title.setOnClickListener {
			open = !open
			update()
			changed.run()
		}
		update()
		box.addView(title, LinearLayout.LayoutParams(WRAP, WRAP))
		box.addView(rows, LinearLayout.LayoutParams(MATCH, WRAP))
		enlargeTouch(box, title)
	}

	/** The line is low, but as easy to touch as a full row. */
	private fun enlargeTouch(box: LinearLayout, title: View) {
		val parent = box.parent as? View ?: return
		box.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
			override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
				if (title.parent !== box) {
					box.removeOnLayoutChangeListener(this)
					return
				}
				val more = maxOf(0, AndroidUtils.dpToPx(box.context, 48f) - title.height) / 2 + 1
				val area = Rect(box.left, box.top + title.top - more, box.right, box.top + title.bottom + more)
				parent.touchDelegate = TouchDelegate(area, title)
			}
		})
	}

	private fun name(kind: BikeShare.Kind) = when (kind) {
		BikeShare.Kind.PATH -> R.string.bike_share_paths
		BikeShare.Kind.LANE -> R.string.bike_share_lanes
		BikeShare.Kind.QUIET -> R.string.bike_share_quiet
		BikeShare.Kind.BUSY -> R.string.bike_share_busy
		BikeShare.Kind.OTHER -> R.string.bike_share_other
	}

	private fun text(box: LinearLayout, value: String, night: Boolean) = TextView(box.context).apply {
		text = value
		textSize = 14f
		setTextColor(ColorUtilities.getSecondaryTextColor(context, night))
	}

	private const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
	private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
}
