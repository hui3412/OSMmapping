package net.osmand.plus.profiles

import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AlertDialog
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.enums.ThemeUsageContext
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.UiUtilities
import java.util.Collections

object RouteIconOrder {
	/** Travel modes shown on a fresh install, in this order. All others can be turned on in [show]. */
	private val defaultModes = listOf(ApplicationMode.CAR, ApplicationMode.EBIKE, ApplicationMode.TIMETABLE,
		ApplicationMode.PEDESTRIAN, ApplicationMode.BICYCLE, ApplicationMode.MIXED)

	/** [defaultModes] first, then the other built-in modes. */
	private fun defaultOrder(): List<ApplicationMode> =
		(listOf(ApplicationMode.DEFAULT) + defaultModes + ApplicationMode.getDefaultValues()).distinct()

	/**
	 * Saves the default tabs and their order. Anything already saved is left alone.
	 * Has to run before [ApplicationMode.onApplicationStart], which sorts the modes and saves orders itself.
	 */
	@JvmStatic fun applyDefaults(app: OsmandApplication) {
		val settings = app.settings
		if (!settings.AVAILABLE_APP_MODES.isSet) {
			settings.AVAILABLE_APP_MODES.set(
				(listOf(ApplicationMode.DEFAULT) + defaultModes).joinToString("") { it.stringKey + "," })
		}
		val order = settings.APP_MODE_ORDER
		if (ApplicationMode.getDefaultValues().none { order.isSetForMode(it) }) {
			defaultOrder().forEachIndexed { index, mode -> order.setModeValue(mode, index) }
		}
	}

	/** Name under the tab icon: the long built-in names are shortened, names chosen by the user are not. */
	@JvmStatic fun getTabTitle(app: OsmandApplication, mode: ApplicationMode): String {
		val short = when (mode) {
			ApplicationMode.TIMETABLE -> R.string.route_tab_timetable
			ApplicationMode.MIXED -> R.string.route_tab_mixed
			else -> null
		}
		return if (short != null && mode.userProfileName.isNullOrEmpty()) app.getString(short) else mode.toHumanString()
	}

	@JvmStatic fun show(activity: MapActivity) {
		val app = activity.application as OsmandApplication
		val modes = ApplicationMode.allPossibleValues().filter { it != ApplicationMode.DEFAULT }.toMutableList()
		val active = ApplicationMode.getModesForRouting(app).toMutableSet()
		// Opened from the route screen or from Settings, which can have different themes
		val night = app.daynightHelper.isNightMode(
			if (activity.mapRouteInfoMenu.isVisible) ThemeUsageContext.OVER_MAP else ThemeUsageContext.APP)
		val ctx = UiUtilities.getThemedContext(activity, night)
		val builder = AlertDialog.Builder(ctx).setTitle(R.string.travel_modes)
		val size = AndroidUtils.dpToPx(ctx, 48f)
		val textColor = ColorUtilities.getPrimaryTextColor(ctx, night)
		val arrowColor = ColorUtilities.getActiveColor(ctx, night)
		val rows = LinearLayout(ctx).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(size / 3, size / 6, size / 3, 0)
		}
		fun render() {
			rows.removeAllViews()
			for ((index, mode) in modes.withIndex()) {
				val row = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
				val label = mode.toHumanString()
				row.addView(CheckBox(ctx).apply {
					text = label
					textSize = 17f
					setTextColor(textColor)
					minHeight = size
					isChecked = mode in active
					setOnCheckedChangeListener { _, checked ->
						if (checked) active.add(mode) else active.remove(mode)
					}
				}, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
				for (step in listOf(-1,1)) {
					val target = index + step
					row.addView(ImageButton(ctx).apply {
						setImageDrawable(app.uiUtilities.getPaintedIcon(
							if (step < 0) R.drawable.ic_action_arrow_up else R.drawable.ic_action_arrow_down, arrowColor))
						setBackgroundResource(AndroidUtils.resolveAttribute(ctx, android.R.attr.selectableItemBackgroundBorderless))
						contentDescription = ctx.getString(if (step < 0) R.string.nav_move_up else R.string.nav_move_down, label)
						isEnabled = target in modes.indices
						alpha = if (isEnabled) 1f else .3f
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
			.setNegativeButton(R.string.shared_string_cancel, null).setPositiveButton(R.string.shared_string_save, null)
			.setNeutralButton(R.string.reset_to_default,null).show()
		// Shows the default tabs in the list, nothing changes until Save
		dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
			val order = defaultOrder()
			modes.sortBy { mode -> order.indexOf(mode).let { if (it < 0) order.size else it } }
			active.clear()
			active.addAll(defaultModes)
			render()
		}
		dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
			if (active.isEmpty()) {
				Toast.makeText(ctx, R.string.nav_modes_keep_one, Toast.LENGTH_SHORT).show()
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
