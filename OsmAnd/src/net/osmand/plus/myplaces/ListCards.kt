package net.osmand.plus.myplaces

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewOutlineProvider
import androidx.recyclerview.widget.RecyclerView
import net.osmand.plus.R
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities

/** Shows the rows of a list as rounded cards on the page background, like the settings screens. */
object ListCards {

	private const val RADIUS = 12f
	private const val SIDE = 16f
	private const val PRESSED = 0x1F808080

	/** Row outline: only the first and the last row of a card have round corners. */
	private class CardOutline(private val radius: Float) : ViewOutlineProvider() {
		var top = false
		var bottom = false

		override fun getOutline(view: View, outline: Outline) {
			val extra = radius.toInt()
			outline.setRoundRect(0, if (top) 0 else -extra, view.width, view.height + if (bottom) 0 else extra, radius)
		}
	}

	private fun shape(row: View, top: Boolean, bottom: Boolean) {
		val outline = row.outlineProvider as? CardOutline
			?: CardOutline(AndroidUtils.dpToPxF(row.context, RADIUS)).also {
				row.outlineProvider = it
				row.clipToOutline = true
			}
		if (outline.top != top || outline.bottom != bottom) {
			outline.top = top
			outline.bottom = bottom
			row.invalidateOutline()
		}
	}

	/** For a row of a plain ListView, which has no decorations. The list shows the press through the row itself. */
	@JvmStatic
	fun bindRow(row: View, top: Boolean, bottom: Boolean) {
		if (row.outlineProvider !is CardOutline) {
			val color = AndroidUtils.getColorFromAttr(row.context, R.attr.list_background_color)
			row.background = RippleDrawable(ColorStateList.valueOf(PRESSED), ColorDrawable(color), null)
		}
		shape(row, top, bottom)
	}

	@JvmStatic
	fun searchField(context: Context, nightMode: Boolean): Drawable {
		val colorId = if (nightMode) R.color.search_field_background_dark else R.color.search_field_background_light
		val field = GradientDrawable().apply {
			setColor(ColorUtilities.getColor(context, colorId))
			cornerRadius = AndroidUtils.dpToPxF(context, RADIUS)
		}
		return RippleDrawable(ColorStateList.valueOf(PRESSED), field, null)
	}

	/**
	 * @param plain  view types shown directly on the page, such as headers
	 * @param starts view types that begin a new card
	 * @param alone  view types that are a card of their own
	 */
	class Decoration @JvmOverloads constructor(
		context: Context,
		nightMode: Boolean,
		private val plain: IntArray,
		private val starts: IntArray = intArrayOf(),
		private val alone: IntArray = intArrayOf()
	) : RecyclerView.ItemDecoration() {

		private val side = AndroidUtils.dpToPx(context, SIDE)
		private val radius = AndroidUtils.dpToPxF(context, RADIUS)
		private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
			color = ColorUtilities.getListBgColor(context, nightMode)
		}

		private fun startsCard(adapter: RecyclerView.Adapter<*>, position: Int): Boolean {
			if (position == 0) return true
			val type = adapter.getItemViewType(position)
			val previous = adapter.getItemViewType(position - 1)
			return type in starts || type in alone || previous in alone || previous in plain
		}

		private fun endsCard(adapter: RecyclerView.Adapter<*>, position: Int): Boolean {
			val next = position + 1
			return next >= adapter.itemCount || adapter.getItemViewType(next) in plain || startsCard(adapter, next)
		}

		override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
			outRect.setEmpty()
			if (parent.getChildViewHolder(view).itemViewType in plain) return
			outRect.set(side, 0, side, 0)
			val adapter = parent.adapter ?: return
			val position = parent.getChildAdapterPosition(view)
			if (position !in 0 until adapter.itemCount || !startsCard(adapter, position)) return
			if (position == 0 || adapter.getItemViewType(position - 1) !in plain) outRect.top = side
		}

		override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
			val adapter = parent.adapter ?: return
			for (i in 0 until parent.childCount) {
				val view = parent.getChildAt(i)
				if (parent.getChildViewHolder(view).itemViewType in plain) continue
				val position = parent.getChildAdapterPosition(view)
				if (position !in 0 until adapter.itemCount) continue
				val top = startsCard(adapter, position)
				val bottom = endsCard(adapter, position)
				shape(view, top, bottom)

				val left = view.left + view.translationX
				val right = view.right + view.translationX
				val start = view.top + view.translationY
				val end = view.bottom + view.translationY
				canvas.save()
				canvas.clipRect(left, start, right, end)
				canvas.drawRoundRect(left, if (top) start else start - radius,
					right, if (bottom) end else end + radius, radius, radius, paint)
				canvas.restore()
			}
		}
	}
}
