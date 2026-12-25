package net.osmand.plus.stm

/**
 * What the user does not want to ride: whole [types] ("bus", "subway", "light_rail", "train") and single [lines] ("24",
 * "exo VH"). The planners leave these rides out while they search and never change the timetable, which is shared.
 * No Android here, see tools/local-map/tests/AvoidedRidesTest.kt.
 */
internal data class AvoidedRides(val types: Set<String> = emptySet(), val lines: Set<String> = emptySet()) {

	val isEmpty get() = types.isEmpty() && lines.isEmpty()

	fun allows(pattern: StmRouter.Pattern) = pattern.type !in types && pattern.ref !in lines

	fun withType(type: String, avoid: Boolean) = AvoidedRides(if (avoid) types + type else types - type, lines)
	fun withLine(ref: String, avoid: Boolean) = AvoidedRides(types, if (avoid) lines + ref else lines - ref)

	/** Lines in the order people count: 9, 24, 105, exo VH. */
	fun sortedLines() = lines.sortedWith(compareBy({ it.toIntOrNull() ?: Int.MAX_VALUE }, { it }))

	fun save() = (TYPES.filter { it in types } + sortedLines()).joinToString(",")

	companion object {
		val TYPES = listOf("bus", "subway", "light_rail", "train")
		private val METRO = setOf("1", "2", "4", "5")

		/** Null when everything is allowed, so that the planners have nothing to check. */
		fun read(saved: String?): AvoidedRides? {
			val all = saved.orEmpty().split(',').filter { it.isNotBlank() }
			if (all.isEmpty()) return null
			val (types, lines) = all.partition { it in TYPES }
			return AvoidedRides(types.toSet(), lines.toSet())
		}

		/** "24", "métro 1" or "exo VH" */
		fun name(ref: String) = if (ref in METRO) "métro $ref" else ref
	}

	/** Asks once for all trips of a pattern, they follow each other in the timetable. */
	class Check(private val avoid: AvoidedRides?) {
		private var seen: StmRouter.Pattern? = null
		private var allowed = true

		fun allows(pattern: StmRouter.Pattern): Boolean {
			if (avoid == null) return true
			if (pattern !== seen) {
				seen = pattern
				allowed = avoid.allows(pattern)
			}
			return allowed
		}
	}
}
