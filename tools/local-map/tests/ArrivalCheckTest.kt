import net.osmand.plus.routepreparationmenu.ArrivalCheck
import java.util.Calendar
import java.util.GregorianCalendar

/** Closed or almost closed when you arrive. It fails with an exception. March 11, 2026 is a Wednesday. */
private fun at(day: Int, hour: Int, minute: Int = 0): Calendar = GregorianCalendar(2026, Calendar.MARCH, day, hour, minute)

private fun result(hours: String?, now: Calendar, arrival: Calendar): String {
	val warning = ArrivalCheck.check(hours, now, arrival) ?: return "fine"
	val closes = warning.closes ?: return "closed"
	return "%02d:%02d".format(closes.get(Calendar.HOUR_OF_DAY), closes.get(Calendar.MINUTE))
}

private fun expect(want: String, hours: String?, now: Calendar, arrival: Calendar) {
	val got = result(hours, now, arrival)
	check(got == want) { "$hours from ${now.time} to ${arrival.time}: $got, not $want" }
}

fun main() {
	val shop = "Mo-Fr 09:00-21:00; Sa 10:00-17:00; Su off"
	expect("21:00", shop, at(11, 20, 30), at(11, 21, 10))
	expect("21:00", shop, at(11, 20, 58), at(11, 21, 2))
	expect("21:00", shop, at(11, 20), at(11, 20, 40))
	expect("21:00", shop, at(11, 20), at(11, 21))
	expect("fine", shop, at(11, 20), at(11, 20, 39))
	expect("fine", shop, at(11, 12), at(11, 12, 30))
	// Closed already before leaving, before it opens, and all day
	expect("closed", shop, at(11, 21, 5), at(11, 21, 30))
	expect("closed", shop, at(11, 8), at(11, 8, 45))
	expect("closed", shop, at(15, 12), at(15, 12, 30))
	// A trip for tomorrow has nothing to do with closing tonight
	expect("closed", shop, at(11, 20), at(12, 6))
	expect("17:00", shop, at(11, 20), at(14, 16, 50))
	// Opens again during the trip
	val break1 = "Mo-Su 09:00-12:00,13:00-18:00"
	expect("12:00", break1, at(11, 11), at(11, 11, 50))
	expect("12:00", break1, at(11, 11), at(11, 12, 30))
	expect("fine", break1, at(11, 11), at(11, 13, 10))
	// After midnight
	val bar = "Mo-Su 17:00-02:00"
	expect("fine", bar, at(11, 23), at(11, 23, 50))
	expect("02:00", bar, at(12, 1), at(12, 1, 45))
	expect("02:00", bar, at(12, 1), at(12, 2, 10))
	expect("00:00", "Mo-Su 10:00-24:00", at(11, 23), at(11, 23, 45))
	expect("00:00", "Mo-Su 10:00-00:00", at(11, 23), at(12, 0, 15))
	expect("fine", "24/7", at(11, 23), at(12, 0, 15))
	expect("fine", "Mo-Su 00:00-24:00", at(11, 23), at(11, 23, 50))
	// Holidays and seasons
	val christmas = GregorianCalendar(2026, Calendar.DECEMBER, 25, 12, 0)
	expect("closed", "Mo-Su 09:00-21:00; PH off", christmas, GregorianCalendar(2026, Calendar.DECEMBER, 25, 12, 30))
	expect("closed", "May-Oct 10:00-18:00", at(11, 12), at(11, 12, 30))
	expect("closed", "off", at(11, 12), at(11, 12, 30))
	// Not known, so nothing is said
	for (hours in listOf(null, "", "\"by appointment\"", "Mo-Fr 09:00-17:00 \"call first\"", "sunrise-sunset", "Mo-Su 18:00+",
			"Mo-Su 18:00-26:00", "SH 10:00-12:00", "week 1-20 Mo-Fr 09:00-17:00", "PH off", "PH 10:00-12:00", "Mo-Fr", "9 to 5",
			"Mo-Fr 08:00-12:00 || \"by appointment\"")) {
		expect("fine", hours, at(11, 22), at(11, 23))
	}
	println("Arrival passed")
}
