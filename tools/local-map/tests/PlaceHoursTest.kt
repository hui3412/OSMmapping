import net.osmand.plus.mapcontextmenu.PlaceHours
import net.osmand.util.OpeningHoursParser
import java.time.LocalDate
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale

/** Opening hours on and around the holidays of Québec. It fails with an exception. */
private fun at(month: Int, day: Int, hour: Int, minute: Int = 0): Calendar = GregorianCalendar(2026, month - 1, day, hour, minute)

private fun expect(hours: String, now: Calendar, open: Boolean, text: String) {
	val info = PlaceHours.getInfo(hours, now)!!.single()
	val got = PlaceHours.text(info, false)
	check(info.isOpened == open && got == text) { "$hours at ${now.time}: ${info.isOpened} $got" }
	check(PlaceHours.isOpen(hours, now) == open) { "$hours at ${now.time}" }
}

fun main() {
	OpeningHoursParser.initLocalStrings(Locale.CANADA)
	OpeningHoursParser.setAdditionalString("off", "closed")
	val holidays = (0L until 365).map { LocalDate.of(2026, 1, 1).plusDays(it) }.filter { PlaceHours.isHoliday(it) }.map { it.toString().drop(5) }
	check(holidays == listOf("01-01", "04-03", "04-06", "05-18", "06-24", "07-01", "09-07", "10-12", "12-25")) { holidays }
	for ((year, easter) in listOf(2024 to "2024-03-31", 2025 to "2025-04-20", 2027 to "2027-03-28", 2038 to "2038-04-25"))
		check(PlaceHours.easter(year).toString() == easter)

	// Friday, December 25
	val office = "Mo-Fr 08:00-17:00; PH off"
	expect(office, at(12, 24, 12), true, "Open until 17:00")
	expect(office, at(12, 24, 16), true, "Will close at 17:00")
	expect(office, at(12, 24, 20), false, "Will open on 08:00 Mon.")
	expect(office, at(12, 25, 10), false, "Will open on 08:00 Mon.")
	expect(office, at(12, 28, 10), true, "Open until 17:00")
	expect("Mo-Fr 08:00-17:00, PH off", at(12, 25, 10), false, "Will open on 08:00 Mon.")
	expect("Mo-Sa 08:00-20:00; Su,PH 10:00-16:00", at(12, 25, 10, 30), true, "Open until 16:00")
	expect("Mo-Sa 08:00-20:00; Su,PH 10:00-16:00", at(12, 25, 17), false, "Will open tomorrow at 08:00")
	expect("Mo-Su,PH 08:00-23:00", at(12, 25, 12), true, "Open until 23:00")
	expect("24/7; PH off", at(12, 25, 12), false, "Will open tomorrow at 00:00")
	// The night before goes on after midnight, the holiday's own night does not start
	val bar = "Mo-Su 17:00-02:00; PH off"
	check(PlaceHours.isOpen(bar, at(12, 25, 1)) && !PlaceHours.isOpen(bar, at(12, 25, 20)) && !PlaceHours.isOpen(bar, at(12, 26, 1)))
	check(PlaceHours.isOpen(bar, at(12, 26, 20)))
	// A rule for the date itself wins
	expect("Mo-Su 09:00-21:00; PH 10:00-12:00; Dec 25 off", at(12, 25, 11), false, "Will open tomorrow at 09:00")

	expect("off", at(12, 28, 10), false, "Closed")
	expect("\"by appointment\"", at(12, 28, 10), true, "By appointment")
	expect("24/7", at(12, 25, 10), true, "Open 24/7")
	check(PlaceHours.mayDiffer("Mo-Su 09:00-21:00", at(12, 25, 10)) && !PlaceHours.mayDiffer("Mo-Su 09:00-21:00", at(12, 24, 10)))
	check(!PlaceHours.mayDiffer("24/7", at(12, 25, 10)) && !PlaceHours.mayDiffer(office, at(12, 25, 10)) && !PlaceHours.mayDiffer(null))
	println("Place hours passed")
}
