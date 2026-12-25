import net.osmand.binary.BinaryMapIndexReader;
import net.osmand.data.LatLon;
import net.osmand.plus.avoidroads.ClosedStretch;
import net.osmand.plus.avoidroads.ClosedStretch.Exit;
import net.osmand.plus.avoidroads.ClosedStretch.Piece;
import net.osmand.router.ClosedRoads;
import net.osmand.router.RoutePlannerFrontEnd;
import net.osmand.router.RouteResultPreparation;
import net.osmand.router.RouteSegmentResult;
import net.osmand.router.RoutingConfiguration;
import net.osmand.router.RoutingContext;
import net.osmand.util.MapUtils;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** "Road closed": the choice of the stretch, and real routes on a small map (first argument: the folder with it). */
public class RoadClosedTest {

	static final ClosedStretch CHOICE = ClosedStretch.INSTANCE;

	static void check(boolean ok, String what) {
		if (!ok) throw new AssertionError(what);
	}

	/** One letter a piece of 100 m, what is where it starts: - nothing, m driveway, X street, S no exit and a stop on it. */
	static List<Piece> pieces(String road, boolean fast, double length) {
		List<Piece> list = new ArrayList<>();
		for (int i = 0; i < road.length(); i++) {
			char c = road.charAt(i);
			Exit exit = c == 'X' ? Exit.REAL : c == 'm' ? Exit.MINOR : Exit.NONE;
			list.add(new Piece(1, i * 10000, 0, i * 10000 + 10000, 0, length, exit, false, fast, null, c == 'S'));
		}
		return list;
	}

	static void choose(String road, int current, boolean fast, double length, boolean walking, String expected) {
		String found = String.valueOf(CHOICE.choose(pieces(road, fast, length), current, walking));
		check(found.equals(expected), road + ": " + found + " instead of " + expected);
	}

	static void choice() {
		choose("--X--X--S", 0, false, 100, false, "2..4");
		choose("--X--X--S", 2, false, 100, false, "5..7"); // past the junction: the piece you are on stays open
		choose("X-m-X-m-X-S", 0, false, 100, false, "4..7"); // driveways are no way out and no end
		choose("--m--m--S", 0, false, 100, false, "2..4"); // unless there is nothing else
		choose("------S", 0, false, 100, false, "1..5"); // only back
		choose("-XXX--X-S", 0, false, 20, false, "1..5"); // a crossing of several lanes
		choose("-XXX--X-S", 0, false, 20, true, "1..2");
		choose("-X-X-X--S", 0, true, 100, false, "1..4"); // an interchange
		choose("-X-S-X--X-S", 0, false, 100, false, "1..2"); // never past a stop
		choose("-X--S", 1, false, 100, false, "2..3");
		choose("-S-X-X-S", 0, false, 100, false, "null");
		choose("SX-X-S", 0, false, 100, false, "null");
		choose("-", 0, false, 100, false, "null");

		List<Piece> list = pieces("-X-------X-S", false, 100);
		check(CHOICE.markStop(list, 0, 34000, 500) == 3, "stop on its piece");
		check(String.valueOf(CHOICE.choose(list, 0, false)).equals("1..2"), "stops before the stop");

		check(CHOICE.isMinor("service", false, false) && CHOICE.isMinor("cycleway", false, false)
				&& !CHOICE.isMinor("cycleway", false, true) && !CHOICE.isMinor("footway", true, false)
				&& !CHOICE.isMinor("residential", false, false), "minor roads");
	}

	static void closedRoads() {
		ClosedRoads roads = new ClosedRoads();
		roads.add(7, 1000000, 2000000, 1010000, 2000000);
		check(roads.isClosed(7, 1000000, 2000000, 1010000, 2000000), "same piece");
		check(roads.isClosed(7, 1010000, 2000000, 1000000, 2000000), "other direction");
		check(roads.isClosed(7, 1000000, 2000000, 1007000, 2000000), "split by the exact start or end");
		check(!roads.isClosed(7, 1010000, 2000000, 1020000, 2000000), "next piece");
		check(!roads.isClosed(8, 1000000, 2000000, 1010000, 2000000), "another road");
	}

	static BinaryMapIndexReader[] maps;

	static List<RouteSegmentResult> route(LatLon from, LatLon to, List<LatLon> stops, String mode, boolean fast, ClosedRoads closed)
			throws Exception {
		RoutePlannerFrontEnd planner = new RoutePlannerFrontEnd();
		RoutePlannerFrontEnd.CALCULATE_MISSING_MAPS = false;
		if (fast) planner.setDefaultHHRoutingConfig();
		else planner.setHHRoutingConfig(null);
		RoutingConfiguration config = RoutingConfiguration.getDefault().build(mode,
				new RoutingConfiguration.RoutingMemoryLimits(300, 300));
		config.closedRoads = closed;
		RoutingContext ctx = planner.buildRoutingContext(config, null, maps, RoutePlannerFrontEnd.RouteCalculationMode.NORMAL);
		RouteResultPreparation.RouteCalcResult result;
		try {
			result = planner.searchRoute(ctx, from, to, stops);
		} catch (IllegalArgumentException e) {
			return Collections.emptyList(); // "Route is not found", the app shows it as no route
		}
		return result == null || result.getList() == null ? Collections.emptyList() : result.getList();
	}

	static List<long[]> steps(List<RouteSegmentResult> route) {
		List<long[]> list = new ArrayList<>();
		for (RouteSegmentResult s : route) {
			int step = s.getStartPointIndex() < s.getEndPointIndex() ? 1 : -1;
			for (int i = s.getStartPointIndex(); i != s.getEndPointIndex(); i += step) {
				var road = s.getObject();
				list.add(new long[] {road.getId(), road.getPoint31XTile(i), road.getPoint31YTile(i),
						road.getPoint31XTile(i + step), road.getPoint31YTile(i + step)});
			}
		}
		return list;
	}

	static LatLon at(long x, long y) {
		return new LatLon(MapUtils.get31LatitudeY((int) y), MapUtils.get31LongitudeX((int) x));
	}

	static void routes(File file) throws Exception {
		maps = new BinaryMapIndexReader[] {new BinaryMapIndexReader(new RandomAccessFile(file, "r"), file)};
		Random random = new Random(5);
		for (String mode : new String[] {"car", "bicycle", "pedestrian"}) {
			for (boolean fast : new boolean[] {false, true}) {
				int around = 0, none = 0, sameRoad = 0;
				for (int n = 0; n < 60; n++) {
					LatLon a = new LatLon(51.3065 + (random.nextDouble() - .5) * .03, 12.4276 + (random.nextDouble() - .5) * .05);
					LatLon b = new LatLon(51.3065 + (random.nextDouble() - .5) * .03, 12.4276 + (random.nextDouble() - .5) * .05);
					List<LatLon> stops = n % 3 == 0 ? List.of(new LatLon(51.3065, 12.4276)) : null;
					List<long[]> before = steps(route(a, b, stops, mode, fast, null));
					if (before.size() < 12) continue;
					int first = 2 + random.nextInt(before.size() - 8);
					long[] start = before.get(first);
					// what a stop is on is never closed
					if (stops != null && MapUtils.getDistance(at(start[1], start[2]), stops.get(0)) < 300) continue;
					ClosedRoads closed = new ClosedRoads();
					for (int i = first; i < first + 3; i++) {
						long[] s = before.get(i);
						closed.add(s[0], (int) s[1], (int) s[2], (int) s[3], (int) s[4]);
						if (i == first && s[0] == before.get(0)[0]) sameRoad++;
					}
					List<long[]> after = steps(route(a, b, stops, mode, fast, closed));
					if (after.isEmpty()) {
						none++;
						continue;
					}
					around++;
					for (int i = 1; i < after.size() - 1; i++) {
						long[] s = after.get(i);
						check(!closed.isClosed(s[0], (int) s[1], (int) s[2], (int) s[3], (int) s[4]),
								mode + (fast ? " fast" : "") + " route " + n + " uses the closed piece " + i + " of " + after.size());
					}
					check(!steps(route(a, b, stops, mode, fast, null)).isEmpty(), "open again");
				}
				System.out.println(mode + (fast ? " fast" : "") + ": " + around + " around, " + none + " without another way, "
						+ sameRoad + " on the road of the start");
				check(around > 10, "too few routes to say anything");
			}
		}
	}

	public static void main(String[] args) throws Exception {
		choice();
		closedRoads();
		File map = args.length > 0 ? new File(args[0], "Routing_test_74_hh_via_block.obf") : null;
		if (map != null && map.isFile()) routes(map);
		else System.out.println("No map, routes not checked");
		System.out.println("RoadClosed OK");
	}
}
