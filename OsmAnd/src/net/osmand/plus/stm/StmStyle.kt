package net.osmand.plus.stm

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import net.osmand.data.TransportRoute
import net.osmand.plus.R
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.router.TransportRoutePlanner.TransportRouteResultSegment
import kotlin.math.roundToInt

// STM routes.txt for the bundled feed, grouped by route_desc.
object StmStyle {
	private val frequent = setOf(18,24,51,67,105,121,141,161,165,439)
	private val peak = setOf(32,33,44,45,48,49,55,64,69,80,90,97,103,106,107,112,136,160,177,187,193,196,197,211,470,496)
	private val purple = 0xFF781B7D.toInt()
	@JvmStatic fun color(route: TransportRoute?): Int {
		if (route == null || route.getOperator() != "STM") return 0
		return color(route.type, route.ref)
	}

	private fun color(type: String?, ref: String?): Int {
		val line = ref?.toIntOrNull() ?: return 0
		return when (type) {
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

	/** Small label with the line's number in its colour. */
	fun label(context: Context, night: Boolean, agency: String, type: String, ref: String): TextView {
		fun dp(size: Float) = AndroidUtils.dpToPx(context, size)
		val color = when (agency) {
			"STM" -> color(type, ref).takeIf { it != 0 } ?: 0xFF009EE0.toInt()
			"REM" -> 0xFF5E8C00.toInt()
			else -> 0xFF3A3A3C.toInt()
		}
		val outlined = color == purple && ref.toIntOrNull() in peak
		return TextView(context).apply {
			text = ref
			textSize = 14f
			maxLines = 1
			gravity = android.view.Gravity.CENTER
			typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
			setPadding(dp(6f), dp(3f), dp(6f), dp(3f))
			setTextColor(when {
				outlined -> purple
				color == 0xFFFFD900.toInt() -> Color.BLACK
				else -> Color.WHITE
			})
			background = GradientDrawable().apply {
				cornerRadius = dp(7f).toFloat()
				setColor(if (outlined) Color.WHITE else color)
				if (outlined) setStroke(dp(2f), purple)
				else if (night && (color == Color.BLACK || agency == "exo")) setStroke(dp(1f), 0xFF8E8E93.toInt())
			}
			contentDescription = if (type == "subway") "Métro $ref" else ref
		}
	}

	/** A line with its direction, the next departure and the ones after it. [departures] is not empty. */
	internal fun row(context: Context, night: Boolean, line: StmBoard.Line, departures: List<StmBoard.Departure>, now: Int): LinearLayout {
		fun dp(size: Int) = AndroidUtils.dpToPx(context, size.toFloat())
		val primary = ColorUtilities.getPrimaryTextColor(context, night)
		fun text(value: String, size: Float, color: Int) = TextView(context).apply {
			text = value
			textSize = size
			setTextColor(color)
		}
		return LinearLayout(context).apply {
			gravity = Gravity.CENTER_VERTICAL
			minimumHeight = dp(48)
			setPadding(dp(16), dp(4), dp(16), dp(4))
			setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
			addView(badgeBox(context, night, line))
			addView(text(line.head, 15f, primary).apply {
				setPaddingRelative(dp(10), 0, dp(10), 0)
				maxLines = 2
				ellipsize = TextUtils.TruncateAt.END
			}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
			addView(LinearLayout(context).apply {
				orientation = LinearLayout.VERTICAL
				gravity = Gravity.END
				addView(text(StmBoard.label(departures[0], now, context.getString(R.string.nearby_now)), 15f, primary))
				val later = departures.drop(1)
				if (later.isNotEmpty()) addView(text(later.joinToString("  ") { StmBoard.clock(it.time) }, 13f,
					ColorUtilities.getSecondaryTextColor(context, night)))
			})
		}
	}

	/** The badge of a line in a column, so that the text beside it is aligned. */
	internal fun badgeBox(context: Context, night: Boolean, line: StmBoard.Line) = FrameLayout(context).apply {
		minimumWidth = AndroidUtils.dpToPx(context, 44f)
		addView(label(context, night, line.agency, line.type, line.ref), FrameLayout.LayoutParams(
			ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
	}

	/** Shows the last rides of the night in a warning colour. */
	@JvmStatic fun warn(context: Context, text: CharSequence, legs: List<TransportRouteResultSegment>): Spannable {
		val warnings = legs.flatMap { (it as? ScheduledLeg)?.warnings.orEmpty() }
		val result = SpannableString.valueOf(text)
		for (warning in warnings) {
			val at = text.indexOf(warning)
			if (at >= 0) result.setSpan(ForegroundColorSpan(ColorUtilities.getColor(context, R.color.color_warning)),
				at, at + warning.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
		}
		return result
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
