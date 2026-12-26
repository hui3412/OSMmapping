package net.osmand.plus.parkwalk

import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.Lifecycle
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import net.osmand.binary.BinaryMapIndexReader.SearchPoiTypeFilter
import net.osmand.data.LatLon
import net.osmand.osm.PoiCategory
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.mapmenu.MapSheetDialog
import net.osmand.plus.routepreparationmenu.OpenNow
import net.osmand.plus.routepreparationmenu.RouteScreenStyle
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.enums.ThemeUsageContext
import net.osmand.plus.times.TravelTimes
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.OsmAndFormatter
import net.osmand.util.MapUtils
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Where to park near the destination, the shortest walk first. */
class ParkingSheet : BottomSheetDialogFragment() {

	private val app get() = requireContext().applicationContext as OsmandApplication
	private var night = false
	private lateinit var content: LinearLayout
	private lateinit var scroll: NestedScrollView
	private val retry = Runnable { load() }

	/** Seconds on foot: an estimate, until the real walk is known. */
	private val seconds = HashMap<Long, Int>()
	private var shown: List<ParkSpot> = emptyList()
	private val rows = HashMap<Long, Pair<TextView, TextView>>()

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		night = app.daynightHelper.isNightMode(ThemeUsageContext.OVER_MAP)
		val dialog = MapSheetDialog(requireContext(), night)
		content = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(0, 0, 0, dp(24))
		}
		scroll = NestedScrollView(requireContext()).apply {
			addView(content)
			isFillViewport = true
			minimumHeight = dialog.behavior.peekHeight
		}
		dialog.setSheet(scroll)
		return dialog
	}

	override fun onStart() {
		super.onStart()
		load()
	}

	override fun onStop() {
		content.removeCallbacks(retry)
		TravelTimes.of(app).cancel(this)
		super.onStop()
	}

	private fun load() {
		val app = app
		val kind = ParkWalk.kind(app)
		val to = ParkWalk.destination(app)
		if (kind == null || to == null) return dismissAllowingStateLoss()
		if (content.childCount == 0) message(kind, R.string.park_looking)
		if (app.isApplicationInitializing) {
			content.removeCallbacks(retry)
			content.postDelayed(retry, 1000)
			return
		}
		executor.execute {
			val spots = find(app, kind, to)
			// Not once it has stopped: onStart looks again, and nothing would cancel the walks asked for here
			app.runInUIThread { if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) show(kind, to, spots) }
		}
	}

	private fun show(kind: ParkKind, to: LatLon, spots: List<ParkSpot>) {
		if (spots.isEmpty()) return message(kind, R.string.park_none)
		val times = TravelTimes.of(app)
		val speed = ApplicationMode.PEDESTRIAN.defaultSpeed.coerceAtLeast(0.5f)
		for (spot in spots) seconds.getOrPut(spot.id) { (spot.metres / speed).roundToInt() }
		val trips = spots.take(EXACT).mapNotNull { spot ->
			times.trip(ApplicationMode.PEDESTRIAN, LatLon(spot.lat, spot.lon), to, planned = true)?.let { spot to it }
		}
		for ((spot, trip) in trips) times.seconds(trip)?.let { seconds[spot.id] = it }
		list(kind, spots)
		if (!times.isPlanning()) return
		val missing = trips.mapTo(HashSet()) { it.second.key }
		times.request(this, trips.map { it.second }, 0) { key, time ->
			missing.remove(key)
			for ((spot, trip) in trips) if (trip.key == key && time != null) {
				seconds[spot.id] = time
				showWalk(spot.id)
			}
			// Once, and not while someone reads further down
			if (missing.isEmpty() && scroll.scrollY == 0 && order(spots) != shown) list(kind, spots)
		}
	}

	private fun order(spots: List<ParkSpot>) = spots.sortedBy { ParkRules.minutes(seconds.getValue(it.id)) }

	private fun showWalk(id: Long) {
		val (time, distance) = rows[id] ?: return
		val walk = seconds.getValue(id)
		time.text = ParkWalk.time(app, walk)
		distance.text = OsmAndFormatter.getFormattedDistance(walk * ApplicationMode.PEDESTRIAN.defaultSpeed, app)
	}

	private fun list(kind: ParkKind, spots: List<ParkSpot>) {
		header(kind)
		rows.clear()
		val card = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.VERTICAL
			background = GradientDrawable().apply {
				setColor(ColorUtilities.getListBgColor(requireContext(), night))
				cornerRadius = dp(12).toFloat()
			}
			clipToOutline = true
		}
		val chosen = ParkWalk.pending(app)
		shown = order(spots)
		shown.forEachIndexed { index, spot ->
			if (index > 0) card.addView(View(requireContext()).apply {
				setBackgroundColor(ColorUtilities.getColor(requireContext(), RouteScreenStyle.getSeparatorColorId(night)))
			}, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(16) })
			card.addView(row(kind, spot, chosen?.isParking(spot.lat, spot.lon) == true))
		}
		content.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
			.apply { setMargins(dp(16), dp(12), dp(16), 0) })
	}

	private fun row(kind: ParkKind, spot: ParkSpot, chosen: Boolean) = LinearLayout(requireContext()).apply {
		gravity = Gravity.CENTER_VERTICAL
		minimumHeight = dp(60)
		setPadding(dp(16), dp(8), dp(16), dp(8))
		setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
		val active = ColorUtilities.getActiveColor(context, night)
		addView(LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			val name = spot.name.ifEmpty { getString(ParkWalk.title(kind)) }
			addView(text(name, 16f, if (chosen) active else primary()))
			val facts = facts(spot)
			if (facts.isNotEmpty()) addView(text(facts, 13f, secondary()))
		}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12) })
		addView(LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			gravity = Gravity.END
			val time = text("", 17f, primary()).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
			val distance = text("", 13f, secondary())
			addView(time)
			addView(distance)
			rows[spot.id] = time to distance
			showWalk(spot.id)
		})
		isSelected = chosen
		setOnClickListener {
			val activity = activity as? MapActivity ?: return@setOnClickListener
			val time = seconds.getValue(spot.id)
			dismissAllowingStateLoss()
			ParkWalk.choose(activity, kind, spot, time)
		}
	}

	private fun facts(spot: ParkSpot): CharSequence {
		val line = SpannableStringBuilder()
		fun add(text: String, color: Int? = null) {
			if (line.isNotEmpty()) line.append(" · ")
			val start = line.length
			line.append(text)
			if (color != null) line.setSpan(ForegroundColorSpan(ColorUtilities.getColor(requireContext(), color)), start, line.length,
				Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
		}
		when (OpenNow.of(spot.hours)) {
			OpenNow.CLOSED -> add(getString(R.string.along_closed), R.color.text_color_negative)
			OpenNow.CLOSES_SOON -> add(getString(R.string.along_closes_soon), R.color.settings_tile_orange)
			else -> {}
		}
		for (fact in spot.facts) when (fact) {
			ParkFact.CUSTOMERS -> add(getString(R.string.park_customers), R.color.settings_tile_orange)
			ParkFact.FREE -> add(getString(R.string.park_free))
			ParkFact.PAID -> add(getString(R.string.park_paid))
			ParkFact.PAID_AT_TIMES -> add(getString(R.string.park_paid_at_times))
			ParkFact.UNDERGROUND -> add(getString(R.string.park_underground))
			ParkFact.GARAGE -> add(getString(R.string.park_garage))
			ParkFact.COVERED -> add(getString(R.string.park_covered))
			ParkFact.LOCKERS -> add(getString(R.string.park_lockers))
		}
		if (spot.places > 0) add(resources.getQuantityString(R.plurals.park_places, spot.places, spot.places))
		return line
	}

	private fun header(kind: ParkKind) {
		content.removeAllViews()
		val handle = if (night) R.color.text_color_tertiary_dark else R.color.text_color_tertiary_light
		content.addView(View(requireContext()).apply {
			background = GradientDrawable().apply {
				setColor(ColorUtilities.getColor(context, handle))
				cornerRadius = dp(3).toFloat()
			}
		}, LinearLayout.LayoutParams(dp(36), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(6) })
		content.addView(text(getString(ParkWalk.title(kind)), 24f, primary()).apply {
			typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
			setPadding(dp(16), dp(8), dp(16), 0)
			ViewCompat.setAccessibilityHeading(this, true)
		})
		val to = ParkWalk.pending(app)?.let { ParkWalk.name(app, it) }
			?: app.targetPointsHelper.pointToNavigate?.getRoutePointDescription(requireContext(), false) ?: return
		content.addView(text(getString(R.string.park_on_foot, to), 13f, secondary()).apply { setPadding(dp(16), 0, dp(16), 0) })
	}

	private fun message(kind: ParkKind, id: Int) {
		header(kind)
		content.addView(text(getString(id), 16f, secondary()).apply { setPadding(dp(16), dp(16), dp(16), 0) })
	}

	private fun text(value: CharSequence, size: Float, color: Int) = TextView(requireContext()).apply {
		text = value
		textSize = size
		setTextColor(color)
		maxLines = 2
		ellipsize = TextUtils.TruncateAt.END
	}

	private fun primary() = ColorUtilities.getPrimaryTextColor(requireContext(), night)
	private fun secondary() = ColorUtilities.getSecondaryTextColor(requireContext(), night)
	private fun dp(value: Int) = AndroidUtils.dpToPx(requireContext(), value.toFloat())

	companion object {
		private const val TAG = "ParkingSheet"
		/** So many walks are calculated, the rest is estimated. */
		private const val EXACT = 12
		private val executor = Executors.newSingleThreadExecutor()

		@JvmStatic
		fun show(activity: MapActivity) {
			val manager = activity.supportFragmentManager
			if (!manager.isStateSaved && manager.findFragmentByTag(TAG) == null) ParkingSheet().show(manager, TAG)
		}

		/** In the background. */
		private fun find(app: OsmandApplication, kind: ParkKind, to: LatLon): List<ParkSpot> {
			val filter = object : SearchPoiTypeFilter {
				override fun accept(type: PoiCategory?, subcategory: String?) = subcategory == kind.type
				override fun isEmpty() = false
			}
			val area = MapUtils.calculateLatLonBbox(to.latitude, to.longitude, kind.radius.toInt())
			val language = app.settings.MAP_PREFERRED_LOCALE.get()
			val spots = app.resourceManager.amenitySearcher.searchAmenities(filter, area, false, null, null).mapNotNull { place ->
				val info = place.additionalInfoKeys.associateWith { place.getAdditionalInfo(it).orEmpty() }
				if (place.isClosed) null else ParkRules.spot(kind, place.id ?: place.location.hashCode().toLong(), place.location.latitude, place.location.longitude,
					place.getName(language).orEmpty(), info, place.openingHours, to.latitude, to.longitude)
			}
			return ParkRules.nearest(kind, spots)
		}
	}
}
