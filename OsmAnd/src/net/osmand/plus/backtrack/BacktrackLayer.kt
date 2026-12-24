package net.osmand.plus.backtrack

import android.content.Context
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
import net.osmand.data.LatLon
import net.osmand.data.PointDescription
import net.osmand.data.RotatedTileBox
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.NativeUtilities
import net.osmand.plus.views.OsmandMapTileView
import net.osmand.plus.views.layers.ContextMenuLayer.IContextMenuProvider
import net.osmand.plus.views.layers.MapSelectionResult
import net.osmand.plus.views.layers.MapSelectionRules
import net.osmand.plus.views.layers.base.OsmandMapLayer

/** Draws the dots of the general backtrack and the parked car. Tapping one shows when you were there. */
class BacktrackLayer(context: Context) : OsmandMapLayer(context), IContextMenuProvider {

	private val helper by lazy { BacktrackHelper.get(application) }
	private val edge = round(0xE6FFFFFF.toInt())
	private val recent = round(0xFFFF3B30.toInt())
	private val old = round(0xFFFF9B95.toInt())
	private val parking = round(BLUE)
	private val parkingIcon by lazy {
		AppCompatResources.getDrawable(context, R.drawable.ic_action_parking_dark)?.mutate()?.apply { setTint(Color.WHITE) }
	}
	private var chip: TextView? = null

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
		val renderer = mapRenderer
		dots(tileBox)?.let { drawDots(canvas, tileBox, renderer, it) }
		helper.car?.let { if (tileBox.containsLatLon(it.lat, it.lon)) drawCar(canvas, tileBox, renderer, it) }
	}

	/** A chosen day is shown even when the dots are off. */
	private fun dots(tileBox: RotatedTileBox) = if (helper.day != null || application.settings.BACKTRACK_SHOW.get())
		helper.shown(tileBox.latLonBounds, tileBox.zoom) else null

	private fun drawDots(canvas: Canvas, tileBox: RotatedTileBox, renderer: MapRendererView?, shown: ShownDots) {
		val oneDay = helper.day != null
		val dayAgo = System.currentTimeMillis() - DateUtils.DAY_IN_MILLIS
		val bounds = tileBox.latLonBounds
		val points = FloatArray(shown.dots.size * 2)
		var front = 0
		var end = points.size
		// Red for the last day from the front of the list, light red for older ones from the back
		for (dot in shown.dots) {
			if (dot.lat > bounds.top || dot.lat < bounds.bottom || dot.lon < bounds.left || dot.lon > bounds.right) continue
			val point = NativeUtilities.getElevatedPixelFromLatLon(renderer, tileBox, dot.lat, dot.lon)
			if (oneDay || dot.time >= dayAgo) {
				points[front++] = point.x
				points[front++] = point.y
			} else {
				points[--end] = point.y
				points[--end] = point.x
			}
		}
		val size = AndroidUtils.dpToPxF(context, 5f)
		edge.strokeWidth = size * 1.4f
		recent.strokeWidth = size
		old.strokeWidth = size
		canvas.drawPoints(points, end, points.size - end, edge)
		canvas.drawPoints(points, 0, front, edge)
		canvas.drawPoints(points, end, points.size - end, old)
		canvas.drawPoints(points, 0, front, recent)
		// The places where the user stayed that day are larger
		for (stay in shown.stays) {
			val point = NativeUtilities.getElevatedPixelFromLatLon(renderer, tileBox, stay.lat, stay.lon)
			canvas.drawCircle(point.x, point.y, size * 1.5f, edge)
			canvas.drawCircle(point.x, point.y, size * 1.2f, recent)
		}
	}

	private fun drawCar(canvas: Canvas, tileBox: RotatedTileBox, renderer: MapRendererView?, car: ParkedCar) {
		val point = NativeUtilities.getElevatedPixelFromLatLon(renderer, tileBox, car.lat, car.lon)
		val radius = AndroidUtils.dpToPxF(context, 14f)
		canvas.drawCircle(point.x, point.y, radius * 1.15f, edge)
		canvas.drawCircle(point.x, point.y, radius, parking)
		parkingIcon?.let {
			val half = (radius * 0.68f).toInt()
			it.setBounds(point.x.toInt() - half, point.y.toInt() - half, point.x.toInt() + half, point.y.toInt() + half)
			it.draw(canvas)
		}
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
		helper.car?.let { if (apart(it.lat, it.lon) <= reach * 1.3) return result.collect(it, this) }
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
			is ParkedCar -> context.getString(R.string.backtrack_car) + " · " + BacktrackActions.moment(context, o.time)
			else -> return null
		}
		return PointDescription(PointDescription.POINT_TYPE_LOCATION, name)
	}

	private companion object {
		val BLUE = 0xFF007AFF.toInt()
	}
}
