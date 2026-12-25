package net.osmand.plus.feedback;

import static net.osmand.plus.feedback.FeedbackHelper.EXCEPTION_PATH;

import android.content.pm.PackageInfo;
import android.text.format.DateFormat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.osmand.PlatformUtil;
import net.osmand.plus.OsmandApplication;
import net.osmand.plus.Version;
import net.osmand.plus.activities.RestartActivity;
import net.osmand.plus.routing.RoutingHelper;
import net.osmand.plus.utils.FileUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.Thread.UncaughtExceptionHandler;
import java.nio.charset.StandardCharsets;

class ExceptionHandler implements UncaughtExceptionHandler {

	private static final long MAX_LOG_SIZE = 5 * 1024 * 1024;

	private final OsmandApplication app;
	private final UncaughtExceptionHandler defaultExceptionHandler = Thread.getDefaultUncaughtExceptionHandler();

	ExceptionHandler(@NonNull OsmandApplication app) {
		this.app = app;
	}

	/** The newer one, when both are there. */
	@Nullable
	File getCrashLog() {
		File file = app.getAppPath(EXCEPTION_PATH);
		File internal = getInternalFile();
		if (FileUtils.isNonEmptyFile(internal) && internal.lastModified() > file.lastModified()) {
			return internal;
		}
		return FileUtils.isNonEmptyFile(file) ? file : null;
	}

	/** Used when the folder of the app cannot be written to, or is not known yet. */
	@NonNull
	private File getInternalFile() {
		return new File(app.getFilesDir(), EXCEPTION_PATH);
	}

	void installAsDefaultHandler() {
		UncaughtExceptionHandler uncaughtExceptionHandler = Thread.getDefaultUncaughtExceptionHandler();
		if (!(uncaughtExceptionHandler instanceof ExceptionHandler)) {
			Thread.setDefaultUncaughtExceptionHandler(new ExceptionHandler(app));
		}
	}

	@Override
	public void uncaughtException(@NonNull Thread thread, @NonNull Throwable throwable) {
		// whatever goes wrong here, Android must still get to end the app
		try {
			saveException(thread, throwable);
		} catch (Throwable e) {
			android.util.Log.e(PlatformUtil.TAG, "Cannot save the exception", e);
		}
		try {
			RoutingHelper routingHelper = app.getRoutingHelper();
			if (routingHelper != null && routingHelper.isFollowingMode()) {
				RestartActivity.doRestartSilent(app);
			}
		} catch (Throwable e) {
			android.util.Log.e(PlatformUtil.TAG, "Exception while handle other exception", e);
		}
		if (defaultExceptionHandler != null) {
			defaultExceptionHandler.uncaughtException(thread, throwable);
		}
	}

	public void saveException(@NonNull Thread thread, @NonNull Throwable throwable) throws IOException {
		StringBuilder builder = new StringBuilder("\n");
		try {
			appendVersion(builder);
		} catch (RuntimeException e) {
			// too early in the start of the app, the exception itself matters more
			builder.append("Version unknown: ").append(e);
		}
		builder.append("\nException occurred in thread ").append(thread).append(" : \n");
		StringWriter trace = new StringWriter();
		throwable.printStackTrace(new PrintWriter(trace, true));
		builder.append(trace);

		byte[] bytes = builder.toString().getBytes(StandardCharsets.UTF_8);
		try {
			append(app.getAppPath(EXCEPTION_PATH), bytes);
		} catch (IOException | RuntimeException e) {
			append(getInternalFile(), bytes);
		}
	}

	private void appendVersion(@NonNull StringBuilder builder) {
		builder.append("Version  ").append(Version.getFullVersion(app))
				.append("\n").append(DateFormat.format("dd.MM.yyyy kk:mm:ss", System.currentTimeMillis()));
		PackageInfo info = app.getFeedbackHelper().getPackageInfo();
		if (info != null) {
			builder.append("\nApk Version : ").append(info.versionName).append(" ").append(info.versionCode);
		}
		builder.append("\nBuild variant : ").append(Version.getBuildVariant());
	}

	private static void append(@NonNull File file, @NonNull byte[] bytes) throws IOException {
		boolean startAgain = file.length() > MAX_LOG_SIZE;
		try (FileOutputStream out = new FileOutputStream(file, !startAgain)) {
			out.write(bytes);
			// the process ends right after this
			out.getFD().sync();
		}
	}
}
