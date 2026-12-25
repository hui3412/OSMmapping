package net.osmand.plus.myplaces.favorites.dialogs;

import static android.view.View.GONE;

import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.SwitchCompat;
import androidx.recyclerview.widget.RecyclerView;

import net.osmand.plus.OsmandApplication;
import net.osmand.plus.R;
import net.osmand.plus.settings.enums.FavoriteListSortMode;
import net.osmand.plus.utils.AndroidUtils;
import net.osmand.plus.utils.ColorUtilities;
import net.osmand.plus.utils.UiUtilities;

public class SortFavoriteViewHolder extends RecyclerView.ViewHolder {

	private final OsmandApplication app;
	private final SortFavoriteListener listener;
	private final boolean nightMode;

	private final TextView title;
	private final TextView description;
	private final ImageView imageView;
	@Nullable
	private final SwitchCompat nearestSwitch;

	public SortFavoriteViewHolder(@NonNull View view, @Nullable SortFavoriteListener listener, boolean nightMode) {
		super(view);
		this.app = (OsmandApplication) view.getContext().getApplicationContext();
		this.listener = listener;
		this.nightMode = nightMode;

		title = view.findViewById(R.id.title);
		description = view.findViewById(R.id.description);
		imageView = view.findViewById(R.id.icon);
		View filterButton = view.findViewById(R.id.filter_button);
		filterButton.setVisibility(GONE);

		if (listener != null && listener.hasNearestSwitch()) {
			nearestSwitch = new SwitchCompat(view.getContext());
			nearestSwitch.setText(R.string.favorites_nearest);
			nearestSwitch.setTextSize(16);
			nearestSwitch.setTextColor(ColorUtilities.getPrimaryTextColor(app, nightMode));
			nearestSwitch.setSwitchPadding(AndroidUtils.dpToPx(app, 8));
			nearestSwitch.setMinHeight(AndroidUtils.dpToPx(app, 48));
			LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
					LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
			params.gravity = Gravity.CENTER_VERTICAL;
			((LinearLayout) filterButton.getParent()).addView(nearestSwitch, params);
			UiUtilities.setupCompoundButton(nightMode, ColorUtilities.getActiveColor(app, nightMode), nearestSwitch);
		} else {
			nearestSwitch = null;
		}
	}

	public void bindView(boolean enabled) {
		FavoriteListSortMode sortMode = listener != null ? listener.getTracksSortMode() : FavoriteListSortMode.getDefaultSortMode();
		int textColorId = enabled ? ColorUtilities.getActiveColorId(nightMode) : ColorUtilities.getSecondaryTextColorId(nightMode);
		int iconColorId = enabled ? ColorUtilities.getActiveIconColorId(nightMode) : ColorUtilities.getSecondaryIconColorId(nightMode);

		title.setTextColor(ColorUtilities.getColor(app, textColorId));
		description.setText(sortMode.getNameId());
		imageView.setImageDrawable(app.getUIUtilities().getIcon(sortMode.getIconId(), iconColorId));
		itemView.setEnabled(enabled);

		if (nearestSwitch != null) {
			nearestSwitch.setOnCheckedChangeListener(null);
			nearestSwitch.setChecked(listener.isNearestOn());
			nearestSwitch.setEnabled(enabled);
			// The list is made again once the switch has moved
			nearestSwitch.setOnCheckedChangeListener((v, checked) -> v.postDelayed(() -> listener.setNearestOn(checked), 200));
		}

		itemView.setOnClickListener(v -> {
			if (listener != null) {
				listener.showSortByDialog();
			}
		});
	}

	public interface SortFavoriteListener {

		void showSortByDialog();

		default boolean hasNearestSwitch() {
			return false;
		}

		default boolean isNearestOn() {
			return false;
		}

		default void setNearestOn(boolean on) {
		}

		default void showFiltersDialog() {
		}

		@NonNull
		FavoriteListSortMode getTracksSortMode();

		void setTracksSortMode(@NonNull FavoriteListSortMode sortMode, boolean sortSubFolders);
	}
}