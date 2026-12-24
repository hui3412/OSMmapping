package net.osmand.plus.stm

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.backend.OsmandSettings
import net.osmand.plus.settings.enums.ThemeUsageContext
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.UiUtilities
import java.util.Locale
import kotlin.math.roundToInt

object TravelSettings {
	private data class Control(val key: String, @StringRes val title: Int, @StringRes val hint: Int,
		val range: IntRange, val read: (OsmandSettings) -> Int,
		val save: (OsmandSettings, Int) -> Unit, val format: (Int) -> String)

	private val controls = listOf(
		Control("mixed_departure", R.string.mixed_departure, R.string.nav_first_stop_hint,
			0..3, { it.MIXED_START.get() }, { s,n -> s.MIXED_START.set(n) }, { AccessMode.entries[it].label }),
		Control("mixed_arrival", R.string.mixed_arrival, R.string.nav_last_stop_hint,
			0..3, { it.MIXED_END.get() }, { s,n -> s.MIXED_END.set(n) }, { AccessMode.entries[it].label }),
		Control("mixed_vehicle_buffer", R.string.mixed_vehicle_buffer, R.string.nav_parking_hint,
			0..30, { it.MIXED_VEHICLE_BUFFER_MIN.get() }, { s,n -> s.MIXED_VEHICLE_BUFFER_MIN.set(n) }, { "$it min" }),
		Control("stm_walking", R.string.local_walk_speed, R.string.nav_walking_speed_hint,
			10..100, { it.STM_WALK_TENTHS.get() }, { s, n -> s.STM_WALK_TENTHS.set(n) },
			{ String.format(Locale.getDefault(), "%.1f km/h", it/10.0) }),
		Control("stm_buffer", R.string.local_transfer_buffer, R.string.nav_transfer_hint,
			0..30, { it.STM_BUFFER_MIN.get() }, { s, n -> s.STM_BUFFER_MIN.set(n) }, { "$it min" }),
		Control("stm_limit", R.string.local_route_limit, R.string.nav_route_count_hint,
			5..100, { it.STM_LIMIT.get() }, { s, n -> s.STM_LIMIT.set(n) }, { "$it routes" }),
		Control("ebike_shortcuts", R.string.local_shortcuts, R.string.nav_shortcuts_hint,
			0..2, { it.EBIKE_SHORTCUTS.get() }, { s, n -> s.EBIKE_SHORTCUTS.set(n) },
			{ listOf("Low", "Medium", "High")[it] }),
		Control("ebike_speed", R.string.local_ebike_speed, R.string.nav_ebike_speed_hint,
			5..35, { (ApplicationMode.EBIKE.defaultSpeed * 3.6f).roundToInt() },
			{ _, n -> ApplicationMode.EBIKE.setDefaultSpeed(n / 3.6f) }, { "$it km/h" })
	)

	@JvmStatic fun summary(s: OsmandSettings, key: String): String {
		val c = controls.first { it.key == key }
		return c.format(c.read(s).coerceIn(c.range))
	}

	@JvmStatic fun edit(ctx: Context, s: OsmandSettings, key: String, refresh: Runnable): Boolean {
		val app = ctx.applicationContext as OsmandApplication
		return edit(ctx, s, key, app.daynightHelper.isNightMode(ThemeUsageContext.APP), refresh)
	}

	@JvmStatic fun edit(context: Context, s: OsmandSettings, key: String, night: Boolean, refresh: Runnable): Boolean {
		val c = controls.find { it.key == key } ?: return false
		val app = context.applicationContext as OsmandApplication
		val ctx = UiUtilities.getThemedContext(context, night)
		fun dp(size: Int) = AndroidUtils.dpToPx(ctx, size.toFloat())
		val builder = AlertDialog.Builder(ctx).setTitle(c.title)
		val root = LinearLayout(ctx).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(0, dp(8), 0, dp(8))
		}
		// The options reach the edges of the popup, everything else lines up with its title
		val inset = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
			.apply { setMargins(dp(24), 0, dp(24), dp(8)) }
		fun hint() = TextView(ctx).apply {
			textSize = 15f
			setTextColor(ColorUtilities.getSecondaryTextColor(ctx, night))
		}
		fun choose(value: Int) {
			if (value != c.read(s)) {
				c.save(s, value)
				refresh.run()
				StmPlanner.settingChanged(app, key)
			}
		}
		root.addView(hint().apply { setText(c.hint) }, inset)
		val options = when (key) {
			"mixed_departure", "mixed_arrival" -> AccessMode.entries.map { Triple(it.icon as Int?, it.label, null as Int?) }
			"ebike_shortcuts" -> listOf(R.string.nav_shortcuts_low, R.string.nav_shortcuts_medium, R.string.nav_shortcuts_high)
				.mapIndexed { index, text -> Triple(null as Int?, c.format(index), text as Int?) }
			else -> null
		}
		if (options != null) {
			val dialog = builder.setView(ScrollView(ctx).apply { addView(root) })
				.setNegativeButton(R.string.shared_string_cancel, null).create()
			val selected = c.read(s)
			options.forEachIndexed { index, (icon, label, description) ->
				root.addView(option(app, ctx, night, icon, label, description?.let { ctx.getString(it) }, index == selected).apply {
					setOnClickListener {
						choose(index)
						dialog.dismiss()
					}
				})
			}
			dialog.show()
			return true
		}
		val picker = NumberPicker(ctx).apply {
			minValue = c.range.first
			maxValue = c.range.last
			displayedValues = c.range.map(c.format).toTypedArray()
			wrapSelectorWheel = false
			descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
			value = c.read(s).coerceIn(c.range)
		}
		root.addView(picker, LinearLayout.LayoutParams(inset))
		var saveAdaptation: () -> Unit = {}
		if (key == "ebike_speed") {
			val mode = ApplicationMode.EBIKE
			val intervals = net.osmand.plus.views.mapwidgets.utils.AverageValueComputer.MEASURED_INTERVALS
			val stored = s.ETA_AVERAGE_SPEED_INTERVAL.getModeValue(mode)
			val adapt = androidx.appcompat.widget.SwitchCompat(ctx).apply {
				setText(R.string.eta_adapt_to_my_speed)
				textSize = 17f
				setTextColor(ColorUtilities.getPrimaryTextColor(ctx, night))
				isChecked = s.ETA_USE_AVERAGE_SPEED.getModeValue(mode)
				minimumHeight = dp(48)
			}
			val label = hint()
			val slider = SeekBar(ctx).apply {
				max = intervals.lastIndex
				progress = intervals.indices.minBy { kotlin.math.abs(intervals[it] - stored) }
				minimumHeight = dp(48)
			}
			fun updateInterval() {
				val seconds = intervals[slider.progress] / 1000
				val duration = if (seconds % 60L == 0L) "${seconds/60} min" else "$seconds sec"
				label.text = ctx.getString(R.string.nav_adapt_hint, duration)
				label.visibility = if (adapt.isChecked) View.VISIBLE else View.GONE
				slider.visibility = label.visibility
				slider.contentDescription = label.text
			}
			slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
				override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) = updateInterval()
				override fun onStartTrackingTouch(bar: SeekBar) {}
				override fun onStopTrackingTouch(bar: SeekBar) {}
			})
			adapt.setOnCheckedChangeListener { _, _ -> updateInterval() }
			updateInterval()
			root.addView(adapt, LinearLayout.LayoutParams(inset))
			root.addView(label, LinearLayout.LayoutParams(inset))
			root.addView(slider, LinearLayout.LayoutParams(inset))
			saveAdaptation = {
				s.ETA_USE_AVERAGE_SPEED.setModeValue(mode, adapt.isChecked)
				s.ETA_AVERAGE_SPEED_INTERVAL.setModeValue(mode, intervals[slider.progress])
			}
		}
		builder.setView(ScrollView(ctx).apply { addView(root) })
			.setNegativeButton(R.string.shared_string_cancel, null)
			.setPositiveButton(R.string.shared_string_save) { _, _ ->
				saveAdaptation()
				choose(picker.value)
			}.show()
		return true
	}

	/** One choice: icon and name, a short explanation below, a check mark at the end when it is chosen. */
	private fun option(app: OsmandApplication, ctx: Context, night: Boolean, icon: Int?, label: String,
		description: String?, selected: Boolean): TextView {
		fun dp(size: Int) = AndroidUtils.dpToPx(ctx, size.toFloat())
		val active = ColorUtilities.getActiveColor(ctx, night)
		val secondary = ColorUtilities.getSecondaryTextColor(ctx, night)
		val name = SpannableStringBuilder(label)
		if (description != null) {
			name.append("\n").append(description)
			name.setSpan(RelativeSizeSpan(0.85f), label.length, name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
			name.setSpan(ForegroundColorSpan(secondary), label.length, name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
		}
		return TextView(ctx).apply {
			text = name
			textSize = 17f
			setTextColor(ColorUtilities.getPrimaryTextColor(ctx, night))
			gravity = Gravity.START or Gravity.CENTER_VERTICAL
			minHeight = dp(52)
			setBackgroundResource(AndroidUtils.resolveAttribute(ctx, android.R.attr.selectableItemBackground))
			setPadding(dp(24), dp(8), dp(24), dp(8))
			compoundDrawablePadding = dp(16)
			setCompoundDrawablesRelativeWithIntrinsicBounds(
				icon?.let { app.uiUtilities.getPaintedIcon(it, if (selected) active else secondary) }, null,
				if (selected) app.uiUtilities.getPaintedIcon(R.drawable.ic_action_done, active) else null, null)
			isSelected = selected
		}
	}

	@JvmStatic fun visibleFor(key: String, mode: ApplicationMode): Boolean = when {
		key.startsWith("mixed_") -> mode == ApplicationMode.MIXED
		key.startsWith("stm_") -> mode == ApplicationMode.TIMETABLE || mode == ApplicationMode.MIXED
		else -> mode == ApplicationMode.EBIKE
	}
}
