package net.osmand.plus.backtrack

/**
 * Finds where the car was left: a drive, followed by some minutes without driving. The spot is where the car stopped,
 * not where the user walked afterwards. Has no Android in it, so the rules can be tested on a computer.
 */
class ParkingDetector {

	/** What is known about the trip from the chosen travel mode or route. */
	enum class Travel { CAR, UNKNOWN, NOT_CAR }

	/** The last parked car. A drive that starts there needs less proof. */
	var car: ParkedCar? = null

	private var previous: Fix? = null
	/** The last position that was still moving faster than walking. */
	private var moving: Fix? = null
	/** Slow positions right after it. */
	private val slow = ArrayList<Fix>()
	private var fastTime = 0L
	private var quickTime = 0L
	private var sure = false
	private var notCar = false

	/** Returns the spot when this position shows that the car was parked. */
	fun next(fix: Fix, travel: Travel): ParkedCar? {
		val before = previous
		if (before != null) {
			if (fix.time <= before.time) {
				// A late one is ignored. After a change of the clock everything starts again.
				if (before.time - fix.time > 60_000) {
					reset()
					previous = fix
				}
				return null
			}
			// Imprecise ones between good ones would look like movement
			if (fix.accuracy > GOOD && fix.time - before.time < 180_000) return null
		}
		previous = fix
		val passed = if (before == null) 0 else fix.time - before.time
		// Between two positions, leaving out what may be an error. Too close together says nothing.
		val travelled = if (before == null || passed < 8000) 0.0 else
			maxOf(0.0, before.distanceTo(fix) - 0.7 * (before.accuracy + fix.accuracy)) / passed * 1000
		// No position for minutes after stopping: a garage or a building, even if a metro ride followed
		if (moving != null && passed >= LOST && (slow.isNotEmpty() || travelled <= WALK)) {
			val spot = finish()
			if (spot != null) return spot
		}
		val speed = maxOf(travelled, fix.speed.toDouble())
		if (speed <= WALK) {
			val from = moving ?: return null
			if (slow.isEmpty() || fix.time - slow[0].time <= SPOT_TIME) {
				if (fix.time - from.time <= 2 * SPOT_TIME) slow.add(fix)
			}
			return if (fix.time - from.time >= PARKED) finish() else null
		}
		if (moving == null) {
			val parked = car
			sure = parked != null && (before ?: fix).distanceTo(parked.lat, parked.lon) <= 100
		}
		if (travel == Travel.CAR) sure = true
		if (travel == Travel.NOT_CAR || speed > TOO_FAST) notCar = true
		if (speed >= FAST) fastTime += minOf(passed, 60_000)
		if (speed >= QUICK && passed <= LOST) quickTime += minOf(passed, 60_000)
		moving = fix
		slow.clear()
		return null
	}

	/** Call when the user looks: indoors there may be no new position to decide with. */
	fun idle(now: Long): ParkedCar? {
		val latest = previous ?: return null
		return if (moving != null && now - latest.time >= 2 * LOST) finish() else null
	}

	/** Call when recording starts again after the app was ended. The end of a drive may have been missed. */
	fun interrupted(now: Long) {
		val latest = previous ?: return
		if (now - latest.time > LOST && slow.isEmpty()) reset()
	}

	private fun finish(): ParkedCar? {
		val drove = !notCar && if (sure) fastTime >= SURE_TIME else fastTime >= FAST_TIME && quickTime >= QUICK_TIME
		val spot = if (drove) spot() else null
		reset()
		if (spot != null) car = spot
		return spot
	}

	private fun spot(): ParkedCar? {
		val end = moving ?: return null
		// Still rolling at the last moving position: the car stopped at the next one
		val first = if (end.speed > WALK) slow.firstOrNull() ?: end else end
		val best = if (first.accuracy <= 20) first else (listOf(first) + slow)
			.filter { it.time - first.time in 0..SPOT_TIME && it.distanceTo(first) <= maxOf(40f, first.accuracy) }
			.minByOrNull { it.accuracy } ?: first
		return ParkedCar(first.time, best.lat, best.lon, false)
	}

	fun reset() {
		moving = null
		slow.clear()
		fastTime = 0
		quickTime = 0
		sure = false
		notCar = false
	}

	fun save(): String = listOf(previous?.save() ?: "", moving?.save() ?: "", Fix.saveAll(slow), fastTime, quickTime,
		sure, notCar).joinToString(";")

	fun load(text: String) {
		val part = text.split(';')
		if (part.size != 7) return
		previous = Fix.loadAll(part[0]).firstOrNull()
		moving = Fix.loadAll(part[1]).firstOrNull()
		slow.clear()
		slow.addAll(Fix.loadAll(part[2]))
		fastTime = part[3].toLong()
		quickTime = part[4].toLong()
		sure = part[5].toBoolean()
		notCar = part[6].toBoolean()
	}

	private companion object {
		/** Speeds in m/s. Anything up to 9 km/h may be someone on foot. */
		const val WALK = 2.6
		/** 20 km/h: driving in town. */
		const val FAST = 5.5
		/** 34 km/h: more than an e-bike. */
		const val QUICK = 9.5
		/** 216 km/h: a train or a plane. */
		const val TOO_FAST = 60.0

		/** A drive needs this long at the speeds above. */
		const val FAST_TIME = 120_000L
		const val QUICK_TIME = 40_000L
		const val SURE_TIME = 60_000L

		/** Not driving for this long means parked. Red lights and most jams are shorter. */
		const val PARKED = 5 * 60_000L
		/** Without any position for this long, the phone is indoors. */
		const val LOST = 4 * 60_000L
		/** Positions this soon after the stop are still at the car. */
		const val SPOT_TIME = 60_000L
		const val GOOD = 50f
	}
}
