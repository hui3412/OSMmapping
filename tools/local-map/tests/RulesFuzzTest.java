import net.osmand.plus.backtrack.*;
import net.osmand.plus.routing.AutoDrivingDecision;
import net.osmand.plus.stops.StopOrder;
import net.osmand.plus.times.TimeKey;
import net.osmand.plus.times.TimeQueue;
import net.osmand.plus.voice.MontrealSpeech;
import net.osmand.plus.voice.WordSounds;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

import kotlin.Unit;

/**
 * Random input for the rules without a timetable: order of stops, travel times, automatic driving mode, backtrack and the
 * voice. Run with the app's compiled Kotlin classes and kotlin-stdlib on the class path:
 * java -cp CLASSES:kotlin-stdlib.jar RulesFuzzTest.java OsmAnd/assets [lexicon-us-en.txt]
 * Without the lexicon the voice is left out. Another SEED in the environment gives other input.
 */
public class RulesFuzzTest {

	static final long SEED = Long.parseLong(System.getenv().getOrDefault("SEED", "1"));
	static final Map<String, Integer> failures = new TreeMap<>();
	static Random random;

	static void check(String name, boolean ok, Object detail) {
		if (!ok && failures.merge(name, 1, Integer::sum) <= 5) System.out.println("FAIL  " + name + ": " + detail);
	}

	static void run(String name, int rounds, Runnable test) {
		long begun = System.nanoTime();
		for (int i = 0; i < rounds; i++) {
			random = new Random(SEED * 1_000_003 + i);
			test.run();
		}
		System.out.println(name + ": " + rounds + " rounds in " + (System.nanoTime() - begun) / 1_000_000 + " ms");
	}

	/** More stops than are tried in every order, with some ways that do not exist. */
	static void manyStops() {
		int places = 11 + random.nextInt(4);
		boolean freeEnd = random.nextBoolean();
		int[][] cost = new int[places][places];
		for (int[] row : cost) for (int i = 0; i < places; i++) row[i] = random.nextInt(8) == 0 ? StopOrder.NEVER : 60 + random.nextInt(4000);
		// At least this order works
		List<Integer> way = new ArrayList<>();
		for (int i = 1; i < places - 1; i++) way.add(i);
		Collections.shuffle(way, random);
		way.add(places - 1);
		int from = 0, sum = 0;
		for (int to : way) {
			if (cost[from][to] == StopOrder.NEVER) cost[from][to] = 60 + random.nextInt(4000);
			sum += cost[from][to];
			from = to;
		}
		StopOrder.Result result = new StopOrder(places, freeEnd, new int[places]).shortest(cost, null);
		if (result == null) {
			check("finds an order when there is one", false, way + " takes " + sum + ", free end " + freeEnd);
			return;
		}
		int real = 0;
		from = 0;
		Set<Integer> seen = new HashSet<>();
		for (int to : result.getOrder()) {
			check("only ways that exist", cost[from][to] != StopOrder.NEVER, Arrays.toString(result.getOrder()));
			real += cost[from][to];
			seen.add(to);
			from = to;
		}
		check("every place once, in the time it says", seen.size() == places - 1 && result.getOrder().length == places - 1 && real == result.getValue() &&
				(freeEnd || from == places - 1), Arrays.toString(result.getOrder()) + " " + real + " " + result.getValue());
	}

	/** A router that answers late, never, or is stopped by the real route, and screens that come and go. */
	static class World implements TimeQueue.Host<String> {
		final TimeQueue<String> queue = new TimeQueue<>(this);
		long now = 1_000_000, wake = -1, answerAt;
		boolean busy, lost;
		int running = -1;
		TimeQueue.Job<String> job;
		final Map<Object, Set<TimeKey>> waiting = new HashMap<>();
		final StringBuilder log = new StringBuilder();

		public long now() { return now; }
		public void wake(long delay) {
			check("queue: wakes later", delay >= 0, delay);
			wake = now + delay;
		}
		public void sleep() { wake = -1; }
		public boolean mayRun(String work) { return !busy; }
		public boolean start(TimeQueue.Job<String> next, int ticket) {
			check("queue: one at a time", running < 0, log);
			check("queue: not while the real route is calculated", !busy, log);
			if (random.nextInt(10) == 0) return false;
			running = ticket;
			job = next;
			lost = false;
			answerAt = now + (random.nextInt(12) == 0 ? 90_000 : random.nextInt(4000));
			return true;
		}
		public boolean isLost(int ticket) {
			if (lost && ticket == running) running = -1;
			return lost;
		}
		public void stop(int ticket) {
			check("queue: stops only what runs", ticket == running, ticket + " " + running);
			running = -1;
		}
		public void changed() { }

		void ask(Object client) {
			List<TimeQueue.Job<String>> jobs = new ArrayList<>();
			Set<TimeKey> keys = new HashSet<>();
			for (int i = random.nextInt(6); i >= 0; i--) {
				TimeKey key = new TimeKey("mode " + random.nextInt(8), List.of(1, 2), "");
				jobs.add(new TimeQueue.Job<>(key, key.getMode()));
				if (!queue.isFresh(key)) keys.add(key);
			}
			waiting.put(client, keys);
			queue.request(client, jobs, random.nextInt(600), (key, seconds) -> {
				check("queue: tells once, and only who asked", waiting.get(client).remove(key), client + " " + key);
				check("queue: tells what it knows", Objects.equals(seconds, queue.seconds(key)), key);
				return Unit.INSTANCE;
			});
		}

		void pass(long time) {
			long end = now + time;
			while (true) {
				long next = running >= 0 && !lost ? Math.min(answerAt, wake < 0 ? Long.MAX_VALUE : wake) : wake;
				if (next < 0 || next > end) break;
				now = Math.max(now, next);
				if (running >= 0 && !lost && answerAt <= now) {
					int ticket = running;
					running = -1;
					queue.finished(ticket, job.getKey(), random.nextInt(5) == 0 ? null : 60 + random.nextInt(3000));
				} else {
					wake = -1;
					queue.run();
				}
			}
			now = end;
		}
	}

	static void queue() {
		World world = new World();
		for (int step = 0; step < 60; step++) {
			switch (random.nextInt(6)) {
				case 0, 1 -> world.ask("screen " + random.nextInt(3));
				case 2 -> {
					String client = "screen " + random.nextInt(3);
					world.waiting.put(client, new HashSet<>());
					world.queue.cancel(client);
				}
				case 3 -> {
					world.busy = !world.busy;
					if (world.busy && random.nextBoolean() && world.running >= 0) world.lost = true;
				}
				default -> world.pass(random.nextInt(random.nextInt(10) == 0 ? 400_000 : 3000));
			}
		}
		world.busy = false;
		world.pass(3_000_000);
		check("queue: everyone gets an answer", world.waiting.values().stream().allMatch(Set::isEmpty), world.waiting);
		check("queue: rests at the end", world.wake == -1 && world.running == -1, world.wake);
	}

	/** Switches only after driving on a road all the time that is asked for. */
	static void autoDriving() {
		AutoDrivingDecision decision = new AutoDrivingDecision();
		long needed = 1000L * (3 + random.nextInt(15)), stop = random.nextInt(4) == 0 ? 0 : 60_000L * (1 + random.nextInt(10)), now = 50_000 + random.nextInt(100_000);
		boolean browsing = true;
		long lastFast = now;
		int kind = 0;
		TreeSet<Long> goods = new TreeSet<>();
		for (int i = 0; i < 1500; i++) {
			if (random.nextInt(20) == 0) kind = random.nextInt(4);
			now += random.nextInt(150) == 0 ? 1000L * random.nextInt(1200) : 1000;
			boolean fast = kind == 0 ? random.nextInt(15) == 0 : kind != 1 || random.nextInt(15) != 0, road = kind != 2 && random.nextInt(12) != 0;
			if (random.nextInt(400) == 0) {
				decision.declined();
				browsing = true;
				goods.clear();
			}
			if (fast) lastFast = now;
			if (browsing && fast && road) goods.add(now);
			AutoDrivingDecision.Change change = decision.next(now, browsing, fast, road, needed, stop);
			if (change == AutoDrivingDecision.Change.DRIVE) {
				check("driving mode only from the map, when fast on a road", browsing && fast && road, i);
				// Every ten seconds of that time there must have been a good position
				long at = now;
				boolean steady = true;
				while (at > now - needed) {
					Long before = goods.lower(at);
					if (before == null || at - before > 10_000) { steady = false; break; }
					at = before;
				}
				check("driving mode after driving all that time", steady, "asked for " + needed + " ms, good positions of the last minute " + goods.tailSet(now - 60_000) + ", now " + now);
				browsing = false;
			} else if (change == AutoDrivingDecision.Change.BROWSE) {
				check("back to the map after the stop time", !browsing && stop > 0 && now - lastFast >= stop, now - lastFast);
				browsing = true;
				goods.clear();
			} else if (!browsing && stop > 0) {
				check("goes back in time", now - lastFast < stop, now - lastFast);
			}
		}
	}

	/** A week in the life of a phone. Restarting the app at any time must not change a thing. */
	static void backtrack() {
		long start = 1_772_380_800_000L, time = start;
		double x = 0, y = 0;
		List<Fix> fixes = new ArrayList<>();
		for (int part = 0; part < 25; part++) {
			int kind = random.nextInt(6);
			double speed = new double[] {0, 0, 1.3, 11, 5, 25}[kind], way = random.nextDouble() * 6.28;
			long step = random.nextInt(4) == 0 ? 120_000 : 30_000;
			if (random.nextInt(8) == 0) time += random.nextInt(6 * 3_600_000);
			for (int i = 10 + random.nextInt(60); i > 0; i--) {
				time += step + random.nextInt(2000);
				x += Math.cos(way) * speed * step / 1000;
				y += Math.sin(way) * speed * step / 1000;
				double noise = random.nextInt(30) == 0 ? 800 : 6;
				fixes.add(new Fix(time, 45.5 + (y + random.nextGaussian() * noise) / 111195, -73.6 + (x + random.nextGaussian() * noise) / 77900,
						noise > 100 && random.nextBoolean() ? 400f : 5f + random.nextInt(20), random.nextInt(4) == 0 ? -1f : (float) speed));
			}
		}
		long needed = 60_000L * (3 + random.nextInt(15));
		TreeMap<Long, Stay> saved = new TreeMap<>(), again = new TreeMap<>();
		StayDetector one = new StayDetector(), two = new StayDetector();
		ParkingDetector car = new ParkingDetector(), other = new ParkingDetector();
		List<ParkedCar> cars = new ArrayList<>();
		for (Fix fix : fixes) {
			for (Stay stay : one.next(fix, needed)) saved.put(stay.getArrival(), stay);
			if (random.nextInt(5) == 0) {
				StayDetector restarted = new StayDetector();
				restarted.load(two.save());
				two = restarted;
				ParkingDetector parking = new ParkingDetector();
				parking.load(other.save());
				parking.setCar(other.getCar());
				other = parking;
			}
			for (Stay stay : two.next(fix, needed)) again.put(stay.getArrival(), stay);
			ParkedCar spot = car.next(fix, ParkingDetector.Travel.UNKNOWN), same = other.next(fix, ParkingDetector.Travel.UNKNOWN);
			check("the same parking spot after a restart", Objects.equals(spot, same), spot + " " + same);
			if (spot != null) {
				check("parked before now", spot.getTime() <= fix.getTime() && (cars.isEmpty() || spot.getTime() > cars.get(cars.size() - 1).getTime()), spot);
				cars.add(spot);
			}
		}
		for (Stay stay : one.finish(needed)) saved.put(stay.getArrival(), stay);
		for (Stay stay : two.finish(needed)) again.put(stay.getArrival(), stay);
		check("the same stays after restarts", saved.equals(again), saved.size() + " " + again.size());
		Stay before = null;
		for (Stay stay : saved.values()) {
			check("stays are long enough", stay.getDuration() >= needed, stay);
			check("stays follow each other", before == null || before.getDeparture() <= stay.getArrival(), before + "\n      " + stay);
			before = stay;
		}
		List<BacktrackDot> dots = new ArrayList<>();
		for (Fix fix : fixes) if (random.nextInt(3) == 0) dots.add(new BacktrackDot(fix.getTime(), fix.getLat(), fix.getLon()));
		TimelineItem last = null;
		int visits = 0;
		for (TimelineItem item : Timeline.INSTANCE.build(new ArrayList<>(saved.values()), dots)) {
			check("the timeline is in order", item.getStart() <= item.getEnd() && (last == null || last.getEnd() <= item.getStart()), item.getStart());
			if (item instanceof TimelineItem.Visit) visits++;
			last = item;
		}
		check("every stay is in the timeline", visits == saved.size(), visits);
	}

	// The voice

	static WordSounds sounds;
	static Set<String> known = new HashSet<>();
	static List<String> names = new ArrayList<>();
	static int mixedUp;

	static void voice(String assets, String lexicon) throws Exception {
		String added = "kilometers z\nkilometres z\n"; // by build.gradle
		sounds = new WordSounds(List.of(new FileInputStream(lexicon), new FileInputStream(assets + "/montreal-lexicon.txt"),
				new ByteArrayInputStream(added.getBytes(StandardCharsets.UTF_8))));
		for (File file : List.of(new File(lexicon), new File(assets, "montreal-lexicon.txt")))
			for (String line : Files.readAllLines(file.toPath())) known.add(line.split(" ")[0]);
		known.addAll(List.of("kilometers", "kilometres"));
		for (String agency : List.of("stm", "rem", "exo")) try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new FileInputStream(assets + "/" + agency + ".bin")))) {
			text(in);
			text(in);
			for (int n = in.readInt(); n > 0; n--) {
				names.add(text(in).split(" · ")[0]);
				in.readDouble();
				in.readDouble();
			}
		}
	}

	static String text(DataInputStream in) throws Exception {
		return new String(in.readNBytes(in.readInt()), StandardCharsets.UTF_8);
	}

	/** Everything that can be said is said: no word is skipped, no number lost, and no name crashes it. */
	static void speech() {
		StringBuilder raw = new StringBuilder();
		String odd = "éÉœßçñ'’-./&+()[]#@!?,;:°ªº½²–—\"«»“”|\\*_~\t\n0123456789 AZaz日本ابЖ😀\u0301\u00a0\u200b";
		int kind = random.nextInt(4);
		for (int i = 0; i <= kind; i++) {
			String name = names.get(random.nextInt(names.size()));
			raw.append(name).append(i < kind ? new String[] {" / ", " ", ", ", "; "}[random.nextInt(4)] : "");
		}
		if (random.nextBoolean()) for (int i = random.nextInt(6); i >= 0; i--) {
			int at = random.nextInt(raw.length() + 1);
			if (random.nextBoolean()) raw.insert(at, odd.charAt(random.nextInt(odd.length())));
			else if (at < raw.length()) raw.deleteCharAt(at);
		}
		if (random.nextInt(4) == 0) raw = new StringBuilder(raw.toString().toUpperCase(Locale.ROOT));
		String spoken = say(raw.toString());
		var word = java.util.regex.Pattern.compile("[\\u4e00-\\u9fff]|[^\\s.,!?;:\\u4e00-\\u9fff]+").matcher(spoken);
		while (word.find()) {
			// The app keeps hashes of the words only, so very rarely a wrong word passes for a known one
			if (!known.contains(word.group()) && sounds.knows(word.group())) mixedUp++;
			else check("the engine knows every word", known.contains(word.group()), "'" + raw + "' > '" + spoken + "': " + word.group());
		}
		check("no empty pauses", !spoken.contains(", ,") && !spoken.contains(",,") && !spoken.startsWith(","), "'" + raw + "' > '" + spoken + "'");
		if (raw.toString().matches("(?s).*[a-zA-Z0-9].*")) check("says something", spoken.matches("(?s).*[a-z\\u4e00-\\u9fff].*"), "'" + raw + "' > '" + spoken + "'");

		// A number is said the way it is read
		int number = random.nextInt(new int[] {100, 2000, 100_000, 100_000_000}[random.nextInt(4)]);
		check("numbers", say("exit " + number).equals("exit " + number(number)), number + " > " + say("exit " + number));
	}

	static String say(String raw) {
		try {
			return MontrealSpeech.INSTANCE.normalize(raw, sounds);
		} catch (RuntimeException e) {
			check("never crashes", false, "'" + raw + "': " + e);
			return "";
		}
	}

	static String number(int n) {
		String[] small = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen").split(" ");
		String[] tens = "- - twenty thirty forty fifty sixty seventy eighty ninety".split(" ");
		if (n >= 1_000_000) return number(n / 1_000_000) + " million" + (n % 1_000_000 == 0 ? "" : " " + number(n % 1_000_000));
		if (n >= 1000) return number(n / 1000) + " thousand" + (n % 1000 == 0 ? "" : " " + number(n % 1000));
		if (n >= 100) return small[n / 100] + " hundred" + (n % 100 == 0 ? "" : " " + number(n % 100));
		return n < 20 ? small[n] : tens[n / 10] + (n % 10 == 0 ? "" : " " + small[n % 10]);
	}

	public static void main(String[] args) throws Exception {
		run("Order of many stops", 60, RulesFuzzTest::manyStops);
		run("Travel times", 3000, RulesFuzzTest::queue);
		run("Automatic driving mode", 2000, RulesFuzzTest::autoDriving);
		run("Backtrack", 1000, RulesFuzzTest::backtrack);
		if (args.length > 1 && new File(args[1]).isFile()) {
			voice(args[0], args[1]);
			run("Voice", 40_000, RulesFuzzTest::speech);
			check("hardly any word is mixed up", mixedUp <= 10, mixedUp);
		} else System.out.println("Voice: left out, no lexicon");
		if (!failures.isEmpty()) throw new AssertionError("Failed: " + failures);
		System.out.println("All passed");
	}
}
