import net.osmand.plus.batterysaver.BatterySaverRules
import net.osmand.plus.batterysaver.BatterySaverRules.State

/** Battery saver: when it asks and when it turns off by itself. Fails with an exception. */
fun main() {
	val hour = 3600_000L
	var now = 1000 * hour
	var state = State()
	var charging = false
	/** Whether it asks at this level. */
	fun at(percent: Int): Boolean {
		state = BatterySaverRules.next(state, percent)
		return BatterySaverRules.shouldAsk(state, percent, charging, now)
	}
	fun choose(on: Boolean, percent: Int) {
		state = BatterySaverRules.choose(on, percent, now)
	}

	check(!at(100) && !at(31) && !at(30)) { "Not low yet" }
	check(at(29) && at(28)) { "Asks until there is an answer" }
	choose(false, 28)
	check(!at(28) && !at(5) && !at(29) && !at(30) && !at(29)) { "Not now: not again at the border" }
	check(!at(31) && at(29)) { "Asks again after it was above 30" }

	choose(true, 29)
	check(!at(29) && state.on && !at(30) && state.on && !at(10) && state.on) { "Stays on while low, and at 30" }
	at(31)
	check(!state.on) { "Off above 30" }
	at(30)
	check(!state.on) { "Does not come back at 30" }

	// By hand while the battery is fine
	choose(true, 60)
	check(!at(60) && state.on && !at(31) && state.on && !at(90) && state.on) { "Does not turn off at once" }
	check(!at(29) && state.on) { "No question when it is on already" }
	at(30)
	check(state.on)
	at(31)
	check(!state.on) { "From then on as always" }
	choose(true, 30)
	at(31)
	check(state.on) { "Turned on at 30" }
	choose(false, 60)
	check(!state.on && at(29)) { "Off by hand above 30 does not answer the question" }

	// By hand below 30
	choose(true, 20)
	choose(false, 20)
	check(!at(19)) { "Turned off by hand: no question" }
	choose(false, 30)
	check(!at(29)) { "Turned off at 30: no question" }

	at(50)
	charging = true
	check(!at(20)) { "Charging" }
	charging = false
	check(at(20)) { "Unplugged and still low" }

	// Charged overnight with the app closed
	choose(false, 25)
	now += 11 * hour
	check(!at(20))
	now += hour
	check(at(20)) { "Another day" }
	choose(false, 25)
	now -= 48 * hour
	check(at(20)) { "The clock was wrong" }

	at(50)
	check(!at(-1) && !at(101)) { "Unknown level" }
	choose(true, -1)
	at(80)
	check(state.on) { "Unknown level: what was said counts" }
	println("Battery saver: all checks passed")
}
