package net.osmand.plus.update

import android.content.Context
import net.osmand.plus.BuildConfig
import net.osmand.plus.R
import net.osmand.plus.update.AppUpdate.Step

/** The update in words, for the settings rows and the notification. */
object UpdateText {

	fun title(context: Context, state: AppUpdate.State, checked: Boolean): String = when (state.step) {
		Step.NONE -> context.getString(if (checked && state.problem == null) R.string.update_none else R.string.update_title)
		Step.CHECKING -> context.getString(R.string.update_checking)
		Step.AVAILABLE -> context.getString(R.string.update_available, AppUpdate.megabytes(state.size))
		Step.PREPARING, Step.DOWNLOADING, Step.BUILDING -> context.getString(R.string.update_downloading)
		Step.READY -> context.getString(R.string.update_ready)
	}

	/** Progress, what went wrong, or what a tap does. */
	fun summary(context: Context, state: AppUpdate.State): String? = when (state.step) {
		Step.PREPARING -> context.getString(R.string.update_preparing)
		Step.DOWNLOADING -> context.getString(R.string.update_progress, AppUpdate.megabytes(state.done), AppUpdate.megabytes(state.total))
		Step.BUILDING -> context.getString(R.string.update_building, (state.done * 100 / maxOf(state.total, 1)).toInt())
		else -> state.problem ?: when (state.step) {
			Step.AVAILABLE -> context.getString(R.string.update_available_descr, state.version.toString())
			Step.READY -> context.getString(R.string.update_ready_descr)
			else -> null
		}
	}

	fun news(context: Context, installed: Int): List<WhatsNew.Release> =
		WhatsNew.read(context.resources.openRawResource(R.raw.whats_new).bufferedReader().use { it.readLines() }, installed)

	/** One line for the About row on the front page of Settings. */
	@JvmStatic
	fun about(context: Context, state: AppUpdate.State): String = when (state.step) {
		Step.NONE, Step.CHECKING -> context.getString(R.string.settings_version, BuildConfig.VERSION_CODE.toString())
		else -> title(context, state, true)
	}
}
