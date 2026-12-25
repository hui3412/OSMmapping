package net.osmand.plus.backtrack

import android.Manifest
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.TwoStatePreference
import net.osmand.plus.R
import net.osmand.plus.settings.backend.preferences.CommonPreference
import net.osmand.plus.settings.fragments.BaseSettingsFragment
import net.osmand.plus.settings.fragments.SettingsCards
import net.osmand.plus.settings.fragments.SettingsScreenType
import net.osmand.plus.settings.fragments.voice.SliderDialog
import net.osmand.plus.utils.OsmAndFormatter

/** The parked car, the history, and both backtracks: the detailed one started by hand, and the dots that can stay on. */
class BacktrackFragment : BaseSettingsFragment() {

	private val helper get() = BacktrackHelper.get(app)
	private var export: BacktrackExport? = null

	private val askLocation = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
		val activity = mapActivity
		if (activity != null && BacktrackHelper.canRecord(app)) {
			BacktrackActions.setDots(activity, true)
			findPreference<TwoStatePreference>(settings.BACKTRACK_ON.id)?.isChecked = true
			setupRestart()
		} else {
			app.showToastMessage(R.string.backtrack_need_location)
		}
	}

	private val askAlways = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
		// Android shows nothing when it was refused before
		if (!allowed && isAdded) app.showToastMessage(getString(R.string.backtrack_restart_how, alwaysLabel()))
	}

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
			Choice(settings.BACKTRACK_STAY_MIN, R.string.backtrack_stay_min, R.string.backtrack_stay_min_hint,
				listOf(3, 5, 10, 15, 20, 30, 45, 60)) { getString(R.string.backtrack_min, it) },
			Choice(settings.BACKTRACK_SHOW_DAYS, R.string.backtrack_show_days, R.string.backtrack_show_days_hint,
				listOf(1, 2, 3, 7, 14, 30, 90, 0), days),
			Choice(settings.BACKTRACK_KEEP_DAYS, R.string.backtrack_keep_days, R.string.backtrack_keep_days_hint,
				listOf(7, 14, 30, 90, 180, 365, 0), days))
	}

	override fun onResume() {
		super.onResume()
		helper.lookForCar { if (isAdded) setupCar() }
		setupRestart()
		// May have been turned off in the notification
		findPreference<TwoStatePreference>(settings.BACKTRACK_ON.id)?.isChecked = settings.BACKTRACK_ON.get()
		helper.names.lookUp { }
	}

	override fun onDestroyView() {
		export?.cancel()
		export = null
		super.onDestroyView()
	}

	private fun alwaysLabel(): CharSequence =
		if (Build.VERSION.SDK_INT >= 30) requireContext().packageManager.backgroundPermissionOptionLabel else ""

	/** Offered while nothing can be recorded, or while a phone restart would stop the recording. */
	private fun setupRestart() {
		val refused = !BacktrackHelper.canRecord(app)
		row("backtrack_restart").apply {
			isVisible = settings.BACKTRACK_ON.get() && (refused || !BacktrackHelper.canStartInBackground(app))
			setTitle(if (refused) R.string.backtrack_allow else R.string.backtrack_restart)
			summary = if (refused) getString(R.string.backtrack_allow_descr) else getString(R.string.backtrack_restart_descr, alwaysLabel())
			icon = tile(R.drawable.ic_action_refresh_dark, R.color.settings_tile_teal)
		}
	}

	private fun setupCar() {
		val car = helper.car
		row("backtrack_car").apply {
			isVisible = car != null
			summary = car?.let { BacktrackActions.describe(app, requireContext(), it) }
			icon = tile(R.drawable.ic_action_parking_dark, R.color.settings_tile_blue)
		}
		row("backtrack_car_walk").apply {
			isVisible = car != null
			icon = tile(R.drawable.ic_action_pedestrian_dark, R.color.settings_tile_green)
		}
		row("backtrack_car_save").icon = tile(R.drawable.ic_action_marker_dark, R.color.settings_tile_orange)
		row("backtrack_car_clear").apply {
			isVisible = car != null
			icon = tile(R.drawable.ic_action_remove_dark, R.color.settings_tile_gray)
		}
	}

	override fun setupPreferences() {
		setupCar()
		setupRestart()
		row("backtrack_timeline").icon = tile(R.drawable.ic_action_time_span, R.color.settings_tile_indigo)
		row("backtrack_places").icon = tile(R.drawable.ic_action_building, R.color.settings_tile_purple)
		row("backtrack_export").icon = tile(R.drawable.ic_action_export, R.color.settings_tile_gray)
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
				if (on && !BacktrackHelper.canRecord(app)) {
					askLocation.launch(LOCATION)
					return false
				}
				BacktrackActions.setDots(activity, on)
				setupRestart()
				return true
			}
			settings.BACKTRACK_SHOW.id -> {
				settings.BACKTRACK_SHOW.set(newValue == true)
				activity.refreshMap()
				return true
			}
			settings.BACKTRACK_PARKING.id -> {
				settings.BACKTRACK_PARKING.set(newValue == true)
				return true
			}
		}
		return super.onPreferenceChange(preference, newValue)
	}

	override fun onPreferenceClick(preference: Preference): Boolean {
		val activity = mapActivity ?: return false
		when (preference.key) {
			"backtrack_car" -> helper.car?.let {
				BacktrackActions.open(activity, it.lat, it.lon, getString(R.string.backtrack_car), it)
			}
			"backtrack_car_walk" -> helper.car?.let { BacktrackActions.walkToCar(activity, it) }
			"backtrack_car_save" -> BacktrackActions.parkHere(activity) { if (isAdded) setupCar() }
			"backtrack_car_clear" -> helper.unpark { if (isAdded) setupCar() }
			"backtrack_restart" -> if (!BacktrackHelper.canRecord(app)) {
				askLocation.launch(LOCATION)
			} else if (Build.VERSION.SDK_INT >= 30) {
				askAlways.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
			}
			"backtrack_timeline" -> showInstance(activity, SettingsScreenType.BACKTRACK_TIMELINE)
			"backtrack_places" -> showInstance(activity, SettingsScreenType.BACKTRACK_PLACES)
			"backtrack_export" -> export = BacktrackExport(activity, isNightMode).also { it.ask() }
			"backtrack_record" -> {
				if (BacktrackActions.isRecording(app)) BacktrackActions.pause(app) else BacktrackActions.start(activity)
				// The start may first ask about battery settings
				view?.postDelayed({ if (isAdded) setupPreferences() }, 600)
			}
			"backtrack_return" -> if (!BacktrackActions.goBack(activity)) app.showShortToastMessage(R.string.backtrack_nothing)
			"backtrack_save" -> BacktrackActions.save(activity) { if (isAdded) setupPreferences() }
			"backtrack_clear" -> AlertDialog.Builder(themedInflater.context).setTitle(R.string.backtrack_clear)
				.setMessage(R.string.backtrack_clear_descr)
				.setNegativeButton(R.string.shared_string_cancel, null)
				.setPositiveButton(R.string.shared_string_delete) { _, _ -> helper.clear { if (isAdded) setupCar() } }.show()
			else -> {
				val choice = choices.find { it.pref.id == preference.key } ?: return super.onPreferenceClick(preference)
				val values = choice.values
				val now = values.indexOf(choice.pref.get()).takeIf { it >= 0 } ?: 0
				SliderDialog.show(requireContext(), isNightMode, choice.title, getString(choice.hint), values.indices, now,
					{ choice.format(values[it]) }, 0, null, true) {
					change(choice, values[it])
				}
			}
		}
		return true
	}

	private fun change(choice: Choice, value: Int) {
		val old = choice.pref.get()
		val apply = {
			choice.pref.set(value)
			helper.reload()
			if (choice.pref === settings.BACKTRACK_INTERVAL_SEC) BacktrackService.refresh()
			if (isAdded) setupPreferences()
		}
		// Keeping less deletes at once, so make sure
		if (choice.pref !== settings.BACKTRACK_KEEP_DAYS || value == 0 || old in 1..value) return apply()
		AlertDialog.Builder(themedInflater.context).setTitle(choice.title)
			.setMessage(getString(R.string.backtrack_keep_days_confirm, choice.format(value)))
			.setNegativeButton(R.string.shared_string_cancel, null)
			.setPositiveButton(R.string.shared_string_delete) { _, _ -> apply() }.show()
	}

	private companion object {
		val LOCATION = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
	}
}
