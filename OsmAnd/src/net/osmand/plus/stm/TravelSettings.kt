package net.osmand.plus.stm

import android.content.Context
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AlertDialog
import net.osmand.plus.OsmandApplication
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.backend.OsmandSettings
import java.util.Locale
import kotlin.math.roundToInt

object TravelSettings {
	private data class Control(val key: String, val title: String, val hint: String,
		val range: IntRange, val read: (OsmandSettings) -> Int,
		val save: (OsmandSettings, Int) -> Unit, val format: (Int) -> String)

	private val controls = listOf(
		Control("mixed_departure", "Mixed transport · Departure", "From your starting point to the first stop. Transfers stay on foot.",
			0..3, { it.MIXED_START.get() }, { s,n -> s.MIXED_START.set(n) }, { AccessMode.entries[it].label }),
		Control("mixed_arrival", "Mixed transport · Arrival", "From the final stop to your destination. Choose Car for pickup.",
			0..3, { it.MIXED_END.get() }, { s,n -> s.MIXED_END.set(n) }, { AccessMode.entries[it].label }),
		Control("mixed_vehicle_buffer", "Vehicle transfer buffer", "Extra time between transit and a car, bike or e-bike. Added at each end that uses a vehicle. Walking adds no buffer.",
			0..30, { it.MIXED_VEHICLE_BUFFER_MIN.get() }, { s,n -> s.MIXED_VEHICLE_BUFFER_MIN.set(n) }, { "$it min" }),
		Control("stm_walking", "Walking speed", "Used for access, transfers and the final walk in Montréal timetables.",
			10..100, { it.STM_WALK_TENTHS.get() }, { s, n -> s.STM_WALK_TENTHS.set(n) },
			{ String.format(Locale.getDefault(), "%.1f km/h", it/10.0) }),
		Control("stm_buffer", "Transfer buffer", "Extra time after each transfer walk. Included in the displayed wait. Does not apply to the first boarding.",
			0..30, { it.STM_BUFFER_MIN.get() }, { s, n -> s.STM_BUFFER_MIN.set(n) }, { "$it min" }),
		Control("stm_limit", "Route limit", "Number of standard timetable results. Mixed transport can show up to twice as many, capped at 100.",
			5..100, { it.STM_LIMIT.get() }, { s, n -> s.STM_LIMIT.set(n) }, { "$it routes" }),
		Control("ebike_shortcuts", "E-bike pedestrian shortcuts",
			"Low · Use pedestrian paths only for major shortcuts.\nMedium · Accept moderate detours to avoid sidewalks.\nHigh · Prefer short routes, with bike lanes winning close calls.\nDismount where required.",
			0..2, { it.EBIKE_SHORTCUTS.get() }, { s, n -> s.EBIKE_SHORTCUTS.set(n) },
			{ listOf("Low", "Medium", "High")[it] }),
		Control("ebike_speed", "E-bike speed", "Average speed for E-biking. Pedestrian routes may include stairs or paths where you must dismount.",
			5..35, { (ApplicationMode.EBIKE.defaultSpeed * 3.6f).roundToInt() },
			{ _, n -> ApplicationMode.EBIKE.setDefaultSpeed(n / 3.6f) }, { "$it km/h" })
	)

	@JvmStatic fun summary(s: OsmandSettings, key: String): String {
		val c = controls.first { it.key == key }
		return c.format(c.read(s).coerceIn(c.range))
	}

	@JvmStatic fun edit(ctx: Context, s: OsmandSettings, key: String, refresh: Runnable): Boolean {
		val c = controls.find { it.key == key } ?: return false
		val builder = AlertDialog.Builder(ctx).setTitle(c.title)
		val pad = (20*ctx.resources.displayMetrics.density).roundToInt()
		val root = LinearLayout(builder.context).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(pad,pad/2,pad,pad/2)
		}
		fun choose(value: Int) {
			if (value != c.read(s)) {
				c.save(s, value)
				refresh.run()
				val app = ctx.applicationContext as? OsmandApplication
				if (app != null) StmPlanner.settingChanged(app, key)
			}
		}
		root.addView(TextView(builder.context).apply { text = c.hint })
		if (key == "mixed_departure" || key == "mixed_arrival") {
			val dialog = builder.setView(ScrollView(builder.context).apply { addView(root) }).create()
			val selected = c.read(s)
			for (pair in AccessMode.entries.chunked(2)) {
				val row = LinearLayout(builder.context)
				for (mode in pair) {
					row.addView(Button(builder.context).apply {
						isAllCaps = false
						isSelected = mode.ordinal == selected
						text = (if (isSelected) "✓  " else "") + mode.label
						setCompoundDrawablesWithIntrinsicBounds(0, mode.icon, 0, 0)
						compoundDrawableTintList = textColors
						minimumHeight = pad * 4
						setOnClickListener {
							choose(mode.ordinal)
							dialog.dismiss()
						}
					}, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
				}
				root.addView(row)
			}
			dialog.show()
			return true
		}
		val picker = NumberPicker(builder.context).apply {
			minValue = c.range.first
			maxValue = c.range.last
			displayedValues = c.range.map(c.format).toTypedArray()
			wrapSelectorWheel = false
			descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
			value = c.read(s).coerceIn(c.range)
		}
		root.addView(picker)
		var saveAdaptation: () -> Unit = {}
		if (key == "ebike_speed") {
			val mode = ApplicationMode.EBIKE
			val intervals = net.osmand.plus.views.mapwidgets.utils.AverageValueComputer.MEASURED_INTERVALS
			val stored = s.ETA_AVERAGE_SPEED_INTERVAL.getModeValue(mode)
			val adapt = androidx.appcompat.widget.SwitchCompat(builder.context).apply {
				setText(net.osmand.plus.R.string.eta_adapt_to_my_speed)
				isChecked = s.ETA_USE_AVERAGE_SPEED.getModeValue(mode)
				minimumHeight = pad * 3
			}
			val label = TextView(builder.context)
			val slider = SeekBar(builder.context).apply {
				max = intervals.lastIndex
				progress = intervals.indices.minBy { kotlin.math.abs(intervals[it] - stored) }
				minimumHeight = pad * 3
			}
			fun updateInterval() {
				val seconds = intervals[slider.progress] / 1000
				val duration = if (seconds % 60L == 0L) "${seconds/60} min" else "$seconds sec"
				label.text = "Estimate arrival using the last $duration of riding. Stops are excluded."
				label.visibility = if (adapt.isChecked) android.view.View.VISIBLE else android.view.View.GONE
				slider.visibility = label.visibility
				slider.contentDescription = "Moving time · $duration"
			}
			slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
				override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) = updateInterval()
				override fun onStartTrackingTouch(bar: SeekBar) {}
				override fun onStopTrackingTouch(bar: SeekBar) {}
			})
			adapt.setOnCheckedChangeListener { _, _ -> updateInterval() }
			updateInterval()
			root.addView(adapt)
			root.addView(label)
			root.addView(slider)
			saveAdaptation = {
				s.ETA_USE_AVERAGE_SPEED.setModeValue(mode, adapt.isChecked)
				s.ETA_AVERAGE_SPEED_INTERVAL.setModeValue(mode, intervals[slider.progress])
			}
		}
		builder.setView(ScrollView(builder.context).apply { addView(root) })
			.setNegativeButton(android.R.string.cancel,null)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				saveAdaptation()
				choose(picker.value)
			}.show()
		return true
	}

	@JvmStatic fun visibleFor(key: String, mode: ApplicationMode): Boolean = when {
		key.startsWith("mixed_") -> mode == ApplicationMode.MIXED
		key.startsWith("stm_") -> mode == ApplicationMode.TIMETABLE || mode == ApplicationMode.MIXED
		else -> mode == ApplicationMode.EBIKE
	}

	@JvmStatic fun show(ctx: Context, s: OsmandSettings, profile: ApplicationMode? = null) {
		val builder = AlertDialog.Builder(ctx).setTitle("Navigation settings")
		val root = LinearLayout(builder.context).apply { orientation = LinearLayout.VERTICAL }
		for (c in controls) {
			if (profile != null && (!visibleFor(c.key, profile) || c.key == "mixed_departure" || c.key == "mixed_arrival")) continue
			val row = Button(builder.context).apply { isAllCaps = false; gravity = Gravity.CENTER }
			val refresh = Runnable { row.text = c.title + "  ·  " + summary(s,c.key) }
			refresh.run()
			row.setOnClickListener { edit(ctx,s,c.key,refresh) }
			root.addView(row)
		}
		builder.setView(ScrollView(builder.context).apply { addView(root) }).setPositiveButton(android.R.string.ok,null).show()
	}
}
