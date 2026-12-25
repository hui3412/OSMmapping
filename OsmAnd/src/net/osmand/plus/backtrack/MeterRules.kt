package net.osmand.plus.backtrack

import java.time.Instant
import java.time.ZoneId

/** When to tell that the parking meter runs out. No Android in it. */
object MeterRules {

	enum class Alert { SOON, END }

	/** One alarm for Android: it may come from [at] until [window] later. */
	class Alarm(val alert: Alert, val at: Long, val window: Long)

	const val MINUTE = 60_000L
	private const val EARLY = 10 * MINUTE
	/** Since Android 12 a window cannot be shorter. */
	private const val WINDOW = 10 * MINUTE
	/** How long the end is still news, e.g. after the phone was off. */
	private const val LATE = 60 * MINUTE
	/** Saved again this close, it is the same spot. */
	private const val SAME_SPOT = 50.0

	/** The next time the clock shows this. */
	fun next(now: Long, hour: Int, minute: Int, zone: ZoneId = ZoneId.systemDefault()): Long {
		val today = Instant.ofEpochMilli(now).atZone(zone).withHour(hour).withMinute(minute).withSecond(0).withNano(0)
		val time = if (today.toInstant().toEpochMilli() > now) today else today.plusDays(1)
		return time.toInstant().toEpochMilli()
	}

	/**
	 * The alarms that are still ahead. Without [exact] ones Android chooses the moment itself, so the first comes 10 to 20
	 * minutes before the end, and the second within 5 minutes of the end.
	 */
	fun alarms(now: Long, end: Long, exact: Boolean): List<Alarm> {
		val alarms = ArrayList<Alarm>()
		if (now < end - EARLY) {
			if (exact) alarms.add(Alarm(Alert.SOON, end - EARLY, 0))
			else alarms.add(Alarm(Alert.SOON, maxOf(now, end - EARLY - WINDOW), WINDOW))
		}
		if (now < end) {
			if (exact) alarms.add(Alarm(Alert.END, end, 0))
			else alarms.add(Alarm(Alert.END, maxOf(now, end - WINDOW / 2), WINDOW))
		}
		return alarms
	}

	/** What to show when an alarm comes, or null when that was [told] already. */
	fun due(now: Long, end: Long, told: Alert?): Alert? = when {
		end <= 0 || now > end + LATE || told == Alert.END -> null
		now >= end - WINDOW / 2 -> Alert.END
		now >= end - EARLY - WINDOW && told == null -> Alert.SOON
		else -> null
	}

	/** Minutes that are left, rounded up. 0 when it has ended. */
	fun left(now: Long, end: Long): Int = if (now >= end) 0 else ((end - now + MINUTE - 1) / MINUTE).toInt()

	/** The meter goes on when the same spot is saved again, e.g. to correct it a little. */
	fun kept(before: ParkedCar?, spot: ParkedCar, now: Long): ParkedCar =
		if (before == null || spot.meter > 0 || before.meter <= now || !before.isNear(spot, SAME_SPOT)) spot
		else spot.copy(meter = before.meter)
}
