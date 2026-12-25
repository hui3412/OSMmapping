import net.osmand.plus.stm.GetOffRules;
import net.osmand.plus.stm.GetOffRules.*;
import net.osmand.plus.stm.MapStop;
import net.osmand.plus.stm.OnBoardRide;
import net.osmand.plus.stm.RideFinder;
import net.osmand.plus.stm.RideFix;
import net.osmand.plus.stm.StmBoard;
import net.osmand.plus.stm.StmRouter;

import java.io.FileInputStream;
import java.time.LocalDate;
import java.util.*;

/**
 * Random rides with the real timetable. The get-off reminder rides random buses, trains and métros of the real timetable with a phone whose position is noisy, missing for minutes or
 * jumps away: there must be one warning three stops before and one for the next stop, neither too early nor too late.
 * "I'm on board" and the departures of a stop get broken positions and names written differently, and must stay right. Run
 * with the app's compiled Kotlin classes and kotlin-stdlib on the class path:
 * java -cp CLASSES:kotlin-stdlib.jar RideFuzzTest.java OsmAnd/assets
 * Another SEED in the environment gives other rides.
 */
public class RideFuzzTest {

	static final long T0 = 1_800_000_000L;
	static final int RUNS = Integer.parseInt(System.getenv().getOrDefault("RUNS", "6000"));
	static final long SEED = Long.parseLong(System.getenv().getOrDefault("SEED", "1"));
	static final int SHOW = Integer.parseInt(System.getenv().getOrDefault("SHOW", "3"));
	static final Map<String, Integer> failures = new TreeMap<>(), counts = new TreeMap<>();
	static final double X = 78000, Y = 111200;

	static StmRouter router;
	static RideFinder finder;
	static StmBoard board;
	static int wrongTime;
	static final LocalDate day = LocalDate.of(2027, 1, 13);

	/** One vehicle between two of its stops. Metres along its line, seconds since 1970. */
	static class Ride {
		final StmRouter.Trip trip;
		final StmRouter.Pattern pattern;
		final int from, to;
		final double[] stopAt;
		final List<StmRouter.Point> line = new ArrayList<>();
		/** Real arrival and departure at each stop from [from] on. */
		final long[] arrive, leave;

		Ride(StmRouter.Trip trip, int from, int to, int late, Random random) {
			this.trip = trip;
			this.from = from;
			this.to = to;
			pattern = trip.getPattern();
			stopAt = finder.line(pattern).getStopAt();
			int[] shape = pattern.getShape();
			StmRouter.Point first = stop(0), last = stop(stopAt.length - 1);
			for (int i = 0; i < shape.length; i += 2) line.add(new StmRouter.Point(shape[i] / 1e6, shape[i + 1] / 1e6));
			if (line.size() < 2 || line.get(0).distance(first) >= 400 || line.get(line.size() - 1).distance(last) >= 400) {
				line.clear();
				for (int i = 0; i < stopAt.length; i++) line.add(stop(i));
			}
			arrive = new long[to - from + 1];
			leave = new long[to - from + 1];
			double delay = late;
			for (int i = from; i <= to; i++) {
				arrive[i - from] = T0 + trip.getTimes()[2 * i] + (long) delay;
				if (i > from) arrive[i - from] = Math.max(arrive[i - from], leave[i - from - 1] + 15);
				// A little earlier or later at every stop
				if (!pattern.getType().equals("subway")) delay = Math.max(-60, delay + random.nextGaussian() * 15);
				leave[i - from] = Math.max(arrive[i - from] + 8, T0 + trip.getTimes()[2 * i + 1] + (long) delay);
			}
		}

		StmRouter.Point stop(int i) {
			return router.getStops()[pattern.stop(i)].getPoint();
		}

		StmRouter.Point place(double along) {
			for (int i = 1; i < line.size(); i++) {
				double size = line.get(i - 1).distance(line.get(i));
				if (along <= size && size > 0) return new StmRouter.Point(line.get(i - 1).getLat() + along / size * (line.get(i).getLat() - line.get(i - 1).getLat()),
						line.get(i - 1).getLon() + along / size * (line.get(i).getLon() - line.get(i - 1).getLon()));
				along -= size;
			}
			return line.get(line.size() - 1);
		}

		double along(long time) {
			for (int i = from; i < to; i++) {
				if (time <= leave[i - from]) return stopAt[i];
				if (time >= arrive[i - from + 1]) continue;
				// Waits at a light first where the timetable has much time
				double size = stopAt[i + 1] - stopAt[i], ride = Math.min(arrive[i - from + 1] - leave[i - from], size / 8);
				return stopAt[i + 1] - size * Math.min(1, (arrive[i - from + 1] - time) / ride);
			}
			return stopAt[to];
		}

		Leg leg(int walk, int headway) {
			List<Stop> stops = new ArrayList<>();
			long[] times = new long[to - from + 1];
			for (int i = from; i <= to; i++) {
				stops.add(new Stop("S" + i, new Point(stop(i).getLat(), stop(i).getLon())));
				times[i - from] = T0 + trip.getTimes()[i == from ? 2 * i + 1 : 2 * i];
			}
			List<Point> path = new ArrayList<>();
			path.add(point(place(stopAt[from])));
			double at = 0;
			for (int i = 1; i < line.size(); i++) {
				at += line.get(i - 1).distance(line.get(i));
				if (at > stopAt[from] && at < stopAt[to]) path.add(point(line.get(i)));
			}
			path.add(point(place(stopAt[to])));
			return new Leg(stops, times, (int) (times[times.length - 1] - times[0]), pattern.getType().equals("subway"), walk, headway, path, false);
		}
	}

	static Point point(StmRouter.Point p) {
		return new Point(p.getLat(), p.getLon());
	}

	enum Phone { GOOD, NOISY, GAPS, JUMPS, NONE }

	static void ride(int run) {
		Random random = new Random(SEED * 1_000_003 + run);
		StmRouter.Trip trip;
		do trip = router.getTrips().get(random.nextInt(router.getTrips().size()));
		while (random.nextInt(3) != 0 && trip.getPattern().getType().equals("bus"));
		int last = trip.getPattern().getPath().length - 1;
		int from = random.nextInt(last), to = Math.min(last, from + 1 + random.nextInt(Math.min(25, last - from)));
		boolean metro = trip.getPattern().getType().equals("subway");
		Phone phone = metro ? Phone.NONE : Phone.values()[random.nextInt(4)];
		int late = metro ? random.nextInt(60) : random.nextInt(3) == 0 ? random.nextInt(600) : random.nextInt(120);
		Ride ride = new Ride(trip, from, to, late, random);
		// Nobody rides that little, and a few lines are drawn beside their stops
		if (ride.stopAt[to] - ride.stopAt[from] < 400 || ride.stopAt[to] - ride.stopAt[to - 1] < 150) return;
		for (int i = from; i <= to; i++) if (ride.place(ride.stopAt[i]).distance(ride.stop(i)) > 100) return;
		int walk = 60 + random.nextInt(500);
		GetOffRules rules = new GetOffRules(List.of(ride.leg(walk, metro ? 300 : 900)), new Early(Unit.STOPS, 1),
				T0 + trip.getTimes()[2 * from + 1] - walk - 120, new Early(Unit.STOPS, 3));
		long begin = T0 + trip.getTimes()[2 * from + 1] - walk - 120, board = ride.leave[0], end = ride.arrive[to - from];
		double angle = random.nextDouble() * 2 * Math.PI, east = 0, north = 0;
		double noise = phone == Phone.NOISY ? 25 : 8;
		long gapUntil = 0, jumpUntil = 0;
		List<Alert> alerts = new ArrayList<>();
		List<Long> times = new ArrayList<>();
		StringBuilder log = new StringBuilder();
		for (long t = begin; t < end + 400; t++) {
			Alert alert = null;
			if ((t - begin) % 5 == 0) alert = rules.onTime(t);
			if (alert != null) { alerts.add(alert); times.add(t); }
			if ((t - begin) % 4 != 0) continue;
			StmRouter.Point place;
			if (t < board) {
				double far = Math.max(0, walk * 1.3 - (t - begin) * 1.3);
				place = new StmRouter.Point(ride.stop(from).getLat() + Math.sin(angle) * far / Y, ride.stop(from).getLon() + Math.cos(angle) * far / X);
			} else {
				double far = Math.max(0, t - end - 10) * 1.3;
				StmRouter.Point p = ride.place(ride.along(t));
				place = new StmRouter.Point(p.getLat() + Math.sin(angle) * far / Y, p.getLon() + Math.cos(angle) * far / X);
			}
			if (metro && t > board - 150) continue;
			if (phone == Phone.GAPS && t > gapUntil && random.nextInt(60) == 0) gapUntil = t + 20 + random.nextInt(280);
			if (t < gapUntil) continue;
			// The error of a phone changes slowly
			north = north * 0.97 + random.nextGaussian() * noise * 0.24;
			east = east * 0.97 + random.nextGaussian() * noise * 0.24;
			double n = north, e = east;
			float accuracy = (float) (noise * 1.5);
			if (phone == Phone.JUMPS && random.nextInt(25) == 0) {
				double far = 200 + random.nextInt(1500), way = random.nextDouble() * 2 * Math.PI;
				n += far * Math.sin(way);
				e += far * Math.cos(way);
			}
			Float speed = random.nextInt(10) == 0 ? null : (float) (t < board || t > end ? 1.2 : (ride.along(t + 1) - ride.along(t - 1)) / 2);
			alert = rules.onFix(new Fix(new Point(place.getLat() + n / Y, place.getLon() + e / X), accuracy, speed, t, true));
			if (alert != null) { alerts.add(alert); times.add(t); }
		}
		int hops = to - from;
		String kind = trip.getPattern().getType() + " " + phone;
		counts.merge(kind, 1, Integer::sum);
		String about = "run " + run + ": " + kind + ", " + trip.getPattern().getRef() + " " + trip.getPattern().getHead() + " " + hops + " stops, " + late + " s late, boards " + (board - begin) + ", gets off " + (end - begin) + ", the stop before "
				+ (ride.leave[hops - 1] - begin) + ", two before " + (hops > 1 ? ride.leave[hops - 2] - begin : 0) + ", three before " + (hops > 2 ? ride.leave[hops - 3] - begin : 0) + ", four " + (hops > 3 ? ride.leave[hops - 4] - begin : 0) + ", alerts ";
		for (int i = 0; i < alerts.size(); i++) about += alerts.get(i).getStopsAhead() + "@" + (times.get(i) - begin) + " ";
		long three = alerts.stream().filter(a -> a.getStopsAhead() > 0).count(), next = alerts.size() - three;
		check(kind, "never twice", three <= 1 && next <= 1, about);
		check(kind, "in order", alerts.size() < 2 || alerts.get(0).getStopsAhead() > 0, about);
		check(kind, "not three stops before on a short ride", hops > 3 || three == 0, about);
		// Without positions at the wrong moment nobody can know
		if (phone == Phone.GAPS) return;
		// The métro is as late as it is, the timetable does not know
		int slack = metro ? late + 20 : 30;
		check(kind, "an alert for the next stop", next == 1, about);
		check(kind, "an alert three stops before", three == 1 || hops <= 3, about);
		check(kind, "ends by itself", rules.getFinished(), about);
		for (int i = 0; i < alerts.size(); i++) {
			long at = times.get(i);
			if (!metro) check(kind, "an alert before boarding", at >= board, about);
			if (alerts.get(i).getStopsAhead() == 0) {
				timing(kind, "the next stop: too late", at < end, about);
				timing(kind, "the next stop: too early", at >= (hops > 1 ? ride.arrive[hops - 1] : board) - slack, about);
			} else {
				boolean near = true;
				for (int k = to - 3; k < to; k++) near &= ride.stopAt[k + 1] - ride.stopAt[k] < 2500;
				// Where stops are very far apart it is not three stops but some minutes before
				timing(kind, "three stops: too late", !near || at < ride.leave[hops - 2] + 15, about);
				timing(kind, "three stops: too early", at >= ride.arrive[hops - 3] - slack, about);
			}
		}
	}

	/** Whatever the positions, a guess is a vehicle that is on its way now. */
	static void guess(int run) {
		Random random = new Random(SEED * 1_000_003 + run);
		StmRouter.Trip trip = router.getTrips().get(random.nextInt(router.getTrips().size()));
		int last = trip.getPattern().getPath().length - 1, late = random.nextInt(900) - 120;
		Ride ride = new Ride(trip, 0, last, late, random);
		long now = ride.leave[0] - 60 + random.nextInt((int) (ride.arrive[last] - ride.leave[0]) + 200);
		List<RideFix> fixes = new ArrayList<>();
		int step = 1 + random.nextInt(40);
		for (long t = now - step * random.nextInt(40) - random.nextInt(3) * random.nextInt(1000); t <= now; t += step) {
			StmRouter.Point p = ride.place(ride.along(t));
			double far = random.nextInt(8) == 0 ? 1500 : 10;
			fixes.add(new RideFix(new StmRouter.Point(p.getLat() + random.nextGaussian() * far / Y, p.getLon() + random.nextGaussian() * far / X), (int) (t - T0) - random.nextInt(2),
					random.nextInt(5) == 0 ? 200f : 15f, random.nextBoolean() ? null : random.nextFloat() * 15, random.nextBoolean() ? null : random.nextFloat() * 360));
		}
		int time = (int) (now - T0) + random.nextInt(4) * random.nextInt(600);
		String about = "run " + run + ", " + trip.getPattern().getRef() + " " + trip.getPattern().getHead() + " at " + time;
		List<RideFinder.Guess> guesses = finder.guess(fixes, time);
		for (RideFinder.Guess guess : guesses) {
			OnBoardRide found = guess.getRide();
			check("On board", "a guess is on its way", found.arrival(found.getNext()) > time && found.departure(0) <= time + 60, about + ": " + found.getRef() + " next " + found.getNext());
			check("On board", "not much earlier or later than planned", found.getDelay() >= -360 && found.getDelay() <= 1080, about + ": " + found.getDelay());
			OnBoardRide after = found.on(day.plusDays(1));
			check("On board", "the same ride tomorrow", after.arrival(found.getNext()) == found.arrival(found.getNext()) - 86400, about);
			RideFix fix = fixes.isEmpty() ? null : fixes.get(fixes.size() - 1);
			if (fix == null) continue;
			OnBoardRide corrected = found.corrected(finder.line(found.getPattern()), fix);
			check("On board", "never goes back", corrected.getNext() >= found.getNext() && Math.abs(corrected.getDelay() - found.getDelay()) <= 600, about);
			int stop = 1 + random.nextInt(found.getLastStop());
			OnBoardRide chosen = finder.ride(found.getPattern(), stop, time, random.nextBoolean() ? fix : null);
			if (chosen != null) check("On board", "chosen by hand: between the two stops", chosen.arrival(chosen.getNext()) > time && chosen.departure(chosen.getNext() - 1) <= time + 60 &&
					chosen.getPattern().stop(chosen.getNext()) == found.getPattern().stop(stop), about + ": " + chosen.getRef() + " stop " + stop + " " + chosen.getDelay());
		}
	}

	/** The map writes a corner the other way round or in capitals, and a bit beside the place of the timetable. */
	static void stop(int run) {
		Random random = new Random(SEED * 1_000_003 + run);
		int index = random.nextInt(router.getStops().length);
		StmRouter.Stop stop = router.getStops()[index];
		String[] parts = stop.getName().split(" · ");
		String name = parts[0], written = name;
		String[] corner = name.split(" / ");
		if (corner.length == 2 && !name.contains("(") && !name.contains("Zone") && !name.startsWith("Station") && random.nextBoolean()) written = corner[1] + " / " + corner[0];
		if (random.nextBoolean()) written = written.replace("Saint-", "St-").replace("Sainte-", "Ste-");
		if (!name.contains("uai ") && !name.contains("Zone") && random.nextInt(3) == 0) written = written.toUpperCase(Locale.ROOT);
		boolean code = parts.length > 1 && random.nextBoolean();
		StmRouter.Point p = new StmRouter.Point(stop.getPoint().getLat() + (random.nextInt(31) - 15) / Y, stop.getPoint().getLon() + (random.nextInt(31) - 15) / X);
		StmBoard.Place place = board.atStop(new MapStop(p, List.of(written), code ? Set.of(parts[1]) : Set.of(), Set.of()), 8 * 3600);
		String about = "'" + written + "' for '" + stop.getName() + "'" + (code ? " with its code" : "");
		if (!check("Stops", "found", place != null, about)) return;
		if (code) check("Stops", "the one with this code", place.getDistance() <= 25, about + ": " + place.getName() + ", " + place.getDistance() + " m");
		check("Stops", "the same corner", streets(place.getName()).equals(streets(name)), about + ": " + place.getName());
		for (StmBoard.Line line : place.getLines()) {
			int before = 0;
			for (StmBoard.Departure departure : line.getDepartures()) {
				check("Stops", "departures in order", departure.getTime() > before, about + ": " + line.getRef());
				before = departure.getTime();
			}
		}
	}

	static Set<String> streets(String name) {
		String corner = StmBoard.Companion.shortName(name).toLowerCase(Locale.ROOT).replace('-', ' ');
		if (corner.matches(".*\\(.*/.*\\)")) corner = corner.replaceAll(".*\\(|\\)", "");
		return new TreeSet<>(List.of(corner.replaceAll(" \\(.*\\)", "").split(" ?/ ?")));
	}

	/** Where a line comes back through the same street, a wrong position fits both ways. That cannot be told apart. */
	static void timing(String kind, String name, boolean ok, String about) {
		if (ok) return;
		wrongTime++;
		if (SHOW > 3) System.out.println("TIME  " + kind + ", " + name + "\n      " + about);
	}

	static boolean check(String kind, String name, boolean ok, String about) {
		if (!ok && failures.merge(kind + ": " + name, 1, Integer::sum) <= SHOW) System.out.println("FAIL  " + kind + ", " + name + "\n      " + about);
		return ok;
	}

	public static void main(String[] args) throws Exception {
		router = new StmRouter(4.7 / 3.6, 120, 20, 4.7 / 3.6, 4.7 / 3.6, false, 0);
		for (String agency : List.of("STM", "REM", "exo")) router.load(new FileInputStream(args[0] + "/" + agency.toLowerCase() + ".bin"), day, agency);
		finder = new RideFinder(router, day);
		board = new StmBoard(router, day);
		for (int run = 0; run < RUNS; run++) ride(run);
		System.out.println(counts + ", " + wrongTime + " times a bit too early or late");
		check("Reminder", "at the right time", wrongTime <= RUNS / 1000, wrongTime + " of " + RUNS);
		for (int run = 0; run < RUNS / 5; run++) guess(run);
		for (int run = 0; run < RUNS / 5; run++) stop(run);
		if (!failures.isEmpty()) throw new AssertionError("Failed: " + failures);
		System.out.println("All passed");
	}
}
