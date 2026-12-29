package net.osmand.plus.backtrack

/**
 * Finds the places where the user stays, from positions that may be half a minute or several hours apart.
 * Has no Android in it, so the rules can be tested on a computer.
 */
class StayDetector {

	private var start = 0L
	private var last = 0L
	private var lat = 0.0
	private var lon = 0.0
	private var weight = 0.0
	private var saved = false
	private var interrupted = false
	/** Positions outside the place. One alone may be a GPS error, so leaving takes two. */
	private val outside = ArrayList<Fix>()
	/** The stay that ended last, to join when the user is back within minutes. */
	private var before: Stay? = null

	/** Since when the user has been in one place, or 0 when moving. */
	val restingSince get() = if (outside.isEmpty()) start else 0L

	val centerLat get() = lat
	val centerLon get() = lon

	/** Returns the stays to save. One with an arrival that was saved before replaces it. */
	fun next(fix: Fix, needed: Long): List<Stay> {
		if (fix.accuracy > MAX_ERROR) return emptyList()
		if (start == 0L) {
			begin(fix)
			return emptyList()
		}
		val latest = outside.lastOrNull()?.time ?: last
		// The clock was set back, or nothing is known about most of a day
		if (fix.time < latest || fix.time - latest > MAX_GAP) return finish(needed).also { begin(fix) }
		if (fix.distanceTo(lat, lon) <= RADIUS + fix.accuracy) {
			outside.clear()
			interrupted = false
			add(fix)
			return listOfNotNull(current(needed))
		}
		outside.add(fix)
		if (outside.size < 2 || fix.time - outside[0].time < LEAVE_TIME) return emptyList()
		return leave(needed)
	}

	private fun leave(needed: Long): List<Stay> {
		val moved = outside.toList()
		// Inside a building there may be no position for hours. Then count back the time it takes to walk here,
		// but not if recording was off: nobody knows where the user was.
		val walk = (moved[0].distanceTo(lat, lon) / WALKING * 1000).toLong()
		if (!interrupted) last = (moved[0].time - walk).coerceIn(last, moved[0].time)
		val stays = ArrayList(finish(needed))
		begin(moved[0])
		for (fix in moved.drop(1)) stays.addAll(next(fix, needed))
		return stays
	}

	private fun begin(fix: Fix) {
		start = fix.time
		last = fix.time
		lat = fix.lat
		lon = fix.lon
		weight = weight(fix)
		saved = false
		interrupted = false
		outside.clear()
	}

	private fun add(fix: Fix) {
		last = fix.time
		val extra = weight(fix)
		weight += extra
		lat += (fix.lat - lat) * extra / weight
		lon += (fix.lon - lon) * extra / weight
	}

	private fun weight(fix: Fix) = 1.0 / maxOf(fix.accuracy, 5f).let { it * it }

	private fun current(needed: Long): Stay? {
		if (!saved) {
			if (last - start < needed) return null
			saved = true
			before?.let {
				if (start - it.departure in 0..REJOIN && Geo.distance(it.lat, it.lon, lat, lon) <= RADIUS) start = it.arrival
			}
		}
		return Stay(start, last, lat, lon, true)
	}

	/** Ends the stay, e.g. when recording is turned off. */
	fun finish(needed: Long): List<Stay> {
		val stay = if (start == 0L) null else current(needed)?.copy(open = false)
		if (stay != null) before = stay
		start = 0L
		outside.clear()
		return listOfNotNull(stay)
	}

	/** Call when recording starts again after the app was ended. */
	fun interrupted() {
		interrupted = true
	}

	fun save(): String = listOf(start, last, lat, lon, weight, saved, Fix.saveAll(outside),
		before?.let { "${it.arrival},${it.departure},${it.lat},${it.lon}" } ?: "").joinToString(";")

	fun load(text: String) {
		val part = text.split(';')
		if (part.size != 8) return
		start = part[0].toLong()
		last = part[1].toLong()
		lat = part[2].toDouble()
		lon = part[3].toDouble()
		weight = part[4].toDouble()
		saved = part[5].toBoolean()
		outside.clear()
		outside.addAll(Fix.loadAll(part[6]))
		before = part[7].takeIf { it.isNotEmpty() }?.split(',')?.let {
			Stay(it[0].toLong(), it[1].toLong(), it[2].toDouble(), it[3].toDouble(), false)
		}
	}

	companion object {
		/** Metres around the centre that still count as the same place. */
		const val RADIUS = 100.0
		private const val MAX_ERROR = 100f
		private const val MAX_GAP = 16 * 3_600_000L
		private const val LEAVE_TIME = 20_000L
		private const val REJOIN = 5 * 60_000L
		private const val WALKING = 1.3
	}
}
