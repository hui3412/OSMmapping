@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

import net.osmand.plus.routing.SpeedToneCadence
import net.osmand.plus.voice.TurnPrompts
import kotlin.system.exitProcess

/** Which prompts and beeps are left out. It exits with 1 when a check fails. */
private var wrong = 0

private fun expect(what: String, ok: Boolean) {
	if (!ok) wrong++
	println((if (ok) "ok    " else "FAIL  ") + what)
}

/** The seconds at which it beeps, for positions that are over the limit: true is far over. */
private fun beeps(repeat: Long, vararg positions: Pair<Double, Boolean>): List<Double> {
	val cadence = SpeedToneCadence()
	return positions.filter { cadence.due(100_000 + (it.first * 1000).toLong(), it.second, repeat) }.map { it.first }
}

fun main() {
	val late = TurnPrompts()
	late.drop()
	expect("a prompt that came too late is not made and not said", !late.wanted && !late.start())
	val begun = TurnPrompts()
	expect("a prompt in time is said", begun.wanted && begun.start())
	begun.drop()
	expect("what belongs to a prompt that has begun is still said", begun.wanted && begun.start())

	expect("a beep every two seconds although positions come a little early",
		beeps(2000, 0.0 to false, 0.99 to false, 1.98 to false, 2.97 to false, 3.96 to false) == listOf(0.0, 1.98, 3.96))
	expect("going under the limit for a moment does not beep again",
		beeps(10000, 0.0 to false, 2.0 to false, 5.0 to false, 9.0 to false, 10.0 to false) == listOf(0.0, 10.0))
	expect("a new warning after some time under the limit", beeps(30000, 0.0 to false, 6.0 to false) == listOf(0.0, 6.0))
	expect("far over the limit beeps at once", beeps(10000, 0.0 to false, 1.0 to true, 2.0 to false, 3.0 to true) == listOf(0.0, 1.0))
	val cadence = SpeedToneCadence()
	cadence.reserveStop(100_000)
	expect("a stop sign goes first", !cadence.due(100_100, true) && cadence.due(100_700, true))
	println(if (wrong == 0) "All passed" else "$wrong failed")
	if (wrong > 0) exitProcess(1)
}
