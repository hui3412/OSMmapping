import net.osmand.plus.routepreparationmenu.OpenNow
import net.osmand.util.OpeningHoursParser
import java.util.GregorianCalendar
import java.util.Locale

/** Open, closes soon or closed, and which place along the route comes first. It fails with an exception. */
fun main() {
	OpeningHoursParser.initLocalStrings(Locale.CANADA)
	// Tuesday, November 10, 2026
	fun at(hour: Int, minute: Int, hours: String?) = OpenNow.of(hours, GregorianCalendar(2026, 10, 10, hour, minute))
	fun expect(state: OpenNow, hour: Int, minute: Int, hours: String?) = at(hour, minute, hours).let { check(it == state) { "$hours $hour:$minute $it" } }
	val shop = "Mo-Fr 08:00-17:00"
	expect(OpenNow.OPEN, 12, 0, shop)
	expect(OpenNow.OPEN, 16, 0, shop)
	expect(OpenNow.CLOSES_SOON, 16, 30, shop)
	expect(OpenNow.CLOSED, 18, 0, shop)
	expect(OpenNow.CLOSED, 7, 30, shop)
	expect(OpenNow.OPEN, 23, 50, "24/7")
	expect(OpenNow.OPEN, 23, 50, "Mo-Su 18:00-02:00")
	expect(OpenNow.UNKNOWN, 12, 0, null)
	expect(OpenNow.UNKNOWN, 12, 0, "\"by appointment\"")
	expect(OpenNow.CLOSED, 12, 0, "off")

	class Place(val name: String, val state: OpenNow, val detour: Float, val index: Int)
	val sorted = listOf(Place("closed", OpenNow.CLOSED, 0f, 1), Place("far", OpenNow.OPEN, 90f, 2), Place("later", OpenNow.OPEN, 5f, 9),
		Place("next", OpenNow.OPEN, 30f, 4), Place("unknown", OpenNow.UNKNOWN, 10f, 3), Place("soon", OpenNow.CLOSES_SOON, 10f, 5))
		.sortedWith { a, b -> OpenNow.compare(a.state, a.detour, a.index, b.state, b.detour, b.index) }.map { it.name }
	check(sorted == listOf("next", "later", "far", "unknown", "soon", "closed")) { sorted }
	println("Open now passed")
}
