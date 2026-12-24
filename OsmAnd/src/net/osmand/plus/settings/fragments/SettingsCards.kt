package net.osmand.plus.settings.fragments

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceViewHolder
import androidx.recyclerview.widget.RecyclerView
import net.osmand.plus.R
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities

/**
 * Shows any preference screen as groups of rounded cards on a plain background.
 * Groups are worked out from the dividers and categories the screens already contain.
 */
@SuppressLint("RestrictedApi")
object SettingsCards {

	private enum class Kind { ROW, LINE, GAP, HEADER }

	private val lines = setOf(R.layout.simple_divider_item, R.layout.divider_half_item,
		R.layout.divider_half_item_with_background)
	private val gaps = setOf(R.layout.list_item_divider, R.layout.card_bottom_divider, R.layout.card_top_divider)
	private val plain = setOf(R.layout.preference_info_descr, R.layout.preference_header)

	private fun kind(preference: Preference?): Kind = when {
		preference == null -> Kind.GAP
		preference.layoutResource in lines -> Kind.LINE
		preference.layoutResource in gaps -> Kind.GAP
		preference is PreferenceCategory || preference.layoutResource in plain -> Kind.HEADER
		else -> Kind.ROW
	}

	private fun neighbour(adapter: PreferenceGroupAdapter, position: Int, step: Int): Kind {
		var index = position + step
		while (index in 0 until adapter.itemCount) {
			val kind = kind(adapter.getItem(index))
			if (kind != Kind.LINE) return kind
			index += step
		}
		return Kind.GAP
	}

	@JvmStatic
	fun bind(adapter: PreferenceGroupAdapter, holder: PreferenceViewHolder, position: Int, nightMode: Boolean) {
		val view = holder.itemView
		val context = view.context
		val top = neighbour(adapter, position, -1) != Kind.ROW
		val bottom = neighbour(adapter, position, 1) != Kind.ROW
		when (kind(adapter.getItem(position))) {
			Kind.GAP -> view.alpha = 0f
			Kind.HEADER -> view.setBackgroundColor(Color.TRANSPARENT)
			Kind.LINE -> {
				view.alpha = if (top || bottom) 0f else 1f
				// An inset line would let the page show through beside it
				(view.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.marginStart = 0
			}
			Kind.ROW -> {
				if (view.background == null) {
					view.setBackgroundColor(ColorUtilities.getListBgColor(context, nightMode))
				}
				val radius = AndroidUtils.dpToPxF(context, 12f)
				view.clipToOutline = top || bottom
				view.outlineProvider = object : ViewOutlineProvider() {
					override fun getOutline(v: View, outline: Outline) {
						val extra = radius.toInt()
						outline.setRoundRect(0, if (top) 0 else -extra, v.width,
							v.height + if (bottom) 0 else extra, radius)
					}
				}
			}
		}
	}

	/** Side margins of the cards and thin lines between rows that have no divider of their own. */
	class Decoration(context: Context, nightMode: Boolean) : RecyclerView.ItemDecoration() {
		private val side = AndroidUtils.dpToPx(context, 16f)
		private val inset = AndroidUtils.dpToPx(context, 60f)
		private val paint = Paint().apply {
			color = ColorUtilities.getDividerColor(context, nightMode)
			strokeWidth = AndroidUtils.dpToPxF(context, 1f)
		}

		override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
			val first = parent.getChildAdapterPosition(view) == 0
			outRect.set(side, if (first) side / 2 else 0, side, 0)
		}

		override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
			val adapter = parent.adapter as? PreferenceGroupAdapter ?: return
			for (i in 0 until parent.childCount) {
				val view = parent.getChildAt(i)
				val position = parent.getChildAdapterPosition(view)
				if (position < 0 || position + 1 >= adapter.itemCount) continue
				if (kind(adapter.getItem(position)) != Kind.ROW || kind(adapter.getItem(position + 1)) != Kind.ROW) continue
				val y = view.bottom + view.translationY - paint.strokeWidth / 2
				val icon = view.findViewById<ImageView>(android.R.id.icon)
				val start = if (icon != null && icon.visibility != View.GONE) inset else side
				if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
					canvas.drawLine(view.left.toFloat(), y, (view.right - start).toFloat(), y, paint)
				} else {
					canvas.drawLine((view.left + start).toFloat(), y, view.right.toFloat(), y, paint)
				}
			}
		}
	}

	/** White symbol on a coloured rounded square. */
	@JvmStatic
	fun tile(context: Context, @DrawableRes iconId: Int, @ColorInt color: Int): Drawable {
		val background = GradientDrawable().apply {
			setColor(color)
			cornerRadius = AndroidUtils.dpToPxF(context, 7f)
		}
		val size = AndroidUtils.dpToPx(context, 30f)
		background.setSize(size, size)
		val icon = AppCompatResources.getDrawable(context, iconId)?.mutate() ?: return background
		icon.setTint(Color.WHITE)
		val inset = AndroidUtils.dpToPx(context, 5f)
		return LayerDrawable(arrayOf(background, icon)).apply { setLayerInset(1, inset, inset, inset, inset) }
	}
}
