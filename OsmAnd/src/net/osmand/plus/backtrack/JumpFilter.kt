package net.osmand.plus.backtrack

/**
 * Holds back a position that is suddenly far away until the next one shows whether the user really went there. In tunnels,
 * the metro and tall buildings a single position can be kilometres off while the phone says that it is precise.
 * Has no Android in it, so the rules can be tested on a computer.
 */
class JumpFilter {

	private var last: Fix? = null
	private var held: Fix? = null
	/** How fast it went until [last], in m/s. */
	private var pace = 0.0

	/** Returns the positions that can be trusted now, oldest first. */
	fun next(fix: Fix): List<Fix> {
		val from = last ?: return accept(fix, 0.0)
		val doubtful = held
		if (fix.time <= (doubtful ?: from).time) {
			// The clock was set back
			held = null
			return accept(fix, 0.0)
		}
		// An imprecise one proves nothing
		if (fix.accuracy > PRECISE) return if (doubtful == null) listOf(fix) else emptyList()
		if (doubtful != null) {
			held = null
			val direct = from.distanceTo(fix)
			val onward = doubtful.distanceTo(fix)
			// Back at the start, or further along the way after a detour that nobody could make in that time
			val back = direct * 3 < onward ||
				(direct * 3 < from.distanceTo(doubtful) + onward && speed(doubtful, fix) > maxOf(WALK, 2 * pace, 2.0 * fix.speed))
			if (!back || fix.time - from.time > MAX_TIME) return accept(doubtful, speed(from, doubtful)) + next(fix)
		}
		val speed = speed(from, fix)
		if (speed > maxOf(WALK, 2 * pace) && fix.speed < speed / 2 &&
			from.distanceTo(fix) > MIN_JUMP && fix.time - from.time <= MAX_TIME) {
			held = fix
			return emptyList()
		}
		return accept(fix, speed)
	}

	private fun accept(fix: Fix, speed: Double): List<Fix> {
		last = fix
		pace = maxOf(speed, fix.speed.toDouble())
		return listOf(fix)
	}

	/** Leaves out what may be an error. */
	private fun speed(from: Fix, to: Fix) =
		maxOf(0.0, from.distanceTo(to) - from.accuracy - to.accuracy) / maxOf(1L, to.time - from.time) * 1000

	fun reset() {
		last = null
		held = null
	}

	private companion object {
		const val WALK = 2.6
		const val PRECISE = 150f
		const val MIN_JUMP = 150.0
		/** After this long the user may well have gone there and back. */
		const val MAX_TIME = 5 * 60_000L
	}
}
