package net.osmand.plus.routing

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R

internal class DrivingTones(context: Context) {
	private val settings = (context.applicationContext as OsmandApplication).settings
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
		if (!DrivingTone.STOP.enabled(settings).get()) return
		cadence.reserveStop(SystemClock.elapsedRealtime())
		play(stop, DrivingTone.STOP, 2)
	}

	@Synchronized
	fun speed(high: Boolean) {
		val tone = if (high) DrivingTone.HIGH else DrivingTone.LOW
		if (!tone.enabled(settings).get()) return
		if (cadence.due(SystemClock.elapsedRealtime(), high, settings.SPEED_BEEP_REPEAT.get() * 1000L)) {
			play(if (high) strong else soft, tone, 1)
		}
	}

	private fun play(sound: Int, tone: DrivingTone, priority: Int) {
		val volume = tone.volume(settings).get().coerceIn(0, 100) / 100f
		pool.play(sound, volume, volume, priority, 0, 1f)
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

	fun due(now: Long, high: Boolean, repeat: Long = 2000): Boolean {
		if (now < stopUntil || (now < nextSpeed && (!high || wasHigh))) return false
		nextSpeed = now + repeat
		wasHigh = high
		return true
	}

	fun reset() {
		nextSpeed = 0
		wasHigh = false
	}
}
