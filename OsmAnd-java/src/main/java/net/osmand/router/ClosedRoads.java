package net.osmand.router;

import gnu.trove.list.array.TIntArrayList;
import gnu.trove.map.hash.TLongObjectHashMap;

import net.osmand.binary.RouteDataObject;

/**
 * Short pieces of road that one route calculation must not pass. Impassable roads always block a whole way of the map,
 * which can be many blocks long and include the place where the route starts. A piece is found by the road and
 * the middle of the piece, because the points of a road shift when the exact start or end of a route is added.
 */
public class ClosedRoads {

	private static final double TOLERANCE = 60; // 31 zoom units, less than a metre

	private final TLongObjectHashMap<TIntArrayList> middles = new TLongObjectHashMap<>();

	public void add(long roadId, int x1, int y1, int x2, int y2) {
		TIntArrayList list = middles.get(roadId);
		if (list == null) {
			list = new TIntArrayList();
			middles.put(roadId, list);
		}
		list.add((int) (((long) x1 + x2) / 2));
		list.add((int) (((long) y1 + y2) / 2));
	}

	public boolean isEmpty() {
		return middles.isEmpty();
	}

	public boolean isClosed(RouteDataObject road, int point, int nextPoint) {
		return middles.containsKey(road.getId()) && isClosed(road.getId(),
				road.getPoint31XTile(point), road.getPoint31YTile(point),
				road.getPoint31XTile(nextPoint), road.getPoint31YTile(nextPoint));
	}

	public boolean isClosed(long roadId, int x1, int y1, int x2, int y2) {
		TIntArrayList list = middles.get(roadId);
		if (list == null) {
			return false;
		}
		double dx = (double) x2 - x1;
		double dy = (double) y2 - y1;
		double length = dx * dx + dy * dy;
		for (int i = 0; i < list.size(); i += 2) {
			double px = (double) list.get(i) - x1;
			double py = (double) list.get(i + 1) - y1;
			double part = length == 0 ? 0 : Math.max(0, Math.min(1, (px * dx + py * dy) / length));
			if (Math.hypot(px - part * dx, py - part * dy) <= TOLERANCE) {
				return true;
			}
		}
		return false;
	}
}
