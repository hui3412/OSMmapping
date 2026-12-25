package net.osmand.plus.stm;

import java.io.FileInputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Prints the next departures near a place from the real timetables. Compile with the app's compiled Kotlin classes and
 * kotlin-stdlib on the class path, then run net.osmand.plus.stm.NearbyDeparturesTest OsmAnd/assets [lat lon date time]
 */
public class NearbyDeparturesTest {

	static StmBoard board;

	static StmBoard load(String assets, LocalDate day) throws Exception {
		long before = used();
		long start = System.nanoTime();
		StmRouter router = new StmRouter(1.3, 120, 20, 1.3, 1.3, false, 0);
		router.load(new FileInputStream(assets + "/stm.bin"), day, "STM");
		router.load(new FileInputStream(assets + "/rem.bin"), day, "REM");
		router.load(new FileInputStream(assets + "/exo.bin"), day, "exo");
		long loaded = System.nanoTime();
		StmBoard result = new StmBoard(router, day);
		System.out.printf("%s: read in %d ms, index in %d ms, %d trips, about %d MB%n", day, (loaded - start) / 1000000,
				(System.nanoTime() - loaded) / 1000000, router.getTrips().size(), (used() - before) >> 20);
		return result;
	}

	static long used() {
		for (int i = 0; i < 3; i++) System.gc();
		return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
	}

	static int print(String title, double lat, double lon, LocalDateTime when) {
		int now = board.seconds(when);
		long start = System.nanoTime();
		List<StmBoard.Place> places = board.nearby(new StmRouter.Point(lat, lon), now, 4);
		long took = (System.nanoTime() - start) / 1000000;
		System.out.println("\n== " + title + " at " + when + ", " + took + " ms");
		if (places == null) {
			System.out.println("no stops nearby");
			return -1;
		}
		for (StmBoard.Row row : StmBoard.Companion.rows(places, now, 3)) {
			System.out.println("  MAP  " + row.getLine().getRef() + " > " + row.getLine().getHead() + ", " + row.getPlace().getName()
					+ "   " + StmBoard.Companion.due(row.getDeparture(), now, "Now"));
		}
		for (StmBoard.Place place : places) {
			System.out.println(place.getName() + ", " + place.getDistance() + " m");
			for (StmBoard.Line line : place.getLines()) {
				StringBuilder text = new StringBuilder("    " + line.getRef() + " > " + line.getHead() + ":");
				text.append("  ").append(StmBoard.Companion.due(line.getDepartures().get(0), now, "Now")).append("  ")
							.append(StmBoard.Companion.times(line.getDepartures(), now));
				System.out.println(text);
			}
		}
		return places.size();
	}

	public static void main(String[] args) throws Exception {
		LocalDate day = LocalDate.parse(args.length > 3 ? args[3] : "2027-01-13");
		board = load(args[0], day);
		if (args.length > 4) {
			print("Chosen place", Double.parseDouble(args[1]), Double.parseDouble(args[2]), LocalDateTime.parse(args[3] + "T" + args[4]));
			return;
		}
		int size = print("McGill", 45.504, -73.571, day.atTime(14, 0));
		if (size <= 0) throw new AssertionError("nothing near McGill");
		print("McGill, after midnight, same timetable", 45.504, -73.571, day.plusDays(1).atTime(0, 40));
		print("McGill, night", 45.504, -73.571, day.atTime(3, 15));
		print("Brossard REM", 45.4475, -73.4365, day.atTime(14, 0));
		if (print("Québec City", 46.81, -71.21, day.atTime(14, 0)) != -1) throw new AssertionError("Québec has no STM");
		System.out.println();
		board = null;
		board = load(args[0], LocalDate.parse("2027-08-11"));
		print("McGill, estimated day", 45.504, -73.571, LocalDate.parse("2027-08-11").atTime(14, 0));
	}
}
