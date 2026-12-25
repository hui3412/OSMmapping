package net.osmand.plus.backtrack

/**
 * There is one parked car, but two places keep it: Backtrack and OsmAnd's own "Parking position" (its widget, favorite and
 * time limit). This decides which of them has to follow the other. No Android in it.
 */
object ParkingJoin {

	enum class Step { NOTHING, ADOPT, WRITE }

	/**
	 * [car] is Backtrack's car or null, [last] the newest one it knew, also when that is gone. [other] is OsmAnd's.
	 * [first] is true until both have been compared once: before, forgetting one said nothing about the other.
	 */
	fun decide(car: ParkedCar?, last: ParkedCar?, other: ParkedCar?, active: Boolean, first: Boolean): Step = when {
		other == null -> if (car != null && active) Step.WRITE else Step.NOTHING
		last == null || other.time / 1000 > last.time / 1000 || first && car == null -> if (same(car, other)) Step.NOTHING else Step.ADOPT
		else -> if (same(car, other)) Step.NOTHING else Step.WRITE
	}

	/** OsmAnd rounds the position by about a metre. */
	fun same(car: ParkedCar?, other: ParkedCar?) = if (car == null || other == null) car == other else
		car.isNear(other, 20.0) && car.meter / 1000 == other.meter / 1000
}
