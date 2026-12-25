package net.osmand.plus.stm

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import net.osmand.data.PointDescription
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.settings.enums.ThemeUsageContext
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.OsmAndFormatter

/** Stops around the user with the next departures of each line. */
class NearbySheet : BottomSheetDialogFragment() {

	private val app get() = requireContext().applicationContext as OsmandApplication
	private var night = false
	private lateinit var content: LinearLayout
	private val refresh = Runnable { load() }

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		night = app.daynightHelper.isNightMode(ThemeUsageContext.OVER_MAP)
		val dialog = BottomSheetDialog(requireContext(), theme)
		dialog.behavior.peekHeight = (resources.displayMetrics.heightPixels * 0.62f).toInt()
		dialog.behavior.maxWidth = dp(560)
		content = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(0, 0, 0, dp(24))
		}
		val scroll = NestedScrollView(requireContext()).apply {
			addView(content)
			isFillViewport = true
			minimumHeight = dialog.behavior.peekHeight
			background = GradientDrawable().apply {
				setColor(ColorUtilities.getActivityBgColor(requireContext(), night))
				val r = dp(20).toFloat()
				cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
			}
		}
		ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
			view.setPadding(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom)
			insets
		}
		message(R.string.nearby_loading)
		dialog.setContentView(scroll)
		dialog.setOnShowListener {
			(scroll.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)
			// Lying down, a part of the height is too little
			if (resources.displayMetrics.run { widthPixels > heightPixels }) dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
		}
		return dialog
	}

	override fun onStart() {
		super.onStart()
		load()
	}

	override fun onStop() {
		content.removeCallbacks(refresh)
		super.onStop()
	}

	private fun load() {
		content.removeCallbacks(refresh)
		content.postDelayed(refresh, 30_000)
		val location = app.locationProvider.lastKnownLocation ?: app.locationProvider.lastStaleKnownLocation
			?: return message(R.string.nearby_no_location)
		StmTimetable.nearby(app, location.latitude, location.longitude) { result ->
			if (isAdded) {
				val places = result?.places
				when {
					result == null -> message(R.string.nearby_failed)
					places == null -> message(R.string.nearby_no_stops)
					places.isEmpty() -> message(R.string.nearby_nothing)
					else -> {
						header()
						for (place in places) card(place, result.now)
					}
				}
			}
		}
	}

	private fun header() {
		content.removeAllViews()
		val handle = if (night) R.color.text_color_tertiary_dark else R.color.text_color_tertiary_light
		content.addView(View(requireContext()).apply { background = rounded(ColorUtilities.getColor(context, handle), 3) },
			LinearLayout.LayoutParams(dp(36), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(6) })
		content.addView(text(getString(R.string.nearby_departures), 24f, primary()).apply {
			typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
			setPadding(dp(20), dp(12), dp(20), 0)
			ViewCompat.setAccessibilityHeading(this, true)
		})
	}

	private fun message(id: Int) {
		header()
		content.addView(text(getString(id), 17f, secondary()).apply { setPadding(dp(20), dp(16), dp(20), 0) })
	}

	private fun card(place: StmBoard.Place, now: Int) {
		val card = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.VERTICAL
			background = rounded(ColorUtilities.getListBgColor(context, night), 12)
			clipToOutline = true
			setPadding(0, 0, 0, dp(6))
		}
		card.addView(LinearLayout(requireContext()).apply {
			gravity = Gravity.CENTER_VERTICAL
			minimumHeight = dp(48)
			setPadding(dp(16), dp(8), dp(14), dp(4))
			setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
			addView(text(place.name, 17f, primary()).apply {
				typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
			}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
			addView(text(OsmAndFormatter.getFormattedDistance(place.distance.toFloat(), app), 15f, secondary())
				.apply { setPaddingRelative(dp(8), 0, dp(8), 0) })
			addView(ImageView(context).apply { setImageResource(R.drawable.ic_settings_chevron) },
				LinearLayout.LayoutParams(dp(16), dp(16)))
			setOnClickListener { showOnMap(place) }
		})
		for (line in place.lines) card.addView(row(line, now).apply { setOnClickListener { showOnMap(place) } })
		content.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
			.apply { setMargins(dp(16), dp(12), dp(16), 0) })
	}

	private fun row(line: StmBoard.Line, now: Int) = LinearLayout(requireContext()).apply {
		gravity = Gravity.CENTER_VERTICAL
		minimumHeight = dp(48)
		setPadding(dp(16), dp(4), dp(16), dp(4))
		setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
		addView(FrameLayout(context).apply {
			minimumWidth = dp(44)
			addView(StmStyle.label(context, night, line.agency, line.type, line.ref), FrameLayout.LayoutParams(
				ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
		})
		addView(text(line.head, 15f, primary()).apply {
			setPaddingRelative(dp(10), 0, dp(10), 0)
			maxLines = 2
			ellipsize = android.text.TextUtils.TruncateAt.END
		}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
		addView(LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			gravity = Gravity.END
			addView(text(StmBoard.label(line.departures[0], now, getString(R.string.nearby_now)), 15f, primary()))
			val later = line.departures.drop(1)
			if (later.isNotEmpty()) addView(text(later.joinToString("  ") { StmBoard.clock(it.time) }, 13f, secondary()))
		})
	}

	private fun showOnMap(place: StmBoard.Place) {
		val activity = activity as? MapActivity ?: return
		dismissAllowingStateLoss()
		app.settings.setMapLocationToShow(place.point.lat, place.point.lon, 17,
			PointDescription(PointDescription.POINT_TYPE_MARKER, place.name), false, null)
		MapActivity.launchMapActivityMoveToTop(activity)
	}

	private fun text(value: String, size: Float, color: Int) = TextView(requireContext()).apply {
		text = value
		textSize = size
		setTextColor(color)
	}

	private fun primary() = ColorUtilities.getPrimaryTextColor(requireContext(), night)
	private fun secondary() = ColorUtilities.getSecondaryTextColor(requireContext(), night)
	private fun dp(value: Int) = AndroidUtils.dpToPx(requireContext(), value.toFloat())
	private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
		setColor(color)
		cornerRadius = dp(radius).toFloat()
	}

	companion object {
		private const val TAG = "NearbySheet"

		fun show(activity: MapActivity) {
			val manager = activity.supportFragmentManager
			if (!manager.isStateSaved && manager.findFragmentByTag(TAG) == null) NearbySheet().show(manager, TAG)
		}
	}
}
