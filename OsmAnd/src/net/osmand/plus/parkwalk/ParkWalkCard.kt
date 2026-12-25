package net.osmand.plus.parkwalk

import android.view.View
import android.widget.ImageView
import android.widget.TextView
import net.osmand.data.LatLon
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.routepreparationmenu.cards.MapBaseCard
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.stops.StopStays
import net.osmand.plus.times.TravelTimes
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.OsmAndFormatter

/** "Then walk 4 min to Home" below the drive. A tap shows the other places to park. */
class ParkWalkCard(activity: MapActivity) : MapBaseCard(activity) {

	override fun getCardLayoutId() = R.layout.park_walk_card

	override fun updateContent() {
		val walk = ParkWalk.pending(app) ?: return
		show(walk)
		view.findViewById<ImageView>(R.id.park_walk_icon).setImageDrawable(
			app.uiUtilities.getPaintedIcon(R.drawable.ic_action_pedestrian_dark, ColorUtilities.getActiveColor(activity, nightMode)))
		view.findViewById<ImageView>(R.id.park_walk_remove).apply {
			setImageDrawable(app.uiUtilities.getPaintedIcon(R.drawable.ic_action_close, ColorUtilities.getSecondaryTextColor(activity, nightMode)))
			setOnClickListener { ParkWalk.remove(mapActivity) }
		}
		view.setOnClickListener { ParkingSheet.show(mapActivity) }

		// The time was only estimated if the list did not know the real one yet
		val times = TravelTimes.of(app)
		val trip = times.trip(ApplicationMode.PEDESTRIAN, LatLon(walk.parkLat, walk.parkLon), LatLon(walk.lat, walk.lon), planned = true)
			?: return
		times.seconds(trip)?.let { save(walk, it) }
		view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
			override fun onViewAttachedToWindow(v: View) =
				times.request(this@ParkWalkCard, listOf(trip), 500) { _, seconds -> if (seconds != null) save(walk, seconds) }

			override fun onViewDetachedFromWindow(v: View) = times.cancel(this@ParkWalkCard)
		})
	}

	private fun save(walk: PendingWalk, seconds: Int) {
		// Another place may have been chosen since
		if (seconds == walk.seconds || ParkWalk.pending(app) != walk) return
		val exact = walk.copy(seconds = seconds)
		app.settings.PARK_WALK.set(exact.save())
		show(exact)
	}

	private fun show(walk: PendingWalk) {
		view.findViewById<TextView>(R.id.park_walk_title).text = app.getString(R.string.park_then_walk,
			ParkWalk.time(app, walk.seconds), ParkWalk.name(app, walk))
		val routing = app.routingHelper
		val facts = arrayListOf(OsmAndFormatter.getFormattedDistance(walk.seconds * ApplicationMode.PEDESTRIAN.defaultSpeed, app))
		if (!routing.isPublicTransportMode && routing.isRouteCalculated && ParkWalk.atEnd(app) != null) {
			val seconds = routing.leftTime + StopStays.total(app) + ParkRules.minutes(walk.seconds) * 60
			facts.add(app.getString(R.string.park_there_at, OsmAndFormatter.getFormattedTimeShort(seconds.toLong(), true)))
		}
		view.findViewById<TextView>(R.id.park_walk_facts).text = facts.joinToString(" · ")
	}
}
