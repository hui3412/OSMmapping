import net.osmand.plus.stm.LastRide;
import net.osmand.plus.stm.StmRouter;
import net.osmand.plus.stm.StmRouter.*;
import net.osmand.plus.stm.StmTrips;
import net.osmand.plus.stm.TripCost;

import java.io.FileInputStream;
import java.time.LocalDate;
import java.util.*;

import kotlin.jvm.functions.Function1;
import kotlin.ranges.IntRange;

/**
 * Random trips with the real timetables, on ordinary days and around the days on which a calendar ends or the clock
 * changes. Every ride must exist, every change must be possible, and a second, much simpler search in the other direction
 * must not find anything better without a change. Run with the app's compiled Kotlin classes and kotlin-stdlib on the class path:
 * java -cp CLASSES:kotlin-stdlib.jar TransitFuzzTest.java OsmAnd/assets
 * Another SEED in the environment gives other trips, a higher RUNS more of them.
 */
public class TransitFuzzTest {

	static final double WALK = 4.7 / 3.6;
	static final int DAY = 86400, NEVER = Integer.MAX_VALUE;
	static final Random random = new Random(Long.parseLong(System.getenv().getOrDefault("SEED", "1")));
	static final int RUNS = Integer.parseInt(System.getenv().getOrDefault("RUNS", "3"));
	static final Map<String, Integer> failures = new TreeMap<>();
	static final Map<String, Integer> counts = new TreeMap<>();
	static String assets;
	static String about = "";

	static void count(String name) {
		counts.merge(name, 1, Integer::sum);
	}

	static boolean check(String name, boolean ok, Object detail) {
		if (!ok && failures.merge(name, 1, Integer::sum) <= 4) System.out.println("FAIL  " + name + ": " + about + "\n      " + detail);
		return ok;
	}

	/**
	 * A short ride whose fastest way on turns back is still dropped as a whole, also when it has another good way on. It
	 * must stay rare. SHOW=1 in the environment prints them.
	 */
	static void missed(boolean better, Object detail) {
		count("compared with the best way");
		if (!better) return;
		count("a better way missed");
		if (System.getenv("SHOW") != null) System.out.println("MISSED  " + about + "\n      " + detail);
	}

	static StmRouter load(LocalDate day) throws Exception {
		StmRouter router = router(120, false);
		for (String agency : List.of("STM", "REM", "exo"))
			router.load(new FileInputStream(assets + "/" + agency.toLowerCase() + ".bin"), day, agency);
		return router;
	}

	static StmRouter router(int buffer, boolean arriveBy) {
		return new StmRouter(WALK, buffer, 20, WALK, WALK, arriveBy, 0);
	}

	static String clock(int t) {
		return String.format("%02d:%02d:%02d", Math.floorDiv(t, 3600), Math.floorMod(t, 3600) / 60, Math.floorMod(t, 60));
	}

	static String text(StmRouter router, Ride ride) {
		StringBuilder s = new StringBuilder();
		for (Ride r = ride; r != null; r = r.getNext())
			s.append(r.getTrip().getPattern().getRef()).append(' ').append(r.getTrip().getPattern().getHead()).append(' ').append(clock(r.getBoard()))
				.append(' ').append(router.getStops()[r.getStart()].getName()).append(" - ").append(clock(r.getArrival())).append(' ')
				.append(router.getStops()[r.getEnd()].getName()).append(" > ");
		return s + "there " + (ride == null ? "" : clock(ride.getFinish()));
	}

	static int seconds(Point a, Point b) {
		return (int) Math.ceil(a.distance(b) * 1.25 / WALK);
	}

	/** Real rides, in order, with time for every change. Returns the time at the last stop. */
	static int follow(StmRouter router, Set<Trip> running, Ride ride, int buffer) {
		Stop[] stops = router.getStops();
		String all = text(router, ride);
		for (Ride r = ride; ; r = r.getNext()) {
			Pattern p = r.getTrip().getPattern();
			int[] times = r.getTrip().getTimes();
			check("the trip runs that day", running.contains(r.getTrip()), all);
			check("gets off after getting on", r.getFrom() < r.getTo() && r.getBoard() <= r.getArrival(), all);
			check("may get on and off", p.getPath()[r.getFrom()] >= 0 && p.drop(r.getTo()), all);
			for (int i = 2 * r.getFrom() + 1; i < 2 * r.getTo(); i++) check("stops in order", times[i] <= times[i + 1], all);
			Ride next = r.getNext();
			if (next == null) return r.getArrival();
			check("time to change", r.getArrival() + seconds(stops[r.getEnd()].getPoint(), stops[next.getStart()].getPoint()) + buffer <= next.getBoard(), all);
			check("same arrival for the whole trip", r.getFinish() == next.getFinish(), all);
		}
	}

	/** Forwards through the day: the earliest arrival, and also without any change. Only as good as the rules of the planner. */
	static class Simple {
		final StmRouter router;
		final int buffer;
		final long[] events;
		final int[][] links;
		int direct;
		Ride way;

		Simple(StmRouter router, int buffer) {
			this.router = router;
			this.buffer = buffer;
			int n = 0;
			for (Trip trip : router.getTrips()) n += trip.getPattern().getPath().length - 1;
			events = new long[n];
			n = 0;
			for (int id = 0; id < router.getTrips().size(); id++) {
				int[] times = router.getTrips().get(id).getTimes();
				for (int i = 0; i < times.length / 2 - 1; i++) events[n++] = ((long) times[2 * i + 1] << 32) + ((long) id << 8) + i;
			}
			Arrays.sort(events);
			Stop[] stops = router.getStops();
			links = new int[stops.length][];
			Integer[] sorted = new Integer[stops.length];
			for (int i = 0; i < sorted.length; i++) sorted[i] = i;
			Arrays.sort(sorted, Comparator.comparingDouble(i -> stops[i].getPoint().getLat()));
			List<List<Integer>> near = new ArrayList<>();
			for (Stop ignored : stops) near.add(new ArrayList<>());
			for (int i = 0; i < sorted.length; i++) for (int j = i; j < sorted.length; j++) {
				Stop a = stops[sorted[i]], b = stops[sorted[j]];
				if (b.getPoint().getLat() - a.getPoint().getLat() > 0.0041) break;
				if (a.getPoint().distance(b.getPoint()) > (a.getRail() || b.getRail() ? 450 : 250)) continue;
				near.get(sorted[i]).add(sorted[j]);
				if (i != j) near.get(sorted[j]).add(sorted[i]);
			}
			for (int i = 0; i < links.length; i++) links[i] = near.get(i).stream().mapToInt(k -> k).toArray();
		}

		int earliest(Point from, Point to, int time) {
			Stop[] stops = router.getStops();
			int[] ready = new int[stops.length], first = new int[stops.length], exit = new int[stops.length];
			Object[] came = new Object[stops.length];
			for (int i = 0; i < stops.length; i++) {
				int access = seconds(from, stops[i].getPoint());
				ready[i] = first[i] = access <= 900 ? time + access : NEVER;
				exit[i] = seconds(stops[i].getPoint(), to);
			}
			int[] on = new int[router.getTrips().size()], start = new int[on.length];
			Arrays.fill(on, -1);
			Arrays.fill(start, -1);
			Object[] before = new Object[on.length];
			int best = NEVER;
			direct = NEVER;
			Object[] last = null;
			int at = Arrays.binarySearch(events, (long) time << 32);
			for (int k = at < 0 ? -at - 1 : at; k < events.length; k++) {
				int dep = (int) (events[k] >> 32), id = (int) (events[k] >> 8 & 0xffffff), i = (int) (events[k] & 255);
				if (dep >= best && dep >= direct || dep > time + 5 * 3600) break;
				Pattern p = router.getTrips().get(id).getPattern();
				int stop = p.stop(i);
				if (p.getPath()[i] >= 0) {
					if (on[id] < 0 && ready[stop] <= dep) {
						on[id] = i;
						before[id] = came[stop];
					}
					if (start[id] < 0 && first[stop] <= dep) start[id] = i;
				}
				if (on[id] < 0 || !p.drop(i + 1)) continue;
				int arrival = router.getTrips().get(id).getTimes()[2 * i + 2], target = p.stop(i + 1);
				Object[] now = {id, on[id], i + 1, before[id]};
				if (exit[target] <= 900) {
					if (arrival + exit[target] < best) {
						best = arrival + exit[target];
						last = now;
					}
					if (start[id] >= 0) direct = Math.min(direct, arrival + exit[target]);
				}
				for (int link : links[target]) {
					int t = arrival + seconds(stops[target].getPoint(), stops[link].getPoint()) + buffer;
					if (t < ready[link]) {
						ready[link] = t;
						came[link] = now;
					}
				}
			}
			way = null;
			for (Object[] x = last; x != null; x = (Object[]) x[3])
				way = new Ride(router.getTrips().get((int) x[0]), (int) x[1], (int) x[2], way, best);
			return best;
		}
	}

	static Point place(StmRouter router, double reach) {
		Stop[] stops = router.getStops();
		Point p = stops[random.nextInt(stops.length)].getPoint();
		return new Point(p.getLat() + random.nextGaussian() * reach / 111200, p.getLon() + random.nextGaussian() * reach / 78000);
	}

	static Point near(StmRouter router, Point from, double most) {
		while (true) {
			Point p = place(router, 200);
			if (p.distance(from) < most) return p;
		}
	}

	/** What this trip costs besides the time it arrives: its rides and walks, see TripCost. */
	static int trouble(StmRouter router, Point from, Point to, Ride ride) {
		Stop[] stops = router.getStops();
		TripCost cost = TripCost.Companion.getNORMAL();
		int sum = cost.walk(seconds(from, stops[ride.getStart()].getPoint()));
		for (Ride r = ride; r != null; r = r.getNext())
			sum += cost.ride(seconds(stops[r.getEnd()].getPoint(), r.getNext() == null ? to : stops[r.getNext().getStart()].getPoint()));
		return sum;
	}

	static void plans(StmRouter loaded, LocalDate day) {
		Set<Trip> running = Collections.newSetFromMap(new IdentityHashMap<>());
		running.addAll(loaded.getTrips());
		int buffer = new int[] {0, 60, 120, 300}[random.nextInt(4)];
		Simple simple = new Simple(loaded, buffer);
		StmRouter router = router(buffer, false), late = router(buffer, true);
		router.share(loaded);
		late.share(loaded);
		for (int run = 0; run < RUNS; run++) {
			Point from = place(loaded, 200), to = near(loaded, from, run % 2 == 0 ? 5000 : 15000);
			int time = random.nextInt(4) == 0 ? new int[] {0, 1800, 82800, 86000}[random.nextInt(4)] : random.nextInt(DAY);
			about = day + " " + clock(time) + ", " + buffer + " s to change, " + from + " to " + to;
			int best = simple.earliest(from, to, time);
			List<Option> options = router.plan(from, to, time, false, false, false);
			count("plans");
			for (Option option : options) {
				Ride ride = option.getRide();
				int arrival = follow(router, running, ride, buffer);
				Ride end = ride;
				while (end.getNext() != null) end = end.getNext();
				check("leaves in time for the first ride", option.getLeave() >= time &&
						option.getLeave() + seconds(from, router.getStops()[ride.getStart()].getPoint()) <= ride.getBoard(), text(router, ride));
				check("arrives when it says", arrival + seconds(router.getStops()[end.getEnd()].getPoint(), to) == ride.getFinish(), text(router, ride));
			}
			// The first one may arrive some minutes later than another when it has fewer changes
			Option fastest = options.stream().min(Comparator.comparingInt((Option o) -> o.getRide().getFinish()).thenComparingInt(o -> -o.getLeave())).orElse(null);
			int found = fastest == null ? NEVER : fastest.getRide().getFinish();
			if (fastest != null) check("the first one is hardly slower", options.get(0).getRide().getFinish() <= found + 180 * 6, text(router, options.get(0).getRide()));
			String got = (fastest == null ? "nothing" : text(router, fastest.getRide())) + "\n      instead of " + (simple.way == null ? "-" : text(router, simple.way));
			// The planner only leaves on this day
			if (simple.way != null && simple.way.getBoard() < DAY) {
				// Trips that take longer than walking are left out
				int cost = options.stream().mapToInt(Option::getCost).min().orElse(NEVER);
				int leave = simple.way.getBoard() - seconds(from, router.getStops()[simple.way.getStart()].getPoint());
				if (best - leave < seconds(from, to)) missed(cost > best + trouble(router, from, to, simple.way) + 60, got);
			}
			check("not better than possible", found >= best || best == NEVER, got);

			if (random.nextInt(3) == 0) vehicles(loaded, running, from, to, time, buffer);
			if (random.nextInt(3) != 0) continue;
			List<Option> onTime = late.plan(from, to, time, false, false, false);
			for (Option option : onTime) {
				follow(late, running, option.getRide(), buffer);
				check("on time", option.getRide().getFinish() <= time, text(late, option.getRide()));
			}
			if (!options.isEmpty() && found < DAY) {
				List<Option> same = late.plan(from, to, found, false, false, false);
				check("arriving when the other one does is as good", same.stream().anyMatch(o -> o.getCost() - o.getLeave() <= fastest.getCost() - fastest.getLeave()), got);
			}
		}
	}

	/** A bike or car to the first stop, from the last one, or both, with time to park. */
	static void vehicles(StmRouter loaded, Set<Trip> running, Point from, Point to, int time, int buffer) {
		boolean start = random.nextBoolean(), end = !start || random.nextBoolean(), arriveBy = random.nextBoolean(), fastest = !arriveBy && random.nextBoolean();
		double there = start ? 5.5 : WALK, on = end ? 5.5 : WALK;
		StmRouter router = new StmRouter(WALK, buffer, 20, there, on, arriveBy, 180);
		router.share(loaded);
		about += start ? ", vehicle at the start" : "";
		about += end ? ", vehicle at the end" : "";
		for (Option option : router.plan(from, to, time, fastest, start, end)) {
			count("with a vehicle");
			Ride ride = option.getRide(), last = ride;
			while (last.getNext() != null) last = last.getNext();
			int arrival = follow(router, running, ride, buffer);
			int access = (int) Math.ceil(from.distance(router.getStops()[ride.getStart()].getPoint()) * 1.25 / there) + (start ? 180 : 0);
			int exit = (int) Math.ceil(router.getStops()[last.getEnd()].getPoint().distance(to) * 1.25 / on) + (end ? 180 : 0);
			check("time to get there and park", option.getLeave() + access <= ride.getBoard() && access <= 1680 && exit <= 1680, text(router, ride));
			check("arrives when it says", arrival + exit == ride.getFinish(), text(router, ride));
			check("at the time asked for", arriveBy ? ride.getFinish() <= time : fastest || option.getLeave() >= time, text(router, ride));
		}
	}

	/** On foot only. What else can be asked for is left out: Java does not know the defaults of Kotlin. */
	static StmTrips trips(List<Point> points, int buffer, Function1<Integer, StmRouter> load) {
		for (var constructor : StmTrips.class.getConstructors()) {
			Class<?>[] types = constructor.getParameterTypes();
			if (types[types.length - 1] != Function1.class) continue;
			Object[] values = Arrays.copyOf(new Object[] {points, WALK, buffer, WALK, WALK, false, false, 0, new IntRange(0, NEVER)}, types.length);
			values[types.length - 1] = load;
			try {
				return (StmTrips) constructor.newInstance(values);
			} catch (ReflectiveOperationException e) {
				throw new AssertionError(e);
			}
		}
		throw new AssertionError("StmTrips is made in another way now");
	}

	/** Trips with stops on the way, from one day into the next. */
	static void stops(StmRouter first, StmRouter second, LocalDate day) {
		List<Set<Trip>> running = new ArrayList<>();
		for (StmRouter router : List.of(first, second)) {
			running.add(Collections.newSetFromMap(new IdentityHashMap<>()));
			running.get(running.size() - 1).addAll(router.getTrips());
		}
		int buffer = 120;
		Simple today = new Simple(first, buffer), tomorrow = new Simple(second, buffer);
		for (int run = 0; run < Math.max(1, RUNS / 5); run++) {
			int n = 2 + random.nextInt(3);
			List<Point> points = new ArrayList<>(List.of(place(first, 200)));
			while (points.size() < n) points.add(near(first, points.get(0), 9000));
			StmTrips trips = trips(points, buffer, d -> {
				if (d < 0 || d > 1) throw new IllegalArgumentException();
				return d == 0 ? first : second;
			});
			int[] order = new int[n - 1], stays = new int[n];
			for (int i = 1; i < n; i++) order[i - 1] = i;
			for (int i = 1; i < n - 1; i++) stays[i] = random.nextInt(5) * 1800;
			for (int k = 0; k < 6; k++) {
				int time = k < 3 ? 77000 + random.nextInt(24000) : random.nextInt(DAY);
				about = day + " " + clock(time) + ", stays " + Arrays.toString(stays) + ", " + points;
				count("trips with stops");
				List<StmTrips.Step> trip = trips.trip(order, stays, time);
				if (trip != null) {
					verify(trips, running, trip, points, stays, time);
					Integer latest = trips.latestStart(order, stays, trip.get(trip.size() - 1).getArrive());
					check("the latest start is not before this one", latest != null && latest >= trip.get(0).getLeave(), latest);
				}
				Integer leave = trips.latestStart(order, stays, time);
				if (leave != null && leave >= 0) {
					List<StmTrips.Step> back = trips.trip(order, stays, leave);
					if (check("a latest start leads there", back != null, clock(leave))) {
						verify(trips, running, back, points, stays, leave);
						check("arrives by then", back.get(back.size() - 1).getArrive() <= time, clock(leave) + " " + clock(back.get(back.size() - 1).getArrive()));
					}
					List<StmTrips.Step> after = trips.trip(order, stays, leave + 1);
					check("no later start is on time", after == null || after.get(after.size() - 1).getArrive() > time, clock(leave));
				}
				// One leg against the simple search on the right day
				StmTrips.Step step = trips.forward(0, 1, false, time);
				boolean next = time >= DAY;
				Simple simple = next ? tomorrow : today;
				int best = simple.earliest(points.get(0), points.get(1), next ? time - DAY : time);
				if (simple.way != null && simple.way.getBoard() < DAY) {
					best += next ? DAY : 0;
					missed(step == null || step.getArrive() > best + trouble(simple.router, points.get(0), points.get(1), simple.way), (step == null ? "nothing" : clock(step.getArrive()) + " " + text(simple.router, step.getRide())) +
							"\n      instead of " + text(simple.router, simple.way));
				}
			}
			for (List<StmTrips.Step> trip : trips.leaving(order, stays, 75000, 5, 100_800)) verify(trips, running, trip, points, stays, 75000);
			for (List<StmTrips.Step> trip : trips.arriving(order, stays, 5000 + random.nextInt(80000), 5)) verify(trips, running, trip, points, stays, trip.get(0).getLeave());
		}
	}

	static void verify(StmTrips trips, List<Set<Trip>> running, List<StmTrips.Step> trip, List<Point> points, int[] stays, int time) {
		int from = 0, free = time;
		for (StmTrips.Step step : trip) {
			String what = clock(step.getLeave()) + " - " + clock(step.getArrive()) + ", free at " + clock(free);
			check("leaves after the stay", step.getFrom() == from && step.getLeave() >= free, what);
			if (step.getRide() == null) {
				check("walk", step.getArrive() == step.getLeave() + seconds(points.get(from), points.get(step.getTo())), what);
			} else {
				StmRouter router = trips.router(step.getDay());
				int shift = step.getDay() * DAY;
				Ride ride = step.getRide();
				int arrival = follow(router, running.get(step.getDay()), ride, 120);
				Ride end = ride;
				while (end.getNext() != null) end = end.getNext();
				check("reaches the first ride", step.getLeave() + seconds(points.get(from), router.getStops()[ride.getStart()].getPoint()) <= ride.getBoard() + shift, what);
				check("arrives when it says", arrival + shift + seconds(router.getStops()[end.getEnd()].getPoint(), points.get(step.getTo())) == step.getArrive(), what);
			}
			free = step.getArrive() + stays[step.getTo()];
			from = step.getTo();
		}
	}

	/** "Last 24 tonight" against a plain look at all departures, and the same whether asked before or after midnight. */
	static void lastRides(StmRouter first, StmRouter second, LocalDate day) {
		Map<String, List<Trip>> tomorrow = new HashMap<>();
		for (Trip trip : second.getTrips()) if (trip.getTimes()[0] < 14400) tomorrow.computeIfAbsent(key(second, trip, 0), k -> new ArrayList<>()).add(trip);
		var now = day.atTime(18, 0);
		for (int run = 0, asked = 0; run < 20000 && asked < 50 * RUNS; run++) {
			Trip trip = first.getTrips().get(random.nextInt(first.getTrips().size()));
			Pattern p = trip.getPattern();
			int from = random.nextInt(p.getPath().length - 1), to = from + 1 + random.nextInt(p.getPath().length - from - 1);
			Ride ride = new Ride(trip, from, to, null, 0);
			if (p.getPath()[from] < 0 || !p.drop(to) || ride.getBoard() < 18 * 3600 || ride.getBoard() >= DAY + 4 * 3600 || p.stop(from) == p.stop(to)) continue;
			asked++;
			count("last rides");
			about = day + " " + text(first, ride);
			LastRide found = LastRide.Companion.find(first, ride, day, now);
			int next = NEVER;
			for (Trip other : first.getTrips()) {
				Pattern q = other.getPattern();
				if (other == trip || !q.getAgency().equals(p.getAgency()) || !p.getAgency().equals("REM") && !q.getLine().equals(p.getLine())) continue;
				if (other.getTimes()[other.getTimes().length - 1] <= ride.getBoard()) continue;
				for (int i = 0; i < q.getPath().length - 1; i++) {
					int time = other.getTimes()[2 * i + 1];
					if (q.getPath()[i] < 0 || q.stop(i) != ride.getStart() || time <= ride.getBoard()) continue;
					for (int j = i + 1; j < q.getPath().length; j++) if (q.drop(j) && q.stop(j) == ride.getEnd()) next = Math.min(next, time);
				}
			}
			String said = found == null ? "nothing said" : found.getText();
			check("warns before a long gap only", (found != null) == (next - ride.getBoard() >= 5400), said + ", next " + clock(next));
			if (found != null) check("the last one", found.getLast() == (next >= DAY + 4 * 3600), said + ", next " + clock(next));
			if (ride.getBoard() < DAY || trip.getTimes()[0] < 18 * 3600) continue;
			for (Trip same : tomorrow.getOrDefault(key(first, trip, DAY), List.of())) {
				LastRide after = LastRide.Companion.find(second, new Ride(same, from, to, null, 0), day.plusDays(1), day.plusDays(1).atTime(0, 5));
				count("last rides after midnight");
				check("the same after midnight", said.equals(after == null ? "nothing said" : after.getText()), said + " / " + (after == null ? "" : after.getText()));
			}
		}
	}

	static String key(StmRouter router, Trip trip, int shift) {
		StringBuilder s = new StringBuilder(trip.getPattern().getRef() + trip.getPattern().getHead());
		for (int i = 0; i < trip.getPattern().getPath().length; i++) s.append(',').append(trip.getPattern().stop(i)).append('@').append(trip.getTimes()[2 * i + 1] - shift);
		return s.toString();
	}

	public static void main(String[] args) throws Exception {
		assets = args[0];
		long begun = System.nanoTime();
		String days = System.getenv().getOrDefault("DAYS", "2026-12-31 2027-01-03 2027-03-13 2027-03-14 2027-03-21");
		StmRouter next = null;
		LocalDate loaded = null;
		for (String text : days.split(" ")) {
			LocalDate day = LocalDate.parse(text);
			StmRouter first = day.equals(loaded) ? next : load(day);
			next = null;
			plans(first, day);
			next = load(day.plusDays(1));
			loaded = day.plusDays(1);
			stops(first, next, day);
			lastRides(first, next, day);
			first = null;
			System.out.println(day + " done after " + (System.nanoTime() - begun) / 1000000000 + " s, " +
					((Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) >> 20) + " MB");
		}
		System.out.println(counts);
		check("hardly ever misses a better way", counts.getOrDefault("a better way missed", 0) <= counts.get("compared with the best way") / 20, counts);
		if (!failures.isEmpty()) throw new AssertionError("Failed: " + failures);
		System.out.println("All passed");
	}
}
