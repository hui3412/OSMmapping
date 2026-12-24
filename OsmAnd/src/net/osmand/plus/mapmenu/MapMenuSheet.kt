package net.osmand.plus.mapmenu

import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import net.osmand.aidlapi.OsmAndCustomizationConstants.DRAWER_DIVIDER_ID
import net.osmand.aidlapi.OsmAndCustomizationConstants.DRAWER_OSMAND_VERSION_ID
import net.osmand.aidlapi.OsmAndCustomizationConstants.DRAWER_SALE_ID
import net.osmand.aidlapi.OsmAndCustomizationConstants.DRAWER_SWITCH_PROFILE_ID
import net.osmand.aidlapi.OsmAndCustomizationConstants.DRAWER_CONFIGURE_PROFILE_ID
import net.osmand.data.LatLon
import net.osmand.data.SpecialPointType
import net.osmand.plus.OsmAndLocationProvider
import net.osmand.plus.OsmandApplication
import net.osmand.plus.R
import net.osmand.plus.activities.MapActivity
import net.osmand.plus.routepreparationmenu.AddPointBottomSheetDialog
import net.osmand.plus.routepreparationmenu.data.PointType
import net.osmand.plus.search.ShowQuickSearchMode
import net.osmand.plus.settings.backend.ApplicationMode
import net.osmand.plus.settings.enums.DayNightMode
import net.osmand.plus.settings.enums.ThemeUsageContext
import net.osmand.plus.settings.fragments.BaseSettingsFragment
import net.osmand.plus.settings.fragments.SettingsCards
import net.osmand.plus.settings.fragments.SettingsScreenType
import net.osmand.plus.stm.StmPlanner
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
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

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		val dialog = BottomSheetDialog(requireContext(), theme)
		dialog.behavior.skipCollapsed = false
		dialog.behavior.peekHeight = (resources.displayMetrics.heightPixels * 0.62f).toInt()
		dialog.behavior.maxWidth = dp(560)
		content = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
		val scroll = NestedScrollView(requireContext()).apply { addView(content) }
		ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
			view.setPadding(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom)
			insets
		}
		render(scroll)
		dialog.setContentView(scroll)
		dialog.setOnShowListener {
			(scroll.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)
			if (resources.displayMetrics.run { widthPixels > heightPixels }) {
				dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
			}
		}
		return dialog
	}

	private fun render(scroll: NestedScrollView) {
		val activity = activityOrNull ?: return
		night = app.daynightHelper.isNightMode(ThemeUsageContext.OVER_MAP)
		scroll.background = GradientDrawable().apply {
			setColor(ColorUtilities.getActivityBgColor(requireContext(), night))
			val r = dp(20).toFloat()
			cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
		}
		content.removeAllViews()
		content.setPadding(0, 0, 0, dp(24))
		val handleColor = if (night) R.color.text_color_tertiary_dark else R.color.text_color_tertiary_light
		content.addView(View(requireContext()).apply { background = rounded(color(handleColor), 3) },
			LinearLayout.LayoutParams(dp(36), dp(5)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(6) })

		val adapter = activity.mapActions.createNormalOptionsMenu()
		ContextMenuUtils.removeHiddenItems(adapter)
		ContextMenuUtils.hideExtraDividers(adapter)
		addLogo(activity)
		addSearch(activity)
		addPlaces(activity)
		if (adapter.getItemById(DRAWER_SWITCH_PROFILE_ID) != null) addProfiles(activity, scroll)
		addQuickSettings(activity, scroll, adapter.getItemById(DRAWER_CONFIGURE_PROFILE_ID) != null)
		addItems(adapter.visibleItems)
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

	private fun addSearch(activity: MapActivity) {
		val hint = ColorUtilities.getSecondaryTextColor(requireContext(), night)
		val field = color(if (night) R.color.search_field_background_dark else R.color.search_field_background_light)
		val row = LinearLayout(requireContext()).apply {
			gravity = Gravity.CENTER_VERTICAL
			setPadding(dp(12), 0, dp(12), 0)
			background = pressable(rounded(field, 12))
			contentDescription = getString(R.string.search_button)
			addView(ImageView(context).apply {
				setImageDrawable(app.uiUtilities.getPaintedIcon(R.drawable.ic_action_search_dark, hint))
			}, LinearLayout.LayoutParams(dp(20), dp(20)))
			addView(text(getString(R.string.search_button), 17f, hint).apply { setPaddingRelative(dp(8), 0, 0, 0) })
			setOnClickListener {
				dismiss()
				activity.fragmentsHelper.dismissCardDialog()
				activity.fragmentsHelper.showQuickSearch(ShowQuickSearchMode.NEW_IF_EXPIRED, false)
			}
		}
		content.addView(row, block(dp(44), dp(12)))
	}

	private fun addPlaces(activity: MapActivity) {
		val row = LinearLayout(requireContext()).apply { setPadding(dp(8), 0, dp(8), 0) }
		fun place(title: Int, icon: Int, tile: Int, click: () -> Unit, longClick: (() -> Unit)? = null) {
			row.addView(LinearLayout(requireContext()).apply {
				orientation = LinearLayout.VERTICAL
				gravity = Gravity.CENTER_HORIZONTAL
				background = pressable(rounded(Color.TRANSPARENT, 12))
				setPadding(dp(2), dp(6), dp(2), dp(6))
				contentDescription = getString(title)
				addView(ImageView(context).apply {
					background = rounded(color(tile), 26)
					setPadding(dp(14), dp(14), dp(14), dp(14))
					setImageDrawable(app.uiUtilities.getPaintedIcon(icon, Color.WHITE))
				}, LinearLayout.LayoutParams(dp(52), dp(52)))
				addView(text(getString(title), 12f, primary()).apply {
					gravity = Gravity.CENTER
					maxLines = 1
					ellipsize = android.text.TextUtils.TruncateAt.END
					setPadding(0, dp(6), 0, 0)
				})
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
			}, longClick = { AddPointBottomSheetDialog.showInstance(activity, pointType) })
		special(SpecialPointType.HOME, PointType.HOME, R.string.home_button, R.drawable.ic_action_home_dark)
		special(SpecialPointType.WORK, PointType.WORK, R.string.work_button, R.drawable.ic_action_work)
		place(R.string.shared_string_favorites, R.drawable.ic_action_favorite, R.color.settings_tile_orange, {
			settings.FAVORITES_TAB.set(R.string.shared_string_my_favorites)
			activity.startActivity(Intent(activity, app.appCustomization.myPlacesActivity)
				.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
		})
		place(R.string.map_menu_transit, R.drawable.ic_action_bus_dark, R.color.settings_tile_indigo, { StmPlanner.show(activity) })
		content.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
			ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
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
			BaseSettingsFragment.showInstance(activity, SettingsScreenType.MAIN_SETTINGS)
		}, chipParams())
		val strip = HorizontalScrollView(requireContext()).apply {
			isHorizontalScrollBarEnabled = false
			addView(row)
		}
		strip.post { selected?.let { strip.scrollTo((it.left - dp(16)).coerceAtLeast(0), 0) } }
		content.addView(strip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
			ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
	}

	private fun addQuickSettings(activity: MapActivity, scroll: NestedScrollView, showProfileSettings: Boolean) {
		val row = LinearLayout(requireContext()).apply { setPadding(dp(16), 0, dp(8), 0) }
		val active = ColorUtilities.getActiveColor(requireContext(), night)
		val voice = !settings.VOICE_MUTE.get()
		row.addView(chip(getString(R.string.map_menu_voice),
			if (voice) R.drawable.ic_action_volume_up else R.drawable.ic_action_volume_mute, voice, active) {
			settings.VOICE_MUTE.set(voice)
			render(scroll)
		}, chipParams())
		val darkMap = app.daynightHelper.isNightMode(ThemeUsageContext.MAP)
		row.addView(chip(getString(R.string.map_menu_dark_map), R.drawable.ic_action_map_night, darkMap, active) {
			settings.DAYNIGHT_MODE.set(if (darkMap) DayNightMode.DAY else DayNightMode.NIGHT)
			activity.refreshMapComplete()
			render(scroll)
		}, chipParams())
		if (showProfileSettings) row.addView(chip(getString(R.string.map_menu_profile_settings), R.drawable.ic_action_settings, false, active) {
			dismiss()
			activity.fragmentsHelper.dismissSettingsScreens()
			BaseSettingsFragment.showInstance(activity, SettingsScreenType.CONFIGURE_PROFILE, settings.applicationMode)
		}, chipParams())
		content.addView(HorizontalScrollView(requireContext()).apply {
			isHorizontalScrollBarEnabled = false
			addView(row)
		}, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
			ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
	}

	private fun addItems(items: List<ContextMenuItem>) {
		val skip = setOf(DRAWER_SWITCH_PROFILE_ID, DRAWER_CONFIGURE_PROFILE_ID)
		var card: LinearLayout? = null
		var index = 0
		for (item in items) {
			if (item.id in skip) continue
			if (item.id == DRAWER_DIVIDER_ID) {
				card = null
				continue
			}
			if (item.id == DRAWER_OSMAND_VERSION_ID) {
				content.addView(text(listOfNotNull(item.title, item.description).joinToString("\n"), 13f,
					ColorUtilities.getSecondaryTextColor(requireContext(), night)).apply {
					gravity = Gravity.CENTER
					setOnClickListener { click(item, it) }
				}, block(ViewGroup.LayoutParams.WRAP_CONTENT, dp(20)))
				card = null
				continue
			}
			if (item.title.isNullOrEmpty()) continue
			val group = card ?: LinearLayout(requireContext()).also {
				it.orientation = LinearLayout.VERTICAL
				it.background = rounded(ColorUtilities.getListBgColor(requireContext(), night), 12)
				it.clipToOutline = true
				content.addView(it, block(ViewGroup.LayoutParams.WRAP_CONTENT, dp(16)))
				card = it
			}
			if (group.childCount > 0) {
				group.addView(View(requireContext()).apply {
					setBackgroundColor(ColorUtilities.getDividerColor(context, night))
				}, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { marginStart = dp(60) })
			}
			group.addView(itemRow(item, tiles[index++ % tiles.size]))
		}
	}

	private fun itemRow(item: ContextMenuItem, tile: Int) = LinearLayout(requireContext()).apply {
		gravity = Gravity.CENTER_VERTICAL
		minimumHeight = dp(52)
		setPadding(dp(16), dp(6), dp(14), dp(6))
		background = pressable(ColorDrawable(Color.TRANSPARENT))
		val iconView = ImageView(context)
		if (item.icon != ContextMenuItem.INVALID_ID) {
			if (item.id == DRAWER_SALE_ID) iconView.setImageResource(item.icon)
			else iconView.setImageDrawable(SettingsCards.tile(context, item.icon, color(tile)))
		}
		addView(iconView, LinearLayout.LayoutParams(dp(30), dp(30)))
		addView(text(item.title, 17f, primary()).apply { setPaddingRelative(dp(14), 0, dp(8), 0) },
			LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
		if (item.id == DRAWER_SALE_ID && !item.secondaryDescription.isNullOrEmpty()) {
			addView(text(item.secondaryDescription, 15f, ColorUtilities.getActiveColor(context, night)))
		}
		addView(ImageView(context).apply { setImageResource(R.drawable.ic_settings_chevron) },
			LinearLayout.LayoutParams(dp(16), dp(16)))
		setOnClickListener { click(item, it) }
	}

	private fun click(item: ContextMenuItem, view: View) {
		activityOrNull?.fragmentsHelper?.dismissCardDialog()
		// The listener reads the row's position on screen, so it runs before the sheet goes away.
		item.itemClickListener?.onContextMenuClick(NO_ADAPTER, view, item, false)
		dismissAllowingStateLoss()
	}

	private fun chip(title: String, icon: Int, on: Boolean, accent: Int, click: () -> Unit) =
		LinearLayout(requireContext()).apply {
			gravity = Gravity.CENTER_VERTICAL
			minimumHeight = dp(40)
			setPadding(dp(12), dp(8), dp(14), dp(8))
			background = pressable(rounded(if (on) accent else ColorUtilities.getListBgColor(context, night), 20))
			isSelected = on
			contentDescription = title
			addView(ImageView(context).apply {
				setImageDrawable(app.uiUtilities.getPaintedIcon(icon, if (on) Color.WHITE else accent))
			}, LinearLayout.LayoutParams(dp(20), dp(20)))
			addView(text(title, 15f, if (on) Color.WHITE else primary()).apply { setPaddingRelative(dp(8), 0, 0, 0) })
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

		private val NO_ADAPTER = object : OnDataChangeUiAdapter {
			override fun onDataSetChanged() = Unit
			override fun onDataSetInvalidated() = Unit
			override fun onRefreshItem(itemId: String) = Unit
		}

		private val tiles = intArrayOf(R.color.settings_tile_blue, R.color.settings_tile_orange,
			R.color.settings_tile_green, R.color.settings_tile_indigo, R.color.settings_tile_red,
			R.color.settings_tile_teal, R.color.settings_tile_purple, R.color.settings_tile_gray)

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
