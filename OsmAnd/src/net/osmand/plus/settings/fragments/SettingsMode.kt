package net.osmand.plus.settings.fragments

import net.osmand.plus.OsmandApplication
import net.osmand.plus.settings.backend.ApplicationMode

/** Which travel mode a page of settings opens for. */
object SettingsMode {

	private val routePages = setOf(SettingsScreenType.NAVIGATION, SettingsScreenType.VOICE_ANNOUNCES,
		SettingsScreenType.SCREEN_ALERTS, SettingsScreenType.ROUTE_PARAMETERS, SettingsScreenType.VEHICLE_PARAMETERS,
		SettingsScreenType.MAP_DURING_NAVIGATION)

	/** The current mode, or Driving while browsing the map: that mode has no routes, voice or beeps of its own. */
	@JvmStatic
	fun forRoutes(app: OsmandApplication): ApplicationMode {
		val current = app.settings.applicationMode
		if (!current.isDerivedRoutingFrom(ApplicationMode.DEFAULT)) return current
		val modes = ApplicationMode.getModesForRouting(app).filter { !it.isDerivedRoutingFrom(ApplicationMode.DEFAULT) }
		return if (ApplicationMode.CAR in modes) ApplicationMode.CAR else modes.firstOrNull() ?: ApplicationMode.CAR
	}

	/** The mode in which this row is there and works. Null when the page is the same for every mode. */
	fun forRow(app: OsmandApplication, screen: SettingsScreenType, key: String?): ApplicationMode? {
		if (!screen.profileDependent) return null
		val mode = if (screen in routePages) forRoutes(app) else app.settings.applicationMode
		val driving = screen == SettingsScreenType.SCREEN_ALERTS || key != null && SettingsWords.isDrivingOnly(key)
		return if (driving && !mode.supportsDrivingAlerts()) ApplicationMode.CAR else mode
	}
}
