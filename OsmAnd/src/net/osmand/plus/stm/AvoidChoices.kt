package net.osmand.plus.stm

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SwitchCompat
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.routepreparationmenu.ChooseRouteFragment
import net.osmand.plus.routepreparationmenu.cards.WarningCard
import net.osmand.plus.settings.backend.OsmandSettings
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.UiUtilities
import net.osmand.router.TransportRoutePlanner.TransportRouteResultSegment

/** The switches and menus for [AvoidedRides]. */
object AvoidChoices {

	/** True when the last search found nothing, but would have without the choices. */
	@JvmStatic
	@Volatile var hidesAll = false
		internal set

	private class Type(val key: String, val name: Int, val without: Int, val avoidAll: Int)

	private val types = listOf(
		Type("bus", R.string.avoid_bus, R.string.avoid_no_bus, R.string.avoid_all_bus),
		Type("subway", R.string.avoid_subway, R.string.avoid_no_subway, R.string.avoid_all_subway),
		Type("light_rail", R.string.avoid_rem, R.string.avoid_no_rem, R.string.avoid_all_rem),
		Type("train", R.string.avoid_train, R.string.avoid_no_train, R.string.avoid_all_train))

	private fun read(settings: OsmandSettings) = AvoidedRides.read(settings.STM_AVOID.get()) ?: AvoidedRides()

	private fun save(app: OsmandApplication, avoided: AvoidedRides) {
		app.settings.STM_AVOID.set(avoided.save())
		StmPlanner.settingChanged(app, "stm_avoid")
	}

	/** "Avoiding 24, métro 1 · No REM", or null when everything is used. */
	fun label(context: Context, settings: OsmandSettings): String? {
		val avoided = read(settings)
		if (avoided.isEmpty) return null
		val lines = avoided.sortedLines().joinToString { AvoidedRides.name(it) }
		return (listOfNotNull(lines.ifEmpty { null }?.let { context.getString(R.string.avoid_lines, it) }) +
			types.filter { it.key in avoided.types }.map { context.getString(it.without) }).joinToString(" · ")
	}

	/** Goes below the chosen time, on a line of its own. Empty when everything is used. */
	@JvmStatic
	fun line(context: Context, app: OsmandApplication, night: Boolean): CharSequence {
		val label = label(context, app.settings) ?: return ""
		return SpannableString("\n" + label).apply {
			setSpan(ForegroundColorSpan(ColorUtilities.getActiveColor(context, night)), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
		}
	}

	internal fun clear(app: OsmandApplication) = save(app, AvoidedRides())

	// The choices

	/** The choices alone, from Settings. */
	fun edit(activity: MapActivity, night: Boolean, onChange: () -> Unit) {
		val context = UiUtilities.getThemedContext(activity, night)
		val box = LinearLayout(context).apply {
			setPadding(AndroidUtils.dpToPx(context, 24f), 0, AndroidUtils.dpToPx(context, 24f), 0)
			addView(view(context, activity.app, night, onChange), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
		}
		AlertDialog.Builder(context).setTitle(R.string.avoid_setting).setView(ScrollView(context).apply { addView(box) })
			.setPositiveButton(R.string.shared_string_done, null).show()
	}

	/** Four switches in two rows, and below them the avoided lines. Every change counts at once. */
	fun view(context: Context, app: OsmandApplication, night: Boolean, onChange: () -> Unit = {}): View {
		fun dp(size: Float) = AndroidUtils.dpToPx(context, size)
		val primary = ColorUtilities.getPrimaryTextColor(context, night)
		val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
		fun change(avoided: AvoidedRides) {
			save(app, avoided)
			onChange()
		}
		fun showLines() {
			list.removeAllViews()
			for (ref in read(app.settings).sortedLines()) {
				list.addView(LinearLayout(context).apply {
					gravity = Gravity.CENTER_VERTICAL
					minimumHeight = dp(48f)
					setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackground))
					addView(TextView(context).apply {
						text = context.getString(R.string.avoid_lines, AvoidedRides.name(ref))
						textSize = 17f
						setTextColor(primary)
					}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
					addView(TextView(context).apply {
						setText(R.string.avoid_allow)
						textSize = 17f
						setTextColor(ColorUtilities.getActiveColor(context, night))
					})
					setOnClickListener {
						change(read(app.settings).withLine(ref, false))
						showLines()
					}
				})
			}
		}
		return LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			addView(TextView(context).apply {
				setText(R.string.avoid_use)
				textSize = 14f
				setTextColor(ColorUtilities.getSecondaryTextColor(context, night))
				setPadding(0, dp(8f), 0, 0)
			})
			for (pair in types.chunked(2)) addView(LinearLayout(context).apply {
				pair.forEachIndexed { index, type ->
					addView(SwitchCompat(context).apply {
						setText(type.name)
						textSize = 17f
						setTextColor(primary)
						minHeight = dp(48f)
						isChecked = type.key !in read(app.settings).types
						setOnCheckedChangeListener { _, use -> change(read(app.settings).withType(type.key, !use)) }
					}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (index > 0) marginStart = dp(32f) })
				}
			})
			addView(list)
			showLines()
		}
	}

	// On a line of a trip

	/** Opens the menu with a long press on [view], and with a tap when [tap]. */
	@JvmStatic
	fun attach(view: View, activity: MapActivity?, segment: TransportRouteResultSegment, night: Boolean, tap: Boolean) {
		if (activity == null || !canAvoid(segment)) return
		view.setOnLongClickListener {
			showMenu(it, activity, segment, night)
			true
		}
		if (tap) {
			view.setBackgroundResource(AndroidUtils.resolveAttribute(view.context, android.R.attr.selectableItemBackgroundBorderless))
			view.setOnClickListener { showMenu(it, activity, segment, night) }
		}
	}

	/** Three dots at the end of the row that was added last to [rows], for the line of [segment]. */
	@JvmStatic
	fun addButton(rows: ViewGroup, activity: MapActivity?, segment: TransportRouteResultSegment, night: Boolean) {
		val row = rows.getChildAt(rows.childCount - 1) as? FrameLayout ?: return
		if (activity == null || !canAvoid(segment)) return
		val context = row.context
		val size = AndroidUtils.dpToPx(context, 48f)
		// The name of the line ends before it
		row.getChildAt(0)?.setPaddingRelative(0, 0, AndroidUtils.dpToPx(context, 36f), 0)
		row.addView(ImageView(context).apply {
			setImageDrawable(activity.app.uiUtilities.getPaintedIcon(R.drawable.ic_overflow_menu_white,
				ColorUtilities.getDefaultIconColor(context, night)))
			scaleType = ImageView.ScaleType.CENTER
			contentDescription = context.getString(R.string.avoid_options)
			setBackgroundResource(AndroidUtils.resolveAttribute(context, android.R.attr.selectableItemBackgroundBorderless))
			setOnClickListener { showMenu(it, activity, segment, night) }
		}, FrameLayout.LayoutParams(size, size, Gravity.END or Gravity.CENTER_VERTICAL))
	}

	/** The user cannot avoid what they sit in. */
	private fun canAvoid(segment: TransportRouteResultSegment) = segment is ScheduledLeg && !OnBoard.isAboard(segment)

	private fun showMenu(anchor: View, activity: MapActivity, segment: TransportRouteResultSegment, night: Boolean) {
		val app = activity.app
		val type = types.firstOrNull { it.key == segment.route.type } ?: return
		val ref = segment.route.ref
		val menu = PopupMenu(UiUtilities.getThemedContext(activity, night), anchor, Gravity.END)
		fun add(title: String, avoid: (AvoidedRides) -> AvoidedRides) = menu.menu.add(title).setOnMenuItemClickListener {
			// The page of this trip makes no sense any more, the results do
			(activity.supportFragmentManager.findFragmentByTag(ChooseRouteFragment.TAG) as? ChooseRouteFragment)?.dismiss(true)
			save(app, avoid(read(app.settings)))
			true
		}
		// The branches of the REM share the track
		if (type.key != "light_rail") add(app.getString(R.string.avoid_line, AvoidedRides.name(ref))) { it.withLine(ref, true) }
		add(app.getString(type.avoidAll)) { it.withType(type.key, true) }
		menu.show()
	}
}

/** In place of the results when nothing is left without what the user avoids. */
class NothingLeftCard(activity: MapActivity) : WarningCard(activity) {
	init {
		imageId = R.drawable.ic_action_no_route
		title = activity.getString(R.string.avoid_nothing_left) + "\n" + AvoidChoices.label(activity, activity.app.settings).orEmpty()
		linkText = activity.getString(R.string.avoid_clear)
	}

	override fun onLinkClicked() = AvoidChoices.clear(app)
}
