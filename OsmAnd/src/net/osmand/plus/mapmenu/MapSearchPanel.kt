package net.osmand.plus.mapmenu

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.search.ShowQuickSearchMode
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.stm.NearbySection
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.widgets.LinearLayoutEx

/** Card at the bottom of the map: search field, directions and menu, and in transit profiles the next departures. Pull it up for Search, tap the handle for the menu. */
class MapSearchPanel @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
	LinearLayoutEx(context, attrs) {

	private val app = context.applicationContext as OsmandApplication
	private var mapActivity: MapActivity? = null
	private var shownNight: Boolean? = null
	private var shownModeKey: String? = null

	private val card = LinearLayout(context)
	private val handle = View(context)
	private val search = LinearLayout(context)
	private val searchIcon = ImageView(context)
	private val searchText = TextView(context)
	private val directions = circleButton(R.string.map_menu_directions)
	private val menu = circleButton(R.string.backToMenu)
	private val nearby = NearbySection(context)

	private val pull = CardRise.Pull(context)
	private var pulled: CardRise? = null
	private var nextOrigin: CardRise.Origin? = null
	private var nextHeld = false
	private var nextRise: CardRise? = null
	private var lastOrigin: CardRise.Origin? = null

	init {
		orientation = VERTICAL
		gravity = Gravity.CENTER_HORIZONTAL
		visibility = GONE
		clipToPadding = false
		setPadding(dp(8), dp(4), dp(8), dp(8))

		card.orientation = LinearLayout.VERTICAL
		card.elevation = dp(4).toFloat()
		card.isClickable = true
		addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

		// Lying down there is little height: the handle goes, the button still opens the menu
		val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
		if (!landscape) card.addView(handle, LinearLayout.LayoutParams(dp(36), dp(5)).apply {
			gravity = Gravity.CENTER_HORIZONTAL
			topMargin = dp(6)
		})

		val row = LinearLayout(context).apply {
			gravity = Gravity.CENTER_VERTICAL
			setPadding(dp(12), dp(if (landscape) 4 else 6), dp(10), dp(if (landscape) 4 else 10))
		}
		card.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

		search.gravity = Gravity.CENTER_VERTICAL
		search.isFocusable = true
		search.contentDescription = context.getString(R.string.search_button)
		searchIcon.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
		search.addView(searchIcon, LinearLayout.LayoutParams(dp(20), dp(20)))
		searchText.setText(R.string.search_button)
		searchText.textSize = 17f
		searchText.setPaddingRelative(dp(8), 0, 0, 0)
		search.addView(searchText)
		search.setOnClickListener { openSearch(origin()) }
		// 44 dp to see, 48 dp to touch, 8 dp between them
		row.addView(search, LinearLayout.LayoutParams(0, dp(48), 1f))
		row.addView(directions, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(6) })
		row.addView(menu, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4) })
		card.addView(nearby, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
		directions.setOnClickListener { mapActivity?.let {
			it.fragmentsHelper.dismissCardDialog()
			app.osmandMap.mapActions.doRoute()
		} }
		menu.setOnClickListener { openMenu() }
		card.setOnClickListener { openMenu() }
	}

	/** Tablets use one layout in both directions. Lying down, the card is as wide as the pages at the side of the map. */
	override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
		val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
		val most = resources.getDimensionPixelSize(R.dimen.dashboard_land_width)
		val width = if (landscape && MeasureSpec.getSize(widthMeasureSpec) > most)
			MeasureSpec.makeMeasureSpec(most, MeasureSpec.EXACTLY) else widthMeasureSpec
		super.onMeasure(width, heightMeasureSpec)
	}

	fun setMapActivity(activity: MapActivity?) {
		mapActivity = activity
	}

	/** Returns true when the panel is on screen, so the buttons it replaces can hide. */
	fun update(visible: Boolean, nightMode: Boolean): Boolean {
		val target = if (visible) View.VISIBLE else View.GONE
		if (visibility != target) visibility = target
		if (visible) applyStyle(nightMode)
		val transit = app.settings.applicationMode.isDerivedRoutingFrom(ApplicationMode.PUBLIC_TRANSPORT)
		nearby.update(transit && app.settings.NEARBY_DEPARTURES.get(), visible, nightMode, mapActivity)
		return visible
	}

	private fun applyStyle(nightMode: Boolean) {
		val mode = app.settings.applicationMode
		if (shownNight == nightMode && shownModeKey == mode.stringKey) return
		shownNight = nightMode
		shownModeKey = mode.stringKey

		fun color(id: Int) = ColorUtilities.getColor(context, id)
		val field = color(if (nightMode) R.color.search_field_background_dark else R.color.search_field_background_light)
		val hint = ColorUtilities.getSecondaryTextColor(context, nightMode)
		val active = ColorUtilities.getActiveColor(context, nightMode)
		card.background = rounded(ColorUtilities.getListBgColor(context, nightMode), 20)
		handle.background = rounded(color(if (nightMode) R.color.text_color_tertiary_dark else R.color.text_color_tertiary_light), 3)
		search.background = InsetDrawable(rounded(field, 12), 0, dp(2), 0, dp(2))
		search.setPadding(dp(12), 0, dp(12), 0)
		searchText.setTextColor(hint)
		searchIcon.setImageDrawable(app.uiUtilities.getPaintedIcon(R.drawable.ic_action_search_dark, hint))
		setCircle(directions, active)
		directions.setImageDrawable(app.uiUtilities.getPaintedIcon(R.drawable.ic_action_gdirections_dark, Color.WHITE))
		setCircle(menu, field)
		menu.setImageDrawable(app.uiUtilities.getPaintedIcon(R.drawable.ic_navigation_drawer, active))
	}

	/** Where a screen can grow from and go back to. Null when the card is not in view or nothing should move. */
	fun origin(): CardRise.Origin? {
		if (!isShown || width == 0 || !CardRise.isWanted(app)) return null
		// A keyboard on top of the map pushes the card up for as long as it is there
		if (ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true) return lastOrigin
		return CardRise.Origin(onScreen(card), onScreen(search), this).also { lastOrigin = it }
	}

	private fun onScreen(view: View): Rect {
		val at = IntArray(2)
		view.getLocationOnScreen(at)
		val left = at[0] - translationX.toInt()
		val top = at[1] - translationY.toInt()
		return Rect(left, top, left + view.width, top + view.height)
	}

	/** Opens Search out of [from], or the plain way without it. Returns the motion, if there is one. */
	fun openSearch(from: CardRise.Origin?, held: Boolean = false): CardRise? {
		val activity = mapActivity ?: return null
		activity.fragmentsHelper.dismissCardDialog()
		nextOrigin = from
		nextHeld = held
		activity.fragmentsHelper.showQuickSearch(ShowQuickSearchMode.NEW_IF_EXPIRED, false)
		// So the screen is there for the next move of the finger
		activity.supportFragmentManager.executePendingTransactions()
		nextOrigin = null
		return nextRise.also { nextRise = null }
	}

	/** For Search when it appears. Only [openSearch] sets it in motion, not a link or a quick action. */
	fun startRise(rise: CardRise) {
		val from = nextOrigin ?: return
		nextOrigin = null
		rise.open(from, nextHeld)
		if (rise.isMoving) nextRise = rise
	}

	/** Back in view after the menu has covered it. */
	fun appear() {
		if (CardRise.isWanted(app)) animate().alpha(1f).setDuration(150).start() else alpha = 1f
	}

	private fun openMenu() {
		MapActivity.clearPrevActivityIntent()
		mapActivity?.openDrawer()
	}

	override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
		pull.add(event)
		if (!pull.goes(up = true, event)) return false
		pulled = openSearch(origin(), held = true)
		return true
	}

	@SuppressLint("ClickableViewAccessibility")
	override fun onTouchEvent(event: MotionEvent): Boolean {
		val rise = pulled ?: return super.onTouchEvent(event)
		pull.add(event)
		rise.pullTo(-pull.down - pull.slop)
		if (pull.isEnd(event)) {
			pulled = null
			rise.release(if (event.actionMasked == MotionEvent.ACTION_CANCEL) 0f else pull.speedUp())
		}
		return true
	}

	private fun circleButton(@StringRes description: Int) = ImageView(context).apply {
		contentDescription = context.getString(description)
		scaleType = ImageView.ScaleType.CENTER_INSIDE
		isFocusable = true
	}

	/** A new background brings its own padding, so the padding comes after it. */
	private fun setCircle(button: ImageView, color: Int) {
		button.background = InsetDrawable(rounded(color, 22), dp(2))
		button.setPadding(dp(12), dp(12), dp(12), dp(12))
	}

	private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
		setColor(color)
		cornerRadius = dp(radius).toFloat()
	}

	private fun dp(value: Int) = AndroidUtils.dpToPx(context, value.toFloat())
}
