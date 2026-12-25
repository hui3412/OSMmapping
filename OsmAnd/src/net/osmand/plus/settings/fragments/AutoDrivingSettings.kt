package net.osmand.plus.settings.fragments

import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.backend.preferences.CommonPreference
import net.osmand.plus.settings.fragments.voice.SliderDialog

/** The rows under "Automatic driving mode". */
object AutoDrivingSettings {

	private class Row(val pref: CommonPreference<Int>, val title: Int, val hint: Int, val range: IntRange,
		val format: (Int) -> String)

	private fun rows(fragment: BaseSettingsFragment): List<Row> {
		val settings = (fragment.requireContext().applicationContext as OsmandApplication).settings
		return listOf(
			Row(settings.AUTO_DRIVING_SPEED, R.string.auto_driving_speed, R.string.auto_driving_speed_hint, 10..80) { "$it km/h" },
			Row(settings.AUTO_DRIVING_SECONDS, R.string.auto_driving_seconds, R.string.auto_driving_seconds_hint, 2..60) { "$it sec" },
			Row(settings.AUTO_DRIVING_RETURN_MIN, R.string.auto_driving_return, R.string.auto_driving_return_hint, 0..60) {
				if (it == 0) fragment.getString(R.string.auto_driving_never) else "$it min"
			})
	}

	@JvmStatic
	fun setup(fragment: BaseSettingsFragment) {
		val app = fragment.requireContext().applicationContext as OsmandApplication
		// It only switches to a mode that is turned on
		fragment.findPreference<androidx.preference.Preference>(app.settings.AUTO_DRIVING.id)?.summary =
			if (ApplicationMode.CAR in ApplicationMode.values(app)) fragment.getString(R.string.auto_driving_descr)
			else fragment.getString(R.string.auto_driving_needs_mode, ApplicationMode.CAR.toHumanString())
		for (row in rows(fragment)) {
			fragment.findPreference<androidx.preference.Preference>(row.pref.id)?.summary = row.format(row.pref.get())
		}
	}

	@JvmStatic
	fun click(fragment: BaseSettingsFragment, key: String): Boolean {
		val row = rows(fragment).find { it.pref.id == key } ?: return false
		SliderDialog.show(fragment.requireContext(), fragment.isNightMode, row.title, fragment.getString(row.hint),
			row.range, row.pref.get(), row.format, 0, null, true) {
			row.pref.set(it)
			if (fragment.isAdded) setup(fragment)
		}
		return true
	}
}
