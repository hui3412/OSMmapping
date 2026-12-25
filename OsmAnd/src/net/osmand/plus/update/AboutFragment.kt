package net.osmand.plus.update

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.result.contract.ActivityResultContracts
import androidx.preference.Preference
import net.osmand.PlatformUtil
import net.osmand.plus.BuildConfig
import net.osmand.plus.R
import net.osmand.plus.Version
import net.osmand.plus.mapcontextmenu.other.ShareMenu
import net.osmand.plus.settings.fragments.BaseSettingsFragment
import net.osmand.plus.settings.fragments.SettingsCards
import net.osmand.plus.utils.AndroidUtils

/** Settings > About: the version, updates, what is new, and reporting a problem. */
class AboutFragment : BaseSettingsFragment() {

	private val update by lazy { AppUpdate.get(app) }

	/** The user allowed installing, but after a restart of the app the update may not be known yet. */
	private var startWhenKnown = false

	/** Back from Android's own page where the user allows this app to install updates. */
	private val allowInstalls = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
		startWhenKnown = mayInstall()
		if (startWhenKnown) showUpdate() else app.showToastMessage(R.string.update_not_allowed)
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		AppUpdate.follow(this, app) { showUpdate() }
	}

	override fun setupPreferences() {
		for ((key, icon, color) in listOf(
			Triple("about_version", R.drawable.ic_action_info_dark, R.color.settings_tile_gray),
			Triple("about_update", R.drawable.ic_action_import, R.color.settings_tile_blue),
			Triple(settings.CHECK_FOR_UPDATES.id, R.drawable.ic_action_time_span, R.color.settings_tile_green),
			Triple("about_news", R.drawable.ic_action_clipboard_notes, R.color.settings_tile_purple),
			Triple("about_report", R.drawable.ic_action_bug_outlined_send, R.color.settings_tile_orange))) {
			row(key).icon = SettingsCards.tile(requireContext(), icon, requireContext().getColor(color))
		}
		row("about_version").title = getString(R.string.settings_version, BuildConfig.VERSION_CODE.toString())
		row("about_check").icon = getIcon(R.drawable.ic_action_refresh_dark, activeColorRes)
		row("about_cancel_info").icon = getIcon(R.drawable.ic_action_remove_dark, activeColorRes)
		showUpdate()
	}

	private fun row(key: String) = requirePreference<Preference>(key)

	private fun showUpdate() {
		if (preferenceScreen == null || findPreference<Preference>("about_update") == null) return
		val state = update.state
		val checked = update.lastChecked
		row("about_update").apply {
			title = UpdateText.title(requireContext(), state, checked > 0)
			summary = UpdateText.summary(requireContext(), state) ?: when {
				state.step != AppUpdate.Step.NONE -> null
				checked == 0L -> getString(R.string.update_never_checked)
				else -> getString(R.string.update_checked, DateUtils.getRelativeTimeSpanString(checked, System.currentTimeMillis(),
					DateUtils.MINUTE_IN_MILLIS))
			}
		}
		row("about_check").isVisible = !state.busy && state.step != AppUpdate.Step.READY
		row("about_check").isEnabled = state.step != AppUpdate.Step.CHECKING
		row("about_cancel_info").isVisible = state.busy
		if (startWhenKnown && state.step == AppUpdate.Step.AVAILABLE) {
			startWhenKnown = false
			startUpdate()
		}
	}

	override fun onPreferenceClick(preference: Preference): Boolean {
		startWhenKnown = false
		when (preference.key) {
			"about_version" -> ShareMenu.copyToClipboardWithToast(requireContext(),
				Version.getFullVersionWithReleaseDate(app) + ", " + BuildConfig.VERSION_CODE, false)
			"about_update" -> when (update.state.step) {
				AppUpdate.Step.NONE -> update.checkNow()
				AppUpdate.Step.AVAILABLE -> startUpdate()
				AppUpdate.Step.READY -> startActivity(Intent(requireContext(), UpdateInstallActivity::class.java))
				else -> Unit
			}
			"about_check" -> update.checkNow()
			"about_cancel_info" -> update.cancel()
			"about_news" -> AboutDialog.show(childFragmentManager, AboutDialog.NEWS)
			"about_report" -> AboutDialog.show(childFragmentManager, AboutDialog.REPORT)
			else -> return super.onPreferenceClick(preference)
		}
		return true
	}

	private fun mayInstall() = Build.VERSION.SDK_INT < 26 || app.packageManager.canRequestPackageInstalls()

	private fun startUpdate() {
		when {
			update.state.step != AppUpdate.Step.AVAILABLE -> Unit
			// First, because Android may close the app when the user allows it
			!mayInstall() -> AboutDialog.show(childFragmentManager, AboutDialog.ALLOW)
			update.isMetered() -> AboutDialog.show(childFragmentManager, AboutDialog.METERED)
			else -> download(false)
		}
	}

	private fun download(allowMetered: Boolean) {
		val activity = activity ?: return
		AndroidUtils.requestNotificationPermissionIfNeeded(activity)
		try {
			UpdateService.start(activity, allowMetered)
		} catch (e: Exception) {
			PlatformUtil.getLog(AboutFragment::class.java).error("Cannot start the update", e)
			app.showToastMessage(R.string.update_failed)
		}
	}

	/** The user agreed in an [AboutDialog]. */
	fun onAgreed(kind: String) {
		when (kind) {
			AboutDialog.METERED -> download(true)
			AboutDialog.REPORT -> app.feedbackHelper.reportProblem()
			AboutDialog.ALLOW -> if (Build.VERSION.SDK_INT >= 26) {
				try {
					allowInstalls.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.packageName)))
				} catch (e: Exception) {
					PlatformUtil.getLog(AboutFragment::class.java).error("No page to allow updates", e)
					app.showToastMessage(R.string.update_not_allowed)
				}
			}
		}
	}
}
