package net.osmand.plus.routepreparationmenu.cards;

import androidx.annotation.NonNull;

import net.osmand.plus.R;
import net.osmand.plus.activities.MapActivity;

public class PublicTransportNotFoundWarningCard extends WarningCard {

	public PublicTransportNotFoundWarningCard(@NonNull MapActivity mapActivity) {
		super(mapActivity);
		imageId = R.drawable.ic_action_pedestrian_dark;
		title = mapActivity.getString(R.string.nav_transit_none);
		linkText = mapActivity.getString(R.string.public_transport_calc_pedestrian);
	}
}
