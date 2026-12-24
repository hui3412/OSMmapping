package net.osmand.plus.views.controls.maphudbuttons;

import static net.osmand.plus.dashboard.DashboardType.CONFIGURE_MAP;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.osmand.StateChangedListener;
import net.osmand.plus.R;
import net.osmand.plus.activities.MapActivity;
import net.osmand.plus.helpers.AndroidUiHelper;
import net.osmand.plus.settings.backend.ApplicationMode;
import net.osmand.plus.utils.AndroidUtils;
import net.osmand.plus.utils.ColorUtilities;
import net.osmand.plus.views.mapwidgets.configure.buttons.ConfigureMapButtonState;
import net.osmand.plus.views.mapwidgets.configure.buttons.MapButtonState;
import net.osmand.plus.widgets.popup.PopUpMenu;
import net.osmand.plus.widgets.popup.PopUpMenuDisplayData;
import net.osmand.plus.widgets.popup.PopUpMenuItem;
import net.osmand.plus.widgets.popup.PopUpMenuWidthMode;
import net.osmand.util.Algorithms;

import java.util.ArrayList;
import java.util.List;

/**
 * Opens the map options. Shows the active profile, with a small layers badge that tells what a tap does.
 * A long press switches the profile.
 */
public class ConfigureMapButton extends MapButton {

	private static final int MIN_BADGE_SIZE_DP = 14;

	private final ConfigureMapButtonState buttonState;
	private final ImageView badge;
	private final StateChangedListener<ApplicationMode> appModeListener;

	public ConfigureMapButton(@NonNull Context context) {
		this(context, null);
	}

	public ConfigureMapButton(@NonNull Context context, @Nullable AttributeSet attrs) {
		this(context, attrs, 0);
	}

	public ConfigureMapButton(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
		super(context, attrs, defStyleAttr);
		buttonState = app.getMapButtonsHelper().getConfigureMapButtonState();

		badge = new ImageView(context);
		badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
		badge.setVisibility(View.GONE);
		addView(badge, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
				ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END));

		appModeListener = mode -> app.runInUIThread(() -> {
			if (mapActivity != null) {
				update();
			}
		});
		setOnClickListener(v -> {
			if (AndroidUtils.isActivityNotDestroyed(mapActivity)) {
				MapActivity.clearPrevActivityIntent();
				mapActivity.getDashboard().setDashboardVisibility(true, CONFIGURE_MAP, AndroidUtils.getCenterViewCoordinates(v));
			}
		});
		setOnLongClickListener(v -> {
			if (AndroidUtils.isActivityNotDestroyed(mapActivity)) {
				showModePicker();
				return true;
			}
			return false;
		});
	}

	@Nullable
	@Override
	public MapButtonState getButtonState() {
		return buttonState;
	}

	private boolean isShowingMode() {
		String iconName = customAppearanceParams != null ? customAppearanceParams.getIconName() : null;
		if (Algorithms.isEmpty(iconName)) {
			iconName = getAppearanceParams().getIconName();
		}
		return Algorithms.stringsEqual(iconName, settings.getApplicationMode().getIconName());
	}

	@Override
	public void update() {
		super.update();
		setContentDescription(app.getString(R.string.map_options_button_descr, settings.getApplicationMode().toHumanString()));
	}

	@Override
	protected void updateColors(boolean nightMode) {
		setIconColor(isShowingMode() ? settings.getApplicationMode().getProfileColor(nightMode)
				: ColorUtilities.getMapButtonIconColor(getContext(), nightMode));
		setBackgroundColors(ColorUtilities.getMapButtonBackgroundColor(getContext(), nightMode),
				ColorUtilities.getMapButtonBackgroundPressedColor(getContext(), nightMode));
	}

	@Override
	protected void updateIcon() {
		super.updateIcon();
		boolean showBadge = isShowingMode();
		if (showBadge) {
			Context context = getContext();
			int size = AndroidUtils.dpToPx(context, Math.max(MIN_BADGE_SIZE_DP, getSize() * 3f / 8));
			int padding = AndroidUtils.dpToPx(context, 2);
			updateSize(badge, size);
			badge.setPadding(padding, padding, padding, padding);
			badge.setImageDrawable(uiUtilities.getPaintedIcon(R.drawable.ic_action_layers,
					ColorUtilities.getMapButtonIconColor(context, nightMode)));
			GradientDrawable background = new GradientDrawable();
			background.setShape(GradientDrawable.OVAL);
			background.setColor(backgroundColor);
			background.setStroke(strokeWidth, ColorUtilities.getDividerColor(context, nightMode));
			badge.setBackground(background);
		}
		AndroidUiHelper.updateVisibility(badge, showBadge);
	}

	private void showModePicker() {
		ApplicationMode current = settings.getApplicationMode();
		List<PopUpMenuItem> items = new ArrayList<>();
		for (ApplicationMode mode : ApplicationMode.values(app)) {
			int color = mode.getProfileColor(nightMode);
			items.add(new PopUpMenuItem.Builder(mapActivity)
					.setTitle(mode.toHumanString())
					.setIcon(uiUtilities.getPaintedIcon(mode.getIconRes(), color))
					.setTrailingIcon(mode == current ? uiUtilities.getPaintedIcon(R.drawable.ic_action_done, color) : null)
					.setOnClickListener(item -> settings.setApplicationMode(mode))
					.create());
		}
		PopUpMenuDisplayData displayData = new PopUpMenuDisplayData();
		displayData.anchorView = this;
		displayData.menuItems = items;
		displayData.nightMode = nightMode;
		displayData.widthMode = PopUpMenuWidthMode.STANDARD;
		PopUpMenu.show(displayData);
	}

	@Override
	public void onViewAttachedToWindow(@NonNull View v) {
		super.onViewAttachedToWindow(v);
		settings.APPLICATION_MODE.addListener(appModeListener);
	}

	@Override
	public void onViewDetachedFromWindow(@NonNull View view) {
		super.onViewDetachedFromWindow(view);
		settings.APPLICATION_MODE.removeListener(appModeListener);
	}

	@Override
	protected boolean shouldShow() {
		return !routeDialogOpened && visibilityHelper.shouldShowTopButtons();
	}
}
