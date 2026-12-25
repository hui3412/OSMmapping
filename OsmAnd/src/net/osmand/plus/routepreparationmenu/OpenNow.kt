package net.osmand.plus.routepreparationmenu

import net.osmand.plus.mapcontextmenu.PlaceHours
import java.util.Calendar

/** Whether a place is open now, in one word. No Android, see tools/local-map/tests/OpenNowTest.kt. */
enum class OpenNow {
	OPEN, CLOSES_SOON, CLOSED, UNKNOWN;

	/** Open ones first. Without opening hours a place may still be open, so it comes before the closed ones. */
	private val rank get() = when (this) {
		OPEN -> 0
		CLOSES_SOON, UNKNOWN -> 1
		CLOSED -> 2
	}

	companion object {
		private const val SOON = 45
		/** A smaller difference in the detour does not matter, then the next one on the way is better. */
		private const val SAME_DETOUR = 50

		@JvmStatic
		@JvmOverloads
		fun of(hours: String?, now: Calendar = Calendar.getInstance()): OpenNow {
			if (hours.isNullOrBlank()) return UNKNOWN
			// Such as "by appointment"
			if (hours.none { it.isDigit() }) return if (hours.trim().lowercase() in listOf("off", "closed")) CLOSED else UNKNOWN
			val open = isOpen(hours, now) ?: return UNKNOWN
			if (!open) return CLOSED
			val later = (now.clone() as Calendar).apply { add(Calendar.MINUTE, SOON) }
			return if (isOpen(hours, later) == false) CLOSES_SOON else OPEN
		}

		private fun isOpen(hours: String, time: Calendar): Boolean? =
			PlaceHours.getInfo(hours, time)?.let { list -> list.any { it.isOpened || it.isOpened24_7 } }

		/** The best place along the route first: open, then little detour, then the next one. [onRoute] grows along the route. */
		@JvmStatic
		fun compare(state: OpenNow, detour: Float, onRoute: Int, otherState: OpenNow, otherDetour: Float, otherOnRoute: Int): Int {
			fun step(metres: Float) = (metres / SAME_DETOUR).toInt()
			return compareValuesBy(Triple(state, detour, onRoute), Triple(otherState, otherDetour, otherOnRoute),
				{ it.first.rank }, { step(it.second) }, { it.third })
		}
	}
}
