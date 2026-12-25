package net.osmand.plus.myplaces.favorites.dialogs

/**
 * The "Nearest" switch above the favorites. It is one switch for all folders, and the [usual] order of each folder is
 * kept below it. No Android, see tools/local-map/tests/NearestFirstTest.kt.
 */
data class NearestFirst<T>(val on: Boolean, val usual: T, private val nearest: T, private val standard: T) {

	/** The order of the list. */
	val order: T get() = if (on) nearest else usual

	/** Also when the folder was already sorted this way before. */
	val isNearest: Boolean get() = order == nearest

	fun switched(on: Boolean) = copy(on = on, usual = if (!on && usual == nearest) standard else usual)

	/** An order picked in "Sort by" is what the user wants to see now. */
	fun picked(order: T) = if (on && order == nearest) this else copy(on = false, usual = order)
}
