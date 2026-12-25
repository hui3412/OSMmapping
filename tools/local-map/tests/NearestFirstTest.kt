import net.osmand.plus.myplaces.favorites.dialogs.NearestFirst

/** The switch above the favorites never loses the usual order. It fails with an exception. */
fun main() {
	fun state(on: Boolean, usual: String) = NearestFirst(on, usual, "nearest", "name")
	check(state(false, "date").order == "date" && !state(false, "date").isNearest)
	val on = state(false, "date").switched(true)
	check(on.order == "nearest" && on.isNearest && on.switched(false) == state(false, "date"))
	// A folder that was sorted by distance before there was a switch
	check(state(false, "nearest").isNearest && state(false, "nearest").switched(false).order == "name")
	check(on.picked("name") == state(false, "name") && on.picked("nearest") == on)
	check(state(false, "date").picked("nearest").isNearest)
	println("Nearest favorites passed")
}
