package net.osmand.plus.routing

import androidx.annotation.StringRes
import net.osmand.plus.R
import net.osmand.plus.settings.backend.OsmandSettings
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.backend.preferences.CommonPreference

/** Warnings whose timing can be set one by one. A stored time of 0 means "follow the general setting", OFF means never. */
enum class WarningTime(val key: String, @StringRes val title: Int, @StringRes val hint: Int, val seconds: IntRange,
	val drivingOnly: Boolean = false, val canTurnOff: Boolean = false) {
	PREPARE("prepare", R.string.warning_prepare, R.string.warning_prepare_hint, 10..300, canTurnOff = true),
	TURN_IN("turn_in", R.string.warning_turn_in, R.string.warning_turn_in_hint, 3..90, canTurnOff = true),
	TURN_NOW("turn_now", R.string.warning_turn_now, R.string.warning_turn_now_hint, 1..30),
	ARRIVAL("arrival", R.string.warning_arrival, R.string.warning_arrival_hint, 1..20),
	OFF_ROUTE("off_route", R.string.warning_off_route, R.string.warning_off_route_hint, 3..60),
	STOP_SIGN("stop_sign", R.string.warning_stop, R.string.warning_stop_hint, 2..30, true),
	POINT_AHEAD("point_ahead", R.string.warning_point_ahead, R.string.warning_point_ahead_hint, 10..180),
	POINT_NOW("point_now", R.string.warning_point_now, R.string.warning_point_now_hint, 3..60);

	fun pref(settings: OsmandSettings): CommonPreference<Int> = settings.getWarningTimePreference(this)

	fun custom(settings: OsmandSettings, mode: ApplicationMode): Int = pref(settings).getModeValue(mode).coerceAtLeast(0)

	fun isOff(settings: OsmandSettings, mode: ApplicationMode): Boolean =
		canTurnOff && pref(settings).getModeValue(mode) == OFF

	companion object {
		const val OFF = -1
	}
}

/** The three driving beeps. */
enum class DrivingTone(val key: String, @StringRes val title: Int, @StringRes val hint: Int, val sound: Int) {
	LOW("low", R.string.beep_low, R.string.beep_low_hint, R.raw.alert_low),
	HIGH("high", R.string.beep_high, R.string.beep_high_hint, R.raw.alert_high),
	STOP("stop", R.string.beep_stop, R.string.beep_stop_hint, R.raw.alert_stop);

	fun enabled(settings: OsmandSettings): CommonPreference<Boolean> = settings.getBeepEnabledPreference(this)

	/** Percent, from 0 to [MAX_VOLUME]. */
	fun volume(settings: OsmandSettings): CommonPreference<Int> = settings.getBeepVolumePreference(this)

	/** See [BeepSounds]. */
	fun soundChoice(settings: OsmandSettings): CommonPreference<String> = settings.getBeepSoundPreference(this)

	companion object {
		const val MAX_VOLUME = 200

		/** Android can only make sounds quieter, so the files in res/raw are twice as loud as they are at 100%. */
		fun gain(percent: Int) = percent.coerceIn(0, MAX_VOLUME) / MAX_VOLUME.toFloat()
	}
}
