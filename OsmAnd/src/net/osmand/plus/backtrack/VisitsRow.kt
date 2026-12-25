package net.osmand.plus.backtrack

import android.content.Context
import android.text.format.DateUtils
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import kotlin.math.cos

/** "Visited 4 times · last on Tuesday" on the page of a place. */
object VisitsRow {

	fun interface Shown {
		fun show(text: String, last: Long)
	}

	/** Looks in the background. [shown] is called on the main thread, and only when the user has been there. */
	@JvmStatic
	fun load(app: OsmandApplication, lat: Double, lon: Double, shown: Shown) {
		val helper = BacktrackHelper.get(app)
		helper.background {
			val up = Visits.REACH / 111_000
			val across = up / maxOf(0.05, cos(Math.toRadians(lat)))
			val visits = Visits.at(lat, lon, helper.store.staysIn(lon - across, lat + up, lon + across, lat - up)) ?: return@background
			app.runInUIThread { shown.show(text(app, visits), visits.last) }
		}
	}

	private fun text(context: Context, visits: Visits): String {
		val count = context.resources.getQuantityString(if (visits.near) R.plurals.visited_near else R.plurals.visited,
			visits.count, visits.count)
		return count + " · " + when (Visits.day(visits.last, System.currentTimeMillis())) {
			Visits.Day.TODAY -> context.getString(R.string.visited_today)
			Visits.Day.YESTERDAY -> context.getString(R.string.visited_yesterday)
			Visits.Day.WEEKDAY -> context.getString(R.string.visited_on,
				DateUtils.formatDateTime(context, visits.last, DateUtils.FORMAT_SHOW_WEEKDAY))
			Visits.Day.DATE -> context.getString(R.string.visited_on,
				DateUtils.formatDateTime(context, visits.last, DateUtils.FORMAT_SHOW_DATE))
		}
	}

	@JvmStatic
	fun open(activity: MapActivity, last: Long) {
		activity.contextMenu.hide()
		TimelineFragment.show(activity, last)
	}
}
