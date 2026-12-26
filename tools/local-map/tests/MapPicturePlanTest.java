import net.osmand.data.LatLon;
import net.osmand.data.RotatedTileBox;
import net.osmand.data.RotatedTileBox.RotatedTileBoxBuilder;
import net.osmand.plus.render.MapPicturePlan;

/** Moves a map over a pretended drawing thread and counts how much of the screen stays blank. */
public class MapPicturePlanTest {

	static final int WIDTH = 1080, HEIGHT = 2400, STEP = 16;
	static int failed;

	interface Move {
		/** The speed in pixels per second, right and down. */
		double[] speed(long time);
	}

	static class Result {
		double blank;
		int begun, finished;
		long whole = -1;

		@Override
		public String toString() {
			return String.format("blank %.1f%%, begun %d, finished %d, whole after the stop %d ms", blank * 100, begun, finished, whole);
		}
	}

	public static void main(String[] args) {
		for (int time : new int[] {300, 800, 1500}) {
			compare("slow drag", time, 400, t -> t < 3000 ? new double[] {400, 0} : null);
			compare("drag", time, 400, t -> t < 2000 ? new double[] {0, 1500} : null);
			compare("fast slanted drag", time, 400, t -> t < 1500 ? new double[] {2500, 2500} : null);
			compare("flings", time, 400, t -> t < 3000 ? new double[] {0, Math.max(0, 4000 - (t % 1000) * 5)} : null);
			compare("back and forth", time, 400, t -> t < 3000 ? new double[] {t / 500 % 2 == 0 ? 1500 : -1500, 0} : null);
			compare("driving", time, 400, t -> t < 20000 ? new double[] {0, -60} : null);
		}
		rest();
		zoom();
		worldEdge();
		if (failed > 0) {
			System.exit(1);
		}
		System.out.println("OK");
	}

	static void compare(String name, int drawingTime, int slack, Move move) {
		Result before = run(move, drawingTime, false, true), after = run(move, drawingTime, true, true);
		Result saver = run(move, drawingTime, true, false);
		System.out.println(name + ", " + drawingTime + " ms: " + before + " -> " + after + "; saver " + saver);
		check(after.blank <= before.blank + 0.002, name + " " + drawingTime + ": more blank than before");
		// a quick phone draws a little more ahead of need
		check(after.begun <= before.begun + 3, name + " " + drawingTime + ": many more pictures begun than before");
		check(saver.begun <= before.begun, name + " " + drawingTime + ": battery saver begins more pictures than before");
		check(after.whole <= before.whole + drawingTime / 2 + slack, name + " " + drawingTime + ": whole too late after the stop");
	}

	/** One picture at a time as in the app: a new request stops the running one. */
	static Result run(Move move, int drawingTime, boolean plan, boolean ahead) {
		Result result = new Result();
		MapPicturePlan picturePlan = new MapPicturePlan();
		RotatedTileBox view = view(16, 0), shown = room(view), drawing = null, requested = shown;
		long done = 0, stopped = -1;
		int frames = 0;
		for (long t = 0; stopped < 0 || t < stopped + 4000; t += STEP) {
			double[] speed = move.speed(t);
			if (speed != null) {
				LatLon to = view.getLatLonFromPixel((float) (WIDTH / 2 + speed[0] * STEP / 1000), (float) (HEIGHT / 2 + speed[1] * STEP / 1000));
				view.setLatLonCenter(to.getLatitude(), to.getLongitude());
			} else if (stopped < 0) {
				stopped = t;
			}
			if (drawing != null && t >= done) {
				shown = drawing;
				drawing = null;
				result.finished++;
				picturePlan.drawn(t);
			}
			RotatedTileBox next = plan ? picturePlan.next(view, requested, drawing != null, false, ahead, t)
					: requested.containsTileBox(view) ? null : room(view);
			if (next != null) {
				requested = drawing = next;
				done = t + drawingTime;
				result.begun++;
			}
			double blank = blank(shown, view);
			if (stopped < 0) {
				result.blank += blank;
				frames++;
			} else if (blank == 0 && result.whole < 0) {
				result.whole = t - stopped;
			} else if (blank > 0) {
				result.whole = -1;
			}
		}
		result.blank /= frames;
		return result;
	}

	static void rest() {
		MapPicturePlan plan = new MapPicturePlan();
		RotatedTileBox view = view(16, 30);
		RotatedTileBox first = plan.next(view, null, false, false, true, 1000);
		check(first != null && first.getPixWidth() == WIDTH + 2 * (WIDTH / 3) && first.getPixHeight() == HEIGHT + 2 * (HEIGHT / 4)
				&& first.getRotate() == view.getRotate(), "the first picture is not as large as before");
		check(first.getLatitude() == view.getLatitude() && first.getLongitude() == view.getLongitude(), "a map at rest is not in the middle");
		for (int t = 1020; t < 9000; t += 100) {
			check(plan.next(view, first, t < 2000, false, true, t) == null, "a map at rest is drawn again");
		}
		check(plan.next(view, first, false, true, true, 9100) != null, "a forced drawing is left out");
		check(plan.next(view(16, 90), first, false, false, true, 9200) != null, "a turned map is not drawn again");
		check(plan.next(view(17, 30), first, true, false, true, 9300) != null, "another zoom level waits for the last one");
	}

	static void zoom() {
		MapPicturePlan plan = new MapPicturePlan();
		RotatedTileBox start = view(16, 0), view = view(17, 0);
		RotatedTileBox first = plan.next(start, null, false, false, true, 0);
		view.setZoomAndAnimation(17, -0.4);
		check(plan.nextWhileZooming(view, first, true, 1000) == null, "zooming stops a running drawing");
		RotatedTileBox next = plan.nextWhileZooming(view, first, false, 1100);
		check(next != null && next.getZoom() == 17 && !next.isZoomAnimated(), "no picture of the next zoom level");
		check(blank(next, view) == 0, "the picture of the next zoom level is too small");
		check(plan.nextWhileZooming(view, next, false, 1200) == null, "the next zoom level is drawn twice");
		view.setZoomAndAnimation(17, 0);
		check(plan.next(view, next, true, false, true, 1300) == null, "drawn again when the fingers are lifted");
	}

	static void worldEdge() {
		MapPicturePlan plan = new MapPicturePlan();
		RotatedTileBox view = view(3, 0), box = null;
		for (int i = 0; i < 60; i++) {
			view.setLatLonCenter(0, Math.min(179.9, 150 + i));
			RotatedTileBox next = plan.next(view, box, false, false, true, i * 16);
			box = next != null ? next : box;
			check(Math.abs(box.getLongitude() - view.getLongitude()) < 180, "the picture is on the other side of the world");
		}
	}

	static RotatedTileBox view(int zoom, float rotate) {
		return new RotatedTileBoxBuilder().setLocation(45.5017, -73.5673).setZoom(zoom).setRotate(rotate).setMapDensity(2.6)
				.setPixelDimensions(WIDTH, HEIGHT).density(2.6f).build();
	}

	static RotatedTileBox room(RotatedTileBox view) {
		RotatedTileBox box = view.copy();
		box.increasePixelDimensions(WIDTH / 3, HEIGHT / 4);
		return box;
	}

	static double blank(RotatedTileBox picture, RotatedTileBox view) {
		int blank = 0;
		for (int x = 0; x <= 20; x++) {
			for (int y = 0; y <= 20; y++) {
				if (!picture.containsLatLon(view.getLatLonFromPixel(1 + (WIDTH - 2) * x / 20f, 1 + (HEIGHT - 2) * y / 20f))) {
					blank++;
				}
			}
		}
		return blank / 441.0;
	}

	static void check(boolean ok, String what) {
		if (!ok) {
			failed++;
			System.out.println("FAIL " + what);
		}
	}
}
