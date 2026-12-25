package net.osmand.plus.voice;

import static net.osmand.IndexConstants.TTSVOICE_INDEX_EXT_JS;
import static net.osmand.IndexConstants.VOICE_PROVIDER_SUFFIX;

import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.osmand.PlatformUtil;
import net.osmand.plus.OsmandApplication;
import net.osmand.plus.R;
import net.osmand.plus.api.AudioFocusHelperImpl;
import net.osmand.plus.routing.VoiceRouter;
import net.osmand.plus.settings.backend.ApplicationMode;
import net.osmand.plus.settings.backend.preferences.OsmandPreference;

import org.apache.commons.logging.Log;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class JsTtsCommandPlayer extends CommandPlayer {
	private static final String PEBBLE_ALERT = "PEBBLE_ALERT";

	private static final Log log = PlatformUtil.getLog(JsTtsCommandPlayer.class);

	private static final long UNLOAD_AFTER_MS = 5 * 60 * 1000;

	private final KokoroSpeech speech;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private final Runnable unloadLater = this::unloadWhenUnused;
	private int queued;
	private int generation;
	private boolean closed;

	protected JsTtsCommandPlayer(@NonNull OsmandApplication app,
	                             @NonNull ApplicationMode applicationMode,
	                             @NonNull VoiceRouter voiceRouter,
	                             @NonNull File voiceProviderDir) throws CommandPlayerException {
		super(app, applicationMode, voiceRouter, voiceProviderDir);

		speech = new KokoroSpeech(app.getAssets());
	}

	@NonNull
	@Override
	public File getTtsFileFromDir(@NonNull File voiceProviderDir) {
		String fileName = voiceProviderDir.getName().replace(VOICE_PROVIDER_SUFFIX, "_" + TTSVOICE_INDEX_EXT_JS);
		return new File(voiceProviderDir, fileName);
	}

	@Override
	protected Reader openVoiceScript() throws IOException {
		// Our own wording comes second, so it replaces OsmAnd's
		return new InputStreamReader(new SequenceInputStream(app.getAssets().open("voice/en/en_tts.js"),
				app.getAssets().open("en_prompts.js")), StandardCharsets.UTF_8);
	}

	@NonNull
	@Override
	public synchronized List<String> playCommands(@NonNull CommandBuilder builder) {
		List<String> commands = builder.execute();
		String text = TextUtils.join(" ", commands).trim();
		if (text.isEmpty()) {
			return commands;
		}
		sendAlertToPebble(text);
		say(text, settings.VOICE_VOLUME.getModeValue(app.getRoutingHelper().getAppMode()));
		if (settings.DISPLAY_TTS_UTTERANCE.get()) {
			app.showToastMessage(text);
		}
		return commands;
	}

	/** Lets the user hear a volume, in percent, before saving it. */
	public synchronized void playSample(@NonNull String text, int volume) {
		stop();
		say(text, volume);
	}

	private void say(@NonNull String text, int volume) {
		if (!closed && !voiceRouter.isMute()) {
			boolean first = queued == 0;
			if (first) {
				requestAudioFocus();
			}
			if (AudioFocusHelperImpl.playbackAuthorized) {
				ApplicationMode mode = app.getRoutingHelper().getAppMode();
				OsmandPreference<Integer> promptDelay = settings.VOICE_PROMPT_DELAY[streamType];
				int delay = first && promptDelay != null ? promptDelay.getModeValue(mode) : 0;
				int usage = settings.AUDIO_USAGE[streamType].get();
				float speed = app.accessibilityEnabled() ? settings.SPEECH_RATE.get() : 1f;
				int request = generation;
				queued++;
				scheduleUnload();
				speech.enqueue(text, speed, usage, delay, volume, () -> onSpeechDone(request));
			} else if (first) {
				abandonAudioFocus();
			}
		}
	}

	public synchronized void prepare(@NonNull CommandBuilder builder) {
		if (closed || voiceRouter.isMute()) return;
		String text = TextUtils.join(" ", builder.execute()).trim();
		if (!text.isEmpty()) {
			scheduleUnload();
			speech.prepare(text, app.accessibilityEnabled() ? settings.SPEECH_RATE.get() : 1f);
		}
	}

	private void scheduleUnload() {
		handler.removeCallbacks(unloadLater);
		handler.postDelayed(unloadLater, UNLOAD_AFTER_MS);
	}

	private synchronized void unloadWhenUnused() {
		if (!closed && !unload()) {
			scheduleUnload();
		}
	}

	/** Frees the memory of the voice, unless a prompt can come at any moment and must not wait for it to load. */
	public synchronized boolean unload() {
		boolean driving = settings.MAP_ACTIVITY_ENABLED && settings.getApplicationMode().supportsDrivingAlerts();
		if (closed || queued > 0 || driving || app.getRoutingHelper().isFollowingMode()) {
			return false;
		}
		handler.removeCallbacks(unloadLater);
		speech.unload();
		return true;
	}

	private synchronized void onSpeechDone(int request) {
		if (request == generation && --queued == 0) {
			abandonAudioFocus();
		}
	}

	@NonNull
	String speedAlarmText(int speedLimit) {
		int message = settings.SPEED_SYSTEM.get().getImperial()
				? R.string.kokoro_speed_warning_mph : R.string.kokoro_speed_warning_kmh;
		return app.getString(message, speedLimit);
	}

	private void sendAlertToPebble(@NonNull String bld) {
		Intent i = new Intent("com.getpebble.action.SEND_NOTIFICATION");
		Map<String, Object> data = new HashMap<>();
		data.put("title", "Voice");
		data.put("body", bld);
		JSONObject jsonData = new JSONObject(data);
		String notificationData = new JSONArray().put(jsonData).toString();
		i.putExtra("messageType", PEBBLE_ALERT);
		i.putExtra("sender", "OsmAnd");
		i.putExtra("notificationData", notificationData);
		if (app != null) {
			app.sendBroadcast(i);
			log.info("Send message to pebble " + bld);
		}
	}

	@NonNull
	@Override
	public CommandBuilder newCommandBuilder() {
		JsCommandBuilder commandBuilder = new JsCommandBuilder(this);
		commandBuilder.setJSContext(jsScope);
		commandBuilder.setParameters(settings.METRIC_SYSTEM.get().toTTSString(), true);
		return commandBuilder;
	}

	@Override
	public synchronized void stop() {
		if (closed) {
			return;
		}
		generation++;
		queued = 0;
		speech.stop();
		abandonAudioFocus();
	}

	@Override
	public synchronized void clear() {
		if (!closed) {
			stop();
			closed = true;
			handler.removeCallbacks(unloadLater);
			speech.close();
		}
	}

	@Override
	public boolean supportsStructuredStreetNames() {
		return true;
	}

	@NonNull
	public static String getTtsVoiceStatus() {
		return "Embedded Kokoro";
	}

	@NonNull
	public static String getTtsVoiceUsed() {
		return "Maple (Kokoro v1.1)";
	}

	public static boolean isMyData(@NonNull File dir) {
		String name = dir.getName();
		if (!name.contains("tts")) {
			return false;
		}
		File file = getLangFile(dir);
		return file != null && file.exists();
	}

	@Nullable
	public static File getLangFile(@NonNull File dir) {
		String name = dir.getName();
		if (!name.contains("tts")) {
			return null;
		}
		String langName = name.replace(VOICE_PROVIDER_SUFFIX, "");
		return new File(dir, langName + "_" + TTSVOICE_INDEX_EXT_JS);
	}
}
