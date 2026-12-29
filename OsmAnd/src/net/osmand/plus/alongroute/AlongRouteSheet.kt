package net.osmand.plus.alongroute

import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import net.osmand.data.PointDescription
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.mapmenu.MapSheetDialog
import net.osmand.plus.routepreparationmenu.OpenNow
import net.osmand.plus.search.ShowQuickSearchMode
import net.osmand.plus.search.places.Place
import net.osmand.plus.search.places.PlaceCatalog
import net.osmand.plus.settings.enums.ThemeUsageContext
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.OsmAndFormatter
import kotlin.math.roundToInt

/** Finds a place on the way, by kind or by name, and adds it to the route as a stop. */
class AlongRouteSheet : BottomSheetDialogFragment() {

	private val app get() = requireContext().applicationContext as OsmandApplication
	private var night = false
	private lateinit var field: EditText
	private lateinit var body: LinearLayout
	private var catalog: PlaceCatalog? = null
	private var kinds: List<Place> = emptyList()
	/** What is searched: a kind, or null for the typed name. */
	private var chosen: String? = null
	private var search: AlongSearch? = null
	private var results: List<Result> = emptyList()
	private val searchTyped = Runnable { find(null) }
	/** For a new view without a new sheet, as when the phone changes to dark. */
	private var kept: Bundle? = null

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		night = app.daynightHelper.isNightMode(ThemeUsageContext.OVER_MAP)
		val dialog = MapSheetDialog(requireContext(), night)
		val content = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(0, 0, 0, dp(24))
		}
		val handle = if (night) R.color.text_color_tertiary_dark else R.color.text_color_tertiary_light
		content.addView(View(requireContext()).apply { background = rounded(ColorUtilities.getColor(context, handle), 3) },
			LinearLayout.LayoutParams(dp(36), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(6) })
		content.addView(text(getString(R.string.alongroute_title), 24f, primary(), true).apply {
			setPadding(dp(16), dp(8), dp(16), dp(8))
			ViewCompat.setAccessibilityHeading(this, true)
		})
		field = EditText(requireContext()).apply {
			id = R.id.along_route_field
			hint = getString(R.string.alongroute_hint)
			textSize = 17f
			setTextColor(primary())
			setHintTextColor(secondary())
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
			imeOptions = EditorInfo.IME_ACTION_SEARCH
			setBackgroundResource(if (night) R.drawable.bg_search_field_dark else R.drawable.bg_search_field_light)
			compoundDrawablePadding = dp(8)
			setCompoundDrawablesRelativeWithIntrinsicBounds(app.uiUtilities.getPaintedIcon(R.drawable.ic_action_search_dark, secondary()), null, null, null)
			setOnEditorActionListener { _, action, _ ->
				if (action == EditorInfo.IME_ACTION_SEARCH && typed().isNotEmpty()) {
					AndroidUtils.hideSoftKeyboard(requireActivity(), this)
					find(null)
				}
				action == EditorInfo.IME_ACTION_SEARCH
			}
		}
		field.setPaddingRelative(dp(12), dp(10), dp(48), dp(10))
		val clear = ImageView(requireContext()).apply {
			scaleType = ImageView.ScaleType.CENTER
			setImageDrawable(app.uiUtilities.getPaintedIcon(R.drawable.ic_action_cancel, secondary()))
			contentDescription = getString(R.string.shared_string_clear)
			setOnClickListener { field.setText("") }
		}
		content.addView(FrameLayout(requireContext()).apply {
			addView(field, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
			addView(clear, FrameLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END))
		}, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
			.apply { setMargins(dp(16), 0, dp(16), dp(8)) })
		body = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
		content.addView(body)
		dialog.setSheet(NestedScrollView(requireContext()).apply {
			addView(content)
			isFillViewport = true
			minimumHeight = dialog.behavior.peekHeight
		})
		val saved = savedInstanceState ?: kept
		var before = saved?.getString(TYPED).orEmpty()
		field.setText(before)
		clear.isVisible = before.isNotEmpty()
		field.doAfterTextChanged {
			clear.isVisible = !it.isNullOrEmpty()
			// Putting the text back after the screen turned is no typing
			if (before != it.toString()) {
				before = it.toString()
				onTyped()
			}
		}
		chosen = saved?.getString(KIND)
		val searched = saved?.getBoolean(SEARCHED) == true
		kinds = KINDS.mapNotNull { PlaceCatalog.button(app, it) }
		// Also a name of one or two letters, which is only searched when asked for
		if (chosen != null || searched) find(chosen) else onTyped()
		PlaceCatalog.load(app) {
			catalog = it
			if (isAdded && chosen == null && typed().isNotEmpty() && search == null) onTyped()
		}
		return dialog
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		save(outState)
	}

	private fun save(outState: Bundle) {
		outState.putString(TYPED, field.text.toString())
		outState.putString(KIND, chosen)
		outState.putBoolean(SEARCHED, search != null)
	}

	override fun onDestroyView() {
		kept = Bundle().also { save(it) }
		field.removeCallbacks(searchTyped)
		search?.cancel()
		super.onDestroyView()
	}

	private fun typed() = field.text.toString().trim()

	private fun onTyped() {
		field.removeCallbacks(searchTyped)
		search?.cancel()
		search = null
		chosen = null
		results = emptyList()
		body.removeAllViews()
		if (!AlongSearch.isPossible(app)) {
			message(R.string.alongroute_no_route)
		} else if (typed().isEmpty()) {
			buttons()
		} else {
			matching()
			if (typed().length >= 3) field.postDelayed(searchTyped, TYPING_PAUSE)
		}
		everywhere()
	}

	/** Kinds of places that fit what is typed. */
	private fun matching() {
		val words = PlaceCatalog.words(typed())
		if (words.isEmpty()) return
		catalog?.all.orEmpty().map { it to it.match(words) }.filter { it.second in 0..2 }.sortedBy { it.second }.take(4).forEach { (kind, _) ->
			body.addView(row(kind.name, null).apply {
				addView(ImageView(context).apply {
					PlaceCatalog.paint(app, this, kind.icon, kind.color)
					setPadding(dp(7), dp(7), dp(7), dp(7))
				}, 0, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(12) })
				setOnClickListener { pick(kind) }
			})
		}
	}

	private fun buttons() {
		for (four in kinds.chunked(4)) {
			val line = LinearLayout(requireContext()).apply { setPadding(dp(8), dp(4), dp(8), dp(4)) }
			for (i in 0 until 4) {
				val kind = four.getOrNull(i)
				val cell = LinearLayout(requireContext()).apply {
					orientation = LinearLayout.VERTICAL
					gravity = Gravity.CENTER_HORIZONTAL
					setPadding(dp(2), dp(6), dp(2), dp(6))
				}
				if (kind != null) {
					cell.setBackgroundResource(AndroidUtils.resolveAttribute(requireContext(), android.R.attr.selectableItemBackground))
					cell.addView(ImageView(requireContext()).apply {
						PlaceCatalog.paint(app, this, kind.icon, kind.color)
						setPadding(dp(12), dp(12), dp(12), dp(12))
					}, LinearLayout.LayoutParams(dp(48), dp(48)))
					cell.addView(text(kind.name, 13f, primary()).apply {
						gravity = Gravity.CENTER
						maxLines = 2
						ellipsize = TextUtils.TruncateAt.END
						setPadding(0, dp(4), 0, 0)
					})
					cell.setOnClickListener { pick(kind) }
				}
				line.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
			}
			body.addView(line)
		}
	}

	private fun pick(kind: Place) {
		AndroidUtils.hideSoftKeyboard(requireActivity(), field)
		field.setText(kind.name)
		field.clearFocus()
		find(kind.id)
	}

	private fun find(kind: String?) {
		field.removeCallbacks(searchTyped)
		search?.cancel()
		search = null
		chosen = kind
		if (!AlongSearch.isPossible(app)) {
			body.removeAllViews()
			return message(R.string.alongroute_no_route)
		}
		show(null, false)
		search = AlongSearch(app, kind, typed()) { found, done -> if (isAdded) show(found ?: emptyList(), done, found == null) }
			.also { it.start() }
	}

	/** [found] is null while nothing is known yet. */
	private fun show(found: List<AlongSearch.Found>?, done: Boolean, failed: Boolean = false) {
		// Building them again would take away the row under the finger
		if (!done && results.isNotEmpty() && results.map { it.place.point } == found?.map { it.point }) {
			return results.forEachIndexed { i, row -> row.show(found[i]) }
		}
		body.removeAllViews()
		if (chosen == null) matching()
		results = found.orEmpty().map { Result(it) }
		for (result in results) body.addView(result.view)
		when {
			failed -> message(R.string.alongroute_failed)
			!done && found.isNullOrEmpty() -> message(R.string.alongroute_searching)
			found.isNullOrEmpty() -> message(R.string.alongroute_nothing)
		}
		everywhere()
	}

	/** One place. Its times are grey while they are only estimated. */
	private inner class Result(var place: AlongSearch.Found) {
		private val below = text("", 15f, secondary())
		private val more = text("", 20f, secondary(), true).apply { setPaddingRelative(dp(12), 0, 0, 0) }
		val view = row(place.name, below).apply {
			addView(more)
			setOnClickListener { add(place) }
		}

		init {
			show(place)
		}

		fun show(place: AlongSearch.Found) {
			this.place = place
			val open = when (place.open) {
				OpenNow.OPEN -> getString(R.string.along_open)
				OpenNow.CLOSES_SOON -> getString(R.string.along_closes_soon)
				OpenNow.CLOSED -> getString(R.string.along_closed)
				OpenNow.UNKNOWN -> null
			}
			val time = getString(R.string.alongroute_in, OsmAndFormatter.getFormattedDuration(place.ahead.coerceAtLeast(60).toLong(), app))
			below.text = listOfNotNull(time, open, place.street).joinToString(" · ")
			more.text = getString(R.string.alongroute_more, (place.detour / 60f).roundToInt())
			more.setTextColor(if (place.exact) primary() else secondary())
			view.alpha = if (place.open == OpenNow.CLOSED) 0.6f else 1f
		}
	}

	private fun add(place: AlongSearch.Found) {
		val app = app
		dismissAllowingStateLoss()
		// A stop may have been passed in the meantime
		val index = (app.targetPointsHelper.intermediatePoints.size - place.stopsAfter).coerceAtLeast(0)
		app.targetPointsHelper.navigateToPoint(place.point, true, index, PointDescription(PointDescription.POINT_TYPE_POI, place.name))
		app.showShortToastMessage(app.getString(R.string.alongroute_added, place.name))
	}

	private fun everywhere() {
		body.addView(text(getString(R.string.alongroute_everywhere), 17f, ColorUtilities.getActiveColor(requireContext(), night)).apply {
			gravity = Gravity.CENTER_VERTICAL
			minHeight = dp(48)
			setPadding(dp(16), dp(8), dp(16), dp(8))
			setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
			setOnClickListener {
				val activity = activity as? MapActivity
				dismissAllowingStateLoss()
				activity?.fragmentsHelper?.showQuickSearch(ShowQuickSearchMode.NEW_IF_EXPIRED, false)
			}
		})
	}

	private fun message(id: Int) = body.addView(text(getString(id), 17f, secondary()).apply { setPadding(dp(16), dp(12), dp(16), dp(12)) })

	private fun row(title: String, below: TextView?) = LinearLayout(requireContext()).apply {
		gravity = Gravity.CENTER_VERTICAL
		minimumHeight = dp(52)
		setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
		setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
		addView(LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			addView(text(title, 17f, primary()).apply {
				maxLines = 1
				ellipsize = TextUtils.TruncateAt.END
			})
			if (below != null) addView(below.apply {
				maxLines = 1
				ellipsize = TextUtils.TruncateAt.END
			})
		}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
	}

	private fun text(value: String, size: Float, color: Int, medium: Boolean = false) = TextView(requireContext()).apply {
		text = value
		textSize = size
		setTextColor(color)
		if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
	}

	private fun primary() = ColorUtilities.getPrimaryTextColor(requireContext(), night)
	private fun secondary() = ColorUtilities.getSecondaryTextColor(requireContext(), night)
	private fun dp(value: Int) = AndroidUtils.dpToPx(requireContext(), value.toFloat())
	private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
		setColor(color)
		cornerRadius = dp(radius).toFloat()
	}

	companion object {
		private const val TAG = "AlongRouteSheet"
		private const val TYPED = "typed"
		private const val KIND = "kind"
		private const val SEARCHED = "searched"
		private const val TYPING_PAUSE = 700L
		private val KINDS = listOf("std_fuel", "std_fast_food", "std_cafe", "std_restaurant", "std_toilets", "std_shop_food",
			"std_charging_station", "std_parking", "std_drinking_water", "std_pharmacy", "std_atm", "std_hotel")

		/** False when there is no route by road to search along. */
		@JvmStatic
		fun show(activity: MapActivity): Boolean {
			if (!AlongSearch.isPossible(activity.app)) return false
			val manager = activity.supportFragmentManager
			if (!manager.isStateSaved && manager.findFragmentByTag(TAG) == null) AlongRouteSheet().show(manager, TAG)
			return true
		}
	}
}
