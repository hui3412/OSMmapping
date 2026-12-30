package net.osmand.plus.settings.fragments

import java.text.Normalizer
import java.util.Locale

/** Matches what someone types to the names of settings, also with everyday words that are not in the name. No Android here. */
object SettingsWords {

	/** Words that say nothing about which setting is meant. */
	private val filler = setOf("a", "an", "and", "the", "my", "to", "in", "on", "off", "of", "for", "is", "it", "how", "where",
		"wheres", "what", "s", "do", "i", "change", "set", "setting", "settings", "turn", "thing", "stuff", "enable", "disable")

	/** Everyday words for a setting, by its key or by the start of its key when that ends with "*". */
	private val extra = mapOf(
		"main_voice" to "beep sound noise audio alert volume mute speak talk stop sign speed limit warning",
		"voice_volume" to "loud quiet sound noise audio speak talk mute",
		"voice_mute" to "sound audio speak talk beep silent",
		"driving_tones" to "beep sound noise tone alert alarm speeding",
		"details_beeps" to "sound noise tone alert loud",
		"beep_*" to "sound noise tone alert loud speeding speed limit",
		"speed_beep_repeat" to "sound noise alert speeding speed limit how often",
		"speak_traffic_warnings" to "beep sound alert warning",
		"speak_speed_limit" to "beep sound alert warning speeding",
		"speed_limit_exceed" to "beep sound alert warning speeding km allowed over",
		"warning_time_*" to "when early late seconds distance alert timing voice",
		"warning_times_reset" to "default",
		"arrival_distance_factor" to "early late warning",
		"audio_stream" to "sound bluetooth speaker media call",
		"interrupt_music" to "spotify song audio",
		"speak_street_names" to "voice",
		"show_routing_alarms" to "warning speed limit stop sign camera",
		"osmand_theme" to "dark light night mode black white colour color appearance",
		"daynight*" to "dark light black white",
		"rotate_map" to "north compass direction turn",
		"map_screen_orientation" to "rotate landscape portrait sideways",
		"screen_control" to "sleep timeout awake lock",
		"default_metric_system" to "km kilometers kilometres miles metric imperial units distance feet",
		"default_speed_system" to "km kmh mph kilometers miles units",
		"unit_of_temperature" to "celsius fahrenheit weather degrees",
		"unit_of_volume" to "liters litres gallons fuel gas",
		"altitude_metrics" to "height elevation meters feet",
		"coordinate_formats" to "gps latitude longitude",
		"do_not_use_animations" to "motion",
		"map_empty_state_allowed" to "full screen hide buttons",
		"preferred_locale" to "english french francais translate",
		"battery_saver" to "power energy saving low mode charge",
		"battery_saving" to "battery saving mode power energy fps",
		"external_storage_dir" to "folder sd card memory space",
		"media_storage" to "photo folder",
		"history" to "delete clear recent private",
		"send_anonymous_data" to "privacy tracking statistics",
		"location_source" to "gps position google",
		"dialogs_and_notifications" to "popup message",
		"default_application_mode_string" to "travel mode start",
		"main_mode_page" to "car driving walk bike bus profile",
		"main_modes" to "tabs directions car bus bike walk",
		"travel_modes" to "tabs directions car bus bike walk",
		"create_profile" to "add travel mode",
		"reorder_profiles" to "travel mode sort delete",
		"auto_driving" to "car switch profile speed",
		"main_downloads" to "download map region country update",
		"main_map" to "layers style",
		"main_map_look" to "layers style satellite dark night day roads",
		"main_buttons" to "zoom compass speedometer arrival time quick action screen",
		"main_display" to "dark theme units km",
		"main_menu_items" to "hide order drawer",
		"main_plugins" to "plugins addons weather ski",
		"main_backup" to "export import save restore copy",
		"export_to_file" to "backup save share",
		"import_from_file" to "backup restore load",
		"weekly_backup*" to "backup automatic save copy safe google drive",
		"main_about" to "version update news bug report number",
		"about_version" to "number build app",
		"about_update" to "version upgrade new download install",
		"about_check" to "update version upgrade new",
		"check_for_updates" to "version upgrade automatic new",
		"about_news" to "changes version update new",
		"about_report" to "bug crash error help feedback log",
		"main_travel" to "bus metro rem train stm exo ebike bike walk public transport",
		"open_transit" to "bus metro rem train stm exo public transport",
		"nearby_departures" to "bus metro rem train stm next times",
		"nearby_rows" to "bus metro departures next",
		"get_off*" to "bus metro train stop alarm vibrate vibration alert",
		"stm_*" to "bus metro train transit public",
		"stm_walking" to "km pace",
		"ebike*" to "ebike electric bicycle bike km",
		"mixed_*" to "park car bike transit bus",
		"main_backtrack" to "history timeline parked car dots record where was",
		"backtrack_car*" to "park parking",
		"backtrack_bike*" to "park parking bicycle ebike",
		"backtrack_parking" to "park car automatic",
		"backtrack_on" to "history location track background",
		"backtrack_show" to "history location track points",
		"backtrack_show_all" to "history raw data points original",
		"backtrack_keep_days" to "delete old",
		"backtrack_clear" to "remove erase",
		"backtrack_record" to "gps track hike",
		"backtrack_export" to "save share backup",
		"default_speed" to "km arrival time faster slower",
		"disable_offroute_recalc" to "reroute recalculation off route",
		"disable_wrong_direction_recalc" to "reroute u turn",
		"customize_route_line" to "color colour width",
		"auto_follow_route" to "recenter center",
		"auto_zoom_map_on_off" to "zoom in out",
		"use_volume_buttons_as_zoom" to "sound keys")

	/** Rows that only do something in a car, on a motorcycle or in a truck. */
	fun isDrivingOnly(key: String) = key == "driving_tones" || key == "details_beeps" || key == "speed_beep_repeat"
		|| key.startsWith("beep_") || key == "speak_traffic_warnings" || key == "speak_speed_limit"
		|| key == "speed_limit_exceed" || key == "warning_time_stop_sign" || key == "show_routing_alarms"

	fun everyday(key: String?): String {
		if (key == null) return ""
		return extra.entries.filter { (name, _) -> if (name.endsWith("*")) key.startsWith(name.dropLast(1)) else key == name }
			.joinToString(" ") { it.value }
	}

	fun plain(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
		.lowercase(Locale.ROOT).replace(Regex("['’]"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

	/** The words of a search that matter, without endings: "beeping" and "beeps" both look for "beep". */
	fun words(query: String): List<String> {
		val all = plain(query).split(' ').filter { it.isNotEmpty() }
		return all.filter { it !in filler }.ifEmpty { all }.map { word ->
			when {
				word.length > 5 && word.endsWith("ing") -> word.dropLast(3)
				word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> word.dropLast(1)
				else -> word
			}
		}
	}

	/** How badly one word fits: 0 is best, [NO_MATCH] is not at all. All texts must be [plain]. */
	fun distance(word: String, title: String, everyday: String, rest: String): Int = when {
		starts(title, word) -> 0
		starts(everyday, word) -> 1
		starts(rest, word) -> 3
		word.length > 2 && title.contains(word) -> 4
		word.length > 2 && rest.contains(word) -> 6
		else -> NO_MATCH
	}

	private fun starts(text: String, word: String) = text.startsWith(word) || text.contains(" $word")

	const val NO_MATCH = 1000
}
