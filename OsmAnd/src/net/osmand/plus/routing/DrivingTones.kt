package net.osmand.plus.routing

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import net.osmand.StateChangedListener
import net.osmand.plus.OsmandApplication
import net.osmand.plus.settings.backend.ApplicationMode

internal class DrivingTones(private val context: Context) {
	private val settings = (context.applicationContext as OsmandApplication).settings
	private val cadence = SpeedToneCadence()
	private val pool = SoundPool.Builder().setMaxStreams(1).setAudioAttributes(
		AudioAttributes.Builder()
			.setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
			.setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
			.build()
	).build()
	private val standard = DrivingTone.entries.associateWith { pool.load(context, it.sound, 1) }
	/** Chosen sounds by [BeepChoice.value], loaded ahead because loading takes a moment. */
	private val chosen = HashMap<String, Int>()
	private val ready = HashSet<Int>()
	// Kept here because settings only hold weak references to their listeners
	private val soundListener = StateChangedListener<String> { reload() }
	private val modeListener = StateChangedListener<ApplicationMode> { reload() }

	init {
		pool.setOnLoadCompleteListener { _, id, status -> loaded(id, status) }
		for (tone in DrivingTone.entries) tone.soundChoice(settings).addListener(soundListener)
		settings.APPLICATION_MODE.addListener(modeListener)
		reload()
	}

	@Synchronized
	private fun loaded(id: Int, status: Int) {
		if (status == 0) ready.add(id)
	}

	@Synchronized
	private fun reload() {
		val choices = DrivingTone.entries.map { choice(it) }.filter { it.sound !in standardSounds }
		val old = chosen.keys - choices.map { it.value }.toSet()
		for (value in old) chosen.remove(value)?.let {
			ready.remove(it)
			pool.unload(it)
		}
		for (choice in choices) if (choice.value !in chosen) {
			chosen[choice.value] = if (choice.file != null) pool.load(choice.file.path, 1) else pool.load(context, choice.sound, 1)
		}
	}

	private fun choice(tone: DrivingTone) = BeepSounds.choice(context, tone, tone.soundChoice(settings).get())

	/** The beep's own sound while the chosen one is loading, or when it cannot be played. */
	private fun sound(tone: DrivingTone): Int {
		val choice = choice(tone)
		DrivingTone.entries.find { it.sound == choice.sound }?.let { return standard.getValue(it) }
		if (choice.value !in chosen) reload()
		return chosen[choice.value]?.takeIf { it in ready } ?: standard.getValue(tone)
	}

	@Synchronized
	fun stopSign() {
		if (!DrivingTone.STOP.enabled(settings).get()) return
		cadence.reserveStop(SystemClock.elapsedRealtime())
		play(DrivingTone.STOP, 2)
	}

	@Synchronized
	fun speed(high: Boolean) {
		val tone = if (high) DrivingTone.HIGH else DrivingTone.LOW
		if (!tone.enabled(settings).get()) return
		if (cadence.due(SystemClock.elapsedRealtime(), high, settings.SPEED_BEEP_REPEAT.get() * 1000L)) {
			play(tone, 1)
		}
	}

	private fun play(tone: DrivingTone, priority: Int) {
		val volume = DrivingTone.gain(tone.volume(settings).get())
		pool.play(sound(tone), volume, volume, priority, 0, 1f)
	}

	private companion object {
		val standardSounds = DrivingTone.entries.map { it.sound }.toSet()
	}
}

// Drive repeats from valid GPS fixes only. Never loop a sound on stale speed data.
internal class SpeedToneCadence {
	private var nextSpeed = 0L
	private var stopUntil = 0L
	private var lastOver = 0L
	private var wasHigh = false

	fun reserveStop(now: Long) {
		stopUntil = now + 600
	}

	/** To be called for each position that is over the limit. */
	fun due(now: Long, high: Boolean, repeat: Long = 2000): Boolean {
		// Going a little under the limit and over it again is not a new warning
		if (now - lastOver > UNDER_LIMIT) {
			nextSpeed = 0
			wasHigh = false
		}
		lastOver = now
		if (now < stopUntil || (now < nextSpeed && (!high || wasHigh))) return false
		nextSpeed = now + repeat - EARLY
		wasHigh = high
		return true
	}

	private companion object {
		const val UNDER_LIMIT = 5000L
		/** Positions come about every second: one that is a moment early must not wait for the next. */
		const val EARLY = 300L
	}
}
