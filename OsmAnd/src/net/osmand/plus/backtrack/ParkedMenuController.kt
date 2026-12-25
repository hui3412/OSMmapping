package net.osmand.plus.backtrack

import android.graphics.drawable.Drawable
import android.view.View
import net.osmand.data.PointDescription
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.mapcontextmenu.BuildRowAttrs
import net.osmand.plus.mapcontextmenu.MenuBuilder
import net.osmand.plus.mapcontextmenu.MenuController

/** The page of the parked car or bike: walk there, the parking meter, and forget it. */
class ParkedMenuController(activity: MapActivity, description: PointDescription, private var spot: ParkedCar) :
	MenuController(ParkedMenuBuilder(activity, spot), description, activity) {

	override fun setObject(value: Any?) {
		if (value is ParkedCar) {
			spot = value
			(builder as ParkedMenuBuilder).spot = value
		}
	}

	override fun getObject(): Any = spot

	override fun getNameStr(): String = mapActivity?.let { BacktrackActions.name(it, spot) } ?: ""
	override fun getTypeStr(): String = mapActivity?.let { BacktrackActions.moment(it, spot.time) } ?: ""
	override fun getInitialMenuStatePortrait() = MenuState.HALF_SCREEN
	override fun displayDistanceDirection() = true
	override fun navigateInPedestrianMode() = true
	override fun getRightIcon(): Drawable? = if (spot.bike) getIcon(R.drawable.ic_action_bicycle_dark, R.color.settings_tile_green)
		else getIcon(R.drawable.ic_action_parking_dark, R.color.settings_tile_blue)
}

private class ParkedMenuBuilder(activity: MapActivity, var spot: ParkedCar) : MenuBuilder(activity) {

	override fun buildInternal(view: View) {
		val helper = BacktrackHelper.get(app)
		val now = helper.parked(spot.bike)
		// A page from before, about a spot that is gone
		if (now == null || now.time != spot.time) return
		val activity = mapActivity ?: return
		fun row(icon: Int, text: String, note: String?, action: () -> Unit) = buildRow(view, BuildRowAttrs.Builder()
			.setIconId(icon).setText(text).setSecondaryText(note).setOnClickListener { action() }.build())
		row(R.drawable.ic_action_pedestrian_dark,
			activity.getString(if (now.bike) R.string.parked_bike_walk else R.string.backtrack_car_walk), null) {
			activity.contextMenu.hide()
			BacktrackActions.walkTo(activity, now)
		}
		row(R.drawable.ic_action_timer, BacktrackActions.meterText(activity, now), BacktrackActions.meterNote(activity, now)) {
			BacktrackActions.chooseMeter(activity, isNightMode, now) {
				// Only when this page is still open
				val changed = helper.parked(now.bike)
				if (changed != null && changed != now && !isHidden && activity.contextMenu.isVisible) BacktrackActions.showPage(activity, changed)
			}
		}
		row(R.drawable.ic_action_remove_dark, activity.getString(R.string.parked_forget), null) {
			helper.unpark(now.bike) { if (!isHidden) activity.contextMenu.close() }
		}
	}
}
