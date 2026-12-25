package net.osmand.plus.settings.fragments

import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import net.osmand.plus.R

/**
 * Hides detailed options under a "details" row that opens in place. In a screen's XML, give the row a key starting with
 * "details_" and the layout preference_details_row. Everything after it, up to the next category, group divider or
 * details row, belongs to it.
 */
class SettingsDetails {

	private val open = HashSet<String>()
	private val hidden = HashMap<String, List<Preference>>()

	/** Keeps opened details open when the phone is turned. */
	fun save(state: Bundle) = state.putStringArrayList(OPEN, ArrayList(open))

	fun restore(state: Bundle?) {
		state?.getStringArrayList(OPEN)?.let { open.addAll(it) }
	}

	/** Call after the screen is filled. Rows a screen has hidden itself stay hidden. */
	fun collapse(screen: PreferenceGroup) {
		hidden.clear()
		for (index in 0 until screen.preferenceCount) {
			val row = screen.getPreference(index)
			if (!isDetails(row)) continue
			val rows = rows(screen, index).filter { it.isVisible }
			if (rows.isEmpty()) row.isVisible = false
			if (row.key !in open) {
				rows.forEach { it.isVisible = false }
				hidden[row.key] = rows
			}
			updateArrow(row)
		}
	}

	fun click(row: Preference): Boolean {
		if (!isDetails(row)) return false
		val key = row.key
		if (open.remove(key)) {
			val screen = row.parent ?: return true
			val index = (0 until screen.preferenceCount).first { screen.getPreference(it) === row }
			val rows = rows(screen, index).filter { it.isVisible }
			rows.forEach { it.isVisible = false }
			hidden[key] = rows
		} else {
			open.add(key)
			hidden.remove(key)?.forEach { it.isVisible = true }
		}
		updateArrow(row)
		return true
	}

	/** Opens the details that contain this row, so that a search can scroll to it. */
	fun reveal(row: Preference) {
		val key = hidden.entries.find { row in it.value }?.key ?: return
		row.preferenceManager.findPreference<Preference>(key)?.let { click(it) }
	}

	fun isOpen(row: Preference) = row.key in open

	private companion object {
		const val OPEN = "open_details"
	}

	fun isDetails(row: Preference) = SettingsCards.isDetails(row)

	private fun rows(screen: PreferenceGroup, index: Int) = (index + 1 until screen.preferenceCount)
		.map { screen.getPreference(it) }
		.takeWhile { !isDetails(it) && it !is PreferenceCategory && it.layoutResource != R.layout.simple_divider_item
			&& it.layoutResource != R.layout.list_item_divider && it.layoutResource != R.layout.card_bottom_divider }

	private fun updateArrow(row: Preference) {
		row.setIcon(if (isOpen(row)) R.drawable.ic_action_arrow_up else R.drawable.ic_action_arrow_down)
	}
}
