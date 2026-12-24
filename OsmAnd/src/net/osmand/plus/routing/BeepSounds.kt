package net.osmand.plus.routing

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.RawRes
import androidx.annotation.StringRes
import net.osmand.PlatformUtil
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.settings.backend.ApplicationMode
import java.io.File

/** Sounds that come with the app. The first three are the beeps' own sounds. */
enum class BeepSound(val key: String, @StringRes val title: Int, @RawRes val sound: Int) {
	LOW("low", R.string.beep_low, R.raw.alert_low),
	HIGH("high", R.string.beep_high, R.raw.alert_high),
	STOP("stop", R.string.beep_stop, R.raw.alert_stop),
	CHIME("chime", R.string.beep_sound_chime, R.raw.beep_chime),
	BELL("bell", R.string.beep_sound_bell, R.raw.beep_bell),
	DROP("drop", R.string.beep_sound_drop, R.raw.beep_drop),
	KNOCK("knock", R.string.beep_sound_knock, R.raw.beep_knock),
	MARIMBA("marimba", R.string.beep_sound_marimba, R.raw.beep_marimba),
	SONAR("sonar", R.string.beep_sound_sonar, R.raw.beep_sonar)
}

/** What to play: a sound of the app, or a file copied from the phone. */
class BeepChoice(val value: String, @RawRes val sound: Int, val file: File?)

/**
 * The sound chosen for each beep. The setting holds a [BeepSound] key, or "file:" and a name in the app's own folder.
 * Empty, unknown or missing means the beep's own sound.
 */
object BeepSounds {

	enum class ImportError(@StringRes val message: Int) {
		TOO_LONG(R.string.beep_sound_too_long),
		UNREADABLE(R.string.beep_sound_unreadable)
	}

	class Import(val value: String?, val error: ImportError?)

	private val LOG = PlatformUtil.getLog(BeepSounds::class.java)
	private const val FILE = "file:"
	private const val MAX_BYTES = 2 * 1024 * 1024
	private const val MAX_MILLIS = 5000L

	fun standard(tone: DrivingTone) = BeepChoice(tone.key, tone.sound, null)

	fun choice(context: Context, tone: DrivingTone, value: String?): BeepChoice {
		if (value.isNullOrEmpty()) return standard(tone)
		if (value.startsWith(FILE)) {
			val file = File(folder(context), File(value.removePrefix(FILE)).name)
			return if (file.isFile) BeepChoice(value, 0, file) else standard(tone)
		}
		val sound = BeepSound.entries.find { it.key == value } ?: return standard(tone)
		return BeepChoice(sound.key, sound.sound, null)
	}

	fun name(context: Context, choice: BeepChoice): String =
		choice.file?.name?.substringAfter('_')
			?: context.getString(BeepSound.entries.first { it.key == choice.value }.title)

	/** Copies a sound of the phone, so that it still works when the original is gone. Not for the main thread. */
	fun copyFromPhone(context: Context, uri: Uri): Import {
		val folder = folder(context)
		var file: File? = null
		try {
			folder.mkdirs()
			val target = File(folder, System.currentTimeMillis().toString() + "_" + displayName(context, uri))
			file = target
			var size = 0
			val input = context.contentResolver.openInputStream(uri) ?: return Import(null, ImportError.UNREADABLE)
			input.use { source ->
				target.outputStream().use { output ->
					val buffer = ByteArray(16 * 1024)
					while (size <= MAX_BYTES) {
						val count = source.read(buffer)
						if (count < 0) break
						output.write(buffer, 0, count)
						size += count
					}
				}
			}
			val millis = if (size > MAX_BYTES) Long.MAX_VALUE else duration(target)
			if (millis in 1..MAX_MILLIS) return Import(FILE + target.name, null)
			target.delete()
			return Import(null, if (millis > MAX_MILLIS) ImportError.TOO_LONG else ImportError.UNREADABLE)
		} catch (e: Exception) {
			LOG.error("Cannot use this sound", e)
			file?.delete()
			return Import(null, ImportError.UNREADABLE)
		}
	}

	/** Deletes copied sounds that no beep of any profile uses. */
	fun cleanUp(app: OsmandApplication) {
		val files = folder(app).listFiles() ?: return
		val used = HashSet<String>()
		for (tone in DrivingTone.entries) {
			for (mode in ApplicationMode.allPossibleValues()) {
				used.add(tone.soundChoice(app.settings).getModeValue(mode) ?: continue)
			}
		}
		for (file in files) if (FILE + file.name !in used) file.delete()
	}

	private fun folder(context: Context) = File(context.filesDir, "beeps")

	/** 0 when it is not a sound the phone can play. */
	private fun duration(file: File): Long {
		val reader = MediaMetadataRetriever()
		try {
			reader.setDataSource(file.path)
			if (reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == null) return 0
			return reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
		} finally {
			reader.release()
		}
	}

	private fun displayName(context: Context, uri: Uri): String {
		val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
			if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null
		}
		return (name ?: "").substringBeforeLast('.').filter { it.isLetterOrDigit() || it in " -_()" }.trim().take(40)
			.ifEmpty { context.getString(R.string.beep_sound_mine) }
	}
}
