package net.osmand.plus.backtrack

import net.osmand.plus.settings.fragments.SettingsWords

/** The list of places: which ones, and in what order. No Android in it. */
object PlaceSearch {

	/** A place with the name to show. It is also found by its address when it has a name of its own. */
	class Entry(val place: Place, val name: String) {
		internal val words = plain(name + " " + (place.name ?: ""))
	}

	/** Every word has to be there, in any order. Accents, capitals and apostrophes don't matter. */
	fun find(all: List<Entry>, query: String, recent: Boolean): List<Entry> {
		val words = plain(query).split(' ').filter { it.isNotEmpty() }
		val found = if (words.isEmpty()) all else all.filter { entry -> words.all { it in entry.words } }
		return if (recent) found.sortedByDescending { it.place.last }
			else found.sortedWith(compareByDescending<Entry> { it.place.visits }.thenByDescending { it.place.last })
	}

	private fun plain(text: String) = SettingsWords.plain(text).replace("œ", "oe").replace("æ", "ae")
}
