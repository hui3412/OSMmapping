package net.osmand.plus.update

import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentManager
import net.osmand.plus.R
import net.osmand.plus.base.BaseAlertDialogFragment

/** The short questions and texts of the About page. They stay open when the screen is turned. */
class AboutDialog : BaseAlertDialogFragment() {

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		updateNightMode()
		val kind = requireArguments().getString(KIND)!!
		val builder = createDialogBuilder()
		fun question(title: Int, text: String, agree: Int): AlertDialog.Builder = builder.setTitle(title).setMessage(text)
			.setNegativeButton(R.string.shared_string_cancel, null)
			.setPositiveButton(agree) { _, _ -> (parentFragment as? AboutFragment)?.onAgreed(kind) }
		when (kind) {
			METERED -> question(R.string.update_mobile_data, getString(R.string.update_mobile_data_descr,
				AppUpdate.megabytes(AppUpdate.get(app).state.size)), R.string.update_download)
			ALLOW -> question(R.string.update_allow, getString(R.string.update_allow_descr), R.string.shared_string_continue)
			REPORT -> question(R.string.report_problem, getString(R.string.report_problem_text) + "\n\n" +
					getString(R.string.report_places), R.string.report_share)
			else -> builder.setTitle(R.string.about_news).setMessage(news()).setPositiveButton(R.string.shared_string_close, null)
		}
		return builder.create()
	}

	/** res/raw/whats_new.txt: a line with a version number, then one line for each change. */
	private fun news(): String {
		val lines = resources.openRawResource(R.raw.whats_new).bufferedReader().use { it.readLines() }
		return lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.withIndex().joinToString("\n") { (index, line) ->
			when {
				line.toIntOrNull() == null -> "• $line"
				index == 0 -> getString(R.string.settings_version, line)
				else -> "\n" + getString(R.string.settings_version, line)
			}
		}
	}

	companion object {
		const val METERED = "metered"
		const val ALLOW = "allow"
		const val REPORT = "report"
		const val NEWS = "news"
		private const val KIND = "kind"
		private const val TAG = "AboutDialog"

		fun show(manager: FragmentManager, kind: String) {
			if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
			AboutDialog().apply { arguments = Bundle().apply { putString(KIND, kind) } }.show(manager, TAG)
		}
	}
}
