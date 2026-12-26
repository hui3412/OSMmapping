@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

import net.osmand.Location
import net.osmand.binary.BinaryMapRouteReaderAdapter.RouteRegion
import net.osmand.binary.RouteDataObject
import net.osmand.plus.routing.DrivingStopSigns
import net.osmand.plus.routing.SpeedToneCadence
import net.osmand.plus.voice.TurnPrompts
import net.osmand.util.MapUtils
import kotlin.system.exitProcess

/** Which prompts, stop signs and beeps are left out. It exits with 1 when a check fails. */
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

/** A street from south to north with a stop sign 60 m up. */
private fun street(): RouteDataObject {
	val region = RouteRegion().apply { initRouteEncodingRule(1, "highway", "stop") }
	return RouteDataObject(region).apply {
		val x = MapUtils.get31TileNumberX(-73.6)
		pointsX = intArrayOf(x, x, x)
		pointsY = doubleArrayOf(45.5, 45.50054, 45.5009).map { MapUtils.get31TileNumberY(it) }.toIntArray()
		pointTypes = arrayOf(null, intArrayOf(1), null)
	}
}

private fun heading(degrees: Float) = Location("").apply {
	latitude = 45.5
	longitude = -73.6
	speed = 8f
	bearing = degrees
}

fun main() {
	fun alarm(degrees: Float) = DrivingStopSigns().nextAlarm(street(), heading(degrees), 10f, 100_000)
	expect("a stop sign ahead", alarm(5f) != null)
	expect("no stop sign of the street that is only crossed", alarm(80f) == null && alarm(280f) == null)
	expect("nor behind", alarm(180f) == null)
	val signs = DrivingStopSigns()
	val first = Any()
	val second = Any()
	expect("a sign of a route is beeped", !signs.beepedBeforeNewRoute(45.5, -73.6, first, 100_000))
	expect("not again for the new route", signs.beepedBeforeNewRoute(45.5, -73.6, second, 105_000))
	expect("the same route coming by again beeps", !signs.beepedBeforeNewRoute(45.5, -73.6, second, 130_000))
	expect("a new route much later beeps", !signs.beepedBeforeNewRoute(45.5, -73.6, first, 200_000))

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
