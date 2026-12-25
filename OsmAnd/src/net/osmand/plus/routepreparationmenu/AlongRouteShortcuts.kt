package net.osmand.plus.routepreparationmenu

import android.content.Context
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
import net.osmand.plus.helpers.WaypointHelper
import net.osmand.plus.parkwalk.ParkWalk
import net.osmand.plus.poi.PoiUIFilter
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import java.util.function.BiConsumer

/** Gas, Coffee, Bike shop and, for a car or a bike, Parking above the places along the route. A second tap turns the places off again. */
class AlongRouteShortcuts(context: Context, private val app: OsmandApplication, private val night: Boolean,
	/** The kind of place, and whether to show it. */
	private val onChosen: BiConsumer<PoiUIFilter, Boolean>,
	/** Opens the places to park near the destination. */
	private val onParking: Runnable) : HorizontalScrollView(context) {

	private val chips = ArrayList<Pair<String, TextView>>()
	private var parking: TextView? = null

	init {
		isHorizontalScrollBarEnabled = false
		isFillViewport = true
		val row = LinearLayout(context)
		val edge = AndroidUtils.dpToPx(context, 16f)
		val gap = AndroidUtils.dpToPx(context, 4f)
		row.setPadding(edge - gap, 0, edge - gap, gap)
		addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
		for ((title, type) in listOf(R.string.along_route_gas to "fuel", R.string.along_route_coffee to "cafe",
			R.string.along_route_bike_shop to "bicycle")) {
			val id = PoiUIFilter.STD_PREFIX + type
			val chip = chip().apply {
				setText(title)
				setOnClickListener {
					// Only now: this adds it to the lists of places
					app.poiFilters.getFilterById(id)?.let { filter -> onChosen.accept(filter, !isOn(id)) }
				}
			}
			chips.add(id to chip)
			add(row, chip)
		}
		ParkWalk.kind(app)?.let { kind ->
			parking = chip().apply {
				setText(ParkWalk.title(kind))
				setOnClickListener { onParking.run() }
			}.also { add(row, it) }
		}
		update()
	}

	private fun chip() = Button(context, null, 0).apply {
		textSize = 15f
		isAllCaps = false
		maxLines = 1
		ellipsize = TextUtils.TruncateAt.END
		gravity = Gravity.CENTER
		isClickable = true
		isFocusable = true
	}

	private fun add(row: LinearLayout, chip: View) {
		val gap = AndroidUtils.dpToPx(context, 4f)
		row.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
			AndroidUtils.dpToPx(context, 28f) + AndroidUtils.spToPx(context, 16f), 1f).apply {
			marginStart = gap
			marginEnd = gap
		})
	}

	private fun isOn(id: String) = app.waypointHelper.isTypeEnabled(WaypointHelper.POI) &&
		app.poiFilters.isPoiFilterSelected(id)

	/** Shows what is on. */
	fun update() {
		val padding = AndroidUtils.dpToPx(context, 12f)
		fun show(chip: TextView, on: Boolean) {
			RouteScreenStyle.applyChip(chip, on, night)
			chip.setPadding(padding, 0, padding, 0)
			chip.isSelected = on
			chip.setTextColor(if (on) ColorUtilities.getActiveButtonsAndLinksTextColor(context, night)
				else ColorUtilities.getPrimaryTextColor(context, night))
		}
		for ((id, chip) in chips) show(chip, isOn(id))
		parking?.let { show(it, false) }
	}
}
