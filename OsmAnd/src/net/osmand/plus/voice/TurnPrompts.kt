package net.osmand.plus.voice

/**
 * Prompts said together about one turn, such as "turn left" and "and arrive at your destination". When newer ones come,
 * or the turn is past, before the first of them could begin, they are left out: they would be wrong by then.
 * No Android here; checked by tools/local-map/tests/VoiceQueueTest.kt.
 */
internal class TurnPrompts {
	private var started = false
	private var dropped = false

	@get:Synchronized
	val wanted get() = started || !dropped

	/** False when they came too late. */
	@Synchronized
	fun start(): Boolean {
		if (wanted) started = true
		return started
	}

	@Synchronized
	fun drop() {
		dropped = true
	}
}
