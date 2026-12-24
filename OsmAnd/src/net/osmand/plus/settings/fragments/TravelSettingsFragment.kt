package net.osmand.plus.settings.fragments

import androidx.preference.Preference
import net.osmand.plus.R
import net.osmand.plus.profiles.RouteIconOrder
import net.osmand.plus.stm.StmPlanner
import net.osmand.plus.stm.TravelSettings

/** Transit, mixed transport and e-bike options in one place, whichever profile is active. */
class TravelSettingsFragment : BaseSettingsFragment() {

	private val keys = listOf("mixed_departure", "mixed_arrival", "mixed_vehicle_buffer",
		"stm_walking", "stm_buffer", "stm_limit", "ebike_speed", "ebike_shortcuts")

	override fun setupPreferences() {
		for (key in keys) requirePreference<Preference>(key).summary = TravelSettings.summary(settings, key)
		for ((key, icon) in mapOf("open_transit" to R.drawable.ic_action_bus_clock,
			"open_mixed" to R.drawable.ic_action_mixed_transport, "travel_modes" to R.drawable.ic_action_edit_dark)) {
			requirePreference<Preference>(key).icon = SettingsCards.tile(requireContext(), icon,
				requireContext().getColor(R.color.settings_tile_blue))
		}
	}

	override fun onPreferenceClick(preference: Preference): Boolean {
		val key = preference.key ?: return false
		val activity = mapActivity ?: return false
		when (key) {
			"open_transit" -> StmPlanner.show(activity)
			"open_mixed" -> StmPlanner.show(activity, true)
			"travel_modes" -> RouteIconOrder.show(activity)
			in keys -> TravelSettings.edit(activity, settings, key) {
				preference.summary = TravelSettings.summary(settings, key)
			}
			else -> return super.onPreferenceClick(preference)
		}
		return true
	}
}
