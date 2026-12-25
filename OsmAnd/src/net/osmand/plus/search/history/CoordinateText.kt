package net.osmand.plus.search.history

/** Tells a position written in numbers, in any of the app's coordinate formats, from a name or an address. */
object CoordinateText {

	private val spaces = Regex("[\\s,;]+")

	@JvmStatic
	fun isCoordinates(text: String): Boolean {
		if (text.count { it.isDigit() } < 4) return false
		// "N", "18T", "XR" and "87Q8G97R+X2" are parts of coordinates, "rue" is not
		return text.split(spaces).none { part ->
			val letters = part.filter { it.isLetter() }
			letters.any { it > 'z' } || letters.length > 2 && part.none { it.isDigit() }
		}
	}
}
