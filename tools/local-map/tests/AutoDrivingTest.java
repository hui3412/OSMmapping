package net.osmand.plus.routing;

import net.osmand.plus.routing.AutoDrivingDecision.Change;

/**
 * Checks when "Automatic driving mode" switches. Run with the app's compiled Kotlin classes and kotlin-stdlib on the class
 * path: java -cp CLASSES:kotlin-stdlib.jar AutoDrivingTest.java
 */
public class AutoDrivingTest {

	static final long NEEDED = 8_000, STOP = 600_000, T0 = 50_000;
	static int failed;

	static void check(String name, boolean ok) {
		System.out.println((ok ? "ok    " : "FAIL  ") + name);
		if (!ok) failed++;
	}

	/** One position a second in "Browse map". Returns the second of the switch, or -1. On a road when the letter is R. */
	static int browse(AutoDrivingDecision decision, String road) {
		for (int i = 0; i < road.length(); i++) {
			char now = road.charAt(i);
			if (decision.next(T0 + i * 1000L, true, now != '-', now == 'R', NEEDED, STOP) == Change.DRIVE) return i;
		}
		return -1;
	}

	public static void main(String[] args) {
		check("driving on a road", browse(new AutoDrivingDecision(), "RRRRRRRRRRRR") == 8);
		check("one lost and one slow position", browse(new AutoDrivingDecision(), "RRRxRR-RRRRR") == 8);
		check("slow in between", browse(new AutoDrivingDecision(), "RRR------RRRRRR") == -1);
		check("a train that crosses roads", browse(new AutoDrivingDecision(), "RxxxxxxxxxxxxxxxxRxxxxxxxxxxxxRR") == -1);

		AutoDrivingDecision declined = new AutoDrivingDecision();
		declined.declined();
		check("not again after a choice by hand", browse(declined, "RRRRRRRRRRRRRRRRRRRR") == -1);

		AutoDrivingDecision stopped = new AutoDrivingDecision();
		stopped.next(T0, false, true, false, NEEDED, STOP);
		check("stays in driving mode at a light", stopped.next(T0 + 120_000, false, false, false, NEEDED, STOP) == null);
		check("goes back after the stop", stopped.next(T0 + STOP, false, false, false, NEEDED, STOP) == Change.BROWSE);

		check("goes back at once when the app was closed since",
				new AutoDrivingDecision().next(T0, false, false, false, NEEDED, STOP) == Change.BROWSE);
		check("but not while driving", new AutoDrivingDecision().next(T0, false, true, false, NEEDED, STOP) == null);
		check("and not when it should never go back", new AutoDrivingDecision().next(T0, false, false, false, NEEDED, 0) == null);

		AutoDrivingDecision trip = new AutoDrivingDecision();
		trip.next(T0, false, true, false, NEEDED, STOP);
		trip.onTrip(T0 + 2 * STOP);
		check("stays in driving mode when a long trip ends at a light",
				trip.next(T0 + 2 * STOP + 1000, false, false, false, NEEDED, STOP) == null);
		check("goes back after a stop that follows a trip",
				trip.next(T0 + 3 * STOP, false, false, false, NEEDED, STOP) == Change.BROWSE);

		if (failed > 0) throw new AssertionError(failed + " failed");
	}
}
