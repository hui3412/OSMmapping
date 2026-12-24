package net.osmand.plus.backtrack

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.format.DateUtils
import net.osmand.core.android.MapRendererView
import net.osmand.data.LatLon
import net.osmand.data.PointDescription
import net.osmand.data.RotatedTileBox
import net.osmand.plus.R
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.NativeUtilities
import net.osmand.plus.views.layers.ContextMenuLayer.IContextMenuProvider
import net.osmand.plus.views.layers.MapSelectionResult
import net.osmand.plus.views.layers.MapSelectionRules
import net.osmand.plus.views.layers.base.OsmandMapLayer

/** Draws the dots of the general backtrack. Tapping one shows when you were there. */
class BacktrackLayer(context: Context) : OsmandMapLayer(context), IContextMenuProvider {

	private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
	private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt() }

	override fun onDraw(canvas: Canvas, tileBox: RotatedTileBox, settings: DrawSettings) = Unit

	override fun onPrepareBufferImage(canvas: Canvas, tileBox: RotatedTileBox, settings: DrawSettings) {
		val app = application
		if (!app.settings.BACKTRACK_SHOW.get()) return
		val radius = AndroidUtils.dpToPxF(context, 4f)
		val dayAgo = System.currentTimeMillis() - DateUtils.DAY_IN_MILLIS
		val seen = visible(tileBox, radius * 1.5f)
		for ((dot, x, y) in seen) canvas.drawCircle(x, y, radius * 1.4f, edge)
		for ((dot, x, y) in seen) {
			// Blue for the last day, grey for older ones
			fill.color = if (dot.time >= dayAgo) 0xFF007AFF.toInt() else 0xFF8E8E93.toInt()
			canvas.drawCircle(x, y, radius, fill)
		}
	}

	private data class Spot(val dot: BacktrackDot, val x: Float, val y: Float)

	/** Newest dots first, leaving out those that would cover one already placed. */
	private fun visible(box: RotatedTileBox, spacing: Float): List<Spot> {
		val bounds = box.latLonBounds
		val taken = HashSet<Long>()
		val spots = ArrayList<Spot>()
		val renderer: MapRendererView? = mapRenderer
		for (dot in BacktrackHelper.get(application).dots.asReversed()) {
			if (dot.lat > bounds.top || dot.lat < bounds.bottom || dot.lon < bounds.left || dot.lon > bounds.right) continue
			val point = NativeUtilities.getElevatedPixelFromLatLon(renderer, box, dot.lat, dot.lon)
			val cell = (point.x / spacing).toLong() * 100_000L + (point.y / spacing).toLong()
			if (taken.add(cell)) spots.add(Spot(dot, point.x, point.y))
			if (spots.size >= MAX_DOTS) break
		}
		return spots
	}

	override fun drawInScreenPixels() = true

	override fun destroyLayer() = Unit

	override fun collectObjectsFromPoint(result: MapSelectionResult, rules: MapSelectionRules) {
		if (!application.settings.BACKTRACK_SHOW.get()) return
		val point = result.point
		val reach = AndroidUtils.dpToPxF(context, 14f)
		visible(result.tileBox, 1f)
			.map { it to Math.hypot((it.x - point.x).toDouble(), (it.y - point.y).toDouble()) }
			.filter { it.second <= reach }.minByOrNull { it.second }
			?.let { result.collect(it.first.dot, this) }
	}

	override fun getObjectLocation(o: Any?): LatLon? = (o as? BacktrackDot)?.let { LatLon(it.lat, it.lon) }

	override fun getObjectName(o: Any?): PointDescription? = (o as? BacktrackDot)?.let {
		val time = DateUtils.formatDateTime(context, it.time, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or
			DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL)
		PointDescription(PointDescription.POINT_TYPE_LOCATION, context.getString(R.string.backtrack_dot, time))
	}

	private companion object {
		const val MAX_DOTS = 3000
	}
}
