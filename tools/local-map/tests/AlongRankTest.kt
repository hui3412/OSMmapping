import net.osmand.plus.alongroute.AlongRank
import net.osmand.plus.alongroute.AlongRank.Candidate
import kotlin.random.Random

/** Which places along the route are shown first, how names are matched, and the times along the route. */
fun main() {
	fun place(id: Int, ahead: Int, detour: Int, closed: Boolean = false) = Candidate(id, ahead * 60, detour * 60, closed)

	// Many in the city at the start with nearly the same detour: the ones further along come in between
	val city = (0 until 10).map { place(it, 6 + it % 3, 2) }
	val mixed = AlongRank.pick(city + place(20, 30, 3) + place(21, 60, 4) + place(22, 100, 5), 5).map { it.id }
	check(mixed[0] < 10) { mixed }
	check(20 in mixed && 21 in mixed) { mixed }
	// A big detour is not shown first only because nothing else is there
	check(AlongRank.pick(listOf(place(0, 10, 1), place(1, 11, 2), place(2, 60, 25)), 3).map { it.id } == listOf(0, 1, 2))
	// Closed ones come later, but are not left out
	check(AlongRank.pick(listOf(place(0, 10, 1, true), place(1, 10, 6)), 2).map { it.id } == listOf(1, 0))
	// What is already on the screen counts
	check(AlongRank.pick(listOf(place(3, 7, 2), place(4, 50, 5)), 2, listOf(place(0, 6, 1), place(1, 6, 1))).map { it.id } == listOf(4, 3))
	check(AlongRank.pick(emptyList(), 5).isEmpty())
	val random = Random(1)
	repeat(2000) {
		val all = List(random.nextInt(40)) { i -> place(i, random.nextInt(200), random.nextInt(20), random.nextInt(5) == 0) }
		val picked = AlongRank.pick(all, 14)
		check(picked.size == minOf(14, all.size) && picked.toSet().size == picked.size)
		// Nothing that is better in everything is left out for a worse one of the same part
		val best = all.filter { !it.closed }.minOfOrNull { it.detour }
		if (best != null) check(!picked[0].closed && picked[0].detour == best)
	}

	fun fits(typed: String, name: String) = AlongRank.matcher(typed)(name)
	for (typed in listOf("mcdonalds", "McDonald's", "mcdonald", "mc donald", "MCDO")) check(fits(typed, "McDonald’s")) { typed }
	check(fits("tim", "Tim Hortons") && fits("hortons", "Tim Hortons") && fits("timhortons", "Tim Hortons"))
	check(fits("cafe", "Café Olimpico") && fits("a&w", "A&W") && fits("petro canada", "Petro-Canada"))
	for (typed in listOf("envol", "l'envol", "lenvol")) check(fits(typed, "Café L’Envol")) { typed }
	check(fits("italia", "Pizza d'Italia") && fits("ile des soeurs", "Metro Île-des-Sœurs") && fits("oeufrier", "L’Œufrier"))
	check(!fits("tim", "Centimètre") && !fits("", "Tim Hortons") && !fits("' ", "Tim Hortons") && !fits("burger king", "Burger Bar"))

	val times = AlongRank.times(floatArrayOf(100f, 200f, 100f), floatArrayOf(10f, 20f, 10f), 60)
	check(times.toList() == listOf(0, 20, 40, 60)) { times.toList() }
	check(AlongRank.times(floatArrayOf(), floatArrayOf(), 0).toList() == listOf(0))
	check(AlongRank.times(floatArrayOf(0f, 0f), floatArrayOf(0f, 0f), 10).toList() == listOf(0, 0, 0))
	println("AlongRankTest OK")
}
