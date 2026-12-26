import net.osmand.plus.settings.fragments.SettingsWords

/** Everyday words lead to the right setting. */
private fun distance(query: String, key: String, title: String, rest: String = ""): Int =
	SettingsWords.words(query).sumOf { SettingsWords.distance(it, SettingsWords.plain(title), SettingsWords.everyday(key),
		SettingsWords.plain(rest)) }

private fun finds(query: String, key: String, title: String) =
	check(distance(query, key, title) < SettingsWords.NO_MATCH) { "\"$query\" does not find $title" }

fun main() {
	val beeps = "Use beeps for speed and stop sign warnings"
	for (query in listOf("beep", "beeps", "beeping", "Where's the beeping thing in the settings?", "stop sign", "stop-signs", "sound",
		"turn off beeps", "noise")) finds(query, "driving_tones", beeps)
	for (query in listOf("beep", "stop sign", "sound", "volume")) finds(query, "main_voice", "Sounds and warnings")
	finds("stop sign", "beep_volume_stop", "Stop sign beep volume")
	finds("battery saver", "battery_saver", "Battery saver")
	finds("battery saving mode", "battery_saving", "Always limit the map to 20 frames per second")
	finds("dark", "osmand_theme", "App theme")
	finds("dark mode", "osmand_theme", "App theme")
	finds("km", "default_metric_system", "Length")
	finds("km", "default_speed_system", "Speed")
	finds("version", "about_version", "Version")
	finds("updates", "about_check", "Check now")
	finds("backup", "weekly_backup_now", "Back up now")
	finds("restore backup", "import_from_file", "Import from file")
	finds("ebike", "ebike_speed", "E-bike speed")
	finds("e-bike", "ebike_speed", "E-bike speed")
	finds("get off", "get_off_reminder", "Get-off reminder")
	finds("métro", "nearby_departures", "Nearby departures")

	// A name comes before an everyday word, and that before the middle of another word
	check(distance("beep", "driving_tones", beeps) < distance("beep", "main_voice", "Sounds and warnings"))
	check(distance("km", "", "Bookmarks") >= SettingsWords.NO_MATCH)
	check(distance("sign", "", "Stop sign") < distance("sign", "", "Design"))
	check(distance("zebra", "driving_tones", beeps) >= SettingsWords.NO_MATCH)
	// Only small words still search for something, and nothing searches for nothing
	check(SettingsWords.words("off") == listOf("off"))
	check(SettingsWords.words(" - ").isEmpty())
	check(SettingsWords.isDrivingOnly("beep_sound_low") && !SettingsWords.isDrivingOnly("voice_volume"))
	println("Settings search: all checks passed")
}
