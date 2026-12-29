package net.osmand.plus.backtrack

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import net.osmand.core.android.MapRendererView
import net.osmand.core.jni.MapMarker
import net.osmand.core.jni.MapMarkerBuilder
import net.osmand.core.jni.MapMarkersCollection
import net.osmand.core.jni.PointI
import net.osmand.data.LatLon
import net.osmand.data.PointDescription
import net.osmand.data.RotatedTileBox
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.NativeUtilities
import net.osmand.plus.utils.OsmAndFormatter
import net.osmand.plus.views.OsmandMapTileView
import net.osmand.plus.views.layers.ContextMenuLayer.IContextMenuProvider
import net.osmand.plus.views.layers.MapSelectionResult
import net.osmand.plus.views.layers.MapSelectionRules
import net.osmand.plus.views.layers.base.OsmandMapLayer
import net.osmand.plus.views.layers.core.LocationPointsTileProvider
import net.osmand.util.MapUtils

/** Draws the dots of the general backtrack and the parked car and bike. Tapping one shows when you were there. */
class BacktrackLayer(context: Context) : OsmandMapLayer(context), IContextMenuProvider {

	private val helper by lazy { BacktrackHelper.get(application) }
	private val edge = round(0xE6FFFFFF.toInt())
	private val recent = round(0xFFFF3B30.toInt())
	private val old = round(0xFFFF9B95.toInt())
	private val place = round(0xFF9E0F08.toInt())
	private val oldPlace = round(0xFFC4605A.toInt())
	private val parking = round(BLUE)
	private val cycling = round(0xFF248A3D.toInt())
	private val parkingIcon by lazy { icon(R.drawable.ic_action_parking_dark) }
	private val bikeIcon by lazy { icon(R.drawable.ic_action_bicycle_dark) }
	private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		textSize = AndroidUtils.spToPx(context, 13f).toFloat()
		textAlign = Paint.Align.CENTER
		strokeJoin = Paint.Join.ROUND
	}
	private var chip: TextView? = null

	/** For the map that the graphics chip draws: it has to move the dots itself, or they come after it. */
	private var points: List<LocationPointsTileProvider> = emptyList()
	private var drawnDots: DotsKey? = null
	private var drawnMarkers: List<MarkerKey> = emptyList()

	private data class DotsKey(val shown: ShownDots, val oneDay: Boolean, val hour: Long)
	private data class MarkerKey(val spot: ParkedCar, val beside: ParkedCar?, val text: String?)

	private fun icon(id: Int) = AppCompatResources.getDrawable(context, id)?.mutate()?.apply { setTint(Color.WHITE) }

	private fun round(paintColor: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		color = paintColor
		strokeCap = Paint.Cap.ROUND
	}

	override fun initLayer(view: OsmandMapTileView) {
		super.initLayer(view)
		helper.onDayChanged = { updateChip() }
	}

	override fun onDraw(canvas: Canvas, tileBox: RotatedTileBox, settings: DrawSettings) = Unit

	override fun onPrepareBufferImage(canvas: Canvas, tileBox: RotatedTileBox, settings: DrawSettings) {
		super.onPrepareBufferImage(canvas, tileBox, settings)
		val renderer = mapRenderer
		val shown = dots(tileBox)
		val markers = markers(tileBox, renderer)
		// Two distances beside each other would run together, and they are the same anyway
		val texts = markers.mapIndexed { index, marker -> if (tileBox.zoom >= LABEL_ZOOM && (index == 0 ||
			Math.hypot((marker.x - markers[0].x).toDouble(), (marker.y - markers[0].y).toDouble()) > label.textSize * 5)) distance(marker.spot) else null }
		if (renderer == null) {
			shown?.let { drawDots(canvas, tileBox, it) }
			markers.forEachIndexed { index, marker -> drawParked(canvas, marker.spot, marker.x, marker.y, texts[index]) }
			return
		}
		if (mapRendererChanged || mapActivityInvalidated) clearSymbols()
		mapRendererChanged = false
		mapActivityInvalidated = false
		showDots(renderer, shown)
		showParked(renderer, markers.mapIndexed { index, marker -> MarkerKey(marker.spot, marker.beside, texts[index]) })
	}

	private fun isRecent(time: Long) = helper.day != null || time >= System.currentTimeMillis() - DateUtils.DAY_IN_MILLIS

	private fun showDots(renderer: MapRendererView, shown: ShownDots?) {
		val key = shown?.let { DotsKey(it, helper.day != null, System.currentTimeMillis() / DateUtils.HOUR_IN_MILLIS) }
		if (key == drawnDots) return
		drawnDots = key
		val before = points
		points = if (shown == null) emptyList() else {
			val (new, old) = shown.dots.partition { isRecent(it.time) }
			val (newPlaces, oldPlaces) = shown.stays.partition { isRecent(it.departure) }
			// A lower number is drawn on top
			listOf(Triple(old.map { LatLon(it.lat, it.lon) }, dot(this.old, 1f), pointsOrder),
				Triple(new.map { LatLon(it.lat, it.lon) }, dot(recent, 1f), pointsOrder - 1),
				Triple(oldPlaces.map { LatLon(it.lat, it.lon) }, dot(oldPlace, PLACE_SIZE), pointsOrder - 2),
				Triple(newPlaces.map { LatLon(it.lat, it.lon) }, dot(place, PLACE_SIZE), pointsOrder - 3))
				.filter { it.first.isNotEmpty() }
				.map { (places, bitmap, order) -> LocationPointsTileProvider(order, places, bitmap).also { it.drawPoints(renderer) } }
		}
		if (before.isEmpty()) return
		// The new ones need a moment to appear
		if (shown == null) before.forEach { it.clearPoints(renderer) }
		else application.runInUIThread({ if (mapRenderer === renderer) before.forEach { it.clearPoints(renderer) } }, SWAP_TIME)
	}

	private fun dot(paint: Paint, scale: Float): Bitmap {
		val size = AndroidUtils.dpToPxF(context, DOT) * scale
		val full = Math.ceil((size * EDGE).toDouble()).toInt()
		val bitmap = Bitmap.createBitmap(full, full, Bitmap.Config.ARGB_8888)
		val canvas = Canvas(bitmap)
		canvas.drawCircle(full / 2f, full / 2f, size * EDGE / 2, edge)
		canvas.drawCircle(full / 2f, full / 2f, size / 2, paint)
		return bitmap
	}

	private fun showParked(renderer: MapRendererView, markers: List<MarkerKey>) {
		if (markers == drawnMarkers) return
		drawnMarkers = markers
		val before = mapMarkersCollection
		mapMarkersCollection = null
		if (markers.isNotEmpty()) {
			val collection = MapMarkersCollection()
			val half = AndroidUtils.dpToPxF(context, 14f) * 1.15f
			for ((index, marker) in markers.withIndex()) {
				// The middle of the picture is on the spot, also when the icon is moved aside or has text below
				val shift = if (marker.beside != null) AndroidUtils.dpToPxF(context, 32f) else 0f
				val width = maxOf(half, (marker.text?.let { label.measureText(it) } ?: 0f) / 2 + label.textSize) + shift
				val height = half + 2 * label.textSize
				val bitmap = Bitmap.createBitmap((width * 2).toInt(), (height * 2).toInt(), Bitmap.Config.ARGB_8888)
				drawParked(Canvas(bitmap), marker.spot, bitmap.width / 2f + shift, bitmap.height / 2f, marker.text)
				val at = marker.beside ?: marker.spot
				MapMarkerBuilder()
					.setPosition(PointI(MapUtils.get31TileNumberX(at.lon), MapUtils.get31TileNumberY(at.lat)))
					.setIsHidden(false)
					.setBaseOrder(pointsOrder - 10 - index)
					.setPinIcon(NativeUtilities.createSkImageFromBitmap(bitmap))
					.setPinIconVerticalAlignment(MapMarker.PinIconVerticalAlignment.CenterVertical)
					.setPinIconHorisontalAlignment(MapMarker.PinIconHorisontalAlignment.CenterHorizontal)
					.buildAndAddToCollection(collection)
			}
			renderer.addSymbolsProvider(collection)
			mapMarkersCollection = collection
		}
		before?.let { renderer.removeSymbolsProvider(it) }
	}

	private fun clearSymbols() {
		clearMapMarkersCollections()
		mapMarkersCollection = null
		mapRenderer?.let { renderer -> points.forEach { it.clearPoints(renderer) } }
		points = emptyList()
		drawnDots = null
		drawnMarkers = emptyList()
	}

	override fun cleanupResources() {
		super.cleanupResources()
		clearSymbols()
	}

	/** A chosen day is shown even when the dots are off. */
	private fun dots(tileBox: RotatedTileBox) = if (helper.day != null || application.settings.BACKTRACK_SHOW.get())
		helper.shown(tileBox.latLonBounds, tileBox.zoom) else null

	private fun drawDots(canvas: Canvas, tileBox: RotatedTileBox, shown: ShownDots) {
		val dayStart = if (helper.day != null) 0L else System.currentTimeMillis() - DateUtils.DAY_IN_MILLIS
		val bounds = tileBox.latLonBounds
		val points = FloatArray(shown.dots.size * 2)
		var front = 0
		var end = points.size
		// Red for the last day from the front of the list, light red for older ones from the back
		for (dot in shown.dots) {
			if (dot.lat > bounds.top || dot.lat < bounds.bottom || dot.lon < bounds.left || dot.lon > bounds.right) continue
			val point = NativeUtilities.getElevatedPixelFromLatLon(null, tileBox, dot.lat, dot.lon)
			if (dot.time >= dayStart) {
				points[front++] = point.x
				points[front++] = point.y
			} else {
				points[--end] = point.y
				points[--end] = point.x
			}
		}
		val size = AndroidUtils.dpToPxF(context, DOT)
		edge.strokeWidth = size * EDGE
		recent.strokeWidth = size
		old.strokeWidth = size
		canvas.drawPoints(points, end, points.size - end, edge)
		canvas.drawPoints(points, 0, front, edge)
		canvas.drawPoints(points, end, points.size - end, old)
		canvas.drawPoints(points, 0, front, recent)
		// One larger dark red dot for each place where the user stayed. The newest is on top.
		for (stay in shown.stays.asReversed()) {
			if (stay.lat > bounds.top || stay.lat < bounds.bottom || stay.lon < bounds.left || stay.lon > bounds.right) continue
			val point = NativeUtilities.getElevatedPixelFromLatLon(null, tileBox, stay.lat, stay.lon)
			canvas.drawCircle(point.x, point.y, size * PLACE_SIZE * EDGE / 2, edge)
			canvas.drawCircle(point.x, point.y, size * PLACE_SIZE / 2, if (stay.departure >= dayStart) place else oldPlace)
		}
	}

	private class Marker(val spot: ParkedCar, val x: Float, val y: Float, val beside: ParkedCar? = null)

	/** Where the car and the bike are drawn: beside each other when they are too close for two icons. */
	private fun markers(tileBox: RotatedTileBox, renderer: MapRendererView?): List<Marker> {
		val size = AndroidUtils.dpToPxF(context, 32f)
		val markers = ArrayList<Marker>()
		for (spot in listOfNotNull(helper.car, helper.bike)) {
			if (!tileBox.containsLatLon(spot.lat, spot.lon)) continue
			val point = NativeUtilities.getElevatedPixelFromLatLon(renderer, tileBox, spot.lat, spot.lon)
			val covered = markers.any { Math.hypot((it.x - point.x).toDouble(), (it.y - point.y).toDouble()) < size }
			markers.add(if (covered) Marker(spot, markers[0].x + size, markers[0].y, markers[0].spot) else Marker(spot, point.x, point.y))
		}
		return markers
	}

	private fun distance(spot: ParkedCar): String? {
		val here = application.locationProvider.lastKnownLocation ?: return null
		val metres = Geo.distance(here.latitude, here.longitude, spot.lat, spot.lon)
		return if (metres < 30) null else OsmAndFormatter.getFormattedDistance(metres.toFloat(), application)
	}

	private fun drawParked(canvas: Canvas, spot: ParkedCar, x: Float, y: Float, text: String?) {
		val radius = AndroidUtils.dpToPxF(context, 14f)
		canvas.drawCircle(x, y, radius * 1.15f, edge)
		canvas.drawCircle(x, y, radius, if (spot.bike) cycling else parking)
		(if (spot.bike) bikeIcon else parkingIcon)?.let {
			val half = (radius * 0.68f).toInt()
			it.setBounds(x.toInt() - half, y.toInt() - half, x.toInt() + half, y.toInt() + half)
			it.draw(canvas)
		}
		if (text == null) return
		val below = y + radius * 1.15f + label.textSize
		label.style = Paint.Style.STROKE
		label.strokeWidth = AndroidUtils.dpToPxF(context, 3f)
		label.color = Color.WHITE
		canvas.drawText(text, x, below, label)
		label.style = Paint.Style.FILL
		label.color = 0xFF1C1C1E.toInt()
		canvas.drawText(text, x, below, label)
	}

	override fun drawInScreenPixels() = true

	override fun destroyLayer() {
		super.destroyLayer()
		helper.onDayChanged = null
	}

	override fun setMapActivity(mapActivity: MapActivity?) {
		if (mapActivity == null) removeChip()
		super.setMapActivity(mapActivity)
		if (mapActivity != null) updateChip()
	}

	/** While one day is shown, a label at the top says which and goes back to normal when tapped. */
	private fun updateChip() {
		removeChip()
		val day = helper.day ?: return
		val hud = mapActivity?.findViewById<ViewGroup>(R.id.map_hud_layout) ?: return
		fun dp(size: Int) = AndroidUtils.dpToPx(hud.context, size.toFloat())
		val panel = hud.findViewById<View>(R.id.top_widgets_panel)
		chip = TextView(hud.context).apply {
			text = context.getString(R.string.backtrack_day_shown, BacktrackActions.dayName(context, day.from))
			contentDescription = context.getString(R.string.backtrack_day_hide)
			textSize = 15f
			setTextColor(Color.WHITE)
			gravity = Gravity.CENTER
			setPadding(dp(16), 0, dp(16), 0)
			minHeight = dp(40)
			elevation = dp(2).toFloat()
			background = GradientDrawable().apply {
				setColor(BLUE)
				cornerRadius = dp(20).toFloat()
			}
			setOnClickListener { helper.showDay(null) }
			// Stay below the widgets at the top
			translationY = if (panel != null && panel.isShown) panel.height.toFloat() else 0f
			val follow = View.OnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ -> translationY = (bottom - top).toFloat() }
			addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
				override fun onViewAttachedToWindow(v: View) {
					panel?.addOnLayoutChangeListener(follow)
				}

				override fun onViewDetachedFromWindow(v: View) {
					panel?.removeOnLayoutChangeListener(follow)
				}
			})
		}
		hud.addView(chip, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
			Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(12) })
	}

	private fun removeChip() {
		chip?.let { (it.parent as? ViewGroup)?.removeView(it) }
		chip = null
	}

	override fun collectObjectsFromPoint(result: MapSelectionResult, rules: MapSelectionRules) {
		val point = result.point
		val box = result.tileBox
		val renderer = mapRenderer
		fun apart(lat: Double, lon: Double): Double {
			val pixel = NativeUtilities.getElevatedPixelFromLatLon(renderer, box, lat, lon)
			return Math.hypot((pixel.x - point.x).toDouble(), (pixel.y - point.y).toDouble())
		}
		val reach = AndroidUtils.dpToPxF(context, 14f).toDouble()
		val marker = markers(box, renderer).map { it to Math.hypot((it.x - point.x).toDouble(), (it.y - point.y).toDouble()) }
			.filter { it.second <= reach * 1.3 }.minByOrNull { it.second }?.first
		if (marker != null) return result.collect(marker.spot, this)
		val shown = dots(box) ?: return
		shown.stays.map { it to apart(it.lat, it.lon) }.filter { it.second <= reach }.minByOrNull { it.second }
			?.let { return result.collect(it.first, this) }
		shown.dots.map { it to apart(it.lat, it.lon) }.filter { it.second <= reach }.minByOrNull { it.second }
			?.let { result.collect(it.first, this) }
	}

	override fun getObjectLocation(o: Any?): LatLon? = when (o) {
		is BacktrackDot -> LatLon(o.lat, o.lon)
		is Stay -> LatLon(o.lat, o.lon)
		is ParkedCar -> LatLon(o.lat, o.lon)
		else -> null
	}

	override fun getObjectName(o: Any?): PointDescription? {
		val name = when (o) {
			is BacktrackDot -> context.getString(R.string.backtrack_dot, BacktrackActions.moment(context, o.time))
			is Stay -> (helper.names.favourites()(o.lat, o.lon, o.name) ?: context.getString(R.string.backtrack_stay)) +
				" · " + BacktrackActions.times(context, o)
			is ParkedCar -> BacktrackActions.name(context, o) + " · " + BacktrackActions.moment(context, o.time)
			else -> return null
		}
		return PointDescription(PointDescription.POINT_TYPE_LOCATION, name)
	}

	private companion object {
		val BLUE = 0xFF007AFF.toInt()
		const val LABEL_ZOOM = 12
		const val DOT = 5f
		/** The white edge around a dot. */
		const val EDGE = 1.4f
		const val PLACE_SIZE = 2.4f
		const val SWAP_TIME = 700L
	}
}
