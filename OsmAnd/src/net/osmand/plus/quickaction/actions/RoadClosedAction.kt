package net.osmand.plus.quickaction.actions

import android.os.Bundle
import android.view.ViewGroup
import android.widget.TextView
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.quickaction.QuickAction
import net.osmand.plus.quickaction.QuickActionIds.ROAD_CLOSED_ACTION_ID
import net.osmand.plus.quickaction.QuickActionType
import net.osmand.plus.utils.UiUtilities

/** "Road closed" on a round button of the map. */
class RoadClosedAction : QuickAction {

	constructor() : super(TYPE)

	constructor(quickAction: QuickAction) : super(quickAction)

	override fun execute(mapActivity: MapActivity, params: Bundle?) {
		mapActivity.app.routingHelper.roadClosed.close(mapActivity)
	}

	override fun drawUI(parent: ViewGroup, mapActivity: MapActivity, nightMode: Boolean) {
		val view = UiUtilities.inflate(parent.context, nightMode, R.layout.quick_action_with_text, parent, false)
		view.findViewById<TextView>(R.id.text).setText(R.string.road_closed_descr)
		parent.addView(view)
	}

	override fun isActionEnable(app: OsmandApplication): Boolean = app.routingHelper.roadClosed.isAvailable

	companion object {
		@JvmField
		val TYPE: QuickActionType = QuickActionType(ROAD_CLOSED_ACTION_ID, "nav.roadclosed", RoadClosedAction::class.java)
			.nameRes(R.string.road_closed).iconRes(R.drawable.ic_action_road_closed).nonEditable()
			.category(QuickActionType.NAVIGATION)
	}
}
