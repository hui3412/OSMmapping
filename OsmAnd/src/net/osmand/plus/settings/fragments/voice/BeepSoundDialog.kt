package net.osmand.plus.settings.fragments.voice

import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.UiUtilities

/** Popup with a list of sounds. A tap plays the sound and marks it, Save keeps it. */
object BeepSoundDialog {

	/** [sounds] holds the value and name of each row. [onClose] also runs after a save. */
	fun show(context: Context, night: Boolean, title: String, sounds: List<Pair<String, String>>, selected: String,
		onPlay: (String) -> Unit, onPhone: () -> Unit, onSave: (String) -> Unit, onClose: () -> Unit) {
		val app = context.applicationContext as OsmandApplication
		val themed = UiUtilities.getThemedContext(context, night)
		fun dp(size: Int) = AndroidUtils.dpToPx(themed, size.toFloat())
		val active = ColorUtilities.getActiveColor(themed, night)
		fun row(name: String, color: Int) = TextView(themed).apply {
			text = name
			textSize = 17f
			setTextColor(color)
			gravity = Gravity.START or Gravity.CENTER_VERTICAL
			minHeight = dp(52)
			setPadding(dp(24), dp(8), dp(24), dp(8))
			compoundDrawablePadding = dp(16)
			setBackgroundResource(AndroidUtils.resolveAttribute(themed, android.R.attr.selectableItemBackground))
		}
		var current = selected
		val list = LinearLayout(themed).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(0, dp(8), 0, 0)
			addView(TextView(themed).apply {
				setText(R.string.beep_sound_hint)
				textSize = 15f
				setTextColor(ColorUtilities.getSecondaryTextColor(themed, night))
				setPadding(dp(24), 0, dp(24), dp(8))
			})
		}
		val rows = sounds.map { (value, name) ->
			value to row(name, ColorUtilities.getPrimaryTextColor(themed, night)).also { list.addView(it) }
		}
		fun mark() {
			for ((value, view) in rows) {
				val on = value == current
				view.isSelected = on
				view.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
					if (on) app.uiUtilities.getPaintedIcon(R.drawable.ic_action_done, active) else null, null)
			}
		}
		for ((value, view) in rows) view.setOnClickListener {
			current = value
			mark()
			onPlay(value)
		}
		mark()
		val phone = row(themed.getString(R.string.beep_sound_from_phone), active)
		list.addView(phone)
		val dialog = AlertDialog.Builder(themed).setTitle(title).setView(ScrollView(themed).apply { addView(list) })
			.setNegativeButton(R.string.shared_string_cancel, null)
			.setPositiveButton(R.string.shared_string_save) { _, _ -> onSave(current) }
			.setOnDismissListener { onClose() }
			.show()
		phone.setOnClickListener {
			dialog.dismiss()
			onPhone()
		}
	}
}
