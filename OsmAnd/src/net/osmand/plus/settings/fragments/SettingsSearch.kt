package net.osmand.plus.settings.fragments

import android.content.Context
import net.osmand.PlatformUtil
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.configmap.ConfigureMapMenu
import net.osmand.plus.plugins.PluginsHelper
import net.osmand.plus.routepreparationmenu.RoutingOptionsHelper
import net.osmand.plus.routing.RouteService
import net.osmand.plus.routing.RoutingHelperUtils
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.backend.OsmandSettings
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.views.mapwidgets.WidgetType
import net.osmand.router.GeneralRouter
import org.xmlpull.v1.XmlPullParser

/** One result: where it is, and how to get there. */
data class SettingsSearchItem(val title: String, val summary: String?, val place: String, val target: Target,
	val screen: SettingsScreenType? = null, val key: String? = null, val mode: ApplicationMode? = null) {

	internal val plainTitle = SettingsWords.plain(title)
	internal val everyday = SettingsWords.everyday(key)
	internal val rest = SettingsWords.plain("${summary ?: ""} $place")

	enum class Target { SCREEN, MAP_APPEARANCE, WIDGETS }
}

/** Finds settings by name. Reads the settings screens' own XML, so new settings are picked up without extra work. */
object SettingsSearch {

	private const val ANDROID = "http://schemas.android.com/apk/res/android"
	private val log = PlatformUtil.getLog(SettingsSearch::class.java)

	private val screens = listOf(SettingsScreenType.MAIN_SETTINGS, SettingsScreenType.MODES,
		SettingsScreenType.MAP_PAGE, SettingsScreenType.BACKUP_PAGE, SettingsScreenType.OSMAND_SERVICES,
		SettingsScreenType.ABOUT, SettingsScreenType.TRAVEL_SETTINGS, SettingsScreenType.BACKTRACK,
		SettingsScreenType.NAVIGATION, SettingsScreenType.VOICE_ANNOUNCES, SettingsScreenType.SCREEN_ALERTS,
		SettingsScreenType.ROUTE_PARAMETERS, SettingsScreenType.VEHICLE_PARAMETERS, SettingsScreenType.MAP_DURING_NAVIGATION,
		SettingsScreenType.TURN_SCREEN_ON, SettingsScreenType.GENERAL_PROFILE, SettingsScreenType.POSITION_ANIMATION,
		SettingsScreenType.EXTERNAL_INPUT_DEVICE, SettingsScreenType.CONFIGURE_PROFILE, SettingsScreenType.PROFILE_APPEARANCE,
		SettingsScreenType.GLOBAL_SETTINGS, SettingsScreenType.DATA_STORAGE, SettingsScreenType.MEDIA_STORAGE,
		SettingsScreenType.DIALOGS_AND_NOTIFICATIONS_SETTINGS, SettingsScreenType.HISTORY_SETTINGS,
		SettingsScreenType.PROXY_SETTINGS, SettingsScreenType.SEND_UUID)

	/** Rows that are never shown, or that are the same setting as a row of another page. */
	private val skipped = setOf("settings_search", "navigation_type", "navigation_settings", "general_settings", "voice_mute",
		"speak_cameras", "speak_pedestrian", "speak_tunnels", "free_favorites_backup_card")

	/** Rows that the pages add themselves, so they are not in the XML. */
	private val added = listOf(
		Triple(SettingsScreenType.VOICE_ANNOUNCES, "audio_stream", R.string.choose_audio_stream),
		Triple(SettingsScreenType.VOICE_ANNOUNCES, "interrupt_music", R.string.interrupt_music),
		Triple(SettingsScreenType.ROUTE_PARAMETERS, "enable_time_conditional_routing", R.string.temporary_conditional_routing),
		Triple(SettingsScreenType.ROUTE_PARAMETERS, "disable_offroute_recalc", R.string.route_recalculation_dist_title),
		Triple(SettingsScreenType.ROUTE_PARAMETERS, "disable_wrong_direction_recalc", R.string.in_case_of_reverse_direction),
		Triple(SettingsScreenType.VEHICLE_PARAMETERS, GeneralRouter.DEFAULT_SPEED, R.string.travel_speed),
		Triple(SettingsScreenType.VEHICLE_PARAMETERS, "fuel_tank_capacity", R.string.fuel_tank_capacity))

	private val travelRows = listOf("mixed_", "stm_", "ebike_")

	/** Everything that can be read away from the UI thread. */
	fun index(app: OsmandApplication, activity: Context): List<SettingsSearchItem> {
		val items = ArrayList<SettingsSearchItem>()
		val plugins = PluginsHelper.getEnabledSettingsScreenPlugins()
		for (screen in screens) collect(app, activity, screen, null, items)
		for (plugin in plugins) collect(app, activity, plugin.settingsScreenType ?: continue, plugin.name, items)
		if (plugins.any { it.settingsScreenType == SettingsScreenType.MONITORING_SETTINGS }) {
			collect(app, activity, SettingsScreenType.LIVE_MONITORING, null, items)
		}
		for ((screen, key, title) in added) {
			items.add(SettingsSearchItem(activity.getString(title), null, pageName(activity, screen),
				SettingsSearchItem.Target.SCREEN, screen, key, SettingsMode.forRow(app, screen, key)))
		}
		for (mode in ApplicationMode.allPossibleValues()) {
			items.add(SettingsSearchItem(mode.toHumanString(), null, activity.getString(R.string.settings_modes),
				SettingsSearchItem.Target.SCREEN, SettingsScreenType.CONFIGURE_PROFILE, null, mode))
		}
		addRouteOptions(app, items)
		val widgets = activity.getString(R.string.layer_map_appearance)
		for (type in WidgetType.values()) {
			if (type.titleId != 0) {
				items.add(SettingsSearchItem(activity.getString(type.titleId), null, widgets, SettingsSearchItem.Target.WIDGETS))
			}
		}
		return items.distinctBy { listOf(it.title, it.place, it.key, it.mode) }
	}

	fun find(items: List<SettingsSearchItem>, query: String): List<SettingsSearchItem> {
		val words = SettingsWords.words(query)
		if (words.isEmpty()) return emptyList()
		val scored = items.map { item ->
			item to words.map { SettingsWords.distance(it, item.plainTitle, item.everyday, item.rest) }
		}
		// Settings that fit every word, or else those that fit most of them
		val most = scored.maxOfOrNull { (_, fits) -> fits.count { it < SettingsWords.NO_MATCH } } ?: 0
		if (most == 0) return emptyList()
		return scored.filter { (_, fits) -> fits.count { it < SettingsWords.NO_MATCH } == most }
			.sortedWith(compareBy<Pair<SettingsSearchItem, List<Int>>>({ (_, fits) -> fits.sum() }, { (item, _) -> item.target },
				{ (item, _) -> !item.plainTitle.startsWith(words[0]) }))
			.map { it.first }.take(60)
	}

	/** The title of a page, as its own XML has it. */
	private fun pageName(context: Context, screen: SettingsScreenType) = context.resources.getXml(screen.preferencesResId).use { xml ->
		while (xml.next() != XmlPullParser.START_TAG && xml.eventType != XmlPullParser.END_DOCUMENT) Unit
		if (xml.eventType == XmlPullParser.START_TAG) context.getString(xml.getAttributeResourceValue(ANDROID, "title", 0)) else ""
	}

	private fun collect(app: OsmandApplication, context: Context, screen: SettingsScreenType, name: String?,
		items: MutableList<SettingsSearchItem>) {
		if (screen.preferencesResId == 0) {
			if (name != null) items.add(SettingsSearchItem(name, null, context.getString(R.string.menu_extras),
				SettingsSearchItem.Target.SCREEN, screen, null, SettingsMode.forRow(app, screen, null)))
			return
		}
		var place = name
		// The heading or details row that the next rows are under
		var group: String? = null
		try {
			context.resources.getXml(screen.preferencesResId).use { xml ->
				while (xml.next() != XmlPullParser.END_DOCUMENT) {
					if (xml.eventType != XmlPullParser.START_TAG) continue
					val titleId = xml.getAttributeResourceValue(ANDROID, "title", 0)
					if (xml.name == "PreferenceScreen") {
						if (place == null && titleId != 0) place = context.getString(titleId)
						if (name != null) items.add(SettingsSearchItem(name, null,
							context.getString(R.string.menu_extras), SettingsSearchItem.Target.SCREEN, screen,
							null, SettingsMode.forRow(app, screen, null)))
						continue
					}
					val key = xml.getAttributeValue(ANDROID, "key")
					if (xml.name == "PreferenceCategory") {
						group = if (titleId == 0) null else context.getString(titleId)
						continue
					}
					val layout = xml.getAttributeResourceValue(ANDROID, "layout", 0)
					if (layout == R.layout.list_item_divider || layout == R.layout.simple_divider_item) group = null
					if (titleId == 0 || key == null || key.endsWith("_info") || key in skipped) continue
					// Never shown on the voice page
					if (screen == SettingsScreenType.VOICE_ANNOUNCES && key == "speed_cameras_uninstalled") continue
					// These have their home on the "Transit and e-bike" page
					if (screen == SettingsScreenType.NAVIGATION && travelRows.any { key.startsWith(it) }) continue
					val where = listOfNotNull(place, group).joinToString(" › ")
					if (key.startsWith("details_")) group = context.getString(titleId)
					val summaryId = xml.getAttributeResourceValue(ANDROID, "summary", 0)
					items.add(SettingsSearchItem(context.getString(titleId),
						if (summaryId == 0) null else context.getString(summaryId), where,
						SettingsSearchItem.Target.SCREEN, screen, key, SettingsMode.forRow(app, screen, key)))
				}
			}
		} catch (e: Exception) {
			log.error("Settings search: cannot read ${screen.name}", e)
		}
	}

	private fun addRouteOptions(app: OsmandApplication, items: MutableList<SettingsSearchItem>) {
		val mode = SettingsMode.forRoutes(app)
		if (mode.routeService != RouteService.OSMAND) return
		val router = app.getRouter(mode) ?: return
		for (parameter in RoutingHelperUtils.getParametersForDerivedProfile(mode, router).values) {
			val id = parameter.id
			val vehicle = id in vehicleOptions
			val screen = if (vehicle) SettingsScreenType.VEHICLE_PARAMETERS else SettingsScreenType.ROUTE_PARAMETERS
			// Several options can share one row
			val key = when {
				id.startsWith(RouteParametersFragment.HAZMAT_CATEGORY_USA_PREFIX) -> continue
				id.startsWith(RouteParametersFragment.AVOID_ROUTING_PARAMETER_PREFIX) -> RouteParametersFragment.AVOID_ROUTING_PARAMETER_PREFIX
				id.startsWith("prefer_") -> "prefer_"
				parameter.group == RoutingOptionsHelper.DRIVING_STYLE -> RoutingOptionsHelper.DRIVING_STYLE
				parameter.group == RouteParametersFragment.RELIEF_SMOOTHNESS_FACTOR ->
					OsmandSettings.ROUTING_PREFERENCE_PREFIX + GeneralRouter.USE_HEIGHT_OBSTACLES
				id == GeneralRouter.HAZMAT_CATEGORY -> "hazmat_transporting_enabled"
				else -> OsmandSettings.ROUTING_PREFERENCE_PREFIX + id
			}
			items.add(SettingsSearchItem(
				AndroidUtils.getRoutingStringPropertyName(app, id, parameter.name),
				AndroidUtils.getRoutingStringPropertyDescription(app, id, parameter.description ?: ""),
				app.getString(if (vehicle) R.string.vehicle_parameters else R.string.route_parameters),
				SettingsSearchItem.Target.SCREEN, screen, key, mode))
		}
	}

	private val vehicleOptions = setOf(GeneralRouter.VEHICLE_HEIGHT, GeneralRouter.VEHICLE_WEIGHT, GeneralRouter.VEHICLE_WIDTH,
		GeneralRouter.VEHICLE_LENGTH, GeneralRouter.MOTOR_TYPE, GeneralRouter.MAX_AXLE_LOAD, GeneralRouter.WEIGHT_RATING)

	/** The map appearance menu is built from live views, so call this on the UI thread. */
	fun mapAppearance(activity: MapActivity): List<SettingsSearchItem> {
		val items = ArrayList<SettingsSearchItem>()
		val place = activity.getString(R.string.configure_map)
		try {
			for (item in ConfigureMapMenu(activity.app).createListAdapter(activity).items) {
				val title = item.title
				if (!title.isNullOrEmpty() && !item.isHidden) {
					items.add(SettingsSearchItem(title, item.description, place, SettingsSearchItem.Target.MAP_APPEARANCE))
				}
			}
		} catch (e: Exception) {
			log.error("Settings search: cannot read map appearance", e)
		}
		return items
	}
}
