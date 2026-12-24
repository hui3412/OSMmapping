package net.osmand.plus.views.mapwidgets.configure.buttons;

import static net.osmand.aidlapi.OsmAndCustomizationConstants.LAYERS_HUD_ID;
import static net.osmand.plus.quickaction.ButtonAppearanceParams.BIG_SIZE_DP;
import static net.osmand.shared.grid.ButtonPositionSize.POS_RIGHT;
import static net.osmand.shared.grid.ButtonPositionSize.POS_TOP;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.osmand.plus.OsmandApplication;
import net.osmand.plus.R;
import net.osmand.plus.settings.backend.preferences.CommonPreference;
import net.osmand.shared.grid.ButtonPositionSize;
import net.osmand.util.Algorithms;

public class ConfigureMapButtonState extends MapButtonState {

	private final CommonPreference<Boolean> visibilityPref;

	public ConfigureMapButtonState(@NonNull OsmandApplication app) {
		super(app, LAYERS_HUD_ID);
		this.visibilityPref = addPreference(settings.registerBooleanPreference(id + "_state", true)).makeProfile();
	}

	@NonNull
	@Override
	public String getName() {
		return app.getString(R.string.configure_map);
	}

	@NonNull
	@Override
	public String getDescription() {
		return app.getString(R.string.configure_map_description);
	}

	@Override
	public int getDefaultLayoutId() {
		return R.layout.configure_map_button;
	}

	@Override
	public int getDefaultSize() {
		return BIG_SIZE_DP;
	}

	@Override
	public boolean isEnabled() {
		return visibilityPref.get();
	}

	@NonNull
	@Override
	public CommonPreference<Boolean> getVisibilityPref() {
		return visibilityPref;
	}

	/** The icon of the active profile. An icon chosen by the user still wins. */
	@NonNull
	@Override
	public String getDefaultIconName(@Nullable Boolean nightMode) {
		String iconName = settings.getApplicationMode().getIconName();
		return Algorithms.isEmpty(iconName) ? "ic_action_layers" : iconName;
	}

	@Override
	protected void updatePosition(@NonNull ButtonPositionSize position) {
		super.updatePosition(position);
		if (!portrait) {
			position.setMoveHorizontal();
		}
	}

	@NonNull
	@Override
	protected ButtonPositionSize setupButtonPosition(@NonNull ButtonPositionSize position) {
		return setupButtonPosition(position, POS_RIGHT, POS_TOP, false, true);
	}
}