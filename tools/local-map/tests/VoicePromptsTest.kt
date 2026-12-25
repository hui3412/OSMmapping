@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

import net.osmand.plus.voice.MontrealSpeech
import org.mozilla.javascript.Context
import org.mozilla.javascript.Function
import org.mozilla.javascript.NativeObject
import org.mozilla.javascript.ScriptableObject
import java.io.File
import kotlin.system.exitProcess

/**
 * The spoken prompts, from the voice script to the text the engine reads, and whether the engine knows every word.
 * Compile together with MontrealSpeech.kt, with rhino on the class path, then run
 * VoicePromptsTestKt ../resources/voice/en/en_tts.js OsmAnd/assets path/to/kokoro-multi-lang-v1_1/lexicon-us-en.txt
 * The last one is optional. It exits with 1 when a check fails.
 */
private lateinit var context: Context
private lateinit var scope: ScriptableObject
private lateinit var known: Set<String>
private var failed = 0

private fun js(name: String, vararg args: Any?): String =
	Context.toString((scope.get(name) as Function).call(context, scope, scope, args))

private fun units(name: String) = js("setMetricConst", name)

private fun street(ref: String = "", name: String = "", dest: String = "", from: String = "") = NativeObject().apply {
	for ((key, value) in mapOf("toRef" to ref, "toStreetName" to name, "toDest" to dest, "fromRef" to "", "fromStreetName" to from))
		ScriptableObject.putProperty(this, key, value)
}

/** Joined like JsTtsCommandPlayer.playCommands does. */
private fun check(expected: String, vararg pieces: String) {
	val spoken = MontrealSpeech.normalize(pieces.joinToString(" ").trim())
	val plain = spoken.replace("mtl", "")
	val missing = if (known.isEmpty()) emptyList() else Regex("[a-z]+").findAll(spoken).map { it.value }.filter { it !in known }.toList()
	val ok = plain == expected && missing.isEmpty()
	if (!ok) failed++
	println((if (ok) "ok    " else "FAIL  ") + plain + (if (plain == expected) "" else "\n      expected: $expected") +
		(if (missing.isEmpty()) "" else "\n      the engine skips: $missing"))
}

private fun trip(meters: Int, seconds: Int, expected: String) = check(expected, js("route_new_calc", meters.toDouble(), seconds))

private fun time(seconds: Int, expected: String) = trip(12400, seconds, "your trip is twelve kilometers and takes $expected.")

fun main(args: Array<String>) {
	context = Context.enter()
	context.optimizationLevel = -1
	scope = context.initSafeStandardObjects()
	context.evaluateString(scope, File(args[0]).readText() + File(args[1], "en_prompts.js").readText(), "JS", 1, null)
	known = if (args.size < 3) emptySet() else listOf(File(args[2]), File(args[1], "montreal-lexicon.txt"))
		.flatMap { it.readLines() }.map { it.substringBefore(' ') }.toSet() + setOf("kilometers", "kilometres") // added by build.gradle
	js("setMode", true)

	units("km-m")
	println("-- Start of a route")
	trip(4, 20, "your trip is ten meters and takes less than a minute.")
	trip(64, 50, "your trip is sixty meters and takes less than a minute.")
	trip(420, 300, "your trip is four hundred meters and takes about five minutes.")
	trip(980, 720, "your trip is one kilometer and takes about twelve minutes.")
	trip(1000, 60, "your trip is one kilometer and takes about one minute.")
	trip(1240, 960, "your trip is one point two kilometers and takes about sixteen minutes.")
	trip(1540, 1200, "your trip is one point five kilometers and takes about twenty minutes.")
	trip(1960, 1200, "your trip is two kilometers and takes about twenty minutes.")
	trip(4370, 900, "your trip is four point five kilometers and takes about fifteen minutes.")
	trip(9800, 1500, "your trip is ten kilometers and takes about twenty five minutes.")
	trip(12370, 1500, "your trip is twelve kilometers and takes about twenty five minutes.")
	trip(104000, 4500, "your trip is one hundred four kilometers and takes about one hour and fifteen minutes.")
	trip(1204000, 45000, "your trip is one thousand two hundred four kilometers and takes about twelve hours and thirty minutes.")
	trip(12400, 0, "your trip is twelve kilometers.")
	trip(0, 0, "your route is ready.")
	time(59, "less than a minute")
	time(60, "about one minute")
	time(100, "about two minutes")
	time(1740, "about twenty nine minutes")
	time(2700, "about forty five minutes")
	time(2820, "about forty five minutes")
	time(3500, "about one hour")
	time(3600, "about one hour")
	time(3700, "about one hour")
	time(3900, "about one hour and five minutes")
	time(7200, "about two hours")
	time(7500, "about two hours and five minutes")
	time(35900, "about ten hours")
	time(86000, "about one day")
	time(86400, "about one day")
	time(93600, "about one day and two hours")
	time(190800, "about two days and five hours")

	println("-- Route recalculated")
	check("route recalculated. twelve kilometers to go, about twenty five minutes.", js("route_recalc", 12370.0, 1500))
	check("route recalculated. three hundred meters to go, less than a minute.", js("route_recalc", 290.0, 40))
	check("route recalculated.", js("route_recalc", 0.0, 0))

	println("-- Miles, feet, yards and nautical miles")
	units("mi-f")
	trip(100, 90, "your trip is three hundred fifty feet and takes about two minutes.")
	trip(300, 90, "your trip is zero point two miles and takes about two minutes.")
	trip(800, 600, "your trip is half a mile and takes about ten minutes.")
	trip(1609, 600, "your trip is one mile and takes about ten minutes.")
	trip(2400, 600, "your trip is one point five miles and takes about ten minutes.")
	trip(167000, 7200, "your trip is one hundred four miles and takes about two hours.")
	check("in five hundred feet, turn left", js("turn", "left", 152.0, street()))
	check("in half a mile, turn left", js("turn", "left", 805.0, street()))
	units("mi-y")
	trip(400, 300, "your trip is four hundred fifty yards and takes about five minutes.")
	units("nm-m")
	trip(3704, 1200, "your trip is two nautical miles and takes about twenty minutes.")
	check("in two hundred meters, turn left", js("turn", "left", 200.0, street()))
	check("in half a nautical mile, turn left", js("turn", "left", 926.0, street()))
	units("nm-f")
	check("in five hundred feet, turn left", js("turn", "left", 152.0, street()))
	units("km-m")

	println("-- Turns")
	val main = street(name = "Rue Sherbrooke Ouest")
	check("in two hundred meters, turn right onto road sherbrooke ouest", js("turn", "right", 200.0, main))
	check("in about one kilometer, turn right", js("turn", "right", 980.0, street()))
	check("in about two kilometers, turn right", js("turn", "right", 1700.0, street()))
	check("after four hundred meters, keep left", js("prepare_turn", "left_keep", 400.0, street()))
	check("turn left onto fifteen, autoroute des laurentides toward saint jerome",
		js("turn", "left", -1.0, street("15; ", "Autoroute des Laurentides", "Saint-Jérôme")))
	check("turn left onto avenue le parc, then turn right",
		js("turn", "left", -1.0, street(name = "Avenue l'Parc")), js("then"), js("turn", "right", 3.0, street()))
	check("then", js("then"))
	check("in three hundred meters, make a u turn", js("make_ut", 300.0, street()))
	check("make a u turn on road sherbrooke ouest", js("make_ut", -1.0, street(name = "Rue Sherbrooke Ouest", from = "Rue Sherbrooke Ouest")))
	check("when possible, please make a u turn", js("make_ut_wp"))
	check("keep right onto exit four a, toward montreal",
		js("take_exit", "right_keep", -1.0, "4 A", 4, street(dest = "Montréal")))
	check("continue for about five kilometers on road sherbrooke ouest",
		js("go_ahead", 5000.0, street(name = "Rue Sherbrooke Ouest", from = "Rue Sherbrooke Ouest")))
	println("-- Roundabouts")
	check("in two hundred meters, enter the roundabout, and take the second exit onto road sherbrooke ouest", js("roundabout", 200.0, 90.0, 2, main))
	check("take the third exit", js("roundabout", -1.0, 90.0, 3, street()))
	check("take the exit", js("roundabout", -1.0, 90.0, 0, street()))
	check("after four hundred meters, enter a roundabout", js("prepare_roundabout", 400.0, 2, street()))
	println("-- The rest")
	check("continue for one hundred fifty meters and arrive at your destination, home",
		js("go_ahead", 150.0, street()), js("and_arrive_destination", "Home"))
	check("you have reached your destination", js("reached_destination", null))
	check("you have reached your destination, notre dame", js("reached_destination", "Notre-Dame"))
	check("you have reached your intermediate destination", js("reached_intermediate", ""))
	check("you are passing a place of interest, cafe central", js("reached_poi", "Café Central"))
	check("continue for one hundred fifty meters and pass a favorite, bakery", js("go_ahead", 150.0, street()), js("and_arrive_favorite", "Bakery"))
	check("you are one hundred fifty meters off the route", js("off_route", 140.0))
	check("you are back on the route", js("back_on_route"))
	check("attention, stop sign", js("attention", "STOP"))
	check("gps signal lost", js("location_lost"))
	check("gps signal is back", js("location_recovered"))
	check("you are over the speed limit. the limit is fifty kilometers per hour.",
		"You are over the speed limit. The limit is 50 kilometers per hour.")
	Context.exit()
	println(if (failed == 0) "All passed" else "$failed failed")
	if (failed > 0) exitProcess(1)
}
