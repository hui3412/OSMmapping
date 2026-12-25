package net.osmand.plus.backtrack

import android.content.Context
import android.text.format.DateUtils
import net.osmand.data.LatLon
import net.osmand.data.PointDescription
import net.osmand.plus.OsmAndLocationProvider
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.plugins.PluginsHelper
import net.osmand.plus.plugins.monitoring.OsmandMonitoringPlugin
import net.osmand.plus.routepreparationmenu.MapRouteInfoMenu
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.controllers.BatteryOptimizationController
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.OsmAndFormatter
import net.osmand.util.MapUtils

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

	fun save(activity: MapActivity, done: () -> Unit) {
		plugin(activity.app)?.saveCurrentTrack(done, activity)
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

	// Parked car

	/** When and how far, e.g. "Today 14:05 · 350 m away". */
	fun describe(app: OsmandApplication, context: Context, car: ParkedCar): String {
		val here = app.locationProvider.lastKnownLocation ?: return moment(context, car.time)
		val distance = MapUtils.getDistance(here.latitude, here.longitude, car.lat, car.lon).toFloat()
		return moment(context, car.time) + " · " +
			context.getString(R.string.backtrack_away, OsmAndFormatter.getFormattedDistance(distance, app))
	}

	fun walkToCar(activity: MapActivity, car: ParkedCar) {
		val app = activity.app
		val targets = app.targetPointsHelper
		targets.clearAllIntermediatePoints(false)
		targets.navigateToPoint(LatLon(car.lat, car.lon), false, -1,
			PointDescription(PointDescription.POINT_TYPE_LOCATION, activity.getString(R.string.backtrack_car)))
		activity.fragmentsHelper.dismissSettingsScreens()
		activity.mapActions.enterRoutePlanningModeGivenGpx(null, ApplicationMode.PEDESTRIAN, null, null, false, true,
			MapRouteInfoMenu.DEFAULT_MENU_STATE, null)
		OsmAndLocationProvider.requestFineLocationPermissionIfNeeded(activity)
	}

	fun parkHere(activity: MapActivity, done: () -> Unit) {
		val app = activity.app
		val here = app.locationProvider.lastKnownLocation
		if (here == null || here.hasAccuracy() && here.accuracy > 150) return app.showToastMessage(R.string.backtrack_no_position)
		BacktrackHelper.get(app).parkHere(here.latitude, here.longitude) {
			app.showShortToastMessage(R.string.backtrack_parked_here)
			done()
		}
	}

	// Showing on the map

	/** Opens the place page, where it can be saved to Favorites or used for directions. */
	fun open(activity: MapActivity, lat: Double, lon: Double, name: String, item: Any?) {
		activity.app.settings.setMapLocationToShow(lat, lon, 17,
			PointDescription(PointDescription.POINT_TYPE_LOCATION, name), false, item)
		MapActivity.launchMapActivityMoveToTop(activity)
	}

	/** Shows only the dots of one day, and moves the map there. */
	fun showDay(activity: MapActivity, from: Long, to: Long) {
		val helper = BacktrackHelper.get(activity.app)
		helper.background {
			val points = helper.store.dots(from, to).map { it.lat to it.lon } + helper.store.stays(from, to).map { it.lat to it.lon }
			activity.app.runInUIThread {
				if (!AndroidUtils.isActivityNotDestroyed(activity)) return@runInUIThread
				if (points.isEmpty()) return@runInUIThread activity.app.showShortToastMessage(R.string.backtrack_empty_day)
				helper.showDay(ShownDay(from, to))
				activity.fragmentsHelper.dismissSettingsScreens()
				activity.mapViewTrackingUtilities.setMapLinkedToLocation(false)
				val edge = 0.002
				activity.mapView.fitRectToMap(points.minOf { it.second } - edge, points.maxOf { it.second } + edge,
					points.maxOf { it.first } + edge, points.minOf { it.first } - edge, 0, 0, 0)
			}
		}
	}

	// Times

	/** E.g. "Fri, 3 Mar". */
	fun dayName(context: Context, time: Long): String = DateUtils.formatDateTime(context, time,
		DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_ALL)

	fun moment(context: Context, time: Long): String {
		val clock = DateUtils.formatDateTime(context, time, DateUtils.FORMAT_SHOW_TIME)
		return (if (DateUtils.isToday(time)) context.getString(R.string.today) else dayName(context, time)) + " " + clock
	}

	fun times(context: Context, from: Long, to: Long): String =
		DateUtils.formatDateRange(context, from, to, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL)

	fun times(context: Context, stay: Stay) = if (stay.open) context.getString(R.string.backtrack_since,
		if (DateUtils.isToday(stay.arrival)) DateUtils.formatDateTime(context, stay.arrival, DateUtils.FORMAT_SHOW_TIME)
		else moment(context, stay.arrival)) else times(context, stay.arrival, stay.departure)
}
