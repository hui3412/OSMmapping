package net.osmand.plus.settings.fragments.voice

import android.content.ActivityNotFoundException
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.preference.Preference
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.routing.BeepChoice
import net.osmand.plus.routing.BeepSound
import net.osmand.plus.routing.BeepSounds
import net.osmand.plus.routing.DrivingTone
import net.osmand.plus.routing.WarningTime
import net.osmand.plus.routing.data.AnnounceTimeDistances
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.fragments.BaseSettingsFragment
import net.osmand.plus.voice.JsTtsCommandPlayer
import net.osmand.plus.utils.OsmAndFormatter

/** The detailed rows of the voice page: the time of each warning, and each beep's switch, volume and sound. */
class WarningDetails(private val fragment: BaseSettingsFragment) {

	private var player: MediaPlayer? = null

	// Has to be registered before the page is created, which is when this object is made
	private val phoneSounds = fragment.registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
		if (uri != null) importSound(uri)
	}

	private val app get() = fragment.requireContext().applicationContext as OsmandApplication
	private val settings get() = app.settings
	private val mode get() = fragment.selectedAppMode

	private fun row(key: String): Preference? = fragment.findPreference(key)
	private fun text(@StringRes id: Int, vararg args: Any) = fragment.getString(id, *args)

	fun setup() {
		val driving = mode.supportsDrivingAlerts()
		val distances = AnnounceTimeDistances(mode, app)
		for (warning in WarningTime.entries) {
			val row = row("warning_time_" + warning.key) ?: continue
			if (warning.drivingOnly && !driving) row.isVisible = false
			val custom = warning.custom(settings, mode)
			row.summary = when {
				warning.isOff(settings, mode) -> text(R.string.warning_off)
				custom > 0 -> describe(custom, distances)
				!distances.isUsed(warning) -> text(R.string.warning_auto_off)
				else -> text(R.string.warning_auto, describe(distances.getSeconds(warning), distances))
			}
		}
		row(settings.VOICE_VOLUME.id)?.summary = percent(settings.VOICE_VOLUME.getModeValue(mode))
		for (tone in DrivingTone.entries) {
			row("beep_volume_" + tone.key)?.summary = percent(tone.volume(settings).getModeValue(mode))
			row("beep_sound_" + tone.key)?.summary = BeepSounds.name(app, choice(tone, tone.soundChoice(settings).getModeValue(mode)))
			if (!driving) {
				row("beep_" + tone.key)?.isVisible = false
				row("beep_volume_" + tone.key)?.isVisible = false
				row("beep_sound_" + tone.key)?.isVisible = false
			}
		}
		row(settings.SPEED_BEEP_REPEAT.id)?.summary = every(settings.SPEED_BEEP_REPEAT.getModeValue(mode))
		if (!driving) {
			row("details_beeps")?.isVisible = false
			row(settings.SPEED_BEEP_REPEAT.id)?.isVisible = false
		}
	}

	fun enableAll() {
		val keys = WarningTime.entries.map { "warning_time_" + it.key } +
			DrivingTone.entries.flatMap { listOf("beep_" + it.key, "beep_volume_" + it.key, "beep_sound_" + it.key) } +
			listOf("driving_tones", "details_beeps", "details_warning_times", "warning_times_reset",
				"arrival_distance_factor", settings.SPEED_BEEP_REPEAT.id)
		for (key in keys) row(key)?.isEnabled = true
	}

	/** True when the row belongs to these details. */
	fun click(preference: Preference): Boolean {
		val key = preference.key ?: return false
		if (key == "warning_times_reset") {
			for (warning in WarningTime.entries) warning.pref(settings).resetModeToDefault(mode)
			timesChanged()
			return true
		}
		if (key == settings.SPEED_BEEP_REPEAT.id) {
			val mode = mode
			slider(R.string.beep_repeat, text(R.string.beep_repeat_hint), 1..30,
				settings.SPEED_BEEP_REPEAT.getModeValue(mode), ::every) {
				settings.SPEED_BEEP_REPEAT.setModeValue(mode, it)
				refresh()
			}
			return true
		}
		if (key == settings.VOICE_VOLUME.id) {
			val mode = mode
			slider(R.string.voice_volume, text(R.string.beep_volume_hint), 0..200, settings.VOICE_VOLUME.getModeValue(mode),
				::percent, R.string.beep_play, false, {
					val app = app
					val sample = text(R.string.voice_volume_sample)
					// Before the first route of the day there is no voice yet
					app.initVoiceCommandPlayer(app, mode, {
						(app.routingHelper.voiceRouter.player as? JsTtsCommandPlayer)?.playSample(sample, it)
					}, false, false, false, false)
				}) {
				settings.VOICE_VOLUME.setModeValue(mode, it)
				refresh()
			}
			return true
		}
		WarningTime.entries.find { "warning_time_" + it.key == key }?.let { editTime(it, mode); return true }
		DrivingTone.entries.find { "beep_volume_" + it.key == key }?.let { editVolume(it, mode); return true }
		DrivingTone.entries.find { "beep_sound_" + it.key == key }?.let {
			editSound(it, mode, it.soundChoice(settings).getModeValue(mode))
			return true
		}
		return false
	}

	private fun editTime(warning: WarningTime, mode: ApplicationMode) {
		val distances = AnnounceTimeDistances(mode, app)
		val custom = warning.custom(settings, mode)
		val off = warning.isOff(settings, mode)
		// The far left of the slider switches off the prompts that can be left out
		val first = warning.seconds.first - if (warning.canTurnOff) 1 else 0
		val value = if (off) first else if (custom > 0) custom else distances.getSeconds(warning)
		val note = text(R.string.warning_speed_note, OsmAndFormatter.getFormattedSpeed(distances.defaultSpeed, app))
		fun isOff(seconds: Int) = seconds < warning.seconds.first
		slider(warning.title, text(warning.hint) + "\n" + note, first..warning.seconds.last, value,
			{ if (isOff(it)) text(R.string.warning_off) else describe(it, distances) },
			R.string.shared_string_automatic, true, { warning.pref(settings).setModeValue(mode, 0); timesChanged() }) {
			warning.pref(settings).setModeValue(mode, if (isOff(it)) WarningTime.OFF else it)
			timesChanged()
		}
	}

	private fun editVolume(tone: DrivingTone, mode: ApplicationMode) {
		val volume = tone.volume(settings)
		slider(tone.title, text(R.string.beep_volume_hint), 0..DrivingTone.MAX_VOLUME, volume.getModeValue(mode), ::percent,
			R.string.beep_play, false, { play(tone, it, choice(tone, tone.soundChoice(settings).getModeValue(mode))) }) {
			volume.setModeValue(mode, it)
			refresh()
		}
	}

	private fun choice(tone: DrivingTone, value: String?) = BeepSounds.choice(app, tone, value)

	private fun editSound(tone: DrivingTone, mode: ApplicationMode, value: String?) {
		val app = app
		val selected = choice(tone, value)
		// The beep's own sound comes first, then the others, then a sound of the phone when there is one
		val own = BeepSounds.standard(tone)
		val sounds = listOf(own.value) + BeepSound.entries.map { it.key }.filter { it != own.value } +
			listOfNotNull(selected.value.takeIf { selected.file != null })
		val rows = sounds.map { sound ->
			val name = BeepSounds.name(app, choice(tone, sound))
			sound to if (sound == own.value) text(R.string.beep_sound_standard, name) else name
		}
		BeepSoundDialog.show(fragment.requireContext(), fragment.isNightMode, text(tone.title), rows, selected.value,
			onPlay = { play(tone, tone.volume(settings).getModeValue(mode), choice(tone, it)) },
			onPhone = {
				waiting = tone to mode
				try {
					phoneSounds.launch("audio/*")
				} catch (e: ActivityNotFoundException) {
					app.showShortToastMessage(R.string.beep_sound_unreadable)
				}
			},
			onSave = {
				tone.soundChoice(settings).setModeValue(mode, if (it == own.value) "" else it)
				refresh()
			},
			onClose = {
				stopSound()
				BeepSounds.cleanUp(app)
			})
	}

	private fun importSound(uri: Uri) {
		val (tone, mode) = waiting ?: return
		waiting = null
		val app = app
		Thread {
			val result = BeepSounds.copyFromPhone(app, uri)
			app.runInUIThread {
				val error = result.error
				if (error != null) app.showToastMessage(error.message)
				if (fragment.isResumed) {
					val value = result.value ?: tone.soundChoice(settings).getModeValue(mode)
					editSound(tone, mode, value)
					if (result.value != null) play(tone, tone.volume(settings).getModeValue(mode), choice(tone, value))
				}
			}
		}.start()
	}

	private fun slider(@StringRes title: Int, hint: String, range: IntRange, value: Int, format: (Int) -> String,
		neutral: Int = 0, neutralCloses: Boolean = true, onNeutral: ((Int) -> Unit)? = null, onSave: (Int) -> Unit) =
		SliderDialog.show(fragment.requireContext(), fragment.isNightMode, title, hint, range, value, format, neutral,
			onNeutral, neutralCloses, onSave)

	private fun timesChanged() {
		if (!fragment.isAdded) return
		app.routingHelper.voiceRouter.updateAppMode()
		setup()
	}

	private fun refresh() {
		if (fragment.isAdded) setup()
	}

	private fun percent(value: Int) = "$value%"
	private fun every(seconds: Int) = text(R.string.beep_repeat_value, seconds)
	private fun describe(seconds: Int, distances: AnnounceTimeDistances) = text(R.string.warning_value, seconds,
		OsmAndFormatter.getFormattedDistance(seconds * distances.defaultSpeed, app))

	private fun play(tone: DrivingTone, percent: Int, choice: BeepChoice) {
		stopSound()
		val context = fragment.context ?: return
		// Same kind of sound as while driving, so the volume heard here is the real one
		val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
			.setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
		val session = (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).generateAudioSessionId()
		val chosen = if (choice.file != null) MediaPlayer.create(context, Uri.fromFile(choice.file), null, attributes, session)
			else MediaPlayer.create(context, choice.sound, attributes, session)
		player = (chosen ?: MediaPlayer.create(context, tone.sound, attributes, session))?.apply {
			setVolume(DrivingTone.gain(percent), DrivingTone.gain(percent))
			start()
		}
	}

	fun stopSound() {
		player?.release()
		player = null
	}

	private companion object {
		/** The beep a sound is being picked for. Kept here because the page may be made again in the meantime. */
		var waiting: Pair<DrivingTone, ApplicationMode>? = null
	}
}
