import net.osmand.plus.stm.StmRouter;
import net.osmand.plus.stm.StmRouter.*;

import java.io.FileInputStream;
import java.time.LocalDate;
import java.util.*;

/**
 * No ride that walking replaces: from where the ride before it ended, the ride after it could be reached on foot in time.
 * Starts with the trip of 25 December 2026 that took a bus for 135 m to change métro lines at Snowdon.
 * java -cp CLASSES:kotlin-stdlib.jar PointlessRideTest.java OsmAnd/assets
 */
public class PointlessRideTest {

	static final double WALK = 4.7 / 3.6;
	static int plans, options, bad, examples;

	static StmRouter load(String assets, LocalDate day) throws Exception {
		StmRouter router = new StmRouter(WALK, 120, 20, WALK, WALK, false, 0);
		for (String agency : List.of("STM", "REM", "exo"))
			router.load(new FileInputStream(assets + "/" + agency.toLowerCase() + ".bin"), day, agency);
		return router;
	}

	static String clock(int t) {
		return String.format("%02d:%02d", t / 3600, t % 3600 / 60);
	}

	static String text(StmRouter router, Ride ride) {
		StringBuilder s = new StringBuilder();
		for (Ride r = ride; r != null; r = r.getNext()) s.append(r.getTrip().getPattern().getRef()).append(' ').append(clock(r.getBoard())).append(' ')
				.append(router.getStops()[r.getStart()].getName()).append(" - ").append(clock(r.getArrival())).append(' ')
				.append(router.getStops()[r.getEnd()].getName()).append(" > ");
		return s + clock(ride.getFinish());
	}

	static boolean pointless(StmRouter router, Ride ride) {
		Stop[] stops = router.getStops();
		for (Ride a = ride; a.getNext() != null; a = a.getNext()) {
			Stop from = stops[a.getEnd()];
			for (Ride c = a.getNext().getNext(); c != null; c = c.getNext()) {
				Stop to = stops[c.getStart()];
				if (from.getPoint().distance(to.getPoint()) <= (from.getRail() || to.getRail() ? 450 : 250)
						&& a.getArrival() + router.walk(from.getPoint(), to.getPoint()) + 120 <= c.getBoard()) return true;
			}
		}
		return false;
	}

	/** Rides away, and later boards where the walk from the start is as short. */
	static boolean comesBack(StmRouter router, Point from, Option option) {
		Stop[] stops = router.getStops();
		int first = router.walk(from, stops[option.getRide().getStart()].getPoint());
		for (Ride c = option.getRide().getNext(); c != null; c = c.getNext()) {
			int access = router.walk(from, stops[c.getStart()].getPoint());
			if (access <= first && option.getLeave() + access <= c.getBoard()) return true;
		}
		return false;
	}

	static List<Option> plan(StmRouter router, Point from, Point to, int time) {
		List<Option> found = router.plan(from, to, time, false, false, false);
		plans++;
		for (Option option : found) {
			options++;
			if (!pointless(router, option.getRide()) && !comesBack(router, from, option)) continue;
			bad++;
			if (examples++ < 12) System.out.println("  " + text(router, option.getRide()));
		}
		return found;
	}

	static Point station(StmRouter router, String name) {
		for (Stop stop : router.getStops()) if (stop.getRail() && stop.getName().contains(name)) return stop.getPoint();
		throw new AssertionError("No " + name);
	}

	public static void main(String[] args) throws Exception {
		StmRouter router = load(args[0], LocalDate.of(2026, 12, 25));
		Point villa = station(router, "Villa-Maria");
		for (String from : List.of("douard-Montpetit", "Outremont", "Parc", "Jean-Talon")) for (int time = 12 * 3600; time < 14 * 3600; time += 600) {
			List<Option> found = plan(router, station(router, from), villa, time);
			if (from.startsWith("douard") && time == 45600 && !found.isEmpty()) System.out.println("Snowdon: " + text(router, found.get(0).getRide()));
		}
		System.out.println("By Snowdon: " + bad + " of " + options + " trips with a pointless ride");
		int runs = Integer.parseInt(System.getenv().getOrDefault("RUNS", "10"));
		Random random = new Random(Long.parseLong(System.getenv().getOrDefault("SEED", "1")));
		for (LocalDate day : List.of(LocalDate.of(2026, 12, 25), LocalDate.of(2027, 1, 13))) {
			if (day.getYear() == 2027) router = load(args[0], day);
			Stop[] stops = router.getStops();
			for (int i = 0; i < runs; i++)
				plan(router, stops[random.nextInt(stops.length)].getPoint(), stops[random.nextInt(stops.length)].getPoint(), 6 * 3600 + random.nextInt(17 * 3600));
		}
		System.out.println(plans + " plans, " + options + " trips, " + bad + " with a pointless ride");
		if (bad > 0) throw new AssertionError("Failed: " + bad + " trips with a pointless ride");
		System.out.println("All passed");
	}
}
