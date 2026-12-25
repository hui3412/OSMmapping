package net.osmand.plus.routepreparationmenu

import net.osmand.plus.mapcontextmenu.PlaceHours
import java.util.Calendar
import java.util.Locale

/** Is the place still open when you get there? Has no Android in it, so it can be tested on a computer. */
object ArrivalCheck {

	/** [closes] is null when the place is closed for a reason other than closing during the trip. */
	class Warning(val closes: Calendar?)

	/** Minutes. */
	private const val SOON = 20
	private const val LOOK_BACK = 180
	private const val STEP = 5

	/**
	 * Only hours made of these words are certain. The parser skips what it does not know, such as "SH", a comment or
	 * "sunset", and the place would look closed.
	 */
	private val CERTAIN = Regex("""(?:24/7|Mo|Tu|We|Th|Fr|Sa|Su|PH|Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec|""" +
			"""off|closed|open|[\d\s:;,\[\]-])+""", RegexOption.IGNORE_CASE)
	/** "18:00-26:00": the parser stops at midnight. */
	private val AFTER_MIDNIGHT = Regex("""\b(?:2[5-9]|[3-9]\d):\d{2}""")
	private val OPEN = Regex("""24/7|\d:\d{2}\s*-\s*\d{1,2}:\d{2}""")
	private val ALWAYS_CLOSED = Regex("""\s*(?:off|closed)\s*""", RegexOption.IGNORE_CASE)

	/** Null when the place is open long enough, and when that is not known. */
	@JvmStatic
	fun check(hours: String?, now: Calendar, arrival: Calendar): Warning? {
		if (hours == null || !isCertain(hours)) return null
		if (PlaceHours.isOpen(hours, arrival)) {
			val closes = closing(hours, arrival, SOON + 1) ?: return null
			return if (closes.timeInMillis - arrival.timeInMillis <= SOON * 60_000L) Warning(closes) else null
		}
		// Closed: did it close during the trip?
		for (back in STEP..LOOK_BACK step STEP) {
			val time = arrival.plus(-back)
			val start = if (time.before(now)) now else time
			if (start.before(arrival) && PlaceHours.isOpen(hours, start)) return Warning(closing(hours, start, STEP + 1))
			if (start === now) break
		}
		return Warning(null)
	}

	private fun isCertain(hours: String) = CERTAIN.matches(hours) && !AFTER_MIDNIGHT.containsMatchIn(hours) &&
		(ALWAYS_CLOSED.matches(hours) || hours.split(';').any { OPEN.containsMatchIn(it) && !it.trim().startsWith("PH") })

	/** When the place closes, if that is at most [limit] minutes after [from], when it is open. */
	private fun closing(hours: String, from: Calendar, limit: Int): Calendar? {
		for (minute in 1..limit) {
			val time = from.plus(minute).apply { set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
			if (PlaceHours.isOpen(hours, time)) continue
			// For the parser a place that closes at 21:00 is still open at 21:00, but not one that closes after midnight
			val before = time.plus(-1)
			return if (isWritten(hours, before)) before else time
		}
		return null
	}

	private fun isWritten(hours: String, time: Calendar): Boolean {
		val text = "%d:%02d".format(Locale.US, time.get(Calendar.HOUR_OF_DAY), time.get(Calendar.MINUTE))
		return Regex("""-\s*0?$text\b""").containsMatchIn(hours)
	}

	private fun Calendar.plus(minutes: Int) = (clone() as Calendar).also { it.add(Calendar.MINUTE, minutes) }
}
