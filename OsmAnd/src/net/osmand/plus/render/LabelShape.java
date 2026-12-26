package net.osmand.plus.render;

import net.osmand.data.QuadRect;

/**
 * The place that a text takes on the map: a box, or a row of small boxes for a name that follows its road, so that nothing
 * is written over a slanted or bent street name. No Android here, see tools/local-map/tests/LabelShapeTest.java.
 */
public class LabelShape {

	private final double[] parts;
	private final boolean flat;
	/** Around all of it. */
	public final QuadRect bounds;
	private final double width;
	private final double height;
	private final double rotation;
	private final double centerX;
	private final double centerY;

	private LabelShape(double[] parts, boolean flat, double width, double height, double rotation) {
		this.parts = parts;
		this.flat = flat;
		this.width = width;
		this.height = height;
		this.rotation = rotation;
		double left = parts[0], top = parts[1], right = parts[2], bottom = parts[3];
		for (int i = 4; i < parts.length; i += 4) {
			left = Math.min(left, parts[i]);
			top = Math.min(top, parts[i + 1]);
			right = Math.max(right, parts[i + 2]);
			bottom = Math.max(bottom, parts[i + 3]);
		}
		bounds = new QuadRect(left, top, right, bottom);
		centerX = bounds.centerX();
		centerY = bounds.centerY();
	}

	/** A text that is written straight. The rotation is the one of its road, to tell where the same name comes again. */
	public static LabelShape box(double left, double top, double right, double bottom, double rotation) {
		return new LabelShape(new double[] {left, top, right, bottom}, true, right - left, bottom - top, rotation);
	}

	/**
	 * A text in the middle of a line, as Android draws it with Align.CENTER.
	 *
	 * @param line   x and y of its points, in the direction of the text
	 * @param offset how far the text is below the line
	 */
	public static LabelShape onLine(float[] line, double width, double height, double offset) {
		double length = 0;
		for (int i = 2; i < line.length; i += 2) {
			length += Math.hypot(line[i] - line[i - 2], line[i + 1] - line[i - 1]);
		}
		double half = height / 2;
		double first = (length - width) / 2 + half;
		double last = Math.max(first, (length + width) / 2 - half);
		int count = (int) Math.ceil((last - first) / Math.max(1, half)) + 1;
		double[] parts = new double[count * 4];
		int segment = 2;
		double before = 0;
		double rotation = Math.atan2(line[line.length - 1] - line[1], line[line.length - 2] - line[0]);
		for (int i = 0; i < count; i++) {
			double at = count == 1 ? length / 2 : first + (last - first) * i / (count - 1);
			double part = Math.hypot(line[segment] - line[segment - 2], line[segment + 1] - line[segment - 1]);
			while (before + part < at && segment + 2 < line.length) {
				before += part;
				segment += 2;
				part = Math.hypot(line[segment] - line[segment - 2], line[segment + 1] - line[segment - 1]);
			}
			double dx = part == 0 ? 1 : (line[segment] - line[segment - 2]) / part;
			double dy = part == 0 ? 0 : (line[segment + 1] - line[segment - 1]) / part;
			double x = line[segment - 2] + dx * (at - before) - dy * offset;
			double y = line[segment - 1] + dy * (at - before) + dx * offset;
			// As wide as a turned piece of the text
			double reach = half * (Math.abs(dx) + Math.abs(dy));
			parts[i * 4] = x - reach;
			parts[i * 4 + 1] = y - reach;
			parts[i * 4 + 2] = x + reach;
			parts[i * 4 + 3] = y + reach;
		}
		return new LabelShape(parts, false, width, height, rotation);
	}

	/** Two straight texts need the space gapX and gapY between them, and next to a name on a road gap is enough. */
	public boolean overlaps(LabelShape other, double gapX, double gapY, double gap) {
		boolean both = flat && other.flat;
		double x = both ? gapX : gap;
		double y = both ? gapY : gap;
		if (!near(bounds, other.bounds.left, other.bounds.top, other.bounds.right, other.bounds.bottom, x, y)) {
			return false;
		}
		for (int i = 0; i < parts.length; i += 4) {
			for (int k = 0; k < other.parts.length; k += 4) {
				if (parts[i] - x < other.parts[k + 2] && other.parts[k] - x < parts[i + 2]
						&& parts[i + 1] - y < other.parts[k + 3] && other.parts[k + 1] - y < parts[i + 3]) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean near(QuadRect a, double left, double top, double right, double bottom, double x, double y) {
		return a.left - x < right && left - x < a.right && a.top - y < bottom && top - y < a.bottom;
	}

	/** Whether the same name so close by is one too many: along the road or beside it. */
	public boolean repeats(LabelShape other, double along, double beside) {
		double dx = other.centerX - centerX;
		double dy = other.centerY - centerY;
		double cos = Math.cos(rotation);
		double sin = Math.sin(rotation);
		return Math.abs(dx * cos + dy * sin) < (width + other.width) / 2 + along
				&& Math.abs(dy * cos - dx * sin) < (height + other.height) / 2 + beside;
	}
}
