package net.osmand.plus.routepreparationmenu

import android.content.Context
import android.content.Intent
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.mapcontextmenu.other.MapLinks
import net.osmand.plus.mapcontextmenu.other.ShareMenu
import net.osmand.plus.parkwalk.ParkWalk
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.stm.ScheduledLeg
import net.osmand.plus.stm.ScheduledResult
import net.osmand.plus.stm.StmPlanner
import net.osmand.plus.stm.StopVisit
import net.osmand.plus.stops.StopStays
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.OsmAndFormatter
import net.osmand.router.TransportRouteResult
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime

/** The current trip as a short text for a message. It is copied, or given to the app that the user picks. Nothing is sent by itself. */
object TripInfo {

	private const val MAX_AGE = 5 * 60_000L

	/** The driving, walking or cycling route, or the transit route that is selected. */
	@JvmStatic
	fun isAvailable(app: OsmandApplication) =
		if (app.routingHelper.isPublicTransportMode) selectedTransit(app) != null else app.routingHelper.isRouteCalculated

	@JvmStatic
	@JvmOverloads
	fun copy(context: Context, transit: TransportRouteResult? = null) {
		val app = context.applicationContext as OsmandApplication
		val text = text(app, transit) ?: return
		if (ShareMenu.copyToClipboard(context, text)) {
			app.showShortToastMessage(R.string.trip_info_copied)
		}
	}

	/** Opens Android's share sheet with the same text. */
	@JvmStatic
	@JvmOverloads
	fun share(context: Context, transit: TransportRouteResult? = null) {
		val text = text(context.applicationContext as OsmandApplication, transit) ?: return
		val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
		AndroidUtils.startActivityIfSafe(context, intent, Intent.createChooser(intent, context.getString(R.string.trip_share_arrival)))
	}

	private fun text(app: OsmandApplication, transit: TransportRouteResult?): String? {
		if (transit == null && !isAvailable(app)) {
			app.showShortToastMessage(R.string.trip_info_no_route)
			return null
		}
		val route = transit ?: if (app.routingHelper.isPublicTransportMode) selectedTransit(app) else null
		return if (route != null) transitText(app, route) else routeText(app)
	}

	private fun selectedTransit(app: OsmandApplication): TransportRouteResult? {
		val helper = app.transportRoutingHelper
		return helper.activeRoute ?: helper.routes?.firstOrNull()
	}

	private fun routeText(app: OsmandApplication): String {
		val routing = app.routingHelper
		val moving = routing.isFollowingMode || routing.isPauseNavigation
		// With a parking near the destination, the route ends there and the walk comes after it
		val left = routing.leftTime.toLong() + (ParkWalk.atEnd(app)?.seconds ?: 0)
		val arrival = OsmAndFormatter.getFormattedTimeShort(left + StopStays.total(app), true)
		val started = routing.tripStartTime
		return join(
			going(app, moving),
			when {
				!moving -> app.getString(R.string.trip_leaving, OsmAndFormatter.getFormattedTimeShort(0, true), arrival)
				started > 0 -> app.getString(R.string.trip_left,
					OsmAndFormatter.getFormattedTimeShort(started / 1000, false), arrival)
				else -> app.getString(R.string.trip_arriving, arrival)
			},
			app.getString(if (moving) R.string.trip_to_go else R.string.trip_length,
				OsmAndFormatter.getFormattedDuration(left, app),
				OsmAndFormatter.getFormattedDistance(routing.leftDistance.toFloat(), app)),
			links(app))
	}

	private fun transitText(app: OsmandApplication, route: TransportRouteResult): String {
		val distance = OsmAndFormatter.getFormattedDistance((route.travelDist + route.walkDist).toFloat(), app)
		fun visits(list: List<StopVisit>) = list.map {
			if (it.stay > 0) app.getString(R.string.trip_visit_stay, it.name(app), StopStays.label(app, it.stay))
			else app.getString(R.string.trip_visit, it.name(app))
		}
		val lines = route.segments.flatMap { leg ->
			val ref = leg.route.ref ?: leg.route.name ?: ""
			val line = if (leg is ScheduledLeg && leg.route.type == "subway") "Métro $ref" else ref
			val stop = leg.getStart().name
			if (leg is ScheduledLeg) visits(leg.before) + app.getString(R.string.trip_line_at, line, leg.boardingTime(), stop) + visits(leg.after)
			else listOf(app.getString(R.string.trip_line, line, stop))
		}.joinToString(app.getString(R.string.trip_then))
		val take = if (lines.isEmpty()) "" else app.getString(R.string.trip_take, lines)
		if (route !is ScheduledResult) {
			val walk = app.transportRoutingHelper.getWalkingTime(route.segments)
			val time = route.travelTime.toLong() + if (walk > 0) walk.toLong() else route.walkTime.toLong()
			return join(going(app, false),
				app.getString(R.string.trip_leaving, OsmAndFormatter.getFormattedTimeShort(0, true),
					OsmAndFormatter.getFormattedTimeShort(time, true)),
				app.getString(R.string.trip_length, OsmAndFormatter.getFormattedDuration(time, app), distance),
				take, links(app))
		}
		val now = ZonedDateTime.now(ZoneId.of("America/Toronto"))
		val midnight = route.day.atStartOfDay(now.zone)
		val toGo = Duration.between(now, midnight.plusSeconds(route.finish.toLong())).seconds
		val moving = toGo > 0 && now.isAfter(midnight.plusSeconds(route.leave + 60L))
		val day = if (route.day == now.toLocalDate()) "" else " (" + StmPlanner.dayLabel(route.day) + ")"
		return join(
			going(app, moving),
			app.getString(if (moving) R.string.trip_left else R.string.trip_leaving,
				(route.segments.first() as ScheduledLeg).time(route.leave) + day,
				(route.segments.last() as ScheduledLeg).time(route.finish)),
			// How much of the distance is done is not known on transit
			if (moving) app.getString(R.string.trip_time_to_go, StmPlanner.duration(toGo.toInt()))
			else app.getString(R.string.trip_length, StmPlanner.duration(route.finish - route.leave), distance),
			take, links(app))
	}

	private fun going(app: OsmandApplication, moving: Boolean) = app.getString(
		if (moving) R.string.trip_on_my_way else R.string.trip_going,
		destination(app) ?: app.getString(R.string.trip_destination), how(app, app.routingHelper.appMode))

	/** Null while the address is still being looked up, or when the place has no name. */
	private fun destination(app: OsmandApplication): String? {
		ParkWalk.atEnd(app)?.let { return ParkWalk.name(app, it) }
		val target = app.targetPointsHelper.pointToNavigate ?: return null
		return if (target.isSearchingAddress(app)) null else target.onlyName.trim().ifEmpty { null }
	}

	private fun how(app: OsmandApplication, mode: ApplicationMode): String = when (mode) {
		ApplicationMode.CAR -> app.getString(R.string.trip_by_car)
		ApplicationMode.EBIKE -> app.getString(R.string.trip_by_ebike)
		ApplicationMode.BICYCLE -> app.getString(R.string.trip_by_bike)
		ApplicationMode.PEDESTRIAN -> app.getString(R.string.trip_on_foot)
		ApplicationMode.TIMETABLE, ApplicationMode.MIXED, ApplicationMode.PUBLIC_TRANSPORT ->
			app.getString(R.string.trip_by_transit)
		else -> "(" + mode.toHumanString() + ")"
	}

	/** The links open Google Maps where it is installed, and any browser elsewhere. */
	private fun links(app: OsmandApplication): String {
		// "I'm here now" must not be a position from long ago
		val here = app.locationProvider.lastKnownLocation ?: app.locationProvider.lastStaleKnownLocation
			?.takeIf { System.currentTimeMillis() - it.time < MAX_AGE }
		val target = app.targetPointsHelper.pointToNavigate
		return join(
			if (here == null) "" else app.getString(R.string.trip_here, MapLinks.google(here.latitude, here.longitude)),
			// Without a name, the map link is the only way to tell where
			if (target == null || destination(app) != null) ""
			else app.getString(R.string.trip_destination_link, MapLinks.google(target.latitude, target.longitude)))
	}

	private fun join(vararg parts: String) = parts.filter { it.isNotEmpty() }.joinToString(" ")
}
