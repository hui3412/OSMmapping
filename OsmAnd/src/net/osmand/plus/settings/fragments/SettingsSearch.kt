package net.osmand.plus.settings.fragments

import android.content.Context
import net.osmand.PlatformUtil
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.configmap.ConfigureMapMenu
import net.osmand.plus.plugins.PluginsHelper
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.views.mapwidgets.WidgetType
import org.xmlpull.v1.XmlPullParser
import java.text.Normalizer
import java.util.Locale

/** One result: where it is, and how to get there. */
data class SettingsSearchItem(val title: String, val summary: String?, val place: String, val target: Target,
	val screen: SettingsScreenType? = null, val key: String? = null) {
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

	/** Everything that can be read away from the UI thread. */
	fun index(app: OsmandApplication, activity: Context, mode: ApplicationMode): List<SettingsSearchItem> {
		val items = ArrayList<SettingsSearchItem>()
		val plugins = PluginsHelper.getEnabledSettingsScreenPlugins()
		for (screen in screens) collect(activity, screen, null, items)
		for (plugin in plugins) collect(activity, plugin.settingsScreenType ?: continue, plugin.name, items)
		addRouteOptions(app, mode, items)
		val widgets = activity.getString(R.string.layer_map_appearance)
		for (type in WidgetType.values()) {
			if (type.titleId != 0) {
				items.add(SettingsSearchItem(activity.getString(type.titleId), null, widgets, SettingsSearchItem.Target.WIDGETS))
			}
		}
		return items.distinctBy { Triple(it.title, it.place, it.key) }
	}

	fun find(items: List<SettingsSearchItem>, query: String): List<SettingsSearchItem> {
		val words = plain(query).split(' ').filter { it.isNotEmpty() }
		if (words.isEmpty()) return emptyList()
		return items.mapNotNull { item ->
			val title = plain(item.title)
			val all = title + " " + plain(item.summary ?: "") + " " + plain(item.place)
			val score = when {
				!words.all { all.contains(it) } -> return@mapNotNull null
				title.startsWith(words[0]) && words.all { title.contains(it) } -> 0
				words.all { title.contains(it) } -> 1
				words.any { title.contains(it) } -> 2
				else -> 3
			}
			score to item
		}.sortedBy { it.first }.map { it.second }.take(60)
	}

	private fun plain(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD)
		.replace(Regex("\\p{Mn}+"), "").lowercase(Locale.getDefault()).replace('-', ' ')

	private fun collect(context: Context, screen: SettingsScreenType, name: String?, items: MutableList<SettingsSearchItem>) {
		if (screen.preferencesResId == 0) {
			if (name != null) items.add(SettingsSearchItem(name, null, context.getString(R.string.menu_extras),
				SettingsSearchItem.Target.SCREEN, screen))
			return
		}
		var place = name
		try {
			context.resources.getXml(screen.preferencesResId).use { xml ->
				while (xml.next() != XmlPullParser.END_DOCUMENT) {
					if (xml.eventType != XmlPullParser.START_TAG) continue
					val titleId = xml.getAttributeResourceValue(ANDROID, "title", 0)
					if (xml.name == "PreferenceScreen") {
						if (place == null && titleId != 0) place = context.getString(titleId)
						if (name != null) items.add(SettingsSearchItem(name, null,
							context.getString(R.string.menu_extras), SettingsSearchItem.Target.SCREEN, screen))
						continue
					}
					val key = xml.getAttributeValue(ANDROID, "key")
					if (titleId == 0 || key == null || xml.name == "PreferenceCategory" || key.endsWith("_info")) continue
					val summaryId = xml.getAttributeResourceValue(ANDROID, "summary", 0)
					items.add(SettingsSearchItem(context.getString(titleId),
						if (summaryId == 0) null else context.getString(summaryId), place ?: "",
						SettingsSearchItem.Target.SCREEN, screen, key))
				}
			}
		} catch (e: Exception) {
			log.error("Settings search: cannot read ${screen.name}", e)
		}
	}

	private fun addRouteOptions(app: OsmandApplication, mode: ApplicationMode, items: MutableList<SettingsSearchItem>) {
		val router = app.getRouter(mode) ?: return
		val place = app.getString(R.string.route_parameters)
		for (parameter in router.parameters.values) {
			items.add(SettingsSearchItem(
				AndroidUtils.getRoutingStringPropertyName(app, parameter.id, parameter.name),
				AndroidUtils.getRoutingStringPropertyDescription(app, parameter.id, parameter.description ?: ""),
				place, SettingsSearchItem.Target.SCREEN, SettingsScreenType.ROUTE_PARAMETERS))
		}
	}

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
