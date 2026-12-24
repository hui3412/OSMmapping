package net.osmand.plus.backtrack

import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.plugins.PluginsHelper
import net.osmand.plus.plugins.monitoring.OsmandMonitoringPlugin
import net.osmand.plus.routepreparationmenu.MapRouteInfoMenu
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.controllers.BatteryOptimizationController
import net.osmand.plus.utils.AndroidUtils

/** What the backtrack buttons do. Shared by the settings page and the menu. */
object BacktrackActions {

	private fun plugin(app: OsmandApplication): OsmandMonitoringPlugin? {
		PluginsHelper.getActivePlugin(OsmandMonitoringPlugin::class.java)?.let { return it }
		// Trip recording does the detailed one. Turn it on if it was switched off in Extras.
		val plugin = PluginsHelper.getPlugin(OsmandMonitoringPlugin::class.java) ?: return null
		PluginsHelper.enablePlugin(null, app, plugin, true)
		return PluginsHelper.getActivePlugin(OsmandMonitoringPlugin::class.java)
	}

	fun isRecording(app: OsmandApplication) =
		PluginsHelper.getActivePlugin(OsmandMonitoringPlugin::class.java) != null && app.settings.SAVE_GLOBAL_TRACK_TO_GPX.get()

	fun hasTrip(app: OsmandApplication) = app.savingTrackHelper.hasDataToSave()

	fun start(activity: MapActivity) {
		val app = activity.app
		val plugin = plugin(app) ?: return
		BatteryOptimizationController.askShowDialog(activity, false) {
			// Draw the line on the map while it is recorded
			app.selectedGpxHelper.selectGpxFile(app.savingTrackHelper.currentTrack.gpxFile,
				net.osmand.plus.track.GpxSelectionParams.getDefaultSelectionParams())
			plugin.startRecording(activity)
		}
	}

	fun pause(app: OsmandApplication) {
		plugin(app)?.stopRecording()
	}

	fun save(activity: MapActivity) {
		plugin(activity.app)?.saveCurrentTrack(null, activity)
	}

	/** Navigates along the recorded line, from its end to its start. False when nothing was recorded yet. */
	fun goBack(activity: MapActivity): Boolean {
		val app = activity.app
		val line = BacktrackHelper.reversed(app.savingTrackHelper.currentGpx) ?: return false
		val mode = app.settings.applicationMode.takeIf { it != ApplicationMode.DEFAULT } ?: ApplicationMode.PEDESTRIAN
		app.settings.GPX_SEGMENT_INDEX.resetToDefault()
		app.settings.GPX_ROUTE_INDEX.resetToDefault()
		activity.fragmentsHelper.dismissSettingsScreens()
		activity.mapActions.enterRoutePlanningModeGivenGpx(line, mode, null, null, false, true,
			MapRouteInfoMenu.DEFAULT_MENU_STATE, true)
		return true
	}

	fun setDots(activity: MapActivity, on: Boolean) {
		val app = activity.app
		app.settings.BACKTRACK_ON.set(on)
		val helper = BacktrackHelper.get(app)
		if (!on) return helper.stop()
		AndroidUtils.requestNotificationPermissionIfNeeded(activity)
		BatteryOptimizationController.askShowDialog(activity, false) { helper.startIfNeeded() }
	}
}
