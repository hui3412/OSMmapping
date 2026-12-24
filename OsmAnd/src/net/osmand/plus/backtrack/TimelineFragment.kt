package net.osmand.plus.backtrack

import android.app.DatePickerDialog
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import net.osmand.plus.R
import net.osmand.plus.settings.fragments.BaseSettingsFragment
import net.osmand.plus.settings.fragments.SettingsCards
import net.osmand.plus.utils.OsmAndFormatter
import net.osmand.plus.utils.UiUtilities
import java.time.LocalDate
import java.time.ZoneId
import java.util.Calendar

/** One day as a list of stays and moves. */
class TimelineFragment : BaseSettingsFragment() {

	private val helper get() = BacktrackHelper.get(app)
	private val rows = ArrayList<Preference>()
	private var day = LocalDate.now()
	private var total = ""

	private fun start(date: LocalDate) = date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

	/** Whether the map shows this day at the moment. */
	private fun isOnMap() = helper.day?.from == start(day)

	override fun onCreate(savedInstanceState: Bundle?) {
		savedInstanceState?.getString(DAY)?.let { day = LocalDate.parse(it) }
		super.onCreate(savedInstanceState)
	}

	override fun onSaveInstanceState(outState: Bundle) {
		outState.putString(DAY, day.toString())
		super.onSaveInstanceState(outState)
	}

	override fun setupPreferences() {
		rows.clear()
		load()
	}

	override fun onResume() {
		super.onResume()
		helper.names.lookUp { if (isAdded) load() }
	}

	private fun choose(date: LocalDate) {
		day = minOf(date, LocalDate.now())
		total = ""
		load()
	}

	private fun load() {
		refreshHead(null)
		val wanted = day
		val from = start(wanted)
		val to = start(wanted.plusDays(1))
		helper.background {
			val stays = helper.store.stays(from, to)
			val items = Timeline.build(stays, helper.store.dots(from, to))
			val name = helper.names.favourites()
			val names = stays.associate { it.arrival to (name(it.lat, it.lon, it.name) ?: BacktrackNames.coordinates(it.lat, it.lon)) }
			app.runInUIThread { if (isAdded && wanted == day) show(items, names) }
		}
	}

	private fun refreshHead(items: List<TimelineItem>?) {
		requirePreference<Preference>("timeline_day").apply {
			title = when (day) {
				LocalDate.now() -> getString(R.string.today)
				LocalDate.now().minusDays(1) -> getString(R.string.yesterday)
				else -> BacktrackActions.dayName(requireContext(), start(day))
			}
			if (items != null) {
				val stops = items.count { it is TimelineItem.Visit }
				total = if (items.isEmpty()) getString(R.string.backtrack_empty_day) else listOfNotNull(
					resources.getQuantityString(R.plurals.backtrack_stops, stops, stops).takeIf { stops > 0 },
					Timeline.distance(items).takeIf { it > 0 }?.let { OsmAndFormatter.getFormattedDistance(it.toFloat(), app) })
					.joinToString(" · ")
			}
			summary = total
		}
		requirePreference<Preference>("timeline_map").apply {
			setTitle(if (isOnMap()) R.string.backtrack_day_hide else R.string.backtrack_day_on_map)
			if (items != null) isEnabled = items.isNotEmpty() || isOnMap()
			icon = tile(R.drawable.ic_show_on_map, R.color.settings_tile_blue)
		}
	}

	private fun show(items: List<TimelineItem>, names: Map<Long, String>) {
		refreshHead(items)
		rows.forEach { preferenceScreen.removePreference(it) }
		rows.clear()
		for (item in items) rows.add(row(item, names))
		rows.forEach { preferenceScreen.addPreference(it) }
	}

	private fun row(item: TimelineItem, names: Map<Long, String>) = Preference(requireContext()).apply {
		isPersistent = false
		val time = BacktrackActions.times(context, item.start, item.end)
		val length = OsmAndFormatter.getFormattedDuration((item.end - item.start) / 1000, app)
		when (item) {
			is TimelineItem.Visit -> {
				val stay = item.stay
				val name = names[stay.arrival] ?: ""
				layoutResource = R.layout.preference_page_row
				title = name
				summary = BacktrackActions.times(context, stay) + " · " + length
				icon = tile(R.drawable.ic_action_marker_dark, R.color.settings_tile_blue)
				setOnPreferenceClickListener {
					mapActivity?.let { BacktrackActions.open(it, stay.lat, stay.lon, name, stay.copy(name = name)) }
					true
				}
			}
			is TimelineItem.Move -> {
				layoutResource = R.layout.backtrack_plain_row
				title = OsmAndFormatter.getFormattedDistance(item.distance.toFloat(), app)
				summary = "$time · $length"
				icon = tile(R.drawable.ic_action_route_distance, R.color.settings_tile_gray)
				isSelectable = false
			}
			is TimelineItem.Gap -> {
				layoutResource = R.layout.backtrack_plain_row
				setTitle(R.string.backtrack_not_recorded)
				summary = "$time · $length"
				icon = tile(R.drawable.ic_action_remove_dark, R.color.settings_tile_gray)
				isSelectable = false
			}
		}
	}

	private fun tile(icon: Int, color: Int) = SettingsCards.tile(requireContext(), icon, requireContext().getColor(color))

	override fun onBindPreferenceViewHolder(preference: Preference, holder: PreferenceViewHolder) {
		super.onBindPreferenceViewHolder(preference, holder)
		if (preference.key != "timeline_day") return
		holder.itemView.isClickable = false
		holder.findViewById(R.id.previous_day)?.setOnClickListener { choose(day.minusDays(1)) }
		holder.findViewById(R.id.next_day)?.apply {
			visibility = if (day.isBefore(LocalDate.now())) View.VISIBLE else View.INVISIBLE
			setOnClickListener { choose(day.plusDays(1)) }
		}
		holder.findViewById(R.id.choose_day)?.setOnClickListener { pickDay() }
		(holder.findViewById(android.R.id.title) as? TextView)?.gravity = android.view.Gravity.CENTER
	}

	private fun pickDay() {
		val dialog = DatePickerDialog(UiUtilities.getThemedContext(requireContext(), isNightMode),
			{ _, year, month, date -> choose(LocalDate.of(year, month + 1, date)) }, day.year, day.monthValue - 1, day.dayOfMonth)
		dialog.datePicker.maxDate = System.currentTimeMillis()
		dialog.datePicker.firstDayOfWeek = Calendar.getInstance().firstDayOfWeek
		dialog.show()
	}

	override fun onPreferenceClick(preference: Preference): Boolean {
		if (preference.key != "timeline_map") return super.onPreferenceClick(preference)
		val activity = mapActivity ?: return false
		if (isOnMap()) {
			helper.showDay(null)
			refreshHead(null)
		} else {
			BacktrackActions.showDay(activity, start(day), start(day.plusDays(1)))
		}
		return true
	}

	private companion object {
		const val DAY = "timeline_day"
	}
}
