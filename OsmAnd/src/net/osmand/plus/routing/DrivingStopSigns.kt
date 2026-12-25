package net.osmand.plus.routing

import android.os.SystemClock
import net.osmand.Location
import net.osmand.binary.RouteDataObject
import net.osmand.data.LatLon
import net.osmand.util.MapUtils

internal class DrivingStopSigns {
	private val announcedAt = mutableMapOf<Pair<Int, Int>, Long>()

	@Synchronized
	fun nextAlarm(road: RouteDataObject, location: Location, seconds: Float): AlarmInfo? {
		if (!location.hasSpeed() || location.speed < 2f || !location.hasBearing() || road.pointsLength < 2) {
			return null
		}

		val points = List(road.pointsLength) { index ->
			LatLon(MapUtils.get31LatitudeY(road.getPoint31YTile(index)), MapUtils.get31LongitudeX(road.getPoint31XTile(index)))
		}
		var nearest = Double.POSITIVE_INFINITY
		var segment = 0
		var projected = points.first()
		for (index in 0 until points.lastIndex) {
			val from = points[index]
			val to = points[index + 1]
			val projection = MapUtils.getProjection(location.latitude, location.longitude,
				from.latitude, from.longitude, to.latitude, to.longitude)
			val distance = MapUtils.getDistance(projection, location.latitude, location.longitude)
			if (distance < nearest && from != to) {
				nearest = distance
				segment = index
				projected = projection
			}
		}
		if (nearest > 25) return null

		val forward = kotlin.math.abs(MapUtils.alignAngleDifference(
			road.directionRoute(segment, true) - Math.toRadians(location.bearing.toDouble()),
		)) < Math.PI / 2
		val indices = if (forward) (segment + 1)..points.lastIndex else segment downTo 0
		val lookAheadMeters = lookAhead(location.speed, seconds)
		val now = SystemClock.elapsedRealtime()
		announcedAt.entries.removeAll { now - it.value >= 120_000 }
		var traveled = 0.0
		var previous = projected
		for (index in indices) {
			val point = points[index]
			traveled += MapUtils.getDistance(previous, point)
			if (traveled > lookAheadMeters) break
			previous = point
			val types = road.getPointTypes(index) ?: continue
			val key = road.getPoint31XTile(index) to road.getPoint31YTile(index)
			if (key in announcedAt) return null // the one after it is announced once this one is past
			for (type in types) {
				val rule = road.region.quickGetEncodingRule(type)
				if (rule.tag == "highway" && rule.value == "stop"
					&& road.isDirectionApplicable(forward, index, -1, -1)) {
					announcedAt[key] = now
					return AlarmInfo.createAlarmInfo(rule, index, location)
				}
			}
		}
		return null
	}

	companion object {
		/** Meters before a stop sign to warn, also during navigation. */
		@JvmStatic
		fun lookAhead(speed: Float, seconds: Float) = (speed * seconds).coerceIn(25f, maxOf(90f, 15 * seconds))
	}
}
