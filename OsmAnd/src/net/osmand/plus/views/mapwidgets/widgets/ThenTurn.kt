package net.osmand.plus.views.mapwidgets.widgets

/** When the turn after the next one stands in the turn card instead of in a box of its own. No Android here. */
object ThenTurn {

	/** The arrows, the divider and all margins of navigation_widget_full.xml. */
	const val FIXED_WIDTH_DP = 113f

	/** As long as a distance gets. */
	const val LONG_DISTANCE = "00.0 km"

	/** Widths in pixels. The street may become shorter, but never a distance or the exit number. */
	@JvmStatic
	fun hasRoom(portrait: Boolean, card: Int, fixed: Int, distance: Float, exit: Float, thenDistance: Float) =
		portrait && fixed + distance + exit + thenDistance <= card

	/** [atSide]: boxes that are switched on in their first place. [elsewhere]: boxes in another panel, which stay. */
	@JvmStatic
	fun replacesBoxes(atSide: Int, elsewhere: Int) = atSide > 0 && elsewhere == 0
}
