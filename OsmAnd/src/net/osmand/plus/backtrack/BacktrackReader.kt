package net.osmand.plus.backtrack

import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Reads back a file that [BacktrackJson] made. It relies on every entry having a line of its own, so that a long history
 * does not have to fit in memory. No Android in it.
 */
class BacktrackReader(private val into: Target) {

	interface Target {
		fun add(stay: Stay)
		fun add(car: ParkedCar)
		fun add(dot: BacktrackDot)
	}

	/** The start of the day being read, in seconds since 1970. */
	private var day = 0L

	/** Throws when it is another kind of file, or not complete. */
	@Throws(IOException::class)
	fun read(input: BufferedReader) {
		if (input.readLine()?.trim() != "{" || input.readLine()?.startsWith("\"about\": ") != true) throw IOException("Not a Backtrack file")
		var complete = false
		for (text in input.lineSequence()) {
			val line = text.trim().removeSuffix(",")
			try {
				when {
					line.startsWith("[\"") -> dot(line)
					line.startsWith("{\"date\"") -> JSONObject("$line]}").let {
						day = LocalDate.parse(it.getString("date")).toEpochDay() * 86_400 -
							ZoneOffset.of(it.getString("utc_offset")).totalSeconds
					}
					line.startsWith("{") -> entry(JSONObject(line))
					line == "}" -> complete = true
				}
			} catch (e: RuntimeException) {
				throw IOException("Damaged: ${line.take(40)}", e)
			} catch (e: org.json.JSONException) {
				throw IOException("Damaged: ${line.take(40)}", e)
			}
		}
		if (!complete) throw IOException("The end is missing")
	}

	private fun entry(json: JSONObject) {
		val lat = json.getDouble("lat")
		val lon = json.getDouble("lon")
		check(lat, lon)
		if (json.has("arrival")) {
			// Nobody is still there after moving to another phone
			into.add(Stay(time(json, "arrival"), time(json, "departure"), lat, lon, false,
				if (json.has("name")) json.getString("name") else null))
		} else {
			into.add(ParkedCar(time(json, "time"), lat, lon, json.getString("saved_by") == "user",
				if (json.has("meter_ends")) time(json, "meter_ends") else 0, json.optString("vehicle") == "bike"))
		}
	}

	private fun time(json: JSONObject, key: String) = OffsetDateTime.parse(json.getString(key)).toEpochSecond() * 1000

	/** ["14:03:05",45.50481,-73.5772] */
	private fun dot(line: String) {
		val part = line.removePrefix("[\"").removeSuffix("]").split(',')
		val seconds = part[0].substring(0, 2).toInt() * 3600 + part[0].substring(3, 5).toInt() * 60 + part[0].substring(6, 8).toInt()
		val lat = part[1].toDouble()
		val lon = part[2].toDouble()
		check(lat, lon)
		into.add(BacktrackDot((day + seconds) * 1000, lat, lon))
	}

	private fun check(lat: Double, lon: Double) = require(lat in -90.0..90.0 && lon in -180.0..180.0) { "Not a position" }
}
