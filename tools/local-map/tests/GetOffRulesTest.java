import net.osmand.plus.stm.GetOffRules;
import net.osmand.plus.stm.GetOffRules.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Plain checks of the get-off reminder rules. Run with the app's compiled Kotlin classes and kotlin-stdlib on the class
 * path: java -cp CLASSES:kotlin-stdlib.jar GetOffRulesTest.java
 */
public class GetOffRulesTest {

	static final double LAT = 45.5, LON = -73.6;
	static final long T0 = 1_800_000_000L;
	static int failed;

	static Point at(double metersNorth) {
		return new Point(LAT + metersNorth / 111200, LON);
	}

	static List<Stop> stops(double... meters) {
		List<Stop> result = new ArrayList<>();
		for (double m : meters) result.add(new Stop("S" + (int) m, at(m)));
		return result;
	}

	static Leg leg(boolean underground, long[] times, int walk, int headway, double... meters) {
		int ride = times == null ? 600 : (int) (times[times.length - 1] - times[0]);
		return new Leg(stops(meters), times, ride, underground, walk, headway, Collections.emptyList());
	}

	static Fix fix(double meters, long time, double speed) {
		return new Fix(at(meters), 10f, (float) speed, time, true);
	}

	static void check(String name, boolean ok, Object got) {
		System.out.println((ok ? "ok    " : "FAIL  ") + name + "  (" + got + ")");
		if (!ok) failed++;
	}

	/** Rides at a steady speed and returns metres at the alert, or -1. */
	static double ride(GetOffRules rules, double from, double to, double speed, long start) {
		for (long t = start; from + (t - start) * speed <= to; t += 5) {
			double m = from + (t - start) * speed;
			if (rules.onFix(fix(m, t, speed)) != null) return m;
		}
		return -1;
	}

	/** Time only, no positions. Returns the time of the alert, or -1. */
	static long wait(GetOffRules rules, long from, long to) {
		for (long t = from; t <= to; t += 5) if (rules.onTime(t) != null) return t;
		return -1;
	}

	static GetOffRules rules(Unit unit, int amount, Leg... legs) {
		return new GetOffRules(List.of(legs), new Early(unit, amount), T0, null);
	}

	public static void main(String[] args) {
		// Bus, 5 stops 500 m apart, 10 m/s, departs at T0+300
		double[] bus = {0, 500, 1000, 1500, 2000};
		long[] busTimes = {T0 + 300, T0 + 350, T0 + 400, T0 + 450, T0 + 500};

		GetOffRules r = rules(Unit.STOPS, 1, leg(false, busTimes, 60, 600, bus));
		long quiet = -1;
		for (long t = T0; t < T0 + 300; t += 5) if (r.onFix(fix(3, t, 0)) != null) quiet = t;
		check("no alert while waiting at the stop", quiet == -1, quiet);
		double m = ride(r, 0, 2000, 10, T0 + 300);
		check("bus: about one stop before", m >= 1500 && m <= 1600, m);
		check("bus: only one alert", ride(r, m + 50, 2000, 10, T0 + 480) == -1, "");

		r = rules(Unit.METERS, 1000, leg(false, busTimes, 60, 600, bus));
		m = ride(r, 0, 2000, 10, T0 + 300);
		check("bus: 1 km before", m >= 850 && m <= 1050, m);

		r = rules(Unit.MINUTES, 1, leg(false, busTimes, 60, 600, bus));
		m = ride(r, 0, 2000, 10, T0 + 300);
		check("bus: 1 min before", m >= 1350 && m <= 1450, m);

		// First warning three stops before, then the real one. The next stop is never the wrong one.
		r = new GetOffRules(List.of(leg(false, busTimes, 60, 600, bus)), new Early(Unit.STOPS, 1), T0, new Early(Unit.STOPS, 3));
		StringBuilder log = new StringBuilder();
		for (long s = T0 + 300; s <= T0 + 500; s += 5) {
			Alert a = r.onFix(fix((s - T0 - 300) * 10, s, 10));
			if (a != null) log.append(a.getStopsAhead()).append('@').append((s - T0 - 300) * 10).append(' ');
		}
		check("two warnings", log.toString().equals("3@550 0@1550 "), log);

		// Stuck in traffic: ten minutes late, with positions all the time
		r = rules(Unit.STOPS, 1, leg(false, busTimes, 60, 600, bus));
		m = ride(r, 0, 700, 10, T0 + 300);
		long early = -1;
		for (long t = T0 + 375; t < T0 + 975; t += 5) if (r.onFix(fix(702, t, 0)) != null) early = t;
		check("late bus: the timetable alone does not trigger", m == -1 && early == -1, early);
		m = ride(r, 702, 2000, 10, T0 + 980);
		check("late bus: alert by position", m >= 1500 && m <= 1600, m);

		// Walking along the line towards the first stop, from further down the line
		r = rules(Unit.STOPS, 1, leg(false, busTimes, 60, 600, bus));
		boolean any = false;
		for (long t = T0; t < T0 + 280; t += 5) any |= r.onFix(fix(400 - (t - T0) * 1.4, t, 1.4)) != null;
		check("walking to the stop does not trigger", !any && r.getStopsLeft() == null, r.getStopsLeft());

		// Position lost in a tunnel after 800 m
		r = rules(Unit.STOPS, 1, leg(false, busTimes, 60, 600, bus));
		ride(r, 0, 800, 10, T0 + 300);
		long t = wait(r, T0 + 385, T0 + 900);
		check("tunnel: goes by the time left", t >= T0 + 430 && t <= T0 + 460, t - T0);

		// Métro, stations 90 s apart, every 4 min, planned at T0+300. Last satellite position at the entrance.
		double[] metro = {0, 900, 1800, 2700, 3600};
		long[] metroTimes = {T0 + 300, T0 + 390, T0 + 480, T0 + 570, T0 + 660};
		r = rules(Unit.STOPS, 1, leg(true, metroTimes, 120, 240, metro));
		for (t = T0; t <= T0 + 150; t += 5) r.onFix(fix(-200 + (t - T0) * 1.3, t, 1.3));
		t = wait(r, T0 + 155, T0 + 1200);
		check("métro on time", t >= T0 + 570 && t <= T0 + 600, t - T0);

		// Reached the station three minutes after the planned train
		r = rules(Unit.STOPS, 1, leg(true, metroTimes, 120, 240, metro));
		for (t = T0; t <= T0 + 480; t += 5) r.onFix(fix(-600 + (t - T0) * 1.25, t, 1.25));
		t = wait(r, T0 + 485, T0 + 1500);
		check("métro: next train when late", t >= T0 + 570 + 240 && t <= T0 + 600 + 240, t - T0);

		// Never any position at all
		r = rules(Unit.STOPS, 1, leg(true, metroTimes, 120, 240, metro));
		t = wait(r, T0, T0 + 1200);
		check("métro without any position", t >= T0 + 570 && t <= T0 + 600, t - T0);

		// Old Wi-Fi positions at the first station do not hold it back
		r = rules(Unit.STOPS, 1, leg(true, metroTimes, 120, 240, metro));
		long got = -1;
		for (t = T0 + 100; t < T0 + 900 && got < 0; t += 5) {
			Alert a = r.onFix(new Fix(at(10), 40f, null, t, false));
			if (a != null) got = t;
		}
		check("métro: old Wi-Fi positions", got >= T0 + 570 && got <= T0 + 600, got - T0);

		// Bus, then métro
		long[] later = {T0 + 800, T0 + 890, T0 + 980};
		r = rules(Unit.STOPS, 1, leg(false, busTimes, 60, 600, bus), leg(true, later, 120, 240, 2050, 2950, 3850));
		Alert first = null;
		for (t = T0 + 300; t <= T0 + 500 && first == null; t += 5) first = r.onFix(fix((t - T0 - 300) * 10, t, 10));
		check("change: first alert", first != null && first.getChange() && first.getStop().equals("S2000"), t - T0);
		for (; t <= T0 + 560; t += 5) r.onFix(fix(Math.min(2040, (t - T0 - 300) * 10), t, 1));
		Alert second = null;
		for (; t < T0 + 1500 && second == null; t += 5) second = r.onTime(t);
		check("change: second alert at the last stop", second != null && !second.getChange()
				&& t > T0 + 600 && t <= T0 + 900, t - T0);
		wait(r, t, t + 400);
		check("finishes by itself", r.getFinished(), r.getFinished());

		// No timetable
		r = rules(Unit.STOPS, 1, leg(false, null, 60, 0, bus));
		m = ride(r, 0, 2000, 10, T0 + 300);
		check("no timetable, by position", m >= 1500 && m <= 1600, m);

		// Never left home
		r = rules(Unit.STOPS, 1, leg(false, busTimes, 60, 600, bus));
		got = -1;
		for (t = T0; t < T0 + 6 * 3600 && !r.getFinished(); t += 10) if (r.onFix(fix(-1500, t, 0)) != null) got = t;
		check("stayed home: no alert, stops after a while", got == -1 && r.getFinished(), (t - T0) / 60 + " min");

		// Follows a path that bends
		List<Point> path = new ArrayList<>();
		for (int i = 0; i <= 100; i++) path.add(new Point(LAT + i * 20 / 111200.0, LON + Math.sin(i / 100.0 * Math.PI) * 0.01));
		Leg bend = new Leg(stops(0, 2000), null, 300, false, 0, 0, path);
		r = rules(Unit.METERS, 300, bend);
		int step = -1;
		for (int i = 0; i <= 100 && step < 0; i++) {
			if (r.onFix(new Fix(path.get(i), 10f, 10f, T0 + i * 3, true)) != null) step = i;
		}
		check("bending line", step > 70 && step < 95, step);

		if (failed > 0) throw new AssertionError(failed + " failed");
		System.out.println("All passed");
	}
}
