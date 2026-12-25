package net.osmand.plus.settings.fragments

import androidx.preference.Preference
import net.osmand.plus.R
import net.osmand.plus.profiles.RouteIconOrder
import net.osmand.plus.settings.fragments.voice.SliderDialog
import net.osmand.plus.stm.AvoidChoices
import net.osmand.plus.stm.GetOffReminder
import net.osmand.plus.stm.StmPlanner
import net.osmand.plus.stm.TravelSettings

/** Transit, mixed transport and e-bike options in one place, whichever profile is active. */
class TravelSettingsFragment : BaseSettingsFragment() {

	private val keys = listOf("mixed_departure", "mixed_arrival", "mixed_vehicle_buffer",
		"stm_walking", "stm_buffer", "stm_limit", "ebike_speed", "ebike_shortcuts")

	override fun setupPreferences() {
		updateTransitRows()
		updateAvoided()
		for (key in keys) requirePreference<Preference>(key).summary = TravelSettings.summary(settings, key)
		for ((key, icon) in mapOf("open_transit" to R.drawable.ic_action_bus_clock,
			"open_mixed" to R.drawable.ic_action_mixed_transport, "travel_modes" to R.drawable.ic_action_edit_dark)) {
			requirePreference<Preference>(key).icon = SettingsCards.tile(requireContext(), icon,
				requireContext().getColor(R.color.settings_tile_blue))
		}
	}

	private fun updateAvoided() {
		requirePreference<Preference>(settings.STM_AVOID.id).summary = AvoidChoices.label(requireContext(), settings)
			?: getString(R.string.avoid_nothing)
	}

	private fun updateTransitRows() {
		requirePreference<Preference>(settings.NEARBY_ROWS.id).summary = settings.NEARBY_ROWS.get().toString()
		requirePreference<Preference>(settings.GET_OFF_FIRST.id).summary =
			GetOffReminder.label(requireContext(), settings.GET_OFF_FIRST.get())
		requirePreference<Preference>(settings.GET_OFF_EARLY.id).summary =
			GetOffReminder.label(requireContext(), settings.GET_OFF_EARLY.get())
	}

	override fun onPreferenceClick(preference: Preference): Boolean {
		val key = preference.key ?: return false
		val activity = mapActivity ?: return false
		when (key) {
			"open_transit" -> StmPlanner.show(activity)
			"open_mixed" -> StmPlanner.show(activity, true)
			"travel_modes" -> RouteIconOrder.show(activity)
			settings.NEARBY_ROWS.id -> SliderDialog.show(activity, isNightMode, R.string.nearby_rows,
				getString(R.string.nearby_rows_hint), 1..3, settings.NEARBY_ROWS.get(), { it.toString() }, 0, null, true) {
				settings.NEARBY_ROWS.set(it)
				if (isAdded) updateTransitRows()
			}
			settings.GET_OFF_FIRST.id, settings.GET_OFF_EARLY.id -> GetOffReminder.chooseEarly(activity, isNightMode,
				key == settings.GET_OFF_FIRST.id) { if (isAdded) updateTransitRows() }
			settings.STM_AVOID.id -> AvoidChoices.edit(activity, isNightMode) { if (isAdded) updateAvoided() }
			in keys -> TravelSettings.edit(activity, settings, key) {
				preference.summary = TravelSettings.summary(settings, key)
			}
			else -> return super.onPreferenceClick(preference)
		}
		return true
	}
}
