package net.osmand.plus.profiles

import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AlertDialog
import net.osmand.plus.OsmandApplication
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.settings.backend.ApplicationMode
import java.util.Collections

object RouteIconOrder {
	@JvmStatic fun show(activity: MapActivity) {
		val app = activity.application as OsmandApplication
		val modes = ApplicationMode.allPossibleValues().filter { it != ApplicationMode.DEFAULT }.toMutableList()
		val active = ApplicationMode.getModesForRouting(app).toMutableSet()
		val builder = AlertDialog.Builder(activity).setTitle("Navigation icons")
		val ctx = builder.context
		val rows = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
		val size = (48 * ctx.resources.displayMetrics.density).toInt()
		fun render() {
			rows.removeAllViews()
			for ((index, mode) in modes.withIndex()) {
				val row = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
				val label = mode.toHumanString()
				row.addView(CheckBox(ctx).apply {
					text = label
					minHeight = size
					isChecked = mode in active
					setOnCheckedChangeListener { _, checked ->
						if (checked) active.add(mode) else active.remove(mode)
					}
				}, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
				for (step in listOf(-1,1)) {
					val target = index + step
					row.addView(Button(ctx).apply {
						text = if (step < 0) "↑" else "↓"
						textSize = 21f
						setPadding(0,0,0,0)
						contentDescription = "Move $label " + if (step < 0) "up" else "down"
						isEnabled = target in modes.indices
						setOnClickListener {
							Collections.swap(modes, index, target)
							render()
						}
					}, size, size)
				}
				rows.addView(row)
			}
		}
		render()
		val dialog = builder.setView(ScrollView(ctx).apply { addView(rows) })
			.setNegativeButton(android.R.string.cancel,null).setPositiveButton("Save",null).show()
		dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
			if (active.isEmpty()) {
				Toast.makeText(ctx, "Keep at least one navigation profile enabled.", Toast.LENGTH_SHORT).show()
				return@setOnClickListener
			}
			val original = ApplicationMode.getModesForRouting(app).toSet()
			for ((index, mode) in modes.withIndex()) {
				mode.setOrder(index+1)
				if ((mode in original) != (mode in active)) ApplicationMode.changeProfileAvailability(mode, mode in active, app)
			}
			ApplicationMode.DEFAULT.setOrder(0)
			ApplicationMode.reorderAppModes()
			activity.mapRouteInfoMenu.updateMenu()
			dialog.dismiss()
		}
	}
}
