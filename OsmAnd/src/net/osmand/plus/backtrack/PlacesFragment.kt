package net.osmand.plus.backtrack

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import androidx.preference.Preference
import androidx.recyclerview.widget.RecyclerView
import net.osmand.plus.R
import net.osmand.plus.settings.fragments.BaseSettingsFragment
import net.osmand.plus.settings.fragments.SettingsCards
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.InsetTarget
import net.osmand.plus.utils.OsmAndFormatter

/** Every place where the user stayed, most visited or most recent first, with a search. */
class PlacesFragment : BaseSettingsFragment() {

	private val helper get() = BacktrackHelper.get(app)
	/** Null until they are read. */
	private var all: List<PlaceSearch.Entry>? = null
	private var query = ""
	private var recent = false
	private val refresh = Runnable { if (isAdded) show() }

	override fun onCreate(savedInstanceState: Bundle?) {
		savedInstanceState?.let {
			query = it.getString(QUERY, "")
			recent = it.getBoolean(RECENT)
		}
		super.onCreate(savedInstanceState)
	}

	override fun onSaveInstanceState(outState: Bundle) {
		outState.putString(QUERY, query)
		outState.putBoolean(RECENT, recent)
		super.onSaveInstanceState(outState)
	}

	override fun getInsetTargets() = super.getInsetTargets().apply { add(InsetTarget.createHorizontalLandscape(R.id.places_head)) }

	override fun createToolbar(inflater: LayoutInflater, view: View) {
		super.createToolbar(inflater, view)
		val context = view.context
		fun round(color: Int, radius: Float) = GradientDrawable().apply {
			setColor(color)
			cornerRadius = AndroidUtils.dpToPxF(context, radius)
		}
		val fill = context.getColor(if (isNightMode) R.color.search_field_background_dark else R.color.search_field_background_light)
		view.findViewById<View>(R.id.places_field).background = round(fill, 12f)
		view.findViewById<View>(R.id.places_order).background = round(fill, 9f)
		val most = view.findViewById<TextView>(R.id.places_most)
		val latest = view.findViewById<TextView>(R.id.places_recent)
		fun mark() {
			for ((button, chosen) in listOf(most to !recent, latest to recent)) {
				button.isSelected = chosen
				button.background = if (chosen) round(ColorUtilities.getListBgColor(context, isNightMode), 7f) else null
				button.setTextColor(if (chosen) ColorUtilities.getPrimaryTextColor(context, isNightMode)
					else ColorUtilities.getSecondaryTextColor(context, isNightMode))
			}
		}
		fun choose(value: Boolean) {
			recent = value
			mark()
			show()
			listView?.scrollToPosition(0)
		}
		most.setOnClickListener { choose(false) }
		latest.setOnClickListener { choose(true) }
		mark()
		view.findViewById<EditText>(R.id.places_query).apply {
			// The fragment keeps the text itself
			isSaveEnabled = false
			setText(query)
			setSelection(query.length)
			doAfterTextChanged {
				if (query == it.toString()) return@doAfterTextChanged
				query = it.toString()
				// Not for every letter while typing fast
				removeCallbacks(refresh)
				postDelayed(refresh, 200)
			}
		}
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		listView?.addOnScrollListener(object : RecyclerView.OnScrollListener() {
			override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
				if (newState != RecyclerView.SCROLL_STATE_DRAGGING) return
				activity?.let { AndroidUtils.hideSoftKeyboard(it, view.findViewById(R.id.places_query)) }
			}
		})
	}

	override fun setupPreferences() = load()

	override fun onResume() {
		super.onResume()
		helper.names.lookUp { if (isAdded) load() }
	}

	private fun load() {
		helper.background {
			val name = helper.names.favourites()
			val entries = Timeline.places(helper.store.stays()).map {
				PlaceSearch.Entry(it, name(it.lat, it.lon, it.name) ?: BacktrackNames.coordinates(it.lat, it.lon))
			}
			app.runInUIThread {
				if (isAdded) {
					all = entries
					show()
				}
			}
		}
	}

	private fun show() {
		val all = all ?: return
		val screen = preferenceScreen ?: return
		screen.removeAll()
		val found = PlaceSearch.find(all, query, recent)
		if (found.isEmpty()) screen.addPreference(note(getString(if (all.isEmpty()) R.string.backtrack_empty_places else R.string.places_none)))
		found.take(MAX_ROWS).forEach { screen.addPreference(row(it.place, it.name)) }
		if (found.size > MAX_ROWS) screen.addPreference(note(getString(R.string.places_rest, found.size - MAX_ROWS)))
	}

	private fun note(text: String) = Preference(requireContext()).apply {
		isPersistent = false
		isSelectable = false
		layoutResource = R.layout.preference_info_descr
		title = text
	}

	private fun row(place: Place, name: String) = BacktrackRow(requireContext(), R.layout.backtrack_place_row,
		resources.getQuantityString(R.plurals.backtrack_visits, place.visits, place.visits)).apply {
		title = name
		summary = OsmAndFormatter.getFormattedDuration(place.total / 1000, app) + " · " +
			getString(R.string.backtrack_last_visit, BacktrackActions.dayName(context, place.last))
		icon = SettingsCards.tile(context, R.drawable.ic_action_building, context.getColor(R.color.settings_tile_purple))
		setOnPreferenceClickListener {
			mapActivity?.let { BacktrackActions.open(it, place.lat, place.lon, name, null) }
			true
		}
	}

	private companion object {
		/** More rows than anyone scrolls through. The search looks at all of them. */
		const val MAX_ROWS = 300
		const val QUERY = "places_query"
		const val RECENT = "places_recent"
	}
}
