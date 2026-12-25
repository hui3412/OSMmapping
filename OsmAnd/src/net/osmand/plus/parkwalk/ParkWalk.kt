package net.osmand.plus.parkwalk

import android.os.SystemClock
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import net.osmand.data.LatLon
import net.osmand.data.PointDescription
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.helpers.TargetPoint
import net.osmand.plus.helpers.WaypointDialogHelper
import net.osmand.plus.routepreparationmenu.RouteScreenStyle
import net.osmand.plus.routepreparationmenu.cards.BaseCard
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.OsmAndFormatter
import kotlin.math.min

/**
 * Drive or ride to a parking near the destination, then walk. The parking takes the place of the destination in the
 * trip, and the real destination is kept in PARK_WALK. That only counts while the parking is a point of the trip, so
 * nothing has to be tidied up when another trip is planned. Use on the main thread.
 */
object ParkWalk {

	private const val ASIDE_TIME = 15 * 60_000L

	private class Aside(val walk: PendingWalk, val parking: PointDescription?, val since: Long)

	/** A parking that was left out because another travel mode was looked at. */
	private var aside: Aside? = null

	@JvmStatic
	fun kindOf(mode: ApplicationMode): ParkKind? = when {
		mode == ApplicationMode.EBIKE -> ParkKind.BIKE
		mode == ApplicationMode.MOPED -> null
		mode.isDerivedRoutingFrom(ApplicationMode.CAR) -> ParkKind.CAR
		mode.isDerivedRoutingFrom(ApplicationMode.BICYCLE) -> ParkKind.BIKE
		else -> null
	}

	/** What to look for in the trip that is planned now, or null when parking makes no sense. */
	@JvmStatic
	fun kind(app: OsmandApplication): ParkKind? = app.routingHelper.let {
		if (app.targetPointsHelper.pointToNavigate == null || it.currentGPXRoute != null) null else kindOf(it.appMode)
	}

	/** The walk that belongs to this trip. */
	fun pending(app: OsmandApplication): PendingWalk? = PendingWalk.read(app.settings.PARK_WALK.get())?.takeIf { walk ->
		app.targetPointsHelper.intermediatePointsWithTarget.any { walk.isParking(it.latitude, it.longitude) }
	}

	/** The same, only when the trip ends at the parking. */
	@JvmStatic
	fun atEnd(app: OsmandApplication): PendingWalk? {
		val end = app.targetPointsHelper.pointToNavigate ?: return null
		return pending(app)?.takeIf { it.isParking(end.latitude, end.longitude) }
	}

	/** Where to go in [mode]: only the matching mode ends at the parking. */
	fun endFor(app: OsmandApplication, mode: ApplicationMode): LatLon? {
		val end = app.targetPointsHelper.pointToNavigate?.latLon ?: return null
		val walk = atEnd(app) ?: return end
		return if (walk.kind == kindOf(mode)) end else LatLon(walk.lat, walk.lon)
	}

	/** The real destination of the trip. */
	fun destination(app: OsmandApplication): LatLon? =
		pending(app)?.let { LatLon(it.lat, it.lon) } ?: app.targetPointsHelper.pointToNavigate?.latLon

	fun name(app: OsmandApplication, walk: PendingWalk): String {
		val description = PointDescription.deserializeFromString(walk.name, LatLon(walk.lat, walk.lon))
		return if (description.name.isNullOrBlank() || description.isSearchingAddress(app)) app.getString(R.string.stops_your_destination)
			else description.name.replace(':', ' ')
	}

	/** "4 min" */
	fun time(app: OsmandApplication, seconds: Int): String =
		OsmAndFormatter.getFormattedDuration(ParkRules.minutes(seconds) * 60L, app)

	@JvmStatic
	fun walkText(app: OsmandApplication, walk: PendingWalk): String =
		app.getString(R.string.park_walk_to, time(app, walk.seconds), name(app, walk))

	fun choose(activity: MapActivity, kind: ParkKind, spot: ParkSpot, seconds: Int) {
		val app = activity.app
		val end = app.targetPointsHelper.pointToNavigate ?: return
		val old = pending(app)
		val walk = old?.copy(kind = kind, parkLat = spot.lat, parkLon = spot.lon, seconds = seconds)
			?: PendingWalk(kind, spot.lat, spot.lon, end.latitude, end.longitude, seconds,
				PointDescription.serializeToString(end.originalPointDescription))
		val place = if (old != null) LatLon(old.parkLat, old.parkLon) else end.latLon
		val title = spot.name.ifEmpty {
			app.getString(if (kind == ParkKind.CAR) R.string.park_near else R.string.park_bike_near, name(app, walk))
		}
		aside = null
		app.settings.PARK_WALK.set(walk.save())
		replace(app, place, LatLon(spot.lat, spot.lon), PointDescription(PointDescription.POINT_TYPE_POI, title), true)
		WaypointDialogHelper.updateControls(activity)
	}

	/** Ends the trip at the destination itself again. */
	fun remove(activity: MapActivity) {
		pending(activity.app)?.let { toDestination(activity.app, it, true) }
		aside = null
		WaypointDialogHelper.updateControls(activity)
	}

	/** The trip is over. */
	@JvmStatic
	fun onFinished(app: OsmandApplication) {
		if (atEnd(app) != null) app.settings.PARK_WALK.set("")
		aside = null
	}

	/** Call after the user chose another travel mode on the route screen. */
	@JvmStatic
	fun onModeChosen(app: OsmandApplication, next: ApplicationMode) {
		val end = app.targetPointsHelper.pointToNavigate ?: return
		val now = SystemClock.elapsedRealtime()
		val parked = atEnd(app)
		val left = aside?.takeIf { now - it.since < ASIDE_TIME }
		when (ParkRules.onMode(kindOf(next), parked, left?.walk, end.latitude, end.longitude)) {
			ParkRules.Move.TO_DESTINATION -> parked?.let {
				aside = Aside(it, end.originalPointDescription, now)
				toDestination(app, it, true)
			}
			ParkRules.Move.TO_PARKING -> left?.let {
				aside = null
				app.settings.PARK_WALK.set(it.walk.save())
				replace(app, end.latLon, LatLon(it.walk.parkLat, it.walk.parkLon), it.parking, true)
			}
			ParkRules.Move.NONE -> {}
		}
	}

	/** On foot from the parking, with guidance at once. */
	@JvmStatic
	fun startWalk(app: OsmandApplication) {
		val walk = atEnd(app) ?: return
		aside = null
		val mode = ApplicationMode.PEDESTRIAN
		// recalculateRoute() takes the mode from here
		app.settings.setApplicationMode(mode, false)
		app.initVoiceCommandPlayer(app, mode, null, false, false, true, false)
		toDestination(app, walk, false)
		val actions = app.osmandMap.mapActions
		actions.recalculateRoute(false)
		actions.startNavigation()
	}

	private fun toDestination(app: OsmandApplication, walk: PendingWalk, updateRoute: Boolean) {
		val place = LatLon(walk.lat, walk.lon)
		replace(app, LatLon(walk.parkLat, walk.parkLon), place, PointDescription.deserializeFromString(walk.name, place), updateRoute)
		app.settings.PARK_WALK.set("")
	}

	/** Only this point changes: the stops before it and their order stay. */
	private fun replace(app: OsmandApplication, old: LatLon, new: LatLon, name: PointDescription?, updateRoute: Boolean) {
		val points = app.targetPointsHelper
		val all = points.intermediatePointsWithTarget
		val index = all.indexOfLast { net.osmand.util.MapUtils.getDistance(it.latLon, old) < ParkRules.SAME_PLACE }
		if (index < 0) return
		all[index] = TargetPoint(new, name)
		points.reorderAllTargetPoints(all, updateRoute)
	}

	// For the route screen

	/** "Parking" among the options of the route, for a car or a bike. */
	@JvmStatic
	fun addChip(activity: MapActivity, options: LinearLayout, night: Boolean) {
		val app = activity.app
		val kind = kind(app) ?: return
		val chip = activity.layoutInflater.inflate(R.layout.route_schedule_chip, options, false)
		// The chip of the timetable is found by this id
		chip.id = View.NO_ID
		RouteScreenStyle.applyChip(chip, night)
		val padding = AndroidUtils.dpToPx(activity, 8f)
		chip.setPadding(padding, 0, padding, 0)
		chip.findViewById<ImageView>(R.id.schedule_icon).setImageDrawable(app.uiUtilities.getPaintedIcon(
			R.drawable.ic_action_parking_dark, ColorUtilities.getActiveColor(activity, night)))
		chip.findViewById<TextView>(R.id.schedule_description).apply {
			setText(title(kind))
			setTextColor(ColorUtilities.getPrimaryTextColor(activity, night))
		}
		chip.contentDescription = activity.getString(title(kind))
		chip.setOnClickListener { ParkingSheet.show(activity) }
		(chip.layoutParams as LinearLayout.LayoutParams).apply {
			marginStart = AndroidUtils.dpToPx(activity, 3f)
			marginEnd = marginStart
		}
		// After the sound button, so that it is in view
		options.addView(chip, min(1, options.childCount))
	}

	fun title(kind: ParkKind) = if (kind == ParkKind.CAR) R.string.park_car else R.string.park_bike

	/** The walk comes after the drive. */
	@JvmStatic
	fun addCard(activity: MapActivity, cards: MutableList<BaseCard>) {
		if (pending(activity.app) != null) cards.add(min(1, cards.size), ParkWalkCard(activity))
	}
}
