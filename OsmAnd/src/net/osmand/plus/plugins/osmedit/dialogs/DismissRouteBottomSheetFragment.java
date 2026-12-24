package net.osmand.plus.plugins.osmedit.dialogs;

import android.content.DialogInterface;
import android.content.DialogInterface.OnDismissListener;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;

import net.osmand.plus.R;
import net.osmand.plus.utils.AndroidUtils;
import net.osmand.plus.widgets.dialogbutton.DialogButtonType;
import net.osmand.plus.activities.MapActivity;
import net.osmand.plus.base.MenuBottomSheetDialogFragment;
import net.osmand.plus.base.bottomsheetmenu.simpleitems.DividerSpaceItem;
import net.osmand.plus.base.bottomsheetmenu.simpleitems.TitleItem;

public class DismissRouteBottomSheetFragment extends MenuBottomSheetDialogFragment {

	public static final String TAG = DismissRouteBottomSheetFragment.class.getSimpleName();

	private Runnable onStopAction;
	private OnDismissListener dismissListener;

	@Override
	public void createMenuItems(Bundle savedInstanceState) {
		items.add(new TitleItem(getString(R.string.nav_stop_title)));

		int padding = getDimensionPixelSize(R.dimen.content_padding_small);
		items.add(new DividerSpaceItem(requireContext(), padding));
	}

	@Override
	protected boolean useVerticalButtons() {
		return false;
	}

	@Override
	protected int getDismissButtonTextId() {
		return R.string.shared_string_cancel;
	}

	@Override
	protected int getRightBottomButtonTextId() {
		return R.string.stop_navigation_service;
	}

	@Override
	protected DialogButtonType getRightBottomButtonType() {
		return DialogButtonType.PRIMARY_HARMFUL;
	}

	@Override
	public int getSecondDividerHeight() {
		return getDimensionPixelSize(R.dimen.bottom_sheet_icon_margin);
	}

	@Override
	protected void onRightBottomButtonClick() {
		MapActivity mapActivity = getMapActivity();
		if (mapActivity != null) {
			mapActivity.getMapActions().stopNavigationWithoutConfirm();
		}
		if (onStopAction != null) {
			onStopAction.run();
		}
		dismiss();
	}

	@Override
	public void onDismiss(@NonNull DialogInterface dialog) {
		super.onDismiss(dialog);
		FragmentActivity activity = getActivity();
		if (activity != null && !activity.isChangingConfigurations() && dismissListener != null) {
			dismissListener.onDismiss(dialog);
		}
	}

	public static void showInstance(@NonNull FragmentManager fragmentManager, @Nullable OnDismissListener listener, @Nullable Runnable onStopAction) {
		if (AndroidUtils.isFragmentCanBeAdded(fragmentManager, TAG)) {
			DismissRouteBottomSheetFragment fragment = new DismissRouteBottomSheetFragment();
			fragment.dismissListener = listener;
			fragment.onStopAction = onStopAction;
			fragment.setRetainInstance(true);
			fragment.show(fragmentManager, TAG);
		}
	}
}