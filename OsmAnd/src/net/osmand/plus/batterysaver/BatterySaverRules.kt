package net.osmand.plus.batterysaver

/** When the battery saver asks, and when it turns off by itself. No Android here, see tools/local-map/tests/BatterySaverRulesTest.kt. */
internal object BatterySaverRules {

	/** Per cent. Asks below it and turns off above it, so nothing happens twice when the level moves around it. */
	const val LIMIT = 30

	/** Nobody sees the battery being charged while the app is closed. After so long under the limit it most likely was. */
	const val ASKED_FOR = 12 * 3600_000L

	/**
	 * [keep]: turned on by hand while the battery was not low, so a full battery does not turn it off until it was low once.
	 * [askedAt]: when the answer was no, 0 when it may be asked.
	 */
	data class State(val on: Boolean = false, val keep: Boolean = false, val askedAt: Long = 0)

	/** After a new battery level. */
	fun next(state: State, percent: Int): State = when {
		percent !in 0..100 -> state
		percent > LIMIT -> State(state.on && state.keep, state.on && state.keep)
		percent < LIMIT -> state.copy(keep = false)
		else -> state
	}

	/** After an answer to the question, or the switch in the settings. */
	fun choose(on: Boolean, percent: Int, now: Long) =
		State(on, on && percent !in 0 until LIMIT, if (!on && percent in 0..LIMIT) now else 0)

	fun shouldAsk(state: State, percent: Int, charging: Boolean, now: Long) =
		!state.on && !charging && percent in 0 until LIMIT && (state.askedAt == 0L || now - state.askedAt !in 0 until ASKED_FOR)
}
