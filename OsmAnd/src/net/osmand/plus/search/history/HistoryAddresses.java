package net.osmand.plus.search.history;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;

import net.osmand.data.LatLon;
import net.osmand.data.PointDescription;
import net.osmand.plus.GeocodingLookupService.AddressLookupRequest;
import net.osmand.plus.OsmandApplication;
import net.osmand.util.Algorithms;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashSet;
import java.util.Queue;
import java.util.Set;

/**
 * Recent places picked on the map are saved with their coordinates as the name.
 * This gives them the address of the point, from the maps on the phone, one after the other.
 */
@UiThread
public class HistoryAddresses {

	private final OsmandApplication app;
	private final Runnable onFound;
	private final Queue<HistoryEntry> queue = new ArrayDeque<>();
	private final Set<LatLon> withoutAddress = new HashSet<>();
	@Nullable
	private AddressLookupRequest request;

	public HistoryAddresses(@NonNull OsmandApplication app, @NonNull Runnable onFound) {
		this.app = app;
		this.onFound = onFound;
	}

	public void find(@NonNull Collection<HistoryEntry> entries) {
		stop();
		for (HistoryEntry entry : entries) {
			if (hasOnlyCoordinates(entry) && !withoutAddress.contains(getLatLon(entry))) {
				queue.add(entry);
			}
		}
		next();
	}

	public void stop() {
		queue.clear();
		if (request != null) {
			app.getGeocodingLookupService().cancel(request);
			request = null;
		}
	}

	private void next() {
		HistoryEntry entry = queue.poll();
		if (entry == null) {
			return;
		}
		LatLon latLon = getLatLon(entry);
		AddressLookupRequest[] current = new AddressLookupRequest[1];
		current[0] = new AddressLookupRequest(latLon, address -> {
			// an answer can still be on its way after stop
			if (request != current[0]) {
				return;
			}
			request = null;
			if (Algorithms.isBlank(address)) {
				withoutAddress.add(latLon);
			} else {
				app.getSearchHistoryHelper().setDisplayName(entry, address);
				onFound.run();
			}
			next();
		}, null);
		request = current[0];
		app.getGeocodingLookupService().lookupAddress(request);
	}

	private boolean hasOnlyCoordinates(@NonNull HistoryEntry entry) {
		PointDescription name = entry.getName();
		if (!name.isLocation() || (entry.getLat() == 0 && entry.getLon() == 0)) {
			return false;
		}
		String shown = entry.getDisplayName();
		return CoordinateText.isCoordinates(!Algorithms.isEmpty(shown) ? shown : name.getSimpleName(app, false));
	}

	@NonNull
	private static LatLon getLatLon(@NonNull HistoryEntry entry) {
		return new LatLon(entry.getLat(), entry.getLon());
	}
}
