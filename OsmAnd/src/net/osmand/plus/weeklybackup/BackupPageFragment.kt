package net.osmand.plus.weeklybackup

import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.preference.Preference
import androidx.preference.TwoStatePreference
import net.osmand.PlatformUtil
import net.osmand.plus.R
import net.osmand.plus.settings.fragments.MainSettingsFragment
import net.osmand.plus.settings.fragments.SettingsCards

/** Settings > Backup: export, import and the weekly backup. */
class BackupPageFragment : MainSettingsFragment() {

	private val backup by lazy { WeeklyBackup.get(app) }
	private val refresh: () -> Unit = { showBackup() }

	private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
		if (tree == null) return@registerForActivityResult
		if (backup.choose(tree)) {
			settings.WEEKLY_BACKUP.set(true)
			findPreference<TwoStatePreference>(settings.WEEKLY_BACKUP.id)?.isChecked = true
			backup.onTurnedOn()
			showBackup()
		} else {
			app.showToastMessage(R.string.weekly_backup_bad_folder)
		}
	}

	private val pickHistory = registerForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
		if (file != null) backup.restoreHistory(file)
	}

	override fun setupPreferences() {
		super.setupPreferences()
		for ((key, icon, color) in listOf(
			Triple(settings.WEEKLY_BACKUP.id, R.drawable.ic_action_save_to_file, R.color.settings_tile_teal),
			Triple("weekly_backup_folder", R.drawable.ic_action_folder, R.color.settings_tile_blue),
			Triple(settings.WEEKLY_BACKUP_HISTORY.id, R.drawable.ic_action_undo_dark, R.color.settings_tile_red))) {
			row(key).icon = SettingsCards.tile(requireContext(), icon, requireContext().getColor(color))
		}
		row("weekly_backup_now").icon = getIcon(R.drawable.ic_action_refresh_dark, activeColorRes)
		row("backtrack_restore").icon = getIcon(R.drawable.ic_action_undo_dark, activeColorRes)
		showBackup()
	}

	private fun row(key: String) = requirePreference<Preference>(key)

	private fun showBackup() {
		if (preferenceScreen == null || findPreference<Preference>("weekly_backup_folder") == null) return
		val last = backup.lastDay(requireContext())
		row(settings.WEEKLY_BACKUP.id).summary = when {
			backup.running -> getString(R.string.weekly_backup_running)
			settings.WEEKLY_BACKUP.get() && backup.problem == WeeklyBackup.Problem.FAILED -> getString(R.string.weekly_backup_failed)
			last != null -> getString(R.string.weekly_backup_last, last)
			else -> getString(R.string.weekly_backup_descr)
		}
		// A backup that is running would count for the new folder
		row("weekly_backup_folder").isEnabled = !backup.running
		row("weekly_backup_folder").summary = when {
			backup.folder == null -> getString(R.string.weekly_backup_choose)
			backup.problem == WeeklyBackup.Problem.FOLDER -> getString(R.string.weekly_backup_no_folder)
			else -> backup.folderName
		}
		row("weekly_backup_now").isEnabled = !backup.running
		row("backtrack_restore").apply {
			isEnabled = !backup.restoring
			setTitle(if (backup.restoring) R.string.backtrack_restoring else R.string.backtrack_restore)
		}
	}

	override fun onResume() {
		super.onResume()
		backup.onChange = refresh
		showBackup()
	}

	override fun onPause() {
		if (backup.onChange === refresh) backup.onChange = null
		super.onPause()
	}

	override fun onPreferenceChange(preference: Preference, newValue: Any?): Boolean {
		// Without a folder the switch turns on once one is chosen
		if (preference.key == settings.WEEKLY_BACKUP.id && newValue == true && backup.folder == null) {
			choose()
			return false
		}
		return super.onPreferenceChange(preference, newValue)
	}

	override fun onPreferenceClick(preference: Preference): Boolean {
		when (preference.key) {
			settings.WEEKLY_BACKUP.id -> {
				if (settings.WEEKLY_BACKUP.get()) backup.onTurnedOn()
				showBackup()
			}
			"weekly_backup_folder" -> choose()
			"weekly_backup_now" -> if (backup.folder == null) choose() else backup.backUpNow()
			"backtrack_restore" -> try {
				// Not every file app knows that it is JSON
				pickHistory.launch(arrayOf("*/*"))
			} catch (e: Exception) {
				PlatformUtil.getLog(BackupPageFragment::class.java).error("No page to choose a file", e)
				app.showToastMessage(R.string.no_activity_for_intent)
			}
			else -> return super.onPreferenceClick(preference)
		}
		return true
	}

	private fun choose() {
		try {
			pickFolder.launch(backup.folder)
		} catch (e: Exception) {
			PlatformUtil.getLog(BackupPageFragment::class.java).error("No page to choose a folder", e)
			app.showToastMessage(R.string.weekly_backup_bad_folder)
		}
	}
}
