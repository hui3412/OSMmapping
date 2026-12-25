package net.osmand.plus.backtrack

import java.time.LocalDate
import java.util.TimeZone

/** Where the export reads from. Dots come in portions, so that a long history does not have to fit in memory. */
interface BacktrackSource {
	fun stays(): List<Stay>
	/** Those of the bike too. */
	fun cars(): List<ParkedCar>
	fun dotCount(): Long
	/** The next dots after this time, oldest first. Empty at the end. */
	fun dotsAfter(time: Long): List<BacktrackDot>
}

/** Writes the whole history as one JSON file that a person or an AI can read. No Android in it. */
class BacktrackJson(private val out: Appendable, private val zone: TimeZone = TimeZone.getDefault()) {

	/** False when [progress] asked to stop. It gets a value from 0 to 100. */
	fun write(source: BacktrackSource, now: Long, progress: (Int) -> Boolean): Boolean {
		val stays = source.stays()
		val cars = source.cars()
		val total = source.dotCount()
		out.append("{\n\"about\": ").append(text(ABOUT))
		out.append(",\n\"exported\": \"").append(time(now)).append("\",\n\"timezone\": ").append(text(zone.id))
		out.append(",\n\"stays\": [")
		stays.forEachIndexed { index, stay ->
			out.append(if (index == 0) "\n" else ",\n")
			out.append("{\"arrival\": \"").append(time(stay.arrival)).append("\", \"departure\": \"").append(time(stay.departure))
			out.append("\", \"minutes\": ").append((stay.duration / 60_000).toString())
			if (!stay.name.isNullOrEmpty()) out.append(", \"name\": ").append(text(stay.name))
			out.append(", \"lat\": ").append(degrees(stay.lat)).append(", \"lon\": ").append(degrees(stay.lon))
			if (stay.open) out.append(", \"still_there\": true")
			out.append('}')
		}
		out.append("\n],\n\"parking_spots\": [")
		cars.forEachIndexed { index, car ->
			out.append(if (index == 0) "\n" else ",\n")
			out.append("{\"time\": \"").append(time(car.time)).append("\", \"lat\": ").append(degrees(car.lat))
			out.append(", \"lon\": ").append(degrees(car.lon))
			out.append(", \"saved_by\": \"").append(if (car.manual) "user" else "app").append('"')
			if (car.bike) out.append(", \"vehicle\": \"bike\"")
			if (car.meter > 0) out.append(", \"meter_ends\": \"").append(time(car.meter)).append('"')
			out.append('}')
		}
		out.append("\n],\n\"dots_by_day\": [")
		val finished = dots(source, total, progress)
		out.append("\n]\n}\n")
		return finished
	}

	private fun dots(source: BacktrackSource, total: Long, progress: (Int) -> Boolean): Boolean {
		var last = Long.MIN_VALUE
		var done = 0L
		var day = Long.MIN_VALUE
		var offset = Int.MIN_VALUE
		while (true) {
			if (!progress(if (total == 0L) 100 else (done * 100 / total).toInt().coerceAtMost(100))) return false
			val dots = source.dotsAfter(last)
			if (dots.isEmpty()) break
			for (dot in dots) {
				val shift = zone.getOffset(dot.time)
				val local = Math.floorDiv(dot.time + shift, 1000L)
				val date = Math.floorDiv(local, DAY)
				if (date != day || shift != offset) {
					// The offset changes within a day when the clocks change
					out.append(if (day == Long.MIN_VALUE) "\n" else "\n]},\n")
					out.append("{\"date\": \"").append(LocalDate.ofEpochDay(date).toString()).append("\", \"utc_offset\": \"")
					out.append(offset(shift)).append("\", \"dots\": [\n")
					day = date
					offset = shift
				} else {
					out.append(",\n")
				}
				out.append("[\"")
				clock(Math.floorMod(local, DAY).toInt())
				out.append("\",").append(degrees(dot.lat)).append(',').append(degrees(dot.lon)).append(']')
			}
			last = dots.last().time
			done += dots.size
		}
		if (day != Long.MIN_VALUE) out.append("\n]}")
		return true
	}

	/** ISO 8601 with offset, e.g. 2026-03-01T14:03:05-05:00. */
	fun time(time: Long): String {
		val shift = zone.getOffset(time)
		val local = Math.floorDiv(time + shift, 1000L)
		val seconds = Math.floorMod(local, DAY).toInt()
		return LocalDate.ofEpochDay(Math.floorDiv(local, DAY)).toString() + "T" + two(seconds / 3600) + ":" +
			two(seconds / 60 % 60) + ":" + two(seconds % 60) + offset(shift)
	}

	private fun clock(seconds: Int) {
		out.append(two(seconds / 3600)).append(':').append(two(seconds / 60 % 60)).append(':').append(two(seconds % 60))
	}

	private fun offset(shift: Int): String {
		val minutes = Math.abs(shift) / 60_000
		return (if (shift < 0) "-" else "+") + two(minutes / 60) + ":" + two(minutes % 60)
	}

	private fun two(value: Int) = if (value < 10) "0$value" else value.toString()

	/** About a metre is precise enough. */
	private fun degrees(value: Double) = (Math.round(value * 100_000) / 100_000.0).toString()

	private fun text(value: String): String {
		val result = StringBuilder("\"")
		for (char in value) {
			when {
				char == '"' || char == '\\' -> result.append('\\').append(char)
				char < ' ' || char == '\u2028' || char == '\u2029' ->
					result.append("\\u").append(char.code.toString(16).padStart(4, '0'))
				else -> result.append(char)
			}
		}
		return result.append('"').toString()
	}

	private companion object {
		const val DAY = 86_400L
		const val ABOUT = "Location history of one person, recorded by their phone and exported by them. All times are in " +
			"the time zone given in 'timezone', also for places in another one. 'stays' are places where they stayed for several minutes, with arrival, departure and the address or " +
			"name if known. 'parking_spots' are where their car was left, or their bike when 'vehicle' says so; the last one of each may be where it is " +
			"now, and 'meter_ends' is when the paid parking time ended. " +
			"'dots_by_day' are positions along the way as [time, latitude, longitude], one each time they had moved some " +
			"distance. A gap in time with no stay means that they did not move or that nothing was recorded. Positions can " +
			"be off by 10 to 100 metres."
	}
}
