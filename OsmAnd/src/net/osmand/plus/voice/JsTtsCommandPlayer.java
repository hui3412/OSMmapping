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
import net.osmand.plus.routing.RoutingHelper;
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
	private boolean focusRequested;
	private boolean failureShown;
	// Set while VoiceRouter goes through the prompts of the next turn
	private TurnPrompts turnPrompts;
	private TurnPrompts lastTurnPrompts;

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
		RoutingHelper routing = app.getRoutingHelper();
		// Without a route the profile on the screen counts, as it does for the beeps
		ApplicationMode mode = routing.isFollowingMode() || routing.isRoutePlanningMode()
				? routing.getAppMode() : settings.getApplicationMode();
		say(text, settings.VOICE_VOLUME.getModeValue(mode));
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
		// At 0% nothing would be heard, and the music would still be turned down
		if (!closed && volume > 0 && !voiceRouter.isMute()) {
			float speed = app.accessibilityEnabled() ? settings.SPEECH_RATE.get() : 1f;
			int request = generation;
			TurnPrompts turn = turnPrompts;
			if (turn != null && turn != lastTurnPrompts) {
				dropTurnPrompts();
				lastTurnPrompts = turn;
			}
			queued++;
			scheduleUnload();
			speech.enqueue(text, speed, volume, new KokoroSpeech.Prompt() {
				@Override
				public boolean isWanted() {
					return turn == null || turn.getWanted();
				}

				@Override
				public KokoroSpeech.Output start() {
					return startSpeech(request, turn);
				}

				@Override
				public void done() {
					onSpeechDone(request);
				}

				@Override
				public void engineFailed() {
					showFailure();
				}
			});
		}
	}

	/** The audio focus is only taken now, so music does not go quiet while the voice is still being made. */
	@Nullable
	private synchronized KokoroSpeech.Output startSpeech(int request, @Nullable TurnPrompts turn) {
		if (request != generation || (turn != null && !turn.start())) {
			return null;
		}
		boolean first = !focusRequested;
		if (first) {
			focusRequested = true;
			requestAudioFocus();
		}
		if (!AudioFocusHelperImpl.playbackAuthorized) {
			return null;
		}
		OsmandPreference<Integer> promptDelay = settings.VOICE_PROMPT_DELAY[streamType];
		int delay = first && promptDelay != null ? promptDelay.getModeValue(app.getRoutingHelper().getAppMode()) : 0;
		return new KokoroSpeech.Output(settings.AUDIO_USAGE[streamType].get(), delay);
	}

	private synchronized void showFailure() {
		if (!failureShown) {
			failureShown = true;
			app.showToastMessage(R.string.kokoro_voice_failed);
		}
	}

	/** Everything said until {@link #endTurnPrompts()} is about the next turn. */
	public synchronized void beginTurnPrompts() {
		turnPrompts = new TurnPrompts();
	}

	public synchronized void endTurnPrompts() {
		turnPrompts = null;
	}

	/** The turn is past: what was not said yet about it is left out. */
	public synchronized void dropTurnPrompts() {
		if (lastTurnPrompts != null) {
			lastTurnPrompts.drop();
		}
	}

	public boolean isSpeaking() {
		return speech.getSpeaking();
	}

	/** Gives back the voice's memory until the next prompt. */
	public synchronized void release() {
		if (!closed) {
			speech.release();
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
		speech.release();
		return true;
	}

	private synchronized void onSpeechDone(int request) {
		if (request == generation && --queued == 0 && focusRequested) {
			focusRequested = false;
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
		focusRequested = false;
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
