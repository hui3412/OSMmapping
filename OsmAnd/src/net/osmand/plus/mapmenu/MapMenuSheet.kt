package net.osmand.plus.mapmenu

import android.app.Dialog
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.TooltipCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import net.osmand.aidlapi.OsmAndCustomizationConstants.*
import net.osmand.data.LatLon
import net.osmand.data.SpecialPointType
import net.osmand.plus.OsmAndLocationProvider
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.AdditionalFeatures
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.plugins.PluginsFragment
import net.osmand.plus.routepreparationmenu.AddPointBottomSheetDialog
import net.osmand.plus.routepreparationmenu.data.PointType
import net.osmand.plus.search.ShowQuickSearchMode
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.enums.DayNightMode
import net.osmand.plus.settings.enums.ThemeUsageContext
import net.osmand.plus.settings.fragments.BaseSettingsFragment
import net.osmand.plus.settings.fragments.SettingsCards
import net.osmand.plus.settings.fragments.SettingsMode
import net.osmand.plus.settings.fragments.SettingsScreenType
import net.osmand.plus.stm.StmPlanner
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.OsmAndFormatter
import net.osmand.plus.widgets.ctxmenu.ContextMenuAdapter
import net.osmand.plus.widgets.ctxmenu.ContextMenuUtils
import net.osmand.plus.widgets.ctxmenu.callback.OnDataChangeUiAdapter
import net.osmand.plus.widgets.ctxmenu.data.ContextMenuItem

/**
 * Main menu, shown as a sheet over the map. The rows come from the same list as the old side menu,
 * so items hidden or reordered in "UI customization" stay that way.
 */
class MapMenuSheet : BottomSheetDialogFragment() {

	private val activityOrNull get() = activity as? MapActivity
	private val app get() = requireContext().applicationContext as OsmandApplication
	private val settings get() = app.settings
	private var night = false
	private lateinit var content: LinearLayout
	private lateinit var backToMain: OnBackPressedCallback
	private var page = Page.MAIN
	private val travelTimes by lazy { PlaceTravelTimes(app, ::showTravelTime) }
	private val placeTiles = HashMap<SpecialPointType, Pair<View, TextView>>()
	private var opened = false
	private var firstCard = true
	private var searchBar: View? = null
	private var rise: CardRise? = null
	private val mapCard get() = activityOrNull?.findViewById<MapSearchPanel>(R.id.map_search_panel)

	private enum class Page { MAIN, LIBRARY, EXTRAS }

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		night = app.daynightHelper.isNightMode(ThemeUsageContext.OVER_MAP)
		val dialog = MapSheetDialog(requireContext(), night)
		content = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
		val scroll = NestedScrollView(requireContext()).apply { addView(content) }
		savedInstanceState?.getString(PAGE)?.let { page = Page.valueOf(it) }
		render(scroll)
		backToMain = object : OnBackPressedCallback(page != Page.MAIN) {
			override fun handleOnBackPressed() = openPage(Page.MAIN, scroll)
		}
		dialog.setSheet(scroll)
		dialog.onBackPressedDispatcher.addCallback(this, backToMain)
		growFromCard(dialog, savedInstanceState != null)
		return dialog
	}

	/** The menu has a search bar at its top: it is the one of the card, which comes back when the menu goes. */
	private fun growFromCard(dialog: MapSheetDialog, restored: Boolean) {
		val sheet = dialog.findViewById<ViewGroup>(com.google.android.material.R.id.design_bottom_sheet) ?: return
		val window = dialog.window ?: return
		val rise = CardRise(sheet, window, null) { searchBar }
		this.rise = rise
		// The sheet is on the card now, so it goes without a second motion
		rise.onClosed = Runnable { dismissAllowingStateLoss() }
		dialog.closeSheet = { rise.close(mapCard?.origin()) }
		if (!restored) mapCard?.origin()?.let { rise.open(it, false) }
		if (!rise.isMoving) mapCard?.alpha = 0f
		dialog.behavior.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
			override fun onStateChanged(sheet: View, state: Int) = Unit
			override fun onSlide(sheet: View, offset: Float) {
				if (!rise.isMoving && offset < 0) mapCard?.alpha = (-2 * offset - 1).coerceIn(0f, 1f)
			}
		})
	}

	override fun onDismiss(dialog: DialogInterface) {
		mapCard?.appear()
		super.onDismiss(dialog)
	}

	override fun onDestroyView() {
		rise?.stop()
		mapCard?.appear()
		super.onDestroyView()
	}

	override fun onSaveInstanceState(outState: Bundle) {
		outState.putString(PAGE, page.name)
		super.onSaveInstanceState(outState)
	}

	override fun onStart() {
		super.onStart()
		opened = true
		travelTimes.start()
	}

	override fun onStop() {
		opened = false
		travelTimes.cancel()
		super.onStop()
	}

	// Closing takes a moment, and what was tapped may need the phone's full attention
	override fun dismiss() {
		travelTimes.cancel()
		super.dismiss()
	}

	override fun dismissAllowingStateLoss() {
		travelTimes.cancel()
		super.dismissAllowingStateLoss()
	}

	private fun showTravelTime(type: SpecialPointType, seconds: Int) {
		val (tile, label) = placeTiles[type] ?: return
		val time = OsmAndFormatter.getFormattedDuration(seconds.toLong(), app)
		label.text = time
		val name = getString(if (type == SpecialPointType.HOME) R.string.home_button else R.string.work_button)
		tile.contentDescription = getString(R.string.ltr_or_rtl_combine_via_comma, name, time)
	}

	private fun render(scroll: NestedScrollView) {
		val activity = activityOrNull ?: return
		night = app.daynightHelper.isNightMode(ThemeUsageContext.OVER_MAP)
		(dialog as? MapSheetDialog)?.setNight(night)
		content.removeAllViews()
		firstCard = true
		content.setPadding(0, 0, 0, dp(24))
		val handleColor = if (night) R.color.text_color_tertiary_dark else R.color.text_color_tertiary_light
		content.addView(View(requireContext()).apply { background = rounded(color(handleColor), 3) },
			LinearLayout.LayoutParams(dp(36), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(6) })

		val adapter = activity.mapActions.createNormalOptionsMenu()
		ContextMenuUtils.removeHiddenItems(adapter)
		ContextMenuUtils.hideExtraDividers(adapter)
		if (page != Page.MAIN) {
			addSubPage(activity, scroll, adapter)
			return
		}
		addLogo(activity)
		addSearch(activity, scroll)
		addPlaces(activity)
		if (adapter.getItemById(DRAWER_SWITCH_PROFILE_ID) != null) addProfiles(activity, scroll)
		addItems(adapter.visibleItems, scroll)
	}

	/** Logo set by another app through the OsmAnd API. */
	private fun addLogo(activity: MapActivity) {
		val logo = app.appCustomization.navDrawerLogo ?: return
		val url = app.appCustomization.navDrawerLogoUrl
		content.addView(ImageView(requireContext()).apply {
			setImageBitmap(logo)
			adjustViewBounds = true
			if (!url.isNullOrEmpty()) setOnClickListener { AndroidUtils.openUrl(activity, url, night) }
		}, block(ViewGroup.LayoutParams.WRAP_CONTENT, dp(12)))
	}

	private fun addSearch(activity: MapActivity, scroll: NestedScrollView) {
		val hint = ColorUtilities.getSecondaryTextColor(requireContext(), night)
		val field = color(if (night) R.color.search_field_background_dark else R.color.search_field_background_light)
		val search = LinearLayout(requireContext()).apply {
			gravity = Gravity.CENTER_VERTICAL
			background = InsetDrawable(pressable(rounded(field, 12)), 0, dp(2), 0, dp(2))
			setPadding(dp(12), 0, dp(12), 0)
			contentDescription = getString(R.string.search_button)
			addView(ImageView(context).apply {
				setImageDrawable(app.uiUtilities.getPaintedIcon(R.drawable.ic_action_search_dark, hint))
			}, LinearLayout.LayoutParams(dp(20), dp(20)))
			addView(text(getString(R.string.search_button), 17f, hint).apply { setPaddingRelative(dp(8), 0, 0, 0) })
			setOnClickListener { openSearch(activity, this) }
		}
		searchBar = search
		val row = LinearLayout(requireContext())
		row.addView(search, LinearLayout.LayoutParams(0, dp(48), 1f))
		addQuickSettings(activity, scroll, row)
		content.addView(row, block(dp(48), dp(10)).apply {
			// Setting only one of them drops the other
			marginStart = dp(16)
			marginEnd = dp(14)
		})
	}

	/** The bar goes on to Search, which covers the menu before that one closes. */
	private fun openSearch(activity: MapActivity, bar: View) {
		val sheet = dialog?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
		val from = if (sheet == null || !CardRise.isWanted(app)) null else
			CardRise.Origin(onScreen(sheet), onScreen(bar), null) { if (isAdded) dismissAllowingStateLoss() }
		val card = mapCard
		if (card == null) {
			dismiss()
			activity.fragmentsHelper.dismissCardDialog()
			activity.fragmentsHelper.showQuickSearch(ShowQuickSearchMode.NEW_IF_EXPIRED, false)
		} else if (card.openSearch(from) == null) {
			dismiss()
		}
	}

	private fun onScreen(view: View): Rect {
		val at = IntArray(2)
		view.getLocationOnScreen(at)
		return Rect(at[0], at[1], at[0] + view.width, at[1] + view.height)
	}

	private fun addPlaces(activity: MapActivity) {
		val row = LinearLayout(requireContext()).apply { setPadding(dp(8), 0, dp(8), 0) }
		placeTiles.clear()
		fun place(title: Int, icon: Int, tile: Int, click: () -> Unit, longClick: (() -> Unit)? = null,
			type: SpecialPointType? = null) {
			row.addView(LinearLayout(requireContext()).apply {
				orientation = LinearLayout.VERTICAL
				gravity = Gravity.CENTER_HORIZONTAL
				background = pressable(rounded(Color.TRANSPARENT, 12))
				setPadding(dp(2), dp(4), dp(2), dp(4))
				contentDescription = getString(title)
				addView(ImageView(context).apply {
					background = rounded(color(tile), 22)
					setPadding(dp(11), dp(11), dp(11), dp(11))
					setImageDrawable(app.uiUtilities.getPaintedIcon(icon, Color.WHITE))
				}, LinearLayout.LayoutParams(dp(44), dp(44)))
				addView(text(getString(title), 13f, primary()).apply {
					gravity = Gravity.CENTER
					maxLines = 1
					ellipsize = android.text.TextUtils.TruncateAt.END
					setPadding(0, dp(4), 0, 0)
				})
				val seconds = type?.let { travelTimes.seconds(it) }
				if (type != null && seconds != null) {
					// The line is there from the start, so nothing moves when the time comes in
					val time = text("", 13f, ColorUtilities.getSecondaryTextColor(context, night)).apply {
						gravity = Gravity.CENTER
						// With large letters "1 h 25 min" takes two lines, and one would drop the "min"
						maxLines = 2
						importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
					}
					addView(time)
					placeTiles[type] = this to time
					if (seconds > 0) showTravelTime(type, seconds)
				}
				setOnClickListener { dismiss(); click() }
				if (longClick != null) setOnLongClickListener { dismiss(); longClick(); true }
			}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
		}
		fun special(type: SpecialPointType, pointType: PointType, title: Int, icon: Int) =
			place(title, icon, R.color.settings_tile_blue, click = {
				val point = app.favoritesHelper.getSpecialPoint(type)
				if (point == null) {
					AddPointBottomSheetDialog.showInstance(activity, pointType)
				} else {
					app.targetPointsHelper.navigateToPoint(LatLon(point.latitude, point.longitude), true, -1,
						point.getPointDescription(app))
					app.osmandMap.mapActions.enterRoutePlanningMode(null, null)
					OsmAndLocationProvider.requestFineLocationPermissionIfNeeded(activity)
				}
			}, longClick = { AddPointBottomSheetDialog.showInstance(activity, pointType) }, type = type)
		special(SpecialPointType.HOME, PointType.HOME, R.string.home_button, R.drawable.ic_action_home_dark)
		special(SpecialPointType.WORK, PointType.WORK, R.string.work_button, R.drawable.ic_action_work)
		place(R.string.shared_string_favorites, R.drawable.ic_action_favorite, R.color.settings_tile_orange, {
			settings.FAVORITES_TAB.set(R.string.shared_string_my_favorites)
			activity.startActivity(Intent(activity, app.appCustomization.myPlacesActivity)
				.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
		})
		place(R.string.map_menu_transit, R.drawable.ic_action_bus_dark, R.color.settings_tile_indigo, { StmPlanner.show(activity) })
		content.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
			ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
		if (opened) travelTimes.start()
	}

	private fun addProfiles(activity: MapActivity, scroll: NestedScrollView) {
		val current = settings.applicationMode
		val row = LinearLayout(requireContext()).apply { setPadding(dp(16), 0, dp(8), 0) }
		var selected: View? = null
		for (mode in ApplicationMode.values(app)) {
			val on = mode == current
			val chip = chip(mode.toHumanString(), mode.iconRes, on, mode.getProfileColor(night)) {
				if (!on) {
					settings.setApplicationMode(mode)
					render(scroll)
				}
			}
			if (on) selected = chip
			row.addView(chip, chipParams())
		}
		row.addView(chip(getString(R.string.shared_string_manage), R.drawable.ic_action_edit_dark, false,
			ColorUtilities.getActiveColor(requireContext(), night)) {
			dismiss()
			BaseSettingsFragment.showInstance(activity, SettingsScreenType.MODES)
		}, chipParams())
		val strip = HorizontalScrollView(requireContext()).apply {
			isHorizontalScrollBarEnabled = false
			addView(row)
		}
		strip.post { selected?.let { strip.scrollTo((it.left - dp(16)).coerceAtLeast(0), 0) } }
		content.addView(strip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
			ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
	}

	/** Voice and dark map, beside Search. */
	private fun addQuickSettings(activity: MapActivity, scroll: NestedScrollView, row: LinearLayout) {
		// Browse map does not speak, so there this is the voice of the mode it goes to
		val voiceMode = SettingsMode.forRoutes(app)
		val voice = !settings.VOICE_MUTE.getModeValue(voiceMode)
		val voiceName = getString(R.string.map_menu_voice)
		row.addView(toggle(if (voiceMode == settings.applicationMode) voiceName else voiceName + " · " + voiceMode.toHumanString(),
			if (voice) R.drawable.ic_action_volume_up else R.drawable.ic_action_volume_mute, voice) {
			settings.VOICE_MUTE.setModeValue(voiceMode, voice)
			render(scroll)
		}, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(6) })
		val darkMap = app.daynightHelper.isNightMode(ThemeUsageContext.MAP)
		row.addView(toggle(getString(R.string.map_menu_dark_map), R.drawable.ic_action_map_night, darkMap) {
			// Back to following the sun where that is normal for this mode, unless it would not change anything now
			settings.DAYNIGHT_MODE.resetModeToDefault(settings.applicationMode)
			if (app.daynightHelper.isNightMode(ThemeUsageContext.MAP) == darkMap) {
				settings.DAYNIGHT_MODE.set(if (darkMap) DayNightMode.DAY else DayNightMode.NIGHT)
			}
			activity.refreshMapComplete()
			render(scroll)
		}, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(4) })
	}

	/** A round switch of 44 dp: filled when it is on. A long press shows its name. */
	private fun toggle(title: String, icon: Int, on: Boolean, click: () -> Unit) = ImageView(requireContext()).apply {
		val active = ColorUtilities.getActiveColor(context, night)
		background = InsetDrawable(pressable(rounded(if (on) active else ColorUtilities.getListBgColor(context, night), 22)), dp(2))
		scaleType = ImageView.ScaleType.CENTER_INSIDE
		setPadding(dp(12), dp(12), dp(12), dp(12))
		setImageDrawable(app.uiUtilities.getPaintedIcon(icon, if (on) Color.WHITE else active))
		contentDescription = title
		TooltipCompat.setTooltipText(this, title)
		// Read aloud as a switch that is on or off
		ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
			override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
				super.onInitializeAccessibilityNodeInfo(host, info)
				info.className = Switch::class.java.name
				info.isCheckable = true
				info.isChecked = on
			}
		})
		setOnClickListener { click() }
	}

	private fun addItems(items: List<ContextMenuItem>, scroll: NestedScrollView) {
		var libraryShown = false
		val main = ArrayList<View>()
		val setup = ArrayList<View>()
		for (item in items) {
			val id = item.id ?: ""
			when {
				id in libraryIds -> if (!libraryShown) {
					libraryShown = true
					main.add(row(getString(R.string.menu_library), getString(R.string.menu_library_descr),
						R.drawable.ic_action_favorite, R.color.settings_tile_orange) { openPage(Page.LIBRARY, scroll) })
				}
				id in elsewhereIds || isExtra(item) || item.title.isNullOrEmpty() -> Unit
				id in setupIds -> setup.add(itemRow(item))
				else -> main.add(itemRow(item))
			}
		}
		val extras = row(getString(R.string.menu_extras), getString(R.string.menu_extras_descr),
			R.drawable.ic_extension_dark, R.color.settings_tile_purple) { openPage(Page.EXTRAS, scroll) }
		val settingsRow = setup.indexOfFirst { it.tag == DRAWER_SETTINGS_ID }
		setup.add(if (settingsRow >= 0) settingsRow else setup.size, extras)
		main.add(row(getString(R.string.backtrack), getString(R.string.backtrack_descr), R.drawable.ic_action_undo_dark,
			R.color.settings_tile_red) {
			val activity = activityOrNull
			dismiss()
			if (activity != null) {
				activity.fragmentsHelper.dismissSettingsScreens()
				BaseSettingsFragment.showInstance(activity, SettingsScreenType.BACKTRACK)
			}
		})
		addCard(main)
		addCard(setup)
	}

	private fun isExtra(item: ContextMenuItem) = item.id !in tiles && item.id !in elsewhereIds &&
		item.id !in libraryIds && !item.title.isNullOrEmpty()

	private fun openPage(target: Page, scroll: NestedScrollView) {
		page = target
		backToMain.isEnabled = target != Page.MAIN
		render(scroll)
		scroll.scrollTo(0, 0)
	}

	private fun addSubPage(activity: MapActivity, scroll: NestedScrollView, visible: ContextMenuAdapter) {
		val title = getString(if (page == Page.LIBRARY) R.string.menu_library else R.string.menu_extras)
		content.addView(LinearLayout(requireContext()).apply {
			gravity = Gravity.CENTER_VERTICAL
			addView(ImageView(context).apply {
				setImageResource(AndroidUtils.getNavigationIconResId(context))
				scaleType = ImageView.ScaleType.CENTER
				background = pressable(rounded(Color.TRANSPARENT, 24))
				contentDescription = getString(R.string.access_shared_string_navigate_up)
				setOnClickListener { openPage(Page.MAIN, scroll) }
			}, LinearLayout.LayoutParams(dp(48), dp(48)))
			addView(text(title, 24f, primary()).apply {
				typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
				ViewCompat.setAccessibilityHeading(this, true)
			})
		}, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)).apply {
			topMargin = dp(4); marginStart = dp(4)
		})
		if (page == Page.LIBRARY) addLibrary(activity) else addExtras(activity, visible)
	}

	private fun addLibrary(activity: MapActivity) {
		// Some of these are hidden in the menu by default, so they come from the full list
		val all = activity.mapActions.createNormalOptionsMenu()
		fun entry(id: String, descr: String?, icon: Int, tile: Int): View? {
			val item = all.getItemById(id) ?: return null
			if (!app.appCustomization.isFeatureEnabled(id)) return null
			return row(item.title, descr, icon, tile) { click(item, it) }
		}
		fun counted(count: Int, descr: Int) = if (count > 0) "$count · " + getString(descr) else getString(descr)
		addCard(listOfNotNull(
			entry(DRAWER_FAVORITES_ID, counted(app.favoritesHelper.favouritePoints.size, R.string.library_favorites_descr),
				R.drawable.ic_action_favorite, R.color.settings_tile_orange),
			entry(DRAWER_MAP_MARKERS_ID, counted(app.mapMarkersHelper.mapMarkers.size, R.string.library_markers_descr),
				R.drawable.ic_action_flag, R.color.settings_tile_red),
			entry(DRAWER_TRACKS_ID, getString(R.string.library_tracks_descr),
				R.drawable.ic_action_polygom_dark, R.color.settings_tile_green)))
		addCard(listOfNotNull(
			entry(DRAWER_AV_NOTES_ID, null, R.drawable.ic_action_folder_av_notes, R.color.settings_tile_purple),
			entry(DRAWER_OSM_EDITS_ID, null, R.drawable.ic_action_folder_osm_notes, R.color.settings_tile_teal),
			all.getItemById(DRAWER_MY_PLACES_ID)?.let { item ->
				row(getString(R.string.library_all), getString(R.string.library_all_descr),
					R.drawable.ic_action_folder, R.color.settings_tile_gray) { click(item, it) }
			}))
	}

	private fun addExtras(activity: MapActivity, visible: ContextMenuAdapter) {
		val rows = visible.visibleItems.filter { isExtra(it) || it.id == DRAWER_TRAVEL_GUIDES_ID }.map { itemRow(it) }
		addCard(rows)
		addCard(listOf(row(getString(R.string.menu_manage_extras), null, R.drawable.ic_extension_dark,
			R.color.settings_tile_gray) {
			dismiss()
			PluginsFragment.showInstance(activity.supportFragmentManager)
		}))
	}

	private fun addCard(rows: List<View>) {
		if (rows.isEmpty()) return
		val card = LinearLayout(requireContext()).apply {
			orientation = LinearLayout.VERTICAL
			background = rounded(ColorUtilities.getListBgColor(context, night), 14)
			clipToOutline = true
		}
		for ((index, view) in rows.withIndex()) {
			if (index > 0) card.addView(View(requireContext()).apply {
				setBackgroundColor(ColorUtilities.getDividerColor(context, night))
			}, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(60) })
			card.addView(view)
		}
		content.addView(card, block(ViewGroup.LayoutParams.WRAP_CONTENT, dp(if (firstCard) 8 else 12)))
		firstCard = false
	}

	private fun itemRow(item: ContextMenuItem) =
		row(if (item.id == DRAWER_DIRECTIONS_ID) getString(R.string.map_menu_directions) else item.title,
			null, item.icon, tiles[item.id] ?: R.color.settings_tile_gray) { click(item, it) }
			.apply { tag = item.id }

	private fun row(title: String?, descr: String?, icon: Int, tile: Int, click: (View) -> Unit) =
		LinearLayout(requireContext()).apply {
			gravity = Gravity.CENTER_VERTICAL
			minimumHeight = dp(48)
			setPadding(dp(16), dp(6), dp(14), dp(6))
			background = pressable(ColorDrawable(Color.TRANSPARENT))
			val iconView = ImageView(context)
			if (icon != ContextMenuItem.INVALID_ID && icon != 0) {
				iconView.setImageDrawable(SettingsCards.tile(context, icon, color(tile)))
			}
			addView(iconView, LinearLayout.LayoutParams(dp(30), dp(30)))
			val name = text(title, 17f, primary())
			val details = descr?.let { text(it, 13f, ColorUtilities.getSecondaryTextColor(context, night)) }
			// At the right when both fit, or else (long words, large letters) below the name
			val beside = details != null &&
				name.paint.measureText(title ?: "") + details.paint.measureText(details.text.toString()) + dp(12) <= rowTextWidth()
			addView(LinearLayout(context).apply {
				orientation = if (beside) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
				gravity = Gravity.CENTER_VERTICAL
				setPaddingRelative(dp(14), 0, dp(8), 0)
				addView(name)
				if (details != null && beside) {
					details.gravity = Gravity.END
					addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
				} else if (details != null) {
					addView(details)
				}
			}, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
			addView(ImageView(context).apply { setImageResource(R.drawable.ic_settings_chevron) },
				LinearLayout.LayoutParams(dp(16), dp(16)))
			setOnClickListener { click(it) }
		}

	/** What a row has for its words: the sheet without the margins, the icon and the arrow. */
	private fun rowTextWidth() = resources.displayMetrics.widthPixels.coerceAtMost(dp(560)) - dp(2 * 16 + 16 + 30 + 14 + 8 + 16 + 14)

	private fun click(item: ContextMenuItem, view: View) {
		activityOrNull?.fragmentsHelper?.dismissCardDialog()
		// The listener reads the row's position on screen, so it runs before the sheet goes away.
		item.itemClickListener?.onContextMenuClick(NO_ADAPTER, view, item, false)
		dismissAllowingStateLoss()
	}

	private fun chip(title: String, icon: Int, on: Boolean, accent: Int, click: () -> Unit) =
		LinearLayout(requireContext()).apply {
			gravity = Gravity.CENTER_VERTICAL
			minimumHeight = dp(48)
			// 40 dp to see, 48 dp to touch
			background = InsetDrawable(
				pressable(rounded(if (on) accent else ColorUtilities.getListBgColor(context, night), 20)), 0, dp(4), 0, dp(4))
			setPadding(dp(12), dp(8), dp(14), dp(8))
			isSelected = on
			contentDescription = title
			// White cannot be read on a light profile colour such as yellow
			val ink = if (ColorUtils.calculateContrast(Color.WHITE, accent or Color.BLACK) < 2.5) Color.BLACK else Color.WHITE
			addView(ImageView(context).apply {
				setImageDrawable(app.uiUtilities.getPaintedIcon(icon, if (on) ink else accent))
			}, LinearLayout.LayoutParams(dp(20), dp(20)))
			addView(text(title, 15f, if (on) ink else primary()).apply { setPaddingRelative(dp(8), 0, 0, 0) })
			setOnClickListener { click() }
		}

	private fun chipParams() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
		ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) }

	private fun block(height: Int, top: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)
		.apply { setMargins(dp(16), top, dp(16), 0) }

	private fun text(value: String?, size: Float, color: Int) = TextView(requireContext()).apply {
		text = value
		textSize = size
		setTextColor(color)
	}

	private fun primary() = ColorUtilities.getPrimaryTextColor(requireContext(), night)
	private fun color(id: Int) = ColorUtilities.getColor(requireContext(), id)
	private fun dp(value: Int) = AndroidUtils.dpToPx(requireContext(), value.toFloat())
	private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
		setColor(color)
		cornerRadius = dp(radius).toFloat()
	}
	private fun pressable(shape: Drawable): Drawable = RippleDrawable(
		android.content.res.ColorStateList.valueOf(if (night) 0x33FFFFFF else 0x1F000000), shape, ColorDrawable(Color.WHITE)
			.takeIf { shape is ColorDrawable })

	companion object {
		const val TAG = "MapMenuSheet"
		private const val PAGE = "page"

		private val NO_ADAPTER = object : OnDataChangeUiAdapter {
			override fun onDataSetChanged() = Unit
			override fun onDataSetInvalidated() = Unit
			override fun onRefreshItem(itemId: String) = Unit
		}

		private val libraryIds = setOf(DRAWER_MY_PLACES_ID, DRAWER_FAVORITES_ID, DRAWER_TRACKS_ID,
			DRAWER_MAP_MARKERS_ID, DRAWER_AV_NOTES_ID, DRAWER_OSM_EDITS_ID)

		/** Shown at the top of the sheet, on the Extras page or in Settings instead. */
		private val elsewhereIds = setOf(DRAWER_SWITCH_PROFILE_ID, DRAWER_CONFIGURE_PROFILE_ID, DRAWER_DIVIDER_ID,
			DRAWER_SEARCH_ID, DRAWER_SALE_ID, DRAWER_BACKUP_RESTORE_ID, DRAWER_LIVE_UPDATES_ID, DRAWER_TRAVEL_GUIDES_ID,
			DRAWER_PLUGINS_ID, DRAWER_HELP_ID, DRAWER_OSMAND_VERSION_ID, DRAWER_CONFIGURE_MAP_ID, DRAWER_CONFIGURE_SCREEN_ID,
			AdditionalFeatures.ID)

		private val setupIds = setOf(DRAWER_DOWNLOAD_MAPS_ID, DRAWER_SETTINGS_ID)

		/** OsmAnd's own entries; anything not listed comes from a plugin or another app and goes to Extras. */
		private val tiles = mapOf(
			DRAWER_DASHBOARD_ID to R.color.settings_tile_gray,
			DRAWER_DIRECTIONS_ID to R.color.settings_tile_blue,
			DRAWER_TRIP_RECORDING_ID to R.color.settings_tile_red,
			DRAWER_MEASURE_DISTANCE_ID to R.color.settings_tile_green,
			DRAWER_DOWNLOAD_MAPS_ID to R.color.settings_tile_teal,
			DRAWER_SETTINGS_ID to R.color.settings_tile_gray)

		@JvmStatic
		fun find(activity: MapActivity) =
			activity.supportFragmentManager.findFragmentByTag(TAG) as? MapMenuSheet

		@JvmStatic
		fun show(activity: MapActivity) {
			val manager = activity.supportFragmentManager
			if (!manager.isStateSaved && find(activity) == null) MapMenuSheet().show(manager, TAG)
		}

		@JvmStatic
		fun hide(activity: MapActivity) {
			find(activity)?.dismissAllowingStateLoss()
		}
	}
}
