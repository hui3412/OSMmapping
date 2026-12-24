package net.osmand.plus.backtrack

import androidx.preference.Preference
import net.osmand.plus.R
import net.osmand.plus.settings.fragments.BaseSettingsFragment
import net.osmand.plus.settings.fragments.SettingsCards
import net.osmand.plus.utils.OsmAndFormatter

/** Every place where the user stayed, most visited first. */
class PlacesFragment : BaseSettingsFragment() {

	private val helper get() = BacktrackHelper.get(app)

	override fun setupPreferences() = load()

	override fun onResume() {
		super.onResume()
		helper.names.lookUp { if (isAdded) load() }
	}

	private fun load() {
		helper.background {
			val places = Timeline.places(helper.store.stays()).take(MAX_ROWS)
			val name = helper.names.favourites()
			val names = places.map { name(it.lat, it.lon, it.name) ?: BacktrackNames.coordinates(it.lat, it.lon) }
			app.runInUIThread { if (isAdded) show(places, names) }
		}
	}

	private fun show(places: List<Place>, names: List<String>) {
		preferenceScreen.removeAll()
		if (places.isEmpty()) preferenceScreen.addPreference(Preference(requireContext()).apply {
			isPersistent = false
			isSelectable = false
			layoutResource = R.layout.preference_info_descr
			setTitle(R.string.backtrack_empty_places)
		})
		places.forEachIndexed { index, place -> preferenceScreen.addPreference(row(place, names[index])) }
	}

	private fun row(place: Place, name: String) = Preference(requireContext()).apply {
		isPersistent = false
		layoutResource = R.layout.preference_page_row
		title = name + " · " + resources.getQuantityString(R.plurals.backtrack_visits, place.visits, place.visits)
		summary = OsmAndFormatter.getFormattedDuration(place.total / 1000, app) + " · " +
			getString(R.string.backtrack_last_visit, BacktrackActions.dayName(context, place.last))
		icon = SettingsCards.tile(context, R.drawable.ic_action_building, context.getColor(R.color.settings_tile_purple))
		setOnPreferenceClickListener {
			mapActivity?.let { BacktrackActions.open(it, place.lat, place.lon, name, null) }
			true
		}
	}

	private companion object {
		/** More rows than anyone scrolls through. The export has them all. */
		const val MAX_ROWS = 300
	}
}
