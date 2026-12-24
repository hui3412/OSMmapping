package net.osmand.plus.routepreparationmenu.cards;

import androidx.annotation.NonNull;

import net.osmand.plus.R;
import net.osmand.plus.activities.MapActivity;
import net.osmand.plus.settings.backend.ApplicationMode;

public class PublicTransportBetaWarningCard extends WarningCard {

	public PublicTransportBetaWarningCard(@NonNull MapActivity mapActivity) {
		super(mapActivity);
		imageId = R.drawable.ic_action_bus_dark;
		ApplicationMode mode = mapActivity.getRoutingHelper().getAppMode();
		boolean timetable = mode == ApplicationMode.TIMETABLE || mode == ApplicationMode.MIXED;
		title = mapActivity.getString(R.string.nav_transit_loading)
				+ (timetable ? "" : "\n" + mapActivity.getString(R.string.nav_transit_loading_descr));
	}
}
