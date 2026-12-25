package net.osmand.plus.views.layers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import net.osmand.core.jni.MapMarker
import net.osmand.core.jni.MapMarkerBuilder
import net.osmand.core.jni.MapMarkersCollection
import net.osmand.core.jni.PointI
import net.osmand.core.jni.QVectorPointI
import net.osmand.core.jni.VectorLineBuilder
import net.osmand.core.jni.VectorLinesCollection
import net.osmand.data.RotatedTileBox
import net.osmand.plus.R
import net.osmand.plus.routing.OtherRoutes
import net.osmand.plus.routing.OtherRoutesRules
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.NativeUtilities
import net.osmand.plus.views.layers.base.OsmandMapLayer
import net.osmand.plus.views.layers.geometry.GeometryWayDrawer
import net.osmand.util.MapUtils
import kotlin.math.abs

/** The routes that were not chosen: grey lines below the blue one, each with a label such as "+3 min". */
class OtherRoutesLayer(context: Context) : OsmandMapLayer(context) {

	private val routes get() = OtherRoutes.of(application)
	private var lines: VectorLinesCollection? = null
	private var labels: MapMarkersCollection? = null
	private var drawn: List<OtherRoutes.Choice>? = null
	private var drawnChosen = -1
	private var drawnNight = false

	private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		style = Paint.Style.STROKE
		strokeCap = Paint.Cap.ROUND
		strokeJoin = Paint.Join.ROUND
	}

	override fun onDraw(canvas: Canvas, tileBox: RotatedTileBox, settings: DrawSettings) = Unit

	override fun onPrepareBufferImage(canvas: Canvas, tileBox: RotatedTileBox, settings: DrawSettings) {
		super.onPrepareBufferImage(canvas, tileBox, settings)
		val shown = routes.shown()
		val renderer = mapRenderer
		if (renderer == null) {
			if (shown != null) draw(canvas, tileBox, shown, settings.isNightMode)
		} else if (shown == null) {
			remove()
		} else if (drawn !== shown.choices || drawnChosen != shown.chosen || drawnNight != settings.isNightMode
			|| mapActivityInvalidated || mapRendererChanged) {
			remove()
			add(shown, settings.isNightMode)
		}
		mapActivityInvalidated = false
		mapRendererChanged = false
	}

	private fun lineColor(night: Boolean) = if (night) 0xFF7C8694.toInt() else 0xFF8D98A7.toInt()

	private fun lineWidth() = AndroidUtils.dpToPxF(context, 8f)

	private inline fun eachOther(shown: OtherRoutes.Shown, action: (OtherRoutes.Choice, String) -> Unit) {
		val chosen = shown.choices[shown.chosen]
		shown.choices.forEachIndexed { index, choice ->
			if (index == shown.chosen) return@forEachIndexed
			val minutes = OtherRoutesRules.minutesMore(choice.seconds, chosen.seconds)
			action(choice, when {
				minutes > 0 -> context.getString(R.string.other_routes_slower, minutes)
				minutes < 0 -> context.getString(R.string.other_routes_faster, -minutes)
				else -> context.getString(R.string.other_routes_same)
			})
		}
	}

	private fun add(shown: OtherRoutes.Shown, night: Boolean) {
		val renderer = mapRenderer ?: return
		val newLines = VectorLinesCollection()
		val newLabels = MapMarkersCollection()
		val width = lineWidth().toDouble() * GeometryWayDrawer.getVectorLineScale(application)
		var id = 1
		eachOther(shown) { choice, text ->
			val points = QVectorPointI()
			for (place in choice.route.immutableAllLocations) points.add(point31(place.latitude, place.longitude))
			VectorLineBuilder()
				.setBaseOrder(baseOrder)
				.setIsHidden(false)
				.setLineId(id++)
				.setLineWidth(width)
				.setPoints(points)
				.setFillColor(NativeUtilities.createFColorARGB(lineColor(night)))
				.setApproximationEnabled(false)
				.buildAndAddToCollection(newLines)
			MapMarkerBuilder()
				.setPosition(point31(choice.place.latitude, choice.place.longitude))
				.setIsHidden(false)
				.setBaseOrder(pointsOrder)
				.setIsAccuracyCircleSupported(false)
				.setPinIconHorisontalAlignment(MapMarker.PinIconHorisontalAlignment.CenterHorizontal)
				.setPinIconVerticalAlignment(MapMarker.PinIconVerticalAlignment.CenterVertical)
				.setPinIcon(NativeUtilities.createSkImageFromBitmap(label(text, night)))
				.buildAndAddToCollection(newLabels)
		}
		renderer.addSymbolsProvider(newLines)
		renderer.addSymbolsProvider(newLabels)
		lines = newLines
		labels = newLabels
		drawn = shown.choices
		drawnChosen = shown.chosen
		drawnNight = night
	}

	private fun point31(lat: Double, lon: Double) = PointI(MapUtils.get31TileNumberX(lon), MapUtils.get31TileNumberY(lat))

	private fun remove() {
		val renderer = mapRenderer
		lines?.let { renderer?.removeSymbolsProvider(it) }
		labels?.let { renderer?.removeSymbolsProvider(it) }
		lines = null
		labels = null
		drawn = null
	}

	/** On a map without OpenGL. */
	private fun draw(canvas: Canvas, tileBox: RotatedTileBox, shown: OtherRoutes.Shown, night: Boolean) {
		linePaint.color = lineColor(night)
		linePaint.strokeWidth = lineWidth()
		eachOther(shown) { choice, _ ->
			val path = Path()
			choice.route.immutableAllLocations.forEachIndexed { index, place ->
				val pixel = NativeUtilities.getElevatedPixelFromLatLon(null, tileBox, place.latitude, place.longitude)
				if (index == 0) path.moveTo(pixel.x, pixel.y) else path.lineTo(pixel.x, pixel.y)
			}
			canvas.drawPath(path, linePaint)
		}
		eachOther(shown) { choice, text ->
			val pixel = NativeUtilities.getElevatedPixelFromLatLon(null, tileBox, choice.place.latitude, choice.place.longitude)
			val label = label(text, night)
			canvas.drawBitmap(label, pixel.x - label.width / 2f, pixel.y - label.height / 2f, null)
		}
	}

	private fun label(text: String, night: Boolean): Bitmap {
		fun dp(size: Float) = AndroidUtils.dpToPxF(context, size)
		val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
			textSize = AndroidUtils.spToPxF(context, 13f)
			isFakeBoldText = true
			color = if (night) Color.WHITE else 0xFF1C1C1E.toInt()
		}
		val width = paint.measureText(text) + dp(18f)
		val height = paint.fontSpacing + dp(8f)
		val bitmap = Bitmap.createBitmap(width.toInt(), height.toInt(), Bitmap.Config.ARGB_8888)
		val canvas = Canvas(bitmap)
		val edge = Paint(Paint.ANTI_ALIAS_FLAG)
		val box = RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
		edge.color = lineColor(night)
		canvas.drawRoundRect(box, height / 2, height / 2, edge)
		box.inset(dp(1.5f), dp(1.5f))
		edge.color = if (night) 0xFF2C2C2E.toInt() else Color.WHITE
		canvas.drawRoundRect(box, height / 2, height / 2, edge)
		canvas.drawText(text, dp(9f), height / 2 - (paint.ascent() + paint.descent()) / 2, paint)
		return bitmap
	}

	/** Takes the route that was tapped. False when it was not one of these. */
	fun choose(point: PointF, tileBox: RotatedTileBox): Boolean {
		val shown = routes.shown() ?: return false
		val renderer = mapRenderer
		shown.choices.forEachIndexed { index, choice ->
			val label = NativeUtilities.getElevatedPixelFromLatLon(renderer, tileBox, choice.place.latitude, choice.place.longitude)
			if (index != shown.chosen && abs(label.x - point.x) < AndroidUtils.dpToPxF(context, 34f)
				&& abs(label.y - point.y) < AndroidUtils.dpToPxF(context, 20f)) return routes.choose(choice)
		}
		val reach = AndroidUtils.dpToPxF(context, 14f)
		val place = NativeUtilities.getLatLonFromElevatedPixel(renderer, tileBox, point) ?: return false
		val beside = NativeUtilities.getLatLonFromElevatedPixel(renderer, tileBox, PointF(point.x + reach, point.y)) ?: return false
		val tapped = OtherRoutesRules.tapped(place.latitude, place.longitude, MapUtils.getDistance(place, beside),
			shown.choices.map { it.line }, shown.chosen)
		return tapped != null && tapped != shown.chosen && routes.choose(shown.choices[tapped])
	}

	override fun drawInScreenPixels() = true

	override fun cleanupResources() {
		super.cleanupResources()
		remove()
	}
}
