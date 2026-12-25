package net.osmand.plus.search.dialogs;

import android.database.DataSetObserver;
import android.os.Bundle;

import androidx.annotation.NonNull;

import net.osmand.plus.stm.LineSearchRows;

public class QuickSearchMainListFragment extends QuickSearchListFragment {

	private final DataSetObserver listObserver = new DataSetObserver() {
		@Override
		public void onChanged() {
			getDialogFragment().onMainListChanged();
		}
	};
	private QuickSearchListAdapter observedAdapter;
	private LineSearchRows lineRows;

	@Override
	@NonNull
	public SearchListFragmentType getType() {
		return SearchListFragmentType.MAIN;
	}

	@Override
	public void onActivityCreated(Bundle savedInstanceState) {
		super.onActivityCreated(savedInstanceState);
		observedAdapter = getListAdapter();
		observedAdapter.registerDataSetObserver(listObserver);
		lineRows = new LineSearchRows(requireContext(), nightMode);
		getListView().addHeaderView(lineRows, null, false);
		// the text may be there before the list, as after turning the phone
		getListView().post(() -> {
			if (isAdded() && getView() != null) {
				showLines();
			}
		});
	}

	/** Bus, metro and train lines that fit the typed text. */
	void showLines() {
		if (lineRows != null) {
			QuickSearchDialogFragment dialog = getDialogFragment();
			boolean lines = !dialog.getSearchType().isTargetPoint() && !dialog.isAddressSearch();
			lineRows.show(getMapActivity(), lines ? dialog.getText() : "");
		}
	}

	@Override
	public void onDestroyView() {
		// a view created again without onActivityCreated, as when the search dialog is
		// refreshed after a uiMode change, has no observer registered
		if (observedAdapter != null) {
			observedAdapter.unregisterDataSetObserver(listObserver);
			observedAdapter = null;
			lineRows = null;
		}
		super.onDestroyView();
	}
}
