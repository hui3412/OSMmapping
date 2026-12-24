package net.osmand.plus.activities

import android.graphics.Typeface
import android.media.MediaPlayer
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.backend.preferences.OsmandPreference
import java.text.NumberFormat
import kotlin.math.roundToInt

object AdditionalFeatures {
	const val ID = "drawer.action.additional_features"

	@JvmStatic
	fun show(activity: MapActivity) {
		val app = activity.application as OsmandApplication
		val settings = app.settings
		val profiles = (listOf(settings.applicationMode, ApplicationMode.DEFAULT, ApplicationMode.CAR) +
			ApplicationMode.values(app)).distinct()
		val dialog = AlertDialog.Builder(activity).setTitle(R.string.additional_features)
			.setPositiveButton(android.R.string.ok, null)
		val context = dialog.context
		fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
		val root = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(22), dp(8), dp(22), dp(8))
		}
		val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
		fun label(id: Int, heading: Boolean = false) {
			body.addView(TextView(context).apply {
				setText(id)
				setPadding(0, dp(if (heading) 16 else 4), 0, dp(4))
				if (heading) {
					setTypeface(typeface, Typeface.BOLD)
					textSize = 17f
				}
			})
		}
		var preview: MediaPlayer? = null
		fun render(mode: ApplicationMode) {
			body.removeAllViews()
			fun toggle(title: Int, pref: OsmandPreference<Boolean>, inverse: Boolean = false) {
				body.addView(SwitchCompat(context).apply {
					setText(title)
					switchPadding = dp(12)
					minHeight = dp(48)
					isChecked = pref.getModeValue(mode) != inverse
					setOnCheckedChangeListener { _, checked -> pref.setModeValue(mode, checked != inverse) }
				})
			}
			label(R.string.extra_audio, true)
			toggle(R.string.extra_enable_audio, settings.VOICE_MUTE, true)
			toggle(R.string.extra_directions, settings.TURN_BY_TURN_DIRECTIONS)
			toggle(R.string.extra_streets, settings.SPEAK_STREET_NAMES)
			preview?.release()
			preview = null
			if (!mode.supportsDrivingAlerts()) return
			label(R.string.extra_driving, true)
			label(R.string.extra_driving_info)
			toggle(R.string.driving_tones, settings.DRIVING_TONES)
			toggle(R.string.extra_stops, settings.SPEAK_TRAFFIC_WARNINGS)
			toggle(R.string.extra_speed, settings.SPEAK_SPEED_LIMIT)
			label(R.string.speed_limit_exceed, true)
			val pref = settings.SPEED_LIMIT_EXCEED_KMH
			val amount = TextView(context).apply { gravity = android.view.Gravity.CENTER; textSize = 18f }
			fun adjust(step: Int) {
				val value = (pref.getModeValue(mode) + step).coerceAtLeast(0f)
				if (step != 0) pref.setModeValue(mode, value)
				amount.text = context.getString(R.string.extra_kmh, NumberFormat.getInstance().format(value))
			}
			adjust(0)
			fun stepButton(step: Int, description: Int) = Button(context).apply {
				text = if (step < 0) "−" else "+"
				contentDescription = context.getString(description)
				setOnClickListener { adjust(step) }
			}
			body.addView(LinearLayout(context).apply {
				addView(stepButton(-1, R.string.extra_less))
				addView(amount, LinearLayout.LayoutParams(0, dp(48), 1f))
				addView(stepButton(1, R.string.extra_more))
			})
			label(R.string.extra_tone_info)
			label(R.string.extra_preview, true)
			for ((title, sound) in listOf(R.string.extra_low to R.raw.alert_low,
				R.string.extra_high to R.raw.alert_high, R.string.extra_pair to R.raw.alert_stop)) {
				body.addView(Button(context).apply {
					setText(title)
					isAllCaps = false
					setOnClickListener {
						preview?.release()
						preview = MediaPlayer.create(context, sound)
						preview?.start()
					}
				})
			}
		}
		root.addView(TextView(context).apply { setText(R.string.extra_profile) })
		root.addView(Spinner(context).apply {
			adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, profiles.map { it.toHumanString() })
			minimumHeight = dp(48)
			onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
				override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) = render(profiles[position])
				override fun onNothingSelected(parent: AdapterView<*>) = Unit
			}
		})
		root.addView(Button(context).apply {
			text = "Montréal · Public transport with timetables"
			isAllCaps = false
			setOnClickListener { net.osmand.plus.stm.StmPlanner.show(activity) }
		})
		root.addView(Button(context).apply {
			text = "Mixed transport · Departure and arrival"
			isAllCaps = false
			setOnClickListener { net.osmand.plus.stm.StmPlanner.show(activity, true) }
		})
		root.addView(Button(context).apply {
			text = "Navigation settings · Transit and e-bike"
			isAllCaps = false
			setOnClickListener { net.osmand.plus.stm.TravelSettings.show(context, settings) }
		})
		root.addView(Button(context).apply {
			text = "Navigation icons · Show, hide and reorder"
			isAllCaps = false
			setOnClickListener { net.osmand.plus.profiles.RouteIconOrder.show(activity) }
		})
		root.addView(body)
		render(profiles.first())
		dialog.setView(ScrollView(context).apply { addView(root) })
			.setOnDismissListener { preview?.release() }.show()
	}
}
