package net.osmand.plus.stm

import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import net.osmand.PlatformUtil
import net.osmand.plus.OsmAndLocationProvider
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.routepreparationmenu.RouteScreenStyle
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.OsmAndFormatter
import net.osmand.plus.utils.UiUtilities
import net.osmand.router.TransportRouteResult
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.time.LocalTime
import java.time.ZoneId

/** Starts and stops the reminder to get off, and turns a transit route into what [GetOffRules] needs. */
object GetOffReminder {

	private val log = PlatformUtil.getLog(GetOffReminder::class.java)
	private const val TOO_EARLY = 90 * 60

	/** Values of the "When" setting. */
	val CHOICES = listOf("stops_1", "stops_2", "stops_3", "min_1", "min_2", "min_3", "min_5", "m_300", "m_500", "m_1000", "m_2000")

	val FIRST_CHOICES = listOf("off", "stops_2", "stops_3", "stops_4", "stops_5")

	/** The trip being followed. Read by the service. */
	@Volatile
	internal var rules: GetOffRules? = null
		private set
	private var route: TransportRouteResult? = null
	private var withNavigation = false
	private val listeners = HashSet<Runnable>()

	private fun now() = System.currentTimeMillis() / 1000

	// Start and stop

	/** Called when "Start" is pressed on a transit route. */
	@JvmStatic
	fun startWithNavigation(activity: MapActivity) {
		val app = activity.app
		val current = if (app.settings.GET_OFF_REMINDER.get()) app.transportRoutingHelper.currentRouteResult else null
		val before = rules
		if (before != null && current != null && route === current) return
		if (current != null) start(activity, current, true)
		// This trip has no reminder, for example because it leaves much later. The one before must not go on buzzing.
		if (before != null && rules === before && withNavigation) stop(app)
	}

	/** Ends a reminder that came with navigation. One started with the button goes on. */
	@JvmStatic
	fun onNavigationClosed(app: OsmandApplication) {
		if (rules != null && withNavigation) stop(app)
	}

	private fun start(activity: MapActivity, result: TransportRouteResult, navigation: Boolean) {
		val app = activity.app
		if (!OsmAndLocationProvider.isLocationPermissionAvailable(app)) {
			OsmAndLocationProvider.requestFineLocationPermissionIfNeeded(activity)
			return
		}
		val legs = try {
			legs(app, result)
		} catch (e: Exception) {
			log.error("Get-off reminder: cannot read the route", e)
			emptyList()
		}
		val leave = legs.firstOrNull()?.times?.first()
		val end = legs.lastOrNull()?.times?.last()
		val problem = when {
			legs.isEmpty() -> R.string.get_off_failed
			leave != null && leave - now() > TOO_EARLY -> R.string.get_off_too_early
			end != null && end < now() -> R.string.get_off_over
			else -> 0
		}
		if (problem != 0) {
			if (!navigation) app.showShortToastMessage(problem)
			else if (problem == R.string.get_off_too_early) app.showToastMessage(R.string.get_off_not_yet)
			return
		}
		AndroidUtils.requestNotificationPermissionIfNeeded(activity)
		rules = GetOffRules(legs, early(app.settings.GET_OFF_EARLY.get()), now(),
			app.settings.GET_OFF_FIRST.get().takeIf { it != "off" }?.let { early(it) })
		route = result
		withNavigation = navigation
		try {
			val intent = Intent(app, GetOffService::class.java)
			if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
		} catch (e: Exception) {
			log.error("Get-off reminder could not start", e)
			rules = null
			route = null
			if (!navigation) app.showShortToastMessage(R.string.get_off_failed)
		}
		save(app)
		changed(app)
	}

	fun stop(app: OsmandApplication) {
		ended(app)
		app.stopService(Intent(app, GetOffService::class.java))
	}

	/** The service has stopped, for whatever reason. */
	internal fun ended(app: OsmandApplication) {
		rules = null
		route = null
		withNavigation = false
		file(app).delete()
		changed(app)
	}

	// Android can end the app in the middle of a trip, and starts only the service again

	private fun file(app: OsmandApplication) = File(app.noBackupFilesDir, "get_off_trip")

	internal fun save(app: OsmandApplication) {
		val current = rules ?: return
		try {
			val fresh = File(app.noBackupFilesDir, "get_off_trip.new")
			ObjectOutputStream(fresh.outputStream().buffered()).use {
				it.writeObject(current)
				it.writeBoolean(withNavigation)
			}
			fresh.renameTo(file(app))
		} catch (e: Exception) {
			log.error("Get-off reminder cannot be saved", e)
		}
	}

	/** The trip that was being followed when the app was ended, or null. */
	internal fun restore(app: OsmandApplication): GetOffRules? {
		rules?.let { return it }
		if (!file(app).exists()) return null
		try {
			ObjectInputStream(file(app).inputStream().buffered()).use {
				val saved = it.readObject() as GetOffRules
				// So that ending navigation still ends it. A file from before has no more in it.
				withNavigation = runCatching { it.readBoolean() }.getOrDefault(false)
				rules = saved
			}
			changed(app)
		} catch (e: Exception) {
			// From another version of the app
			log.error("Get-off reminder cannot go on", e)
		}
		return rules
	}

	private fun changed(app: OsmandApplication) = app.runInUIThread { listeners.toList().forEach { it.run() } }

	// The route

	private fun legs(app: OsmandApplication, result: TransportRouteResult): List<GetOffRules.Leg> {
		val locale = app.settings.MAP_PREFERRED_LOCALE.get()
		val transliterate = app.settings.MAP_TRANSLITERATE_NAMES.get()
		// Timetables count from noon minus 12 hours, which matters on days when the clock changes
		val midnight = (result as? ScheduledResult)?.day?.atTime(LocalTime.NOON)?.atZone(ZoneId.of("America/Toronto"))
			?.toEpochSecond()?.minus(43200)
		return result.segments.map { segment ->
			val scheduled = segment as? ScheduledLeg
			val stops = segment.travelStops.map { stop ->
				GetOffRules.Stop(StmBoard.shortName(stop.getName(locale, transliterate) ?: ""),
					GetOffRules.Point(stop.location.latitude, stop.location.longitude))
			}
			val times = if (midnight != null && scheduled != null && scheduled.stopTimes.size == stops.size)
				LongArray(stops.size) { midnight + scheduled.stopTimes[it] } else null
			val headway = scheduled?.nextDeparture?.let { it.first - scheduled.board }?.takeIf { it in 60..3600 } ?: 0
			val path = segment.nodes.map { GetOffRules.Point(it.latitude, it.longitude) }
			// Elsewhere a "subway" often runs in the open, so only Montréal's counts as underground
			val underground = scheduled != null && segment.route.type == "subway"
			GetOffRules.Leg(stops, times, segment.getTravelTime().toInt().coerceAtLeast(60), underground,
				segment.walkTime.toInt(), headway, path, OnBoard.isAboard(segment))
		}
	}

	// The button on the page of a route

	/** Puts the button above [buttons], or updates it. */
	@JvmStatic
	fun updateButton(buttons: View, activity: MapActivity, result: TransportRouteResult, night: Boolean) {
		val parent = buttons.parent as? LinearLayout ?: return
		val app = activity.app
		var button = parent.findViewWithTag<TextView>(TAG)
		if (!app.settings.GET_OFF_REMINDER.get()) {
			if (button != null) parent.removeView(button)
			return
		}
		if (button == null) {
			button = TextView(parent.context).apply {
				tag = TAG
				gravity = Gravity.CENTER
				textSize = 15f
				minHeight = AndroidUtils.dpToPx(context, 44f)
				typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
			}
			parent.addView(button, parent.indexOfChild(buttons), LinearLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
				.apply { bottomMargin = AndroidUtils.dpToPx(parent.context, 10f) })
			val view = button
			val listener = Runnable { show(view, night) }
			view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
				override fun onViewAttachedToWindow(v: View) {
					listeners.add(listener)
					listener.run()
				}
				override fun onViewDetachedFromWindow(v: View) {
					listeners.remove(listener)
				}
			})
		}
		button.setTag(R.id.route_buttons, result)
		button.setOnClickListener {
			if (rules != null && route === result) stop(app) else start(activity, result, false)
		}
		show(button, night)
	}

	private fun show(button: TextView, night: Boolean) {
		val on = rules != null && route === button.getTag(R.id.route_buttons)
		button.setText(if (on) R.string.get_off_stop else R.string.get_off_start)
		button.setTextColor(ColorUtilities.getActiveColor(button.context, night))
		RouteScreenStyle.applyButton(button, false, night)
	}

	// The "When" setting

	private fun early(value: String): GetOffRules.Early {
		val amount = value.substringAfter('_').toIntOrNull() ?: 1
		return when (value.substringBefore('_')) {
			"min" -> GetOffRules.Early(GetOffRules.Unit.MINUTES, amount)
			"m" -> GetOffRules.Early(GetOffRules.Unit.METERS, amount)
			else -> GetOffRules.Early(GetOffRules.Unit.STOPS, amount)
		}
	}

	fun label(context: Context, value: String): String {
		if (value == "off") return context.getString(R.string.shared_string_off)
		val early = early(value)
		return when (early.unit) {
			GetOffRules.Unit.STOPS -> context.resources.getQuantityString(R.plurals.get_off_stops, early.amount, early.amount)
			GetOffRules.Unit.MINUTES -> context.getString(R.string.get_off_minutes, early.amount)
			GetOffRules.Unit.METERS -> context.getString(R.string.get_off_distance, OsmAndFormatter.getFormattedDistance(
				early.amount.toFloat(), context.applicationContext as OsmandApplication))
		}
	}

	fun chooseEarly(activity: MapActivity, night: Boolean, first: Boolean, onChange: () -> Unit) {
		val settings = activity.app.settings
		val preference = if (first) settings.GET_OFF_FIRST else settings.GET_OFF_EARLY
		val choices = if (first) FIRST_CHOICES else CHOICES
		AlertDialog.Builder(UiUtilities.getThemedContext(activity, night)).setTitle(if (first) R.string.get_off_first else R.string.get_off_early)
			.setSingleChoiceItems(choices.map { label(activity, it) }.toTypedArray(), choices.indexOf(preference.get())) { dialog, index ->
				preference.set(choices[index])
				onChange()
				dialog.dismiss()
			}
			.setNegativeButton(R.string.shared_string_cancel, null)
			.show()
	}

	private const val TAG = "get_off_button"
}
