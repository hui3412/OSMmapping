package net.osmand.plus.stm

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.ImageView
import android.widget.TextView
import net.osmand.data.TransportRoute
import kotlin.math.roundToInt

// STM routes.txt for the bundled feed, grouped by route_desc.
object StmStyle {
	private val frequent = setOf(18,24,51,67,105,121,141,161,165,439)
	private val peak = setOf(32,33,44,45,48,49,55,64,69,80,90,97,103,106,107,112,136,160,177,187,193,196,197,211,470,496)
	private val purple = 0xFF781B7D.toInt()
	@JvmStatic fun color(route: TransportRoute?): Int {
		if (route == null || route.getOperator() != "STM") return 0
		val line = route.ref?.toIntOrNull() ?: return 0
		return when (route.type) {
			"subway" -> when (line) {
				1 -> 0xFF00B300.toInt()
				2 -> 0xFFD95700.toInt()
				4 -> 0xFFFFD900.toInt()
				5 -> 0xFF0095E6.toInt()
				else -> 0
			}
			"bus" -> when (line) {
				in 300..399 -> Color.BLACK
				in frequent, in peak -> purple
				else -> 0xFF009EE0.toInt()
			}
			else -> 0
		}
	}

	@JvmStatic fun badge(route: TransportRoute, background: GradientDrawable, icon: ImageView, title: TextView) {
		val color = color(route)
		if (color == 0) return
		val outlined = color == purple && route.ref.toInt() in peak
		val ink = when {
			outlined -> purple
			color == 0xFFFFD900.toInt() -> Color.BLACK
			else -> Color.WHITE
		}
		background.mutate()
		background.setColor(if (outlined) Color.WHITE else color)
		if (outlined) background.setStroke((2 * title.resources.displayMetrics.density).roundToInt(), purple)
		title.setTextColor(ink)
		if (outlined) {
			// Use a fresh bus silhouette instead of the cached white route glyph.
			icon.clearColorFilter()
			icon.setImageResource(net.osmand.plus.R.drawable.ic_action_bus_dark)
			icon.imageTintList = android.content.res.ColorStateList.valueOf(purple)
		} else {
			icon.setColorFilter(ink)
		}
	}
}
