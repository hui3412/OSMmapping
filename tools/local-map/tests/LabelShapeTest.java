import net.osmand.plus.render.LabelShape;

import java.util.Random;

/** Checks where names on the map are in each other's way, against exact geometry. It fails with an exception. */
public class LabelShapeTest {

	static void check(boolean ok, String what) {
		if (!ok) throw new IllegalStateException(what);
	}

	/** Whether a turned rectangle and a straight one touch, by their four axes. */
	static boolean touch(double cx, double cy, double w, double h, double a, double l, double t, double r, double b) {
		double cos = Math.cos(a), sin = Math.sin(a);
		double[][] one = new double[4][], two = {{l, t}, {r, t}, {r, b}, {l, b}};
		for (int i = 0; i < 4; i++) {
			double x = (i == 0 || i == 3 ? -w : w) / 2, y = (i < 2 ? -h : h) / 2;
			one[i] = new double[] {cx + x * cos - y * sin, cy + x * sin + y * cos};
		}
		for (double[] axis : new double[][] {{1, 0}, {0, 1}, {cos, sin}, {-sin, cos}}) {
			double min1 = 1e9, max1 = -1e9, min2 = 1e9, max2 = -1e9;
			for (int i = 0; i < 4; i++) {
				double p = one[i][0] * axis[0] + one[i][1] * axis[1], q = two[i][0] * axis[0] + two[i][1] * axis[1];
				min1 = Math.min(min1, p); max1 = Math.max(max1, p); min2 = Math.min(min2, q); max2 = Math.max(max2, q);
			}
			if (max1 <= min2 || max2 <= min1) return false;
		}
		return true;
	}

	public static void main(String[] args) {
		// The street in the photo: a steep name with a house number on top of it, which the old check let through
		LabelShape street = LabelShape.onLine(new float[] {500, 300, 640, 700}, 300, 36, 0);
		check(street.overlaps(LabelShape.box(540, 480, 640, 510, 0), 18, 60, 9), "the number is on the name");
		check(LabelShape.box(540, 480, 640, 510, 0).overlaps(street, 18, 60, 9), "and the other way round");
		check(!street.overlaps(LabelShape.box(640, 400, 740, 430, 0), 18, 60, 9), "beside the name is free");

		Random random = new Random(3);
		int hits = 0;
		for (int i = 0; i < 200_000; i++) {
			double w = 40 + random.nextInt(400), h = 20 + random.nextInt(30), a = random.nextDouble() * Math.PI * 2;
			double length = w * (1 + random.nextDouble()), cx = random.nextInt(500), cy = random.nextInt(500), offset = random.nextInt(41) - 20;
			double x = Math.cos(a) * length / 2, y = Math.sin(a) * length / 2;
			// With a point somewhere on the way, that changes nothing
			float k = random.nextFloat() * 2 - 1;
			LabelShape name = LabelShape.onLine(new float[] {(float) (cx - x), (float) (cy - y), (float) (cx + k * x), (float) (cy + k * y),
					(float) (cx + x), (float) (cy + y)}, w, h, offset);
			double l = random.nextInt(500), t = random.nextInt(500), r = l + 20 + random.nextInt(100), b = t + 15 + random.nextInt(30);
			double mx = cx - Math.sin(a) * offset, my = cy + Math.cos(a) * offset;
			boolean found = name.overlaps(LabelShape.box(l, t, r, b, 0), 0, 0, 0);
			if (touch(mx, my, w - 0.1, h - 0.1, a, l, t, r, b)) {
				hits++;
				check(found, "missed: " + a + " " + w + " " + h);
			} else if (!touch(mx, my, w + h + 1, 2 * h + 1, a, l, t, r, b)) {
				check(!found, "too careful: " + a + " " + w + " " + h);
			}
		}
		check(hits > 10_000, "the check did not check much");

		// A road with a bend: the text is around the corner, the space inside the bend stays free
		LabelShape bent = LabelShape.onLine(new float[] {0, 0, 300, 0, 300, 300}, 400, 30, 0);
		check(bent.overlaps(LabelShape.box(290, 100, 340, 120, 0), 0, 0, 0), "after the corner");
		check(!bent.overlaps(LabelShape.box(100, 100, 200, 130, 0), 0, 0, 0), "inside the bend");
		// Points on the same place, a text that is longer than its line, a single short one
		LabelShape.onLine(new float[] {5, 5, 5, 5}, 100, 20, 0);
		LabelShape.onLine(new float[] {0, 0, 10, 0}, 100, 20, 0);
		check(LabelShape.onLine(new float[] {0, 0, 100, 0}, 5, 20, 0).bounds.centerX() == 50, "in the middle");

		// The same name again along the road, but not of the next parallel road
		LabelShape next = LabelShape.onLine(new float[] {640, 700, 780, 1100}, 300, 36, 0);
		check(street.repeats(next, 200, 100), "again too soon");
		check(!street.repeats(next, 50, 100), "far enough");
		check(!street.repeats(LabelShape.onLine(new float[] {800, 300, 940, 700}, 300, 36, 0), 200, 100), "another road");
		System.out.println("LabelShape: all good");
	}
}
