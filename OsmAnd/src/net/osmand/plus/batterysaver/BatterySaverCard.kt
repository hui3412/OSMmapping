package net.osmand.plus.batterysaver

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.snackbar.BaseTransientBottomBar
import com.google.android.material.snackbar.ContentViewCallback
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities

/** "Battery is at 28%. Turn on battery saver?" at the bottom of the map, for a while. Use on the main thread. */
object BatterySaverCard {

	/** Like a snackbar, with two buttons. It lies under everything that opens over the map. */
	private class Bar(parent: ViewGroup, content: View) : BaseTransientBottomBar<Bar>(parent, content, NO_ANIMATION) {
		init {
			view.background = ColorDrawable(Color.TRANSPARENT)
			view.elevation = 0f
			view.setPadding(0, 0, 0, 0)
			view.clipToPadding = false
		}
	}

	private var bar: Bar? = null
	private var notBefore = 0L

	/** Call when the map is drawn. [free]: nothing but the map is on the screen, or the navigation. */
	@JvmStatic
	fun update(activity: MapActivity, free: Boolean, night: Boolean) {
		if (!BatterySaver.isAsking && bar == null) return
		val parent = activity.findViewById<View>(R.id.map_hud_container)?.parent as? ViewGroup
		val show = BatterySaver.isAsking && free && parent != null && activity.isMapVisible
			&& activity.findViewById<View>(R.id.map_hud_layout).isShown && !hidesTurn(activity, parent)
		if (!show) hide()
		else if (bar == null && SystemClock.elapsedRealtime() >= notBefore) show(activity, parent!!, night)
	}

	fun hide() {
		val shown = bar ?: return
		bar = null
		shown.dismiss()
	}

	private fun show(activity: MapActivity, parent: ViewGroup, night: Boolean) {
		val next = Bar(parent, content(activity, night))
		next.view.layoutParams = (next.view.layoutParams as FrameLayout.LayoutParams).apply {
			width = width(activity, parent)
			gravity = Gravity.BOTTOM or if (isLandscape(activity)) Gravity.RIGHT else Gravity.CENTER_HORIZONTAL
		}
		next.anchorView = anchor(activity)
		next.duration = TIME
		next.addCallback(object : BaseTransientBottomBar.BaseCallback<Bar>() {
			override fun onDismissed(gone: Bar, event: Int) {
				if (bar !== gone) return
				bar = null
				// Asked once: no answer is also an answer
				if (event == DISMISS_EVENT_TIMEOUT) BatterySaver.choose(activity.app, false)
				// Another message took its place
				else notBefore = SystemClock.elapsedRealtime() + TIME
			}
		})
		bar = next
		next.show()
	}

	private fun answer(activity: MapActivity, on: Boolean) {
		hide()
		BatterySaver.choose(activity.app, on)
	}

	private fun anchor(activity: MapActivity): View? {
		// Lying down, the search card is at the other side
		val ids = if (isLandscape(activity)) listOf(R.id.map_bottom_widgets_panel) else listOf(R.id.map_search_panel, R.id.map_bottom_widgets_panel)
		return ids.map { activity.findViewById<View>(it) }.firstOrNull { it != null && it.isShown && it.height > 0 }
			// Has no height, but is above the bar of the phone
			?: activity.findViewById(R.id.bottomFragmentContainer)
	}

	/** The turns are at the top or the side, and on a small screen those can reach down to the card. */
	private fun hidesTurn(activity: MapActivity, parent: ViewGroup): Boolean {
		if (!activity.app.routingHelper.isFollowingMode) return false
		val card = place(parent)
		val width = width(activity, parent)
		card.left = if (isLandscape(activity)) card.right - width else card.centerX() - width / 2
		card.right = card.left + width
		card.bottom = anchor(activity)?.let { place(it).top } ?: card.bottom
		card.top = card.bottom - (AndroidUtils.dpToPx(activity, HEIGHT) * activity.resources.configuration.fontScale.coerceAtLeast(1f)).toInt()
		return TURN_PANELS.any { id ->
			val panel = activity.findViewById<View>(id)
			panel != null && panel.isShown && Rect.intersects(place(panel), card)
		}
	}

	private fun place(view: View): Rect {
		val corner = IntArray(2)
		view.getLocationInWindow(corner)
		return Rect(corner[0], corner[1], corner[0] + view.width, corner[1] + view.height)
	}

	private fun isLandscape(activity: MapActivity) = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

	private fun width(activity: MapActivity, parent: ViewGroup) =
		minOf(parent.width, AndroidUtils.dpToPx(activity, if (isLandscape(activity)) 336f else 440f))

	private fun content(activity: MapActivity, night: Boolean): View {
		fun dp(value: Int) = AndroidUtils.dpToPx(activity, value.toFloat())
		fun text(value: String, color: Int) = TextView(activity).apply {
			text = value
			textSize = 16f
			setTextColor(color)
		}
		fun button(title: Int, color: Int, on: Boolean) = text(activity.getString(title), color).apply {
			gravity = Gravity.CENTER
			minWidth = dp(64)
			setPadding(dp(12), 0, dp(12), 0)
			setBackgroundResource(AndroidUtils.resolveAttribute(activity, android.R.attr.selectableItemBackground))
			setOnClickListener { answer(activity, on) }
			if (on) typeface = Typeface.DEFAULT_BOLD
		}
		val buttons = LinearLayout(activity).apply {
			gravity = Gravity.END
			addView(button(R.string.battery_saver_not_now, ColorUtilities.getSecondaryTextColor(activity, night), false),
				LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
			addView(button(R.string.battery_saver_turn_on, ColorUtilities.getActiveColor(activity, night), true),
				LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
		}
		val card = LinearLayout(activity).apply {
			orientation = LinearLayout.VERTICAL
			background = GradientDrawable().apply {
				setColor(ColorUtilities.getListBgColor(activity, night))
				cornerRadius = dp(20).toFloat()
			}
			elevation = dp(4).toFloat()
			setPadding(dp(16), dp(14), dp(4), dp(2))
			addView(text(activity.getString(R.string.battery_saver_question, BatterySaver.percent),
				ColorUtilities.getPrimaryTextColor(activity, night)).apply { setPadding(0, 0, dp(12), 0) })
			addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
		}
		return FrameLayout(activity).apply {
			setPadding(dp(8), dp(8), dp(8), dp(8))
			clipToPadding = false
			addView(card)
		}
	}

	private val NO_ANIMATION = object : ContentViewCallback {
		override fun animateContentIn(delay: Int, duration: Int) = Unit
		override fun animateContentOut(delay: Int, duration: Int) = Unit
	}

	private val TURN_PANELS = listOf(R.id.top_widgets_panel, R.id.map_left_widgets_panel, R.id.map_right_widgets_panel,
		R.id.lanes_widget_special_position)
	private const val TIME = 20_000
	/** Of the card with two lines of text. */
	private const val HEIGHT = 130f
}
