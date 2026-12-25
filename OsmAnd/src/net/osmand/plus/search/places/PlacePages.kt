package net.osmand.plus.search.places

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import net.osmand.plus.R
import net.osmand.plus.base.BaseFullScreenDialogFragment
import net.osmand.plus.helpers.AndroidUiHelper
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.InsetTarget
import net.osmand.plus.utils.InsetTargetsCollection
import net.osmand.plus.utils.UiUtilities
import net.osmand.plus.utils.UiUtilities.CardItemPosition
import net.osmand.plus.views.controls.ReorderItemTouchHelperCallback

/** A full screen list in rounded cards, opened from the top of Search. */
abstract class PlacesPage : BaseFullScreenDialogFragment() {

	/** A line of the list. Lines without a break between them form one card. */
	protected class Row(
		val title: String,
		val icon: Int = 0,
		val color: Int = 0,
		val subtitle: String = "",
		val end: Int = 0,
		val accent: Boolean = false,
		val label: Boolean = false,
		val expanded: Boolean? = null,
		val button: Int = 0,
		val buttonColor: Int = 0,
		val buttonText: String = "",
		val onButton: (() -> Unit)? = null,
		val movable: Boolean = false,
		val id: String? = null,
		val onClick: (() -> Unit)? = null
	)

	protected val rows = ArrayList<Row>()
	protected lateinit var list: RecyclerView
	protected val adapter = Adapter()

	override fun getStatusBarColorId() = ColorUtilities.getActivityBgColorId(nightMode)

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
		updateNightMode()
		val view = inflate(R.layout.places_page, container, false)
		view.findViewById<Toolbar>(R.id.toolbar).apply {
			navigationIcon = getPaintedIcon(AndroidUtils.getNavigationIconResId(app), ColorUtilities.getAppBarContentColor(app, nightMode))
			setNavigationContentDescription(R.string.shared_string_back)
			setNavigationOnClickListener { dismiss() }
		}
		list = view.findViewById(R.id.places_list)
		list.layoutManager = LinearLayoutManager(requireContext())
		list.itemAnimator = null
		list.adapter = adapter
		return view
	}

	protected fun setTitle(view: View, title: Int) {
		view.findViewById<TextView>(R.id.title).setText(title)
	}

	override fun onStart() {
		super.onStart()
		dialog?.window?.let {
			AndroidUiHelper.setStatusBarColor(it, getColor(getStatusBarColorId()))
			AndroidUiHelper.setStatusBarContentColor(it.decorView, nightMode)
		}
	}

	override fun getInsetTargets(): InsetTargetsCollection = super.getInsetTargets().apply {
		replace(InsetTarget.createScrollable(R.id.places_list))
		add(InsetTarget.createHorizontalLandscape(R.id.places_filter).build())
	}

	protected fun show(newRows: List<Row>) {
		view?.findViewById<View>(R.id.places_loading)?.isVisible = false
		rows.clear()
		rows.addAll(newRows)
		adapter.notifyDataSetChanged()
	}

	protected open fun startDrag(holder: RecyclerView.ViewHolder) {}

	protected open fun move(row: Row, by: Int) {}

	protected inner class Holder(view: View, private val label: Boolean) : RecyclerView.ViewHolder(view),
		ReorderItemTouchHelperCallback.UnmovableItem {
		var row: Row? = null
		private val actions = ArrayList<Int>()

		override fun isMovingDisabled() = row?.movable != true

		fun bind(row: Row) {
			this.row = row
			if (label) {
				(itemView as TextView).text = row.title
				ViewCompat.setAccessibilityHeading(itemView, true)
				return
			}
			background()
			val title = itemView.findViewById<TextView>(R.id.place_title)
			title.text = row.title
			title.setTextColor(if (row.accent) ColorUtilities.getActiveColor(app, nightMode) else ColorUtilities.getPrimaryTextColor(app, nightMode))
			itemView.findViewById<TextView>(R.id.place_subtitle).apply {
				text = row.subtitle
				isVisible = row.subtitle.isNotEmpty()
			}
			itemView.findViewById<ImageView>(R.id.place_icon).apply {
				isVisible = row.icon != 0
				if (row.icon != 0) PlaceCatalog.paint(app, this, row.icon, row.color)
				(layoutParams as ViewGroup.MarginLayoutParams).marginStart = dpToPx(if (row.button != 0) 4f else 16f)
			}
			// without an icon the text keeps the place it has on the other lines
			(title.parent as View).setPaddingRelative(if (row.icon == 0) dpToPx(16f) else 0, dpToPx(8f), 0, dpToPx(8f))
			itemView.findViewById<ImageView>(R.id.place_button).apply {
				isVisible = row.button != 0
				if (row.button != 0) setImageDrawable(getPaintedIcon(row.button, row.buttonColor))
				contentDescription = row.buttonText
				setOnClickListener { row.onButton?.invoke() }
			}
			itemView.findViewById<ImageView>(R.id.place_end).apply {
				val icon = when (row.expanded) {
					true -> R.drawable.ic_action_arrow_up
					false -> R.drawable.ic_action_arrow_down
					null -> row.end
				}
				isVisible = icon != 0
				if (icon == R.drawable.ic_settings_chevron) setImageResource(icon)
				else if (icon != 0) setImageDrawable(getPaintedIcon(icon, ColorUtilities.getSecondaryIconColor(app, nightMode)))
				importantForAccessibility = if (row.movable) View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO
				contentDescription = if (row.movable) getString(R.string.places_move_name, row.title) else null
				setOnTouchListener(if (!row.movable) null else View.OnTouchListener { _, event ->
					if (event.actionMasked == MotionEvent.ACTION_DOWN) startDrag(this@Holder)
					false
				})
			}
			ViewCompat.setStateDescription(itemView, row.expanded?.let {
				getString(if (it) R.string.access_expanded_list else R.string.access_collapsed_list)
			})
			itemView.setOnClickListener(row.onClick?.let { click -> View.OnClickListener { click() } })
			itemView.isClickable = row.onClick != null
			actions.forEach { ViewCompat.removeAccessibilityAction(itemView, it) }
			actions.clear()
			if (row.movable) {
				actions.add(ViewCompat.addAccessibilityAction(itemView, getString(R.string.stops_move_up)) { _, _ -> move(row, -1); true })
				actions.add(ViewCompat.addAccessibilityAction(itemView, getString(R.string.stops_move_down)) { _, _ -> move(row, 1); true })
			}
		}

		private fun background() {
			val at = bindingAdapterPosition
			val first = at <= 0 || rows[at - 1].label
			val last = at >= rows.lastIndex || rows[at + 1].label
			UiUtilities.applyCardItemBackground(itemView, when {
				first && last -> CardItemPosition.SINGLE
				first -> CardItemPosition.TOP
				last -> CardItemPosition.BOTTOM
				else -> CardItemPosition.MIDDLE
			})
		}
	}

	protected inner class Adapter : RecyclerView.Adapter<Holder>() {

		override fun getItemCount() = rows.size

		override fun getItemViewType(position: Int) = if (rows[position].label) 1 else 0

		override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
			val label = viewType == 1
			val view = inflate(if (label) R.layout.places_label else R.layout.places_row, parent, false)
			(view.layoutParams as ViewGroup.MarginLayoutParams).apply {
				marginStart = dpToPx(16f)
				marginEnd = dpToPx(16f)
			}
			return Holder(view, label)
		}

		override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(rows[position])
	}
}

/** Every place type in everyday groups that open in place, with a field to find one by name. */
class AllPlacesFragment : PlacesPage() {

	private var catalog: PlaceCatalog? = null
	private var own: List<Place> = emptyList()
	private val open = HashSet<String>()
	private lateinit var filter: EditText

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		savedInstanceState?.getStringArrayList(OPEN)?.let { open.addAll(it) }
	}

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
		val view = super.onCreateView(inflater, container, savedInstanceState)
		setTitle(view, R.string.places_all)
		view.findViewById<View>(R.id.places_filter).isVisible = true
		view.findViewById<View>(R.id.places_filter_field)
			.setBackgroundResource(if (nightMode) R.drawable.bg_search_field_dark else R.drawable.bg_search_field_light)
		val iconColor = ColorUtilities.getSecondaryIconColor(app, nightMode)
		view.findViewById<ImageView>(R.id.places_filter_icon).setImageDrawable(getPaintedIcon(R.drawable.ic_action_search_dark, iconColor))
		filter = view.findViewById(R.id.places_filter_text)
		filter.setOnEditorActionListener { _, action, _ ->
			if (action == EditorInfo.IME_ACTION_SEARCH) hideKeyboard()
			action == EditorInfo.IME_ACTION_SEARCH
		}
		view.findViewById<ImageView>(R.id.places_filter_clear).apply {
			setImageDrawable(getPaintedIcon(R.drawable.ic_action_cancel, iconColor))
			setOnClickListener { filter.setText("") }
		}
		list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
			override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
				if (newState == RecyclerView.SCROLL_STATE_DRAGGING) hideKeyboard()
			}
		})
		return view
	}

	override fun onViewStateRestored(savedInstanceState: Bundle?) {
		super.onViewStateRestored(savedInstanceState)
		var typed = filter.text.toString()
		filter.doAfterTextChanged {
			// turning the screen puts the same text back, then the list stays where it was
			if (typed != it.toString()) {
				typed = it.toString()
				update()
				list.scrollToPosition(0)
			}
		}
		PlaceCatalog.load(app) {
			catalog = it
			update()
		}
		PlaceCatalog.loadOwnFilters(app) {
			own = it
			if (it.isNotEmpty()) update()
		}
		update()
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		outState.putStringArrayList(OPEN, ArrayList(open))
	}

	private fun hideKeyboard() {
		activity?.let { AndroidUtils.hideSoftKeyboard(it, filter) }
	}

	private fun update() {
		val view = view ?: return
		val catalog = catalog ?: return
		val typed = PlaceCatalog.words(filter.text.toString())
		view.findViewById<View>(R.id.places_filter_clear).isVisible = filter.text.isNotEmpty()
		val groups = if (own.isEmpty()) catalog.groups else
			listOf(PlaceList(OWN, getString(R.string.places_my_filters), R.drawable.ic_action_filter_dark, own[0].color, own, emptyList())) +
					catalog.groups
		val result = ArrayList<Row>()
		if (typed.isEmpty()) {
			for (group in groups) addGroup(result, group)
		} else {
			for (group in groups) if (" ${PlaceCatalog.words(group.title)}".contains(" $typed")) addGroup(result, group)
			val found = (own + catalog.all).map { Pair(it, it.match(typed)) }.filter { it.second >= 0 }
				.sortedWith(compareBy({ it.second }, { it.first.name.lowercase() }))
			found.mapTo(result) { row(it.first, it.first.where) }
			if (result.isEmpty()) result.add(Row(getString(R.string.nothing_found), label = true))
		}
		show(result)
	}

	private fun addGroup(result: MutableList<Row>, group: PlaceList) {
		val expanded = group.key in open
		result.add(Row(group.title, group.icon, group.color, expanded = expanded) { toggle(group.key) })
		if (!expanded) return
		group.places.mapTo(result) { row(it, "") }
		for (part in group.more) {
			val partOpen = part.key in open
			result.add(Row(part.title, accent = true, expanded = partOpen) { toggle(part.key) })
			if (partOpen) part.places.mapTo(result) { row(it, "") }
		}
	}

	private fun row(place: Place, subtitle: String) = Row(place.name, place.icon, place.color, subtitle) {
		hideKeyboard()
		val picker = parentFragment as? PlacePicker
		dismissAllowingStateLoss()
		picker?.onPlacePicked(place.id)
	}

	private fun toggle(key: String) {
		if (!open.remove(key)) open.add(key)
		update()
	}

	companion object {
		private const val TAG = "AllPlacesFragment"
		private const val OPEN = "open"
		private const val OWN = "own"

		/** The fragment that owns [manager] gets the choice, see [PlacePicker]. */
		fun show(manager: FragmentManager) {
			if (AndroidUtils.isFragmentCanBeAdded(manager, TAG, true)) AllPlacesFragment().show(manager, TAG)
		}
	}
}

/** Choose the buttons at the top of Search and their order. Every change is saved at once. */
class EditPlaceButtonsFragment : PlacesPage(), PlacePicker {

	private var own: List<Place> = emptyList()
	private lateinit var touch: ItemTouchHelper

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
		val view = super.onCreateView(inflater, container, savedInstanceState)
		setTitle(view, R.string.places_edit_buttons)
		touch = ItemTouchHelper(ReorderItemTouchHelperCallback(object : ReorderItemTouchHelperCallback.OnItemMoveCallback {
			override fun onItemMove(from: Int, to: Int): Boolean {
				rows.add(to, rows.removeAt(from))
				adapter.notifyItemMoved(from, to)
				return true
			}

			override fun onItemDismiss(holder: RecyclerView.ViewHolder) {
				save(rows.mapNotNull { it.id })
			}
		}))
		touch.attachToRecyclerView(list)
		return view
	}

	override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
		super.onViewCreated(view, savedInstanceState)
		PlaceCatalog.loadOwnFilters(app) {
			own = it
			update()
		}
	}

	private fun save(ids: List<String>) {
		PlaceButtons.save(app, ids)
		// the list may still be finishing a drag
		list.post { update() }
	}

	private fun update() {
		if (view == null) return
		val filters = own.associateBy { it.id }
		fun place(id: String) = PlaceCatalog.button(app, id) ?: filters[id]
		val shown = PlaceButtons.ids(app).mapNotNull { place(it) }
		val ids = shown.map { it.id }
		val result = ArrayList<Row>()
		if (shown.isNotEmpty()) result.add(Row(getString(R.string.places_shown), label = true))
		for (place in shown) {
			result.add(Row(place.name, place.icon, place.color, end = R.drawable.ic_action_item_move, movable = true, id = place.id,
				button = R.drawable.ic_action_remove, buttonColor = getColor(R.color.color_osm_edit_delete),
				buttonText = getString(R.string.places_remove_name, place.name), onButton = { save(ids - place.id) }))
		}
		result.add(Row(getString(R.string.places_add), label = true))
		for (place in PlaceGroups.DEFAULT_BUTTONS.filter { it !in ids }.mapNotNull { place(it) } + own.filter { it.id !in ids }) {
			val add = { save(ids + place.id) }
			result.add(Row(place.name, place.icon, place.color, place.where, button = R.drawable.ic_action_add,
				buttonColor = getColor(R.color.color_osm_edit_create), buttonText = getString(R.string.places_add_name, place.name),
				onButton = add, onClick = add))
		}
		result.add(Row(getString(R.string.places_add_other), accent = true, end = R.drawable.ic_settings_chevron) {
			AllPlacesFragment.show(childFragmentManager)
		})
		if (ids != PlaceGroups.DEFAULT_BUTTONS) {
			result.add(Row("", label = true))
			result.add(Row(getString(R.string.reset_to_default), accent = true) { save(PlaceGroups.DEFAULT_BUTTONS) })
		}
		show(result)
	}

	override fun onPlacePicked(id: String) {
		val ids = PlaceButtons.ids(app)
		if (id !in ids) save(ids + id)
	}

	override fun startDrag(holder: RecyclerView.ViewHolder) = touch.startDrag(holder)

	override fun move(row: Row, by: Int) {
		val ids = rows.mapNotNull { it.id }.toMutableList()
		val from = ids.indexOf(row.id)
		if (from >= 0 && from + by in ids.indices) {
			ids.add(from + by, ids.removeAt(from))
			save(ids)
		}
	}

	companion object {
		private const val TAG = "EditPlaceButtonsFragment"

		fun show(manager: FragmentManager) {
			if (AndroidUtils.isFragmentCanBeAdded(manager, TAG, true)) EditPlaceButtonsFragment().show(manager, TAG)
		}
	}
}
