package net.osmand.plus.backtrack

import android.Manifest
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.preference.Preference
import net.osmand.plus.OsmAndLocationProvider
import net.osmand.plus.R
import net.osmand.plus.settings.backend.preferences.CommonPreference
import net.osmand.plus.settings.fragments.BaseSettingsFragment
import net.osmand.plus.settings.fragments.SettingsCards
import net.osmand.plus.settings.fragments.voice.SliderDialog
import net.osmand.plus.utils.OsmAndFormatter

/** Both backtracks on one page: the detailed one started by hand, and the dots that can stay on. */
class BacktrackFragment : BaseSettingsFragment() {

	private class Choice(val pref: CommonPreference<Int>, val title: Int, val hint: Int, val values: List<Int>,
		val format: (Int) -> String)

	private val choices by lazy {
		val days = { value: Int -> if (value == 0) getString(R.string.backtrack_always) else getString(R.string.backtrack_days, value) }
		listOf(
			Choice(settings.BACKTRACK_DISTANCE, R.string.backtrack_distance, R.string.backtrack_distance_hint,
				listOf(20, 30, 50, 75, 100, 150, 200, 300, 500, 1000)) { OsmAndFormatter.getFormattedDistance(it.toFloat(), app) },
			Choice(settings.BACKTRACK_INTERVAL_SEC, R.string.backtrack_interval, R.string.backtrack_interval_hint,
				listOf(10, 20, 30, 60, 120, 300, 600)) {
				if (it < 60) getString(R.string.backtrack_seconds, it) else getString(R.string.backtrack_minutes, it / 60)
			},
			Choice(settings.BACKTRACK_SHOW_DAYS, R.string.backtrack_show_days, R.string.backtrack_show_days_hint,
				listOf(1, 2, 3, 7, 14, 30, 90, 0), days),
			Choice(settings.BACKTRACK_KEEP_DAYS, R.string.backtrack_keep_days, R.string.backtrack_keep_days_hint,
				listOf(7, 14, 30, 90, 180, 365, 0), days))
	}

	override fun setupPreferences() {
		val recording = BacktrackActions.isRecording(app)
		val trip = BacktrackActions.hasTrip(app)
		row("backtrack_record").apply {
			setTitle(if (recording) R.string.backtrack_pause else if (trip) R.string.backtrack_continue else R.string.backtrack_start)
			summary = if (trip) getString(R.string.backtrack_recorded,
				OsmAndFormatter.getFormattedDistance(app.savingTrackHelper.distance, app)) else getString(R.string.backtrack_start_descr)
			icon = tile(if (recording) R.drawable.ic_pause else R.drawable.ic_action_track_recordable, R.color.settings_tile_red)
		}
		row("backtrack_return").apply {
			isEnabled = trip
			icon = tile(R.drawable.ic_action_undo_dark, R.color.settings_tile_blue)
		}
		row("backtrack_save").apply {
			isVisible = trip
			icon = tile(R.drawable.ic_action_save_to_file, R.color.settings_tile_green)
		}
		row(settings.BACKTRACK_ON.id).icon = tile(R.drawable.ic_action_marker_dark, R.color.settings_tile_blue)
		row(settings.BACKTRACK_SHOW.id).icon = tile(R.drawable.ic_action_layers, R.color.settings_tile_green)
		for (choice in choices) row(choice.pref.id).summary = choice.format(choice.pref.get())
	}

	private fun row(key: String) = requirePreference<Preference>(key)
	private fun tile(icon: Int, color: Int) = SettingsCards.tile(requireContext(), icon, requireContext().getColor(color))

	override fun onPreferenceChange(preference: Preference, newValue: Any?): Boolean {
		val activity = mapActivity ?: return false
		when (preference.key) {
			settings.BACKTRACK_ON.id -> {
				val on = newValue == true
				if (on && !OsmAndLocationProvider.isLocationPermissionAvailable(activity)) {
					ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
						Manifest.permission.ACCESS_COARSE_LOCATION), OsmAndLocationProvider.REQUEST_LOCATION_PERMISSION)
					return false
				}
				BacktrackActions.setDots(activity, on)
				return true
			}
			settings.BACKTRACK_SHOW.id -> {
				settings.BACKTRACK_SHOW.set(newValue == true)
				activity.refreshMap()
				return true
			}
		}
		return super.onPreferenceChange(preference, newValue)
	}

	override fun onPreferenceClick(preference: Preference): Boolean {
		val activity = mapActivity ?: return false
		when (preference.key) {
			"backtrack_record" -> {
				if (BacktrackActions.isRecording(app)) BacktrackActions.pause(app) else BacktrackActions.start(activity)
				// The start may first ask about battery settings
				view?.postDelayed({ if (isAdded) setupPreferences() }, 600)
			}
			"backtrack_return" -> if (!BacktrackActions.goBack(activity)) app.showShortToastMessage(R.string.backtrack_nothing)
			"backtrack_save" -> BacktrackActions.save(activity)
			"backtrack_clear" -> AlertDialog.Builder(themedInflater.context).setTitle(R.string.backtrack_clear)
				.setMessage(R.string.backtrack_clear_descr)
				.setNegativeButton(R.string.shared_string_cancel, null)
				.setPositiveButton(R.string.shared_string_delete) { _, _ -> BacktrackHelper.get(app).clear() }.show()
			else -> {
				val choice = choices.find { it.pref.id == preference.key } ?: return super.onPreferenceClick(preference)
				val values = choice.values
				val now = values.indexOf(choice.pref.get()).takeIf { it >= 0 } ?: 0
				SliderDialog.show(requireContext(), isNightMode, choice.title, getString(choice.hint), values.indices, now,
					{ choice.format(values[it]) }, 0, null, true) {
					choice.pref.set(values[it])
					val helper = BacktrackHelper.get(app)
					helper.reload()
					if (BacktrackService.running && choice.pref === settings.BACKTRACK_INTERVAL_SEC) helper.restart()
					if (isAdded) setupPreferences()
				}
			}
		}
		return true
	}
}
