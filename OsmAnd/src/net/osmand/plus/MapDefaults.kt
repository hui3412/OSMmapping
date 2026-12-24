package net.osmand.plus

import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.enums.ScreenLayoutMode
import net.osmand.plus.views.mapwidgets.MapWidgetRegistry.SETTINGS_SEPARATOR
import net.osmand.plus.views.mapwidgets.WidgetType

/** Changes to what is on the map that also have to reach phones where the app is already set up. Each runs once. */
object MapDefaults {

	@JvmStatic
	fun apply(app: OsmandApplication) {
		val done = app.settings.REC_BUTTON_MOVED
		if (done.get()) return
		// The REC button moved to the menu. It can still be added again in "Buttons and widgets".
		val rec = WidgetType.TRIP_RECORDING_DISTANCE.id
		for (layout in listOf(null, ScreenLayoutMode.PORTRAIT, ScreenLayoutMode.LANDSCAPE)) {
			val shown = app.settings.getMapInfoControls(layout)
			for (mode in ApplicationMode.allPossibleValues()) {
				val ids = shown.getModeValue(mode)?.split(SETTINGS_SEPARATOR) ?: continue
				if (rec in ids || "+$rec" in ids) {
					shown.setModeValue(mode, ids.filter { it != rec && it != "+$rec" }.joinToString(SETTINGS_SEPARATOR))
				}
			}
		}
		done.set(true)
	}
}
