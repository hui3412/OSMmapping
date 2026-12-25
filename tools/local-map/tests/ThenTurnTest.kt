import net.osmand.plus.views.mapwidgets.widgets.ThenTurn

/** Checks when the turn after the next one moves into the turn card. It fails with an exception. */
fun main() {
	// About the widths of Roboto on a phone 411 dp wide
	fun room(card: Int, font: Float = 1f, exit: Float = 0f, portrait: Boolean = true) =
		ThenTurn.hasRoom(portrait, card, ThenTurn.FIXED_WIDTH_DP.toInt(), 125 * font, exit * font, 52 * font)
	check(room(411))
	check(room(411, exit = 75f))
	check(room(411, font = 1.3f))
	check(room(360))
	check(!room(411, font = 1.3f, exit = 75f)) { "The exit number would be cut" }
	check(!room(411, font = 2f))
	check(!room(205)) { "Compact panels are half as wide" }
	check(!room(845, portrait = false)) { "Lying down the box at the side stays" }

	check(ThenTurn.replacesBoxes(1, 0))
	check(ThenTurn.replacesBoxes(2, 0))
	check(!ThenTurn.replacesBoxes(0, 0)) { "Switched off stays off" }
	check(!ThenTurn.replacesBoxes(0, 1)) { "Moved by the owner: stays there" }
	check(!ThenTurn.replacesBoxes(1, 1)) { "Never twice" }
	println("ThenTurn: all good")
}
