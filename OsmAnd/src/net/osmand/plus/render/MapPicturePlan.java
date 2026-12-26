package net.osmand.plus.render;

import net.osmand.data.LatLon;
import net.osmand.data.RotatedTileBox;

/**
 * Tells which part of the map the software renderer draws next, and when, so that a moving map runs into its blank edge
 * as rarely as possible. No Android here, see tools/local-map/tests/MapPicturePlanTest.java.
 */
public class MapPicturePlan {

	private static final float MAX_ROTATION = 25;
	private static final float MAX_ROTATION_WHILE_DRAWING = 60;
	private static final int MAX_DRAWING_TIME = 3000;
	/** Longest time between two calls while the map moves, see OsmandMapTileView.MAX_BUFFER_AGE. */
	private static final int CALL_INTERVAL = 250;
	private static final int STOPPED_AFTER = 2 * CALL_INTERVAL;
	private static final int SHIFT_TIME = 4000;
	/** The part of the room around the screen that moves to the side the map goes to. */
	private static final double MAX_SHIFT = 0.6;

	private RotatedTileBox asked;
	private long askedAt;
	private long drawingTime = 1000;

	private RotatedTileBox lastView;
	private long lastTime;
	// pixels per millisecond on the screen
	private double speedX;
	private double speedY;

	/**
	 * @param view    what is on the screen
	 * @param drawn   the last picture that was drawn or begun, null if there is none
	 * @param drawing whether a picture is being drawn now
	 * @param force   the map has to be drawn again even if there is a picture of this place
	 * @param ahead   whether a picture may be drawn before it is needed
	 * @return the box to draw now, which stops the running drawing, or null
	 */
	public synchronized RotatedTileBox next(RotatedTileBox view, RotatedTileBox drawn, boolean drawing, boolean force, boolean ahead, long now) {
		updateSpeed(view, now);
		if (force) {
			return ask(view, now);
		}
		RotatedTileBox picture = drawing && asked != null ? asked : drawn;
		if (picture == null || !sameScale(picture, view)) {
			return ask(view, now);
		}
		float rotation = rotationBetween(picture, view);
		if (rotation > MAX_ROTATION || !picture.containsTileBox(view)) {
			// a picture that is still of use is finished: begun again and again it would never be seen
			boolean finish = drawing && rotation <= MAX_ROTATION_WHILE_DRAWING && (isMoving() || now - askedAt > drawingTime / 2)
					&& coversHalf(picture, view);
			return finish ? null : ask(view, now);
		}
		if (ahead && !drawing && isMoving()) {
			long time = drawingTime + CALL_INTERVAL;
			RotatedTileBox later = shifted(view, limit(speedX * time, roomX(view)), limit(speedY * time, roomY(view)));
			if (!picture.containsTileBox(later)) {
				return ask(view, now);
			}
		}
		return null;
	}

	/** While fingers zoom, the picture of the next zoom level is drawn as soon as nothing else is. */
	public synchronized RotatedTileBox nextWhileZooming(RotatedTileBox view, RotatedTileBox drawn, boolean drawing, long now) {
		lastView = null;
		speedX = speedY = 0;
		if (drawing || drawn != null && sameScale(drawn, view)) {
			return null;
		}
		return ask(view, now);
	}

	/** The picture asked for last was finished. */
	public synchronized void drawn(long now) {
		if (asked != null) {
			drawingTime = Math.min(MAX_DRAWING_TIME, now - askedAt);
		}
	}

	private RotatedTileBox ask(RotatedTileBox view, long now) {
		RotatedTileBox box = shifted(view, limit(speedX * SHIFT_TIME, MAX_SHIFT * roomX(view)),
				limit(speedY * SHIFT_TIME, MAX_SHIFT * roomY(view)));
		// a zoom animation would put the picture in the wrong place
		box.setZoomAndAnimation(box.getZoom(), 0);
		box.increasePixelDimensions(roomX(view), roomY(view));
		asked = box;
		askedAt = now;
		return box.copy();
	}

	private void updateSpeed(RotatedTileBox view, long now) {
		long time = now - lastTime;
		if (lastView == null || !sameScale(lastView, view) || time > STOPPED_AFTER) {
			speedX = speedY = 0;
		} else {
			double x = view.getCenterPixelX() - view.getPixXFromTile(lastView.getCenterTileX(), lastView.getCenterTileY(), lastView.getZoom());
			double y = view.getCenterPixelY() - view.getPixYFromTile(lastView.getCenterTileX(), lastView.getCenterTileY(), lastView.getZoom());
			if (Math.abs(x) < 1 && Math.abs(y) < 1) {
				if (time < CALL_INTERVAL / 2) {
					return;
				}
				speedX = speedY = 0;
			} else if (time < 8) {
				return;
			} else {
				boolean first = speedX == 0 && speedY == 0;
				speedX = first ? x / time : (speedX + x / time) / 2;
				speedY = first ? y / time : (speedY + y / time) / 2;
			}
		}
		lastView = view.copy();
		lastTime = now;
	}

	private boolean isMoving() {
		return speedX != 0 || speedY != 0;
	}

	public static boolean sameScale(RotatedTileBox a, RotatedTileBox b) {
		return a.getZoom() == b.getZoom() && a.getMapDensity() == b.getMapDensity();
	}

	/** Whether a picture of one box fits the other without scaling. */
	public static boolean isSameSize(RotatedTileBox a, RotatedTileBox b) {
		return sameScale(a, b) && a.getZoomAnimation() == b.getZoomAnimation() && a.getZoomFloatPart() == b.getZoomFloatPart();
	}

	/** Where the left edge of a picture is on the screen, for boxes of the same size and rotation. */
	public static float offsetX(RotatedTileBox picture, RotatedTileBox view) {
		return view.getPixXFromTile(picture.getCenterTileX(), picture.getCenterTileY(), picture.getZoom()) - picture.getCenterPixelX();
	}

	public static float offsetY(RotatedTileBox picture, RotatedTileBox view) {
		return view.getPixYFromTile(picture.getCenterTileX(), picture.getCenterTileY(), picture.getZoom()) - picture.getCenterPixelY();
	}

	private static int roomX(RotatedTileBox view) {
		return view.getPixWidth() / 3;
	}

	private static int roomY(RotatedTileBox view) {
		return view.getPixHeight() / 4;
	}

	private static double limit(double value, double max) {
		return Math.max(-max, Math.min(max, value));
	}

	private static float rotationBetween(RotatedTileBox a, RotatedTileBox b) {
		float diff = Math.abs(a.getRotate() - b.getRotate()) % 360;
		return Math.min(diff, 360 - diff);
	}

	private static RotatedTileBox shifted(RotatedTileBox view, double x, double y) {
		RotatedTileBox box = view.copy();
		if (x != 0 || y != 0) {
			LatLon center = view.getLatLonFromPixel((float) (view.getCenterPixelX() + x), (float) (view.getCenterPixelY() + y));
			// not over the edge of the world
			if (Math.abs(center.getLongitude()) < 180 && Math.abs(center.getLatitude()) < 85) {
				box.setLatLonCenter(center.getLatitude(), center.getLongitude());
			}
		}
		return box;
	}

	private static boolean coversHalf(RotatedTileBox picture, RotatedTileBox view) {
		int inside = 0;
		for (int i = 0; i < 25; i++) {
			float x = view.getPixWidth() * (i % 5) / 4f;
			float y = view.getPixHeight() * (i / 5) / 4f;
			if (picture.containsLatLon(view.getLatLonFromPixel(x, y))) {
				inside++;
			}
		}
		return inside >= 13;
	}
}
