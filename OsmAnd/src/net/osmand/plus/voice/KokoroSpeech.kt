package net.osmand.plus.voice

import android.content.res.AssetManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import net.osmand.PlatformUtil
import net.osmand.plus.api.AudioFocusHelperImpl
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.tanh

internal class KokoroSpeech(private val assets: AssetManager) {
	private val log = PlatformUtil.getLog(KokoroSpeech::class.java)
	private val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue())
	private val generation = AtomicInteger()
	private var engine: OfflineTts? = null

	// Only the synthesis worker touches ONNX and the cache. Playback is ordered
	// separately so the next maneuver can be rendered while a prompt is audible.
	private val playback = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue())
	/** One text to say. Everything is called on this class's own threads. */
	interface Prompt {
		/** False when it came too late to be true. */
		fun isWanted(): Boolean

		/** Right before the first sound: takes the audio focus. Null when it cannot be said now. */
		fun start(): Output?
		fun done()

		/** The voice itself cannot run on this phone now. */
		fun engineFailed()
	}

	class Output(val usage: Int, val delayMs: Int)
	private class EngineFailure(cause: Throwable) : Exception(cause)

	/** True while a prompt can be heard. */
	@Volatile
	var speaking = false
		private set

	private class Clip(val samples: FloatArray, val sampleRate: Int)
	private val cache = object : android.util.LruCache<Pair<String, Float>, Clip>(8 * 1024 * 1024) {
		override fun sizeOf(key: Pair<String, Float>, value: Clip) = value.samples.size * 4
	}

	// Read on the synthesis worker, before the first prompt
	private val sounds by lazy(LazyThreadSafetyMode.NONE) { WordSounds(LEXICONS.map(assets::open)) }

	private fun render(text: String, speed: Float, request: Int): Clip? {
		if (generation.get() != request) return null
		val key = MontrealSpeech.normalize(text, sounds) to speed
		cache.get(key)?.let { return it }
		val tts = engine ?: try {
			createEngine().also { engine = it }
		} catch (error: Throwable) { // also a missing library or too little memory
			throw EngineFailure(error)
		}
		if (generation.get() != request) return null
		val audio = tts.generateWithConfig(key.first, GenerationConfig(silenceScale = 0.10f, speed = speed, sid = 0,
			extra = mapOf("max_words_in_sentence" to "100"))) // a respelled word counts as many
		if (audio.samples.isEmpty() || generation.get() != request) return null
		return Clip(audio.samples, audio.sampleRate).also { cache.put(key, it) }
	}

	fun prepare(text: String, speed: Float) {
		val request = generation.get()
		executor.execute {
			try {
				render(text, speed, request)
			} catch (error: Exception) {
				log.warn("Kokoro prediction failed", error)
			} catch (error: OutOfMemoryError) {
				log.warn("No memory for a Kokoro prediction", error)
			}
		}
	}

	fun enqueue(text: String, speed: Float, volume: Int, prompt: Prompt) {
		val request = generation.get()
		val ready = executor.submit<Clip?> {
			if (generation.get() == request && prompt.isWanted()) render(text, speed, request) else null
		}
		playback.execute {
			try {
				val clip = ready.get()
				if (clip != null && generation.get() == request) {
					prompt.start()?.let { play(clip, it.usage, it.delayMs, volume, request) }
				}
			} catch (error: Exception) {
				log.error("Kokoro navigation speech failed", error)
				if (error.cause is EngineFailure) prompt.engineFailed()
			} finally {
				prompt.done()
			}
		}
	}

	fun stop() {
		generation.incrementAndGet()
		// Let pending render futures finish as cancelled by generation, never strand a waiting player.
		playback.queue.clear()
		executor.execute { cache.evictAll() }
	}

	/** Gives back the memory of the voice, some hundreds of MB, after what is still waiting. The next prompt loads it again. */
	fun release() {
		executor.execute {
			engine?.release()
			engine = null
		}
	}

	fun close() {
		stop()
		release()
		executor.shutdown()
		playback.shutdown()
	}

	private fun isCurrent(request: Int): Boolean =
		generation.get() == request && AudioFocusHelperImpl.playbackAuthorized

	/** Android itself can only make sounds quieter. Loud parts are rounded off, because cutting them crackles. */
	private fun louder(samples: FloatArray, volume: Int): FloatArray {
		if (volume == 100) return samples
		val gain = volume.coerceIn(0, 200) / 100f
		return FloatArray(samples.size) {
			val value = samples[it] * gain
			val size = abs(value)
			if (gain <= 1 || size <= KNEE) value else (KNEE + (1 - KNEE) * tanh((size - KNEE) / (1 - KNEE))) * sign(value)
		}
	}

	private companion object {
		const val KNEE = 0.7f
		const val MODEL = "kokoro-multi-lang-v1_1"
		val LEXICONS = listOf("$MODEL/lexicon-us-en.txt", "montreal-lexicon.txt")
	}

	private fun createEngine(): OfflineTts {
		val kokoro = OfflineTtsKokoroModelConfig(
			model = "$MODEL/model.onnx",
			voices = "$MODEL/voices.bin",
			tokens = "$MODEL/tokens.txt",
			lexicon = LEXICONS.joinToString(","),
			lang = "en-us",
		)
		return OfflineTts(assets, OfflineTtsConfig(model = OfflineTtsModelConfig(kokoro = kokoro, numThreads = 2)))
	}

	private fun play(audio: Clip, usage: Int, delayMs: Int, volume: Int, request: Int) {
		val samples = louder(audio.samples, volume)
		if (samples.isEmpty() || !isCurrent(request)) return

		val sampleRate = audio.sampleRate
		val channels = AudioFormat.CHANNEL_OUT_MONO
		val encoding = AudioFormat.ENCODING_PCM_FLOAT
		val bufferSize = AudioTrack.getMinBufferSize(sampleRate, channels, encoding)
		check(bufferSize > 0) { "AudioTrack buffer is unavailable: $bufferSize" }
		val attributes = AudioAttributes.Builder()
			.setUsage(usage)
			.setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
			.build()
		val format = AudioFormat.Builder()
			.setSampleRate(sampleRate)
			.setChannelMask(channels)
			.setEncoding(encoding)
			.build()
		val track = AudioTrack(attributes, format, bufferSize, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE)
		try {
			check(track.state == AudioTrack.STATE_INITIALIZED) { "AudioTrack could not initialize" }
			if (delayMs > 0) SystemClock.sleep(delayMs.toLong())
			if (!isCurrent(request)) return
			speaking = true
			track.play()
			var written = 0
			var deadline = SystemClock.elapsedRealtime() + 3000
			while (written < samples.size && isCurrent(request) && SystemClock.elapsedRealtime() < deadline) {
				val count = track.write(samples, written, samples.size - written, AudioTrack.WRITE_NON_BLOCKING)
				check(count >= 0) { "AudioTrack write failed: $count" }
				if (count == 0) {
					SystemClock.sleep(8)
				} else {
					written += count
					deadline = SystemClock.elapsedRealtime() + 3000
				}
			}
			val drainDeadline = SystemClock.elapsedRealtime() + 3000
			while (isCurrent(request) && track.playbackHeadPosition < written && SystemClock.elapsedRealtime() < drainDeadline) {
				SystemClock.sleep(10)
			}
		} finally {
			speaking = false
			track.release()
		}
	}
}
