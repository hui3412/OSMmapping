package net.osmand.plus.search.places

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import net.osmand.StateChangedListener
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.search.dialogs.QuickSearchDialogFragment
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.UiUtilities
import net.osmand.plus.utils.UiUtilities.CardItemPosition

/** Top of Search while nothing is typed: one tap for common places, and the way to all the others. */
class PlacesHeader(private val search: QuickSearchDialogFragment, inflater: LayoutInflater, parent: ViewGroup, night: Boolean) {

	private val app = parent.context.applicationContext as OsmandApplication
	val view: View = inflater.inflate(R.layout.places_header, parent, false)
	private val all: View
	private val tiles: PlaceTilesView = view.findViewById(R.id.places_tiles)
	private val loading: View = view.findViewById(R.id.places_loading)

	// the setting keeps only a weak reference
	private val changed = StateChangedListener<String> { app.runInUIThread { reload() } }

	init {
		ViewCompat.setAccessibilityHeading(view.findViewById(R.id.places_header_title), true)
		view.findViewById<View>(R.id.places_edit).setOnClickListener {
			search.hideKeyboard()
			EditPlaceButtonsFragment.show(search.childFragmentManager)
		}
		val container = view.findViewById<FrameLayout>(R.id.places_all_container)
		all = inflater.inflate(R.layout.places_row, container, false)
		all.findViewById<TextView>(R.id.place_title).setText(R.string.places_all)
		PlaceCatalog.paint(app, all.findViewById(R.id.place_icon), R.drawable.ic_action_categories_search,
			ColorUtilities.getActiveColor(app, night))
		all.findViewById<ImageView>(R.id.place_end).setImageResource(R.drawable.ic_settings_chevron)
		all.setOnClickListener {
			search.hideKeyboard()
			AllPlacesFragment.show(search.childFragmentManager)
		}
		container.addView(all)

		tiles.onPlace = { search.onPlacePicked(it.id) }
		tiles.show(PlaceCatalog.lastButtons())
		view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
			override fun onViewAttachedToWindow(v: View) {
				app.settings.PLACE_BUTTONS.addListener(changed)
				reload()
			}

			override fun onViewDetachedFromWindow(v: View) = app.settings.PLACE_BUTTONS.removeListener(changed)
		})
	}

	/** Whether the closed row below belongs to the same card. */
	fun setJoinsNext(joins: Boolean) =
		UiUtilities.applyCardItemBackground(all, if (joins) CardItemPosition.TOP else CardItemPosition.SINGLE)

	/** Reads the buttons again, also because a saved filter may have a new name or be gone. */
	fun reload() {
		// only the first time and only when the app is still starting is there nothing to show yet
		loading.isVisible = PlaceCatalog.lastButtons().isEmpty() && app.isApplicationInitializing
		PlaceCatalog.loadButtons(app) {
			loading.isVisible = false
			tiles.show(it)
		}
	}
}

/** Round buttons in one row if they fit, else in two rows that scroll sideways together. */
class PlaceTilesView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : HorizontalScrollView(context, attrs) {

	var onPlace: (Place) -> Unit = {}
	private val grid = Grid(context)
	private var shown: List<Place> = emptyList()

	init {
		isHorizontalScrollBarEnabled = false
		addView(grid, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
	}

	fun show(places: List<Place>) {
		if (places.size == shown.size && places.indices.all { same(places[it], shown[it]) }) return
		shown = places
		val app = context.applicationContext as OsmandApplication
		grid.removeAllViews()
		for (place in places) {
			val tile = LayoutInflater.from(context).inflate(R.layout.places_tile, grid, false)
			PlaceCatalog.paint(app, tile.findViewById(R.id.place_icon), place.icon, place.color)
			tile.findViewById<TextView>(R.id.place_title).text = place.name
			tile.setOnClickListener { onPlace(place) }
			grid.addView(tile)
		}
	}

	private fun same(a: Place, b: Place) = a.id == b.id && a.name == b.name && a.icon == b.icon

	override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
		val width = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
		if (grid.available != width) {
			grid.available = width
			grid.forceLayout()
		}
		super.onMeasure(widthMeasureSpec, heightMeasureSpec)
	}

	private class Grid(context: Context) : ViewGroup(context) {

		var available = 0
		private var perRow = 1
		private var tileWidth = 0
		private var tileHeight = 0

		override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
			val smallest = AndroidUtils.dpToPx(context, 68f)
			perRow = (if (childCount * smallest <= available) childCount else (childCount + 1) / 2).coerceAtLeast(1)
			tileWidth = (available / perRow).coerceIn(smallest, AndroidUtils.dpToPx(context, 96f))
			tileHeight = 0
			val width = MeasureSpec.makeMeasureSpec(tileWidth, MeasureSpec.EXACTLY)
			val height = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
			for (i in 0 until childCount) {
				getChildAt(i).measure(width, height)
				tileHeight = maxOf(tileHeight, getChildAt(i).measuredHeight)
			}
			setMeasuredDimension(if (childCount == 0) 0 else perRow * tileWidth, (childCount + perRow - 1) / perRow * tileHeight)
		}

		override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
			val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
			for (i in 0 until childCount) {
				val column = i % perRow
				val left = if (rtl) width - (column + 1) * tileWidth else column * tileWidth
				val top = i / perRow * tileHeight
				getChildAt(i).layout(left, top, left + tileWidth, top + getChildAt(i).measuredHeight)
			}
		}
	}
}
