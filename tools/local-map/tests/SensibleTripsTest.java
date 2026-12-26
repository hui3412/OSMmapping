import net.osmand.plus.stm.StmRouter;
import net.osmand.plus.stm.StmRouter.*;

import java.io.FileInputStream;
import java.time.LocalDate;
import java.util.*;

/**
 * Plans many trips all over Montréal, at all hours, and looks at every suggestion the way a person would. Prints how many
 * look odd, with examples.
 * java -cp CLASSES:kotlin-stdlib.jar SensibleTripsTest.java OsmAnd/assets
 * RUNS=500 plans more of them for each day, SEED=2 others, SHOW=20 prints more examples. DAYS="2026-12-25 2027-01-13".
 */
public class SensibleTripsTest {

	static final double WALK = 4.7 / 3.6;
	static final int BUFFER = 120, SHOW = Integer.parseInt(System.getenv().getOrDefault("SHOW", "3"));
	static final Map<String, Integer> odd = new TreeMap<>(), oddFirst = new TreeMap<>();
	static StmRouter router;
	static Stop[] stops;
	static int plans, trips, slowestPlan;

	static StmRouter load(String assets, LocalDate day, boolean arriveBy) throws Exception {
		StmRouter router = new StmRouter(WALK, BUFFER, 20, WALK, WALK, arriveBy, 0);
		for (String agency : List.of("STM", "REM", "exo"))
			router.load(new FileInputStream(assets + "/" + agency.toLowerCase() + ".bin"), day, agency);
		return router;
	}

	static String clock(int t) {
		return String.format("%02d:%02d", Math.floorDiv(t, 3600), Math.floorMod(t, 3600) / 60);
	}

	static String text(Option option) {
		StringBuilder s = new StringBuilder(clock(option.getLeave())).append(" walk");
		for (Ride r = option.getRide(); r != null; r = r.getNext()) s.append(" | ").append(r.getTrip().getPattern().getRef()).append(' ')
				.append(r.getTrip().getPattern().getHead()).append(' ').append(clock(r.getBoard())).append(' ').append(stops[r.getStart()].getName())
				.append(" > ").append(clock(r.getArrival())).append(' ').append(stops[r.getEnd()].getName());
		return s + " | there " + clock(option.getRide().getFinish());
	}

	static Point board(Ride r) {
		return stops[r.getStart()].getPoint();
	}

	static Point exit(Ride r) {
		return stops[r.getEnd()].getPoint();
	}

	static double reach(Stop a, Stop b) {
		return a.getRail() || b.getRail() ? 450 : 250;
	}

	static String line(Ride r) {
		return r.getTrip().getPattern().getAgency() + r.getTrip().getPattern().getLine();
	}

	/** Everything about this trip that a person would find strange. */
	static Set<String> strange(Point from, Point to, Option option) {
		Set<String> found = new TreeSet<>();
		List<Ride> rides = new ArrayList<>();
		for (Ride r = option.getRide(); r != null; r = r.getNext()) rides.add(r);
		Ride last = rides.get(rides.size() - 1);
		int firstWalk = router.walk(from, board(rides.get(0))), lastWalk = router.walk(exit(last), to);
		for (int a = 0; a < rides.size(); a++) {
			Ride r = rides.get(a);
			Pattern p = r.getTrip().getPattern();
			// The next ones, seen from where this one ends
			for (int c = a + 2; c < rides.size(); c++) {
				Stop x = stops[r.getEnd()], y = stops[rides.get(c).getStart()];
				// A bus instead of a longer walk is welcome
				if (router.walk(x.getPoint(), y.getPoint()) < 300 && x.getPoint().distance(y.getPoint()) <= reach(x, y) &&
						r.getArrival() + router.walk(x.getPoint(), y.getPoint()) + BUFFER <= rides.get(c).getBoard()) found.add("1 a ride that walking replaces");
			}
			if (a > 0 && router.walk(from, board(r)) <= firstWalk && option.getLeave() + router.walk(from, board(r)) <= r.getBoard())
				found.add("2 comes back to the start");
			if (a < rides.size() - 1 && router.walk(exit(r), to) <= lastWalk && r.getArrival() + router.walk(exit(r), to) <= option.getRide().getFinish())
				found.add("3 was already there");
			for (int c = a + 1; c < rides.size(); c++) {
				Ride s = rides.get(c);
				if (!line(r).equals(line(s))) continue;
				if (r.getTrip().getPattern().getHead().equals(s.getTrip().getPattern().getHead())) found.add("4 gets off and takes the same line on");
				else found.add("5 the same line there and back");
			}
			// Passes a place where the ride after the next, or a later one, starts or goes
			for (int c = a + 1; c < rides.size(); c++) {
				Ride s = rides.get(c);
				for (int i = r.getFrom(); i < r.getTo(); i++) {
					Stop x = stops[p.stop(i)];
					Stop y = stops[s.getEnd()];
					if (x.getPoint().distance(y.getPoint()) < 100) found.add("6 goes past a place and comes back to it");
				}
			}
			// What would be left to walk without this ride
			Point before = a == 0 ? from : exit(rides.get(a - 1)), after = a == rides.size() - 1 ? to : board(rides.get(a + 1));
			double saved = before.distance(after) - before.distance(board(r)) - exit(r).distance(after);
			if (rides.size() > 1 && saved < 100) found.add("7 a ride that saves no walk");
		}
		if (router.walk(from, to) <= option.getDuration()) found.add("8 slower than walking");
		if (rides.size() > 5) found.add("9 more than 5 rides");
		return found;
	}

	static void look(String about, Point from, Point to, List<Option> found) {
		plans++;
		for (int i = 0; i < found.size(); i++) {
			trips++;
			for (String what : strange(from, to, found.get(i))) {
				if (i == 0) oddFirst.merge(what, 1, Integer::sum);
				if (odd.merge(what, 1, Integer::sum) <= SHOW) System.out.println(what + ": " + about + " no. " + (i + 1) + "\n    " + text(found.get(i)));
			}
		}
	}

	/** At the end of the night the bus after it still counts, and nobody is sent out early to wait on the way. */
	static void edges(String assets) throws Exception {
		router = load(assets, LocalDate.of(2026, 12, 27), false);
		stops = router.getStops();
		Point from = new Point(45.58748, -73.54365), to = new Point(45.45778, -73.71278);
		List<Option> found = router.plan(from, to, 8 * 3600 + 480, false, false, false);
		for (Option late : found) if (late != found.get(0) && late.getLeave() >= found.get(0).getLeave() + 600 && late.getRide().getFinish() <= found.get(0).getRide().getFinish()
				&& late.getCost() <= found.get(0).getCost() + 20) throw new AssertionError("Failed: leaves too early: " + text(found.get(0)));
		Random random = new Random(7);
		for (int i = 0; i < 8; i++) {
			Point a = stops[random.nextInt(stops.length)].getPoint(), b = stops[random.nextInt(stops.length)].getPoint();
			look("end of the night", a, b, router.plan(a, b, 23 * 3600 + 1800, false, false, false));
		}
	}

	public static void main(String[] args) throws Exception {
		int runs = Integer.parseInt(System.getenv().getOrDefault("RUNS", "15"));
		Random random = new Random(Long.parseLong(System.getenv().getOrDefault("SEED", "1")));
		for (String text : System.getenv().getOrDefault("DAYS", "2026-12-25 2027-01-13").split(" ")) {
			LocalDate day = LocalDate.parse(text);
			boolean arriveBy = false;
			router = load(args[0], day, arriveBy);
			stops = router.getStops();
			for (int i = 0; i < runs; i++) {
				// Addresses, not stops: up to 300 m from one
				Point[] ends = new Point[2];
				for (int e = 0; e < 2; e++) {
					Point p = stops[random.nextInt(stops.length)].getPoint();
					ends[e] = new Point(p.getLat() + (random.nextDouble() - .5) * .005, p.getLon() + (random.nextDouble() - .5) * .007);
				}
				int time = 5 * 3600 + random.nextInt(19 * 3600);
				boolean fastest = i % 5 == 4;
				look(day + " " + clock(time) + (fastest ? " best of the day" : ""), ends[0], ends[1],
						router.plan(ends[0], ends[1], time, fastest, false, false));
			}
			router.clearPlan();
		}
		edges(args[0]);
		System.out.println(plans + " plans, " + trips + " trips");
		System.out.println("Odd:              " + odd);
		System.out.println("Odd and first:    " + oddFirst);
		for (String never : List.of("1 a ride that walking replaces", "2 comes back to the start"))
			if (odd.containsKey(never)) throw new AssertionError("Failed: " + odd);
		System.out.println("All passed");
	}
}
