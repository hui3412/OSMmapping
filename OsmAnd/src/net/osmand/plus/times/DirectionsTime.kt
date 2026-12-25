package net.osmand.plus.times

import android.view.View
import android.widget.TextView
import net.osmand.data.LatLon
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.utils.OsmAndFormatter

/**
 * "Directions · 12 min" on the button of the place page, for the trip that the button would plan. Without a time the
 * button stays as it is. Use on the main thread.
 */
class DirectionsTime(private val app: OsmandApplication) {

	private val times = TravelTimes.of(app)
	private var button: View? = null
	private var caption = ""
	private var place: LatLon? = null
	private var walking = false
	private var resumed = false
	private var shown: Int? = null

	/** Call after the button was set up with its [caption]. [place] is null when it does not plan a trip there. */
	fun update(button: View, caption: String, place: LatLon?, walking: Boolean) {
		this.button = button
		this.caption = caption
		this.place = place
		this.walking = walking
		update()
	}

	fun resume() {
		resumed = true
		update()
	}

	fun pause() {
		resumed = false
		times.cancel(this)
	}

	private fun update() {
		val trip = trip()
		show(trip?.let { times.seconds(it) })
		if (!resumed) return
		if (trip == null) return times.cancel(this)
		times.request(this, listOf(trip), DELAY) { _, seconds -> show(seconds) }
	}

	/** With stops left from an earlier trip the button asks what to do with them first. */
	private fun trip(): TimeQueue.Job<TravelTimes.Trip>? {
		val to = place ?: return null
		val targets = app.targetPointsHelper
		if (!times.isIdle() || targets.intermediatePoints.isNotEmpty()) return null
		// The same start as MapActions.startRoutePlanningWithDestination()
		val chosen = if (targets.pointToNavigateBackup == null) targets.pointToStartBackup?.latLon else null
		return times.trip(if (walking) ApplicationMode.PEDESTRIAN else times.currentMode(), chosen ?: times.position() ?: return null, to)
	}

	private fun show(seconds: Int?) {
		shown = seconds
		val button = button ?: return
		val text = button.findViewById<TextView>(R.id.text) ?: return
		if (seconds == null) {
			if (text.text.toString() != caption) text.text = caption
			button.contentDescription = caption
			return
		}
		button.contentDescription = app.getString(R.string.ltr_or_rtl_combine_via_comma, caption,
			OsmAndFormatter.getFormattedDuration(seconds.toLong(), app))
		if (button.width > 0) write(button, text, seconds)
		// Not laid out yet
		else button.post { shown?.let { if (this.button === button) write(button, text, it) } }
	}

	/** On a narrow button the time alone stays on the one line, so that the row keeps its height. */
	private fun write(button: View, text: TextView, seconds: Int) {
		val time = TravelTimes.short(app, seconds)
		val full = app.getString(R.string.directions_with_time, caption, time)
		val room = button.width - button.paddingLeft - button.paddingRight
		text.text = if (text.paint.measureText(full) <= room) full else time
	}

	private companion object {
		/** Many places are only looked at for a moment. */
		const val DELAY = 700L
	}
}
