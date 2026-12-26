package net.osmand.plus.alongroute

import java.text.Normalizer
import java.util.Locale

/**
 * Chooses which places along a route to show, and in which order. No Android here, see
 * tools/local-map/tests/AlongRankTest.kt.
 */
object AlongRank {

	/** [ahead] is how many seconds from now the place is reached, and [detour] how many it adds to the trip. */
	class Candidate(val id: Int, val ahead: Int, val detour: Int, val closed: Boolean)

	/** A place at the same part of the route as one above it has to save this much to come before one from another part. */
	private const val SPREAD = 4 * 60
	private const val CLOSED = 20 * 60
	/** Minutes ahead where the next part of the route begins. The first ones matter most to someone hungry. */
	private val parts = intArrayOf(5, 12, 25, 45, 75, 120, 180, 270, 400, 600)

	private fun part(ahead: Int) = parts.count { ahead >= it * 60 }

	/**
	 * The [count] best ones, best first: little detour, but from everywhere along the route, so that near and far ones are
	 * mixed. [before] are already shown above them.
	 */
	fun pick(candidates: List<Candidate>, count: Int, before: List<Candidate> = emptyList()): List<Candidate> {
		val shown = HashMap<Int, Int>()
		for (one in before) shown.merge(part(one.ahead), 1, Int::plus)
		val left = candidates.toMutableList()
		val result = ArrayList<Candidate>()
		while (result.size < count) {
			val next = left.minWithOrNull(compareBy({ cost(it) + (shown[part(it.ahead)] ?: 0) * SPREAD }, { it.ahead }, { it.id })) ?: break
			left.remove(next)
			shown.merge(part(next.ahead), 1, Int::plus)
			result.add(next)
		}
		return result
	}

	private fun cost(one: Candidate) = one.detour + if (one.closed) CLOSED else 0

	private val accents = Regex("\\p{M}+")
	private val apostrophes = Regex("['’`]")
	private val elision = Regex("""(?<!\p{L})([ldLD])['’`]""")
	private val other = Regex("[^\\p{L}\\p{N}]+")

	private fun words(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD).replace(accents, "").replace(apostrophes, "")
		.lowercase(Locale.ROOT).replace("œ", "oe").replace("æ", "ae").replace(other, " ").trim()

	/** Whether what was typed is the beginning of words in one of the names: "mcdonalds" and "mc donald" are McDonald’s. */
	fun matcher(typed: String): (String) -> Boolean {
		val wanted = words(typed)
		val joined = wanted.replace(" ", "")
		return { name ->
			val given = words(name)
			// In "L’Envol" and "d’Italia" the word after the apostrophe can be typed alone
			joined.isNotEmpty() && (" $given".contains(" $wanted") || " ${words(name.replace(elision, "$1 "))}".contains(" $wanted")
					|| joined.length > 3 && given.replace(" ", "").startsWith(joined))
		}
	}

	/** Seconds from the first point to each one, for a route whose point i belongs to a part with speed [speeds] i. */
	fun times(distances: FloatArray, speeds: FloatArray, total: Int): IntArray {
		val result = DoubleArray(distances.size + 1)
		for (i in distances.indices) result[i + 1] = result[i] + distances[i] / speeds[i].coerceAtLeast(0.5f)
		val factor = if (total > 0 && result.last() > 0) total / result.last() else 1.0
		return IntArray(result.size) { (result[it] * factor).toInt() }
	}
}
