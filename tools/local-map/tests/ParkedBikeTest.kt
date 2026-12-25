import net.osmand.plus.backtrack.*
import net.osmand.plus.backtrack.MeterRules.Alert
import net.osmand.plus.backtrack.ParkingJoin.Step
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

/** The parked bike, the parking meter, visits to a place and the search in the list of places. */
private const val MIN = 60_000L
private val zone = ZoneId.of("America/Toronto")
private fun at(day: Int, hour: Int, minute: Int, month: Int = 12) =
	ZonedDateTime.of(2026, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

private fun same(what: String, found: Any?, expected: Any?) = check(found == expected) { "$what: $found instead of $expected" }

private fun meter() {
	val now = at(25, 13, 0)
	same("later today", MeterRules.next(now, 14, 30, zone), at(25, 14, 30))
	same("after midnight", MeterRules.next(at(25, 23, 30), 0, 15, zone), at(26, 0, 15))
	same("right now means tomorrow", MeterRules.next(now, 13, 0, zone), at(26, 13, 0))
	same("over the change to summer time", MeterRules.next(at(7, 20, 0, 3), 9, 0, zone), at(8, 9, 0, 3))

	val end = at(25, 14, 30)
	same("exact", MeterRules.alarms(now, end, true).map { it.alert to it.at }, listOf(Alert.SOON to end - 10 * MIN, Alert.END to end))
	val loose = MeterRules.alarms(now, end, false)
	check(loose[0].at + loose[0].window <= end - 10 * MIN) { "the first one must not be late" }
	check(loose[0].at + loose[0].window < loose[1].at) { "never both at once" }
	check(loose[1].at + loose[1].window <= end + 5 * MIN) { "the second one is close to the end" }
	same("a short meter only has an end", MeterRules.alarms(end - 8 * MIN, end, true).map { it.alert }, listOf(Alert.END))
	check(MeterRules.alarms(end - 8 * MIN, end, false).all { it.at >= end - 8 * MIN }) { "not in the past" }
	check(MeterRules.alarms(end, end, true).isEmpty()) { "ended" }

	// Every moment Android may choose shows the right one, once
	for (exact in listOf(true, false)) for (alarm in MeterRules.alarms(now, end, exact)) for (late in listOf(0L, alarm.window / 2, alarm.window)) {
		same("due", MeterRules.due(alarm.at + late, end, if (alarm.alert == Alert.END) Alert.SOON else null), alarm.alert)
		same("told", MeterRules.due(alarm.at + late, end, alarm.alert), null)
	}
	same("phone was off", MeterRules.due(end + 20 * MIN, end, null), Alert.END)
	same("long ago", MeterRules.due(end + 120 * MIN, end, null), null)
	same("no meter", MeterRules.due(now, 0, null), null)
	same("left", listOf(end - 10 * MIN, end - 1, end).map { MeterRules.left(it, end) }, listOf(10, 1, 0))

	val car = ParkedCar(now, 45.5, -73.6, true, end)
	same("same spot saved again", MeterRules.kept(car, ParkedCar(now + 1, 45.5002, -73.6, true), now).meter, end)
	same("another spot", MeterRules.kept(car, ParkedCar(now + 1, 45.51, -73.6, true), now).meter, 0L)
	same("ended meter", MeterRules.kept(car, ParkedCar(end + 1, 45.5, -73.6, true), end + 1).meter, 0L)
}

private fun join() {
	val old = ParkedCar(1_000_000, 45.5, -73.6, true)
	val new = ParkedCar(9_000_000, 45.6, -73.6, false)
	fun decide(car: ParkedCar?, last: ParkedCar?, other: ParkedCar?, active: Boolean = true, first: Boolean = false) =
		ParkingJoin.decide(car, last, other, active, first)
	same("nothing anywhere", decide(null, null, null), Step.NOTHING)
	same("only here", decide(new, new, null), Step.WRITE)
	same("only here, OsmAnd's is off", decide(new, new, null, active = false), Step.NOTHING)
	same("only in OsmAnd", decide(null, null, old, first = true), Step.ADOPT)
	same("saved in OsmAnd later", decide(old, old, new), Step.ADOPT)
	same("found here later", decide(new, new, old), Step.WRITE)
	same("forgotten here", decide(null, new, new), Step.WRITE)
	same("an earlier car forgotten before both were joined", decide(null, new, old, first = true), Step.ADOPT)
	same("the same, rounded", decide(new, new, new.copy(lat = 45.600004, manual = true)), Step.NOTHING)
	same("meter set here", decide(new.copy(meter = 9_500_000), new, new), Step.WRITE)
	same("limit set in OsmAnd", decide(new, new, new.copy(time = 9_100_000, meter = 9_500_000)), Step.ADOPT)
}

private fun visits() {
	fun stay(day: Int, lat: Double) = Stay(at(day, 10, 0), at(day, 12, 0), lat, -73.6, false)
	// Four at the place, two 110 m away
	val stays = listOf(stay(1, 45.5), stay(3, 45.5001), stay(8, 45.4999), stay(22, 45.5), stay(23, 45.5015), stay(24, 45.5015))
	val here = Visits.at(45.5, -73.6, stays)!!
	same("here", listOf(here.count, here.last, here.near), listOf(4, at(22, 12, 0), false))
	val near = Visits.at(45.4990, -73.6, stays)!!
	same("near", listOf(near.count, near.near), listOf(4, true))
	same("too far", Visits.at(45.4980, -73.6, stays), null)
	same("never", Visits.at(45.5, -73.6, emptyList()), null)
	val now = at(25, 0, 30)
	same("days", listOf(at(25, 0, 10), at(24, 23, 50), at(19, 12, 0), at(18, 23, 0)).map { Visits.day(it, now, zone) },
		listOf(Visits.Day.TODAY, Visits.Day.YESTERDAY, Visits.Day.WEEKDAY, Visits.Day.DATE))
}

private fun search() {
	fun entry(name: String, visits: Int, last: Long, address: String? = null) = PlaceSearch.Entry(Place(45.5, -73.6).also {
		it.visits = visits
		it.last = last
		it.name = address
	}, name)
	val all = (1..1000).map { entry("$it Rue Example", 2000 - it, it.toLong()) } +
		entry("Café Olimpico", 1, 5000, "124 Rue Saint-Viateur") + entry("Sacré-Cœur", 1, 4000) + entry("L'Île Noire", 1, 3000)
	fun find(query: String, recent: Boolean = false) = PlaceSearch.find(all, query, recent).map { it.name }
	same("no accent", find("cafe"), listOf("Café Olimpico"))
	same("accent", find("CAFÉ"), listOf("Café Olimpico"))
	same("by address", find("viateur 124"), listOf("Café Olimpico"))
	same("ligature", find("sacre coeur"), listOf("Sacré-Cœur"))
	same("apostrophe", find("l’ile"), listOf("L'Île Noire"))
	same("far down the list", find("987 rue"), listOf("987 Rue Example"))
	same("nothing", find("zzz"), emptyList<String>())
	same("most visited", find("").first(), "1 Rue Example")
	same("recent", find(" ", true).take(2), listOf("Café Olimpico", "Sacré-Cœur"))
}

private fun export() {
	val spots = listOf(ParkedCar(at(1, 9, 0), 45.5, -73.6, false), ParkedCar(at(2, 9, 0), 45.6, -73.6, true, at(2, 11, 0)),
		ParkedCar(at(3, 9, 0), 45.7, -73.6, true, bike = true), ParkedCar(at(4, 9, 0), 45.8, -73.6, true, at(4, 10, 0), true))
	val text = StringBuilder()
	BacktrackJson(text, TimeZone.getTimeZone(zone)).write(object : BacktrackSource {
		override fun stays() = emptyList<Stay>()
		override fun cars() = spots
		override fun dotCount() = 0L
		override fun dotsAfter(time: Long) = emptyList<BacktrackDot>()
	}, at(5, 9, 0)) { true }
	val back = ArrayList<ParkedCar>()
	BacktrackReader(object : BacktrackReader.Target {
		override fun add(stay: Stay) = Unit
		override fun add(car: ParkedCar) { back.add(car) }
		override fun add(dot: BacktrackDot) = Unit
	}).read(text.toString().reader().buffered())
	same("car, bike and meter in a backup", back, spots)
}

fun main() {
	meter()
	join()
	visits()
	search()
	export()
	println("All passed")
}
