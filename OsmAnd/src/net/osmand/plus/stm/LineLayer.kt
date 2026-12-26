package net.osmand.plus.stm

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import net.osmand.core.android.MapRendererView
import net.osmand.core.jni.MapMarker
import net.osmand.core.jni.MapMarkerBuilder
import net.osmand.core.jni.MapMarkersCollection
import net.osmand.core.jni.PointI
import net.osmand.core.jni.QVectorPointI
import net.osmand.core.jni.VectorLineBuilder
import net.osmand.core.jni.VectorLinesCollection
import net.osmand.data.LatLon
import net.osmand.data.RotatedTileBox
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.NativeUtilities
import net.osmand.plus.views.layers.base.OsmandMapLayer
import net.osmand.plus.views.layers.geometry.GeometryWayDrawer
import net.osmand.util.MapUtils

/** The line of the open [LineSheet] with its stops. Draws nothing without one. */
internal class LineLayer(context: Context) : OsmandMapLayer(context) {

	class Shown(val color: Int, val points: List<LatLon>, val stops: List<LatLon>, val marked: LatLon)

	@Volatile private var shown: Shown? = null
	private var drawn: Shown? = null
	private var lines: VectorLinesCollection? = null

	fun show(line: Shown?) {
		if (shown === line) return
		shown = line
		view?.refreshMap()
	}

	override fun onDraw(canvas: Canvas, tileBox: RotatedTileBox, settings: DrawSettings) = Unit

	override fun onPrepareBufferImage(canvas: Canvas, tileBox: RotatedTileBox, settings: DrawSettings) {
		super.onPrepareBufferImage(canvas, tileBox, settings)
		val line = shown
		val renderer = mapRenderer
		if (renderer == null) {
			if (line != null) draw(canvas, tileBox, line)
			return
		}
		if (line === drawn && !mapRendererChanged && !mapActivityInvalidated) return
		clear()
		if (line != null) add(renderer, line)
		drawn = line
		mapRendererChanged = false
		mapActivityInvalidated = false
	}

	private fun add(renderer: MapRendererView, line: Shown) {
		if (line.points.size > 1) {
			val points = QVectorPointI()
			for (point in line.points) points.add(point31(point))
			val scale = GeometryWayDrawer.getVectorLineScale(context)
			val collection = VectorLinesCollection()
			VectorLineBuilder().setPoints(points)
				.setIsHidden(false)
				.setLineId(1)
				.setLineWidth((dp(WIDTH) * scale).toDouble())
				.setOutlineWidth((dp(EDGE) * scale).toDouble())
				.setFillColor(NativeUtilities.createFColorARGB(line.color))
				.setOutlineColor(NativeUtilities.createFColorARGB(Color.WHITE))
				.setApproximationEnabled(false)
				.setBaseOrder(baseOrder)
				.buildAndAddToCollection(collection)
			renderer.addSymbolsProvider(collection)
			lines = collection
		}
		val markers = MapMarkersCollection()
		fun mark(stops: List<LatLon>, marked: Boolean, order: Int) {
			val bitmap = dot(line.color, marked)
			for (stop in stops) MapMarkerBuilder()
				.setPosition(point31(stop))
				.setIsHidden(false)
				.setBaseOrder(order)
				.setPinIcon(NativeUtilities.createSkImageFromBitmap(bitmap))
				.setPinIconVerticalAlignment(MapMarker.PinIconVerticalAlignment.CenterVertical)
				.setPinIconHorisontalAlignment(MapMarker.PinIconHorisontalAlignment.CenterHorizontal)
				.buildAndAddToCollection(markers)
		}
		mark(line.stops.filter { it != line.marked }, false, pointsOrder - 1)
		mark(listOf(line.marked), true, pointsOrder - 2)
		renderer.addSymbolsProvider(markers)
		mapMarkersCollection = markers
	}

	private fun point31(point: LatLon) = PointI(MapUtils.get31TileNumberX(point.longitude), MapUtils.get31TileNumberY(point.latitude))

	/** For a map without OpenGL. */
	private fun draw(canvas: Canvas, box: RotatedTileBox, line: Shown) {
		val path = Path()
		for ((index, point) in line.points.withIndex()) {
			val x = box.getPixXFromLatLon(point.latitude, point.longitude)
			val y = box.getPixYFromLatLon(point.latitude, point.longitude)
			if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
		}
		val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
			style = Paint.Style.STROKE
			strokeJoin = Paint.Join.ROUND
			strokeCap = Paint.Cap.ROUND
		}
		paint.color = Color.WHITE
		paint.strokeWidth = dp(WIDTH + 2 * EDGE)
		canvas.drawPath(path, paint)
		paint.color = line.color
		paint.strokeWidth = dp(WIDTH)
		canvas.drawPath(path, paint)
		val plain = dot(line.color, false)
		val marked = dot(line.color, true)
		for (stop in line.stops.filter { it != line.marked } + line.marked) {
			val bitmap = if (stop == line.marked) marked else plain
			canvas.drawBitmap(bitmap, box.getPixXFromLatLon(stop.latitude, stop.longitude) - bitmap.width / 2f,
				box.getPixYFromLatLon(stop.latitude, stop.longitude) - bitmap.height / 2f, null)
		}
	}

	/** White inside for a stop, and larger and filled for the one that was tapped. */
	private fun dot(color: Int, marked: Boolean): Bitmap {
		val radius = dp(if (marked) 9f else 5f)
		val bitmap = Bitmap.createBitmap((radius * 2).toInt(), (radius * 2).toInt(), Bitmap.Config.ARGB_8888)
		val canvas = Canvas(bitmap)
		val paint = Paint(Paint.ANTI_ALIAS_FLAG)
		val center = bitmap.width / 2f
		paint.color = if (marked) Color.WHITE else color
		canvas.drawCircle(center, center, center, paint)
		paint.color = if (marked) color else Color.WHITE
		canvas.drawCircle(center, center, center - dp(if (marked) 3f else 1.5f), paint)
		return bitmap
	}

	private fun dp(value: Float) = AndroidUtils.dpToPxF(context, value)

	private fun clear() {
		clearMapMarkersCollections()
		lines?.let { mapRenderer?.removeSymbolsProvider(it) }
		lines = null
		drawn = null
	}

	override fun cleanupResources() {
		super.cleanupResources()
		clear()
	}

	override fun drawInScreenPixels() = true

	private companion object {
		const val WIDTH = 5f
		const val EDGE = 1.5f
	}
}
