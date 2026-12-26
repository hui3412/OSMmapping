package net.osmand.plus.mapcontextmenu

import net.osmand.util.OpeningHoursParser
import net.osmand.util.OpeningHoursParser.OpeningHours
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.temporal.TemporalAdjusters
import java.util.Calendar
import java.util.Locale

/** Opening hours that know the public holidays of Québec. Has no Android in it, so it can be tested on a computer. */
object PlaceHours {

	/** "PH", maybe with more days after it, then "off" or times. */
	private val HOLIDAY_RULE = Regex("""\bPH\b(?:\s*,\s*(?:SH|[A-Z][a-z](?:-[A-Z][a-z])?))*:?\s+""" +
			"""(off|closed|\d{1,2}:\d{2}\s*-\s*\d{1,2}:\d{2}(?:\s*,\s*\d{1,2}:\d{2}\s*-\s*\d{1,2}:\d{2})*)""")

	private val DAYS = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")

	@JvmStatic
	@JvmOverloads
	fun getInfo(hours: String?, now: Calendar = Calendar.getInstance()): List<OpeningHours.Info>? =
		if (hours.isNullOrEmpty()) null else parse(hours, date(now))?.getInfo(now)

	fun isOpen(hours: String, now: Calendar = Calendar.getInstance()): Boolean = parse(hours, date(now))?.isOpenedForTime(now) == true

	/**
	 * The parser does not know which days are holidays. Within one week every weekday comes once, so the holiday rule
	 * simply takes the place of the usual one on that weekday.
	 */
	@JvmStatic
	fun parse(hours: String): OpeningHours? = parse(hours, date(Calendar.getInstance()))

	private fun parse(hours: String, today: LocalDate): OpeningHours? {
		val rule = HOLIDAY_RULE.findAll(hours).lastOrNull()?.groupValues?.get(1)
		// From yesterday, whose night may still go on, until the days that "opens at 08:00 Mon" is about
		val holidays = if (rule == null || "||" in hours) emptyList()
			else (-1L..5L).map { today.plusDays(it) }.filter { isHoliday(it) && dateName(it) !in hours }
		if (holidays.isEmpty()) return OpeningHoursParser.parseOpenedHours(hours)
		val added = holidays.joinToString("") { "; " + DAYS[it.dayOfWeek.ordinal] + " " + rule }
		val parsed = OpeningHoursParser.parseOpenedHours(hours.trim().trimEnd(';') + added) ?: return null
		for (usual in parsed.rules.dropLast(holidays.size)) {
			if (usual is OpeningHoursParser.BasicOpeningHourRule && !usual.hasDayMonths()) {
				for (day in holidays) usual.days[day.dayOfWeek.ordinal] = false
			}
		}
		return parsed
	}

	/** On a holiday, when nothing is said about holidays and the place is not always open. */
	@JvmStatic
	@JvmOverloads
	fun mayDiffer(hours: String?, now: Calendar = Calendar.getInstance()): Boolean {
		if (hours.isNullOrEmpty() || !isHoliday(date(now)) || Regex("""\bPH\b""").containsMatchIn(hours)) return false
		return dateName(date(now)) !in hours && !hours.trim().startsWith("24/7")
	}

	/** One line about now. "24/7" next to "closed" or a comment comes from the parser and only confuses. */
	@JvmStatic
	fun text(info: OpeningHours.Info, brief: Boolean): String {
		val text = if (brief) info.shortInfo else info.info
		if (!info.isOpened && text.startsWith("24/7 ")) return text.removePrefix("24/7 ").trimStart('-', ' ').replaceFirstChar { it.uppercase() }
		if (info.isOpened && "24/7 - " in text) return text.substringAfter("24/7 - ").replaceFirstChar { it.uppercase() }
		return text
	}

	fun isHoliday(day: LocalDate): Boolean {
		val year = day.year
		val easter = easter(year)
		return when (day) {
			LocalDate.of(year, 1, 1), LocalDate.of(year, 6, 24), LocalDate.of(year, 7, 1), LocalDate.of(year, 12, 25) -> true
			easter.minusDays(2), easter.plusDays(1) -> true
			// Journée nationale des patriotes: the Monday before May 25
			LocalDate.of(year, Month.MAY, 25).with(TemporalAdjusters.previous(DayOfWeek.MONDAY)) -> true
			LocalDate.of(year, Month.SEPTEMBER, 1).with(TemporalAdjusters.firstInMonth(DayOfWeek.MONDAY)) -> true
			LocalDate.of(year, Month.OCTOBER, 1).with(TemporalAdjusters.dayOfWeekInMonth(2, DayOfWeek.MONDAY)) -> true
			else -> false
		}
	}

	internal fun easter(year: Int): LocalDate {
		val a = year % 19
		val b = year / 100
		val c = year % 100
		val h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30
		val l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7
		val m = (a + 11 * h + 22 * l) / 451
		return LocalDate.of(year, (h + l - 7 * m + 114) / 31, (h + l - 7 * m + 114) % 31 + 1)
	}

	/** "Dec 25", as in the opening hours. */
	private fun dateName(day: LocalDate) = day.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() } +
		" " + "%02d".format(Locale.US, day.dayOfMonth)

	private fun date(now: Calendar) = LocalDate.of(now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH))
}
