package net.osmand.plus.quickaction.actions;

import static net.osmand.plus.quickaction.QuickActionIds.COPY_TRIP_INFO_ACTION_ID;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.osmand.plus.OsmandApplication;
import net.osmand.plus.R;
import net.osmand.plus.activities.MapActivity;
import net.osmand.plus.quickaction.QuickAction;
import net.osmand.plus.quickaction.QuickActionType;
import net.osmand.plus.routepreparationmenu.TripInfo;
import net.osmand.plus.utils.UiUtilities;

public class CopyTripInfoAction extends QuickAction {

	public static final QuickActionType TYPE = new QuickActionType(COPY_TRIP_INFO_ACTION_ID,
			"nav.copytripinfo", CopyTripInfoAction.class)
			.nameRes(R.string.trip_info).iconRes(R.drawable.ic_action_copy).nonEditable()
			.category(QuickActionType.NAVIGATION).nameActionRes(R.string.shared_string_copy);

	public CopyTripInfoAction() {
		super(TYPE);
	}

	public CopyTripInfoAction(QuickAction quickAction) {
		super(quickAction);
	}

	@Override
	public void execute(@NonNull MapActivity mapActivity, @Nullable Bundle params) {
		TripInfo.copy(mapActivity);
	}

	@Override
	public void drawUI(@NonNull ViewGroup parent, @NonNull MapActivity mapActivity, boolean nightMode) {
		View view = UiUtilities.inflate(parent.getContext(), nightMode, R.layout.quick_action_with_text, parent, false);
		((TextView) view.findViewById(R.id.text)).setText(R.string.trip_info_copy_descr);
		parent.addView(view);
	}

	@Override
	public boolean isActionEnable(OsmandApplication app) {
		return TripInfo.isAvailable(app);
	}
}
