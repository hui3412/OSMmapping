package net.osmand.plus.settings.fragments.voice

import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import net.osmand.plus.R
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.UiUtilities

/** Small popup with one slider, the chosen value in large text, and an optional third button. */
object SliderDialog {

	fun show(context: Context, night: Boolean, @StringRes title: Int, hint: String, range: IntRange, value: Int,
		format: (Int) -> String, @StringRes neutral: Int, onNeutral: ((Int) -> Unit)?, neutralCloses: Boolean,
		onSave: (Int) -> Unit) {
		val themed = UiUtilities.getThemedContext(context, night)
		fun dp(size: Int) = AndroidUtils.dpToPx(themed, size.toFloat())
		val shown = TextView(themed).apply {
			textSize = 28f
			gravity = Gravity.CENTER
			setTextColor(ColorUtilities.getPrimaryTextColor(themed, night))
			setPadding(0, dp(16), 0, dp(8))
		}
		val slider = SeekBar(themed).apply {
			max = range.last - range.first
			progress = value.coerceIn(range) - range.first
			minimumHeight = dp(48)
			contentDescription = themed.getString(title)
		}
		fun current() = slider.progress + range.first
		fun refresh() {
			shown.text = format(current())
		}
		slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
			override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) = refresh()
			override fun onStartTrackingTouch(bar: SeekBar) = Unit
			override fun onStopTrackingTouch(bar: SeekBar) = Unit
		})
		refresh()
		val body = LinearLayout(themed).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(24), dp(8), dp(24), 0)
			addView(TextView(themed).apply {
				text = hint
				textSize = 15f
				setTextColor(ColorUtilities.getSecondaryTextColor(themed, night))
			})
			addView(shown)
			addView(slider)
		}
		val builder = AlertDialog.Builder(themed).setTitle(title).setView(ScrollView(themed).apply { addView(body) })
			.setNegativeButton(R.string.shared_string_cancel, null)
			.setPositiveButton(R.string.shared_string_save) { _, _ -> onSave(current()) }
		if (onNeutral != null) builder.setNeutralButton(neutral) { _, _ -> onNeutral(current()) }
		val dialog = builder.show()
		if (onNeutral != null && !neutralCloses) {
			dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { onNeutral(current()) }
		}
	}
}
