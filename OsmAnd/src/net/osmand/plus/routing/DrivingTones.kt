package net.osmand.plus.routing

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import net.osmand.plus.R

internal class DrivingTones(context: Context) {
	private val cadence = SpeedToneCadence()
	private val pool = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(
		AudioAttributes.Builder()
			.setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
			.setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
			.build()
	).build()
	private val soft = pool.load(context, R.raw.alert_low, 1)
	private val strong = pool.load(context, R.raw.alert_high, 1)
	private val stop = pool.load(context, R.raw.alert_stop, 1)

	@Synchronized
	fun stopSign() {
		cadence.reserveStop(SystemClock.elapsedRealtime())
		pool.play(stop, 1f, 1f, 2, 0, 1f)
	}

	@Synchronized
	fun speed(high: Boolean) {
		if (cadence.due(SystemClock.elapsedRealtime(), high)) {
			pool.play(if (high) strong else soft, 1f, 1f, 1, 0, 1f)
		}
	}

	@Synchronized
	fun resetSpeed() = cadence.reset()
}

// Drive repeats from valid GPS fixes only. Never loop a sound on stale speed data.
internal class SpeedToneCadence {
	private var nextSpeed = 0L
	private var stopUntil = 0L
	private var wasHigh = false

	fun reserveStop(now: Long) {
		stopUntil = now + 600
	}

	fun due(now: Long, high: Boolean): Boolean {
		if (now < stopUntil || (now < nextSpeed && (!high || wasHigh))) return false
		nextSpeed = now + 2000
		wasHigh = high
		return true
	}

	fun reset() {
		nextSpeed = 0
		wasHigh = false
	}
}
