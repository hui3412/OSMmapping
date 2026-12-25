package net.osmand.plus.settings.fragments;

import static net.osmand.aidlapi.OsmAndCustomizationConstants.DRAWER_TRAVEL_GUIDES_ID;
import static net.osmand.plus.backup.ui.BackupUiUtils.getLastBackupTimeDescription;
import static net.osmand.plus.importfiles.ImportType.SETTINGS;
import static net.osmand.plus.profiles.SelectProfileBottomSheet.PROFILES_LIST_UPDATED_ARG;
import static net.osmand.plus.profiles.SelectProfileBottomSheet.PROFILE_KEY_ARG;

import android.graphics.drawable.Drawable;
import android.content.Intent;
import android.os.Bundle;

import androidx.annotation.ColorRes;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceViewHolder;
import androidx.preference.TwoStatePreference;

import net.osmand.plus.R;
import net.osmand.plus.activities.MapActivity;
import net.osmand.plus.dashboard.DashboardType;
import net.osmand.plus.help.HelpActivity;
import net.osmand.plus.liveupdates.LiveUpdatesFragment;
import net.osmand.plus.profiles.RouteIconOrder;
import net.osmand.plus.widgets.ctxmenu.data.ContextMenuItem;
import net.osmand.plus.plugins.PluginsFragment;
import net.osmand.plus.settings.fragments.configureitems.ConfigureMenuRootFragment;
import net.osmand.plus.views.mapwidgets.configure.dialogs.ConfigureScreenFragment;
import net.osmand.plus.backup.ui.BackupAuthorizationFragment;
import net.osmand.plus.backup.ui.BackupCloudFragment;
import net.osmand.plus.helpers.AndroidUiHelper;
import net.osmand.plus.profiles.SelectBaseProfileBottomSheet;
import net.osmand.plus.profiles.SelectProfileBottomSheet.OnSelectProfileCallback;
import net.osmand.plus.profiles.data.ProfileDataUtils;
import net.osmand.plus.settings.backend.ApplicationMode;
import net.osmand.plus.settings.fragments.profileappearance.ProfileAppearanceFragment;
import net.osmand.plus.settings.preferences.SwitchPreferenceEx;
import net.osmand.plus.settings.purchase.PurchasesFragment;
import net.osmand.plus.update.AppUpdate;
import net.osmand.plus.update.UpdateText;
import net.osmand.plus.utils.ColorUtilities;
import net.osmand.util.Algorithms;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class MainSettingsFragment extends BaseSettingsFragment implements OnSelectProfileCallback {

	public static final String TAG = MainSettingsFragment.class.getName();

	private static final String BACKUP_AND_RESTORE = "backup_and_restore";
	private static final String APP_PROFILES = "app_profiles";
	private static final String PURCHASES_SETTINGS = "purchases_settings";
	private static final String CREATE_PROFILE = "create_profile";
	private static final String REORDER_PROFILES = "reorder_profiles";
	private static final String EXPORT_TO_FILE = "export_to_file";
	private static final String IMPORT_FROM_FILE = "import_from_file";

	// The big topics opened from the front page. They share its rows; each shows the ones in its own XML.
	/** Travel modes and automatic driving mode. */
	public static class Modes extends MainSettingsFragment {
	}

	/** How the map looks and behaves. */
	public static class MapPage extends MainSettingsFragment {
	}

	/** OsmAnd's own online services. */
	public static class OsmAndServices extends MainSettingsFragment {
	}

	private List<ApplicationMode> allAppModes;
	private Set<ApplicationMode> availableAppModes;

	@Override
	public void onCreate(@Nullable Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		AppUpdate.follow(this, app, this::showAbout);
	}

	private void showAbout() {
		Preference about = findPreference("main_about");
		if (about != null) {
			about.setSummary(UpdateText.about(requireContext(), AppUpdate.get(app).getState()));
		}
	}

	@Override
	@ColorRes
	protected int getBackgroundColorRes() {
		return ColorUtilities.getActivityBgColorId(isNightMode());
	}

	@Override
	protected void setupPreferences() {
		allAppModes = new ArrayList<>(ApplicationMode.allPossibleValues());
		availableAppModes = new LinkedHashSet<>(ApplicationMode.values(app));
		tile("main_routes", R.drawable.ic_action_gdirections_dark, R.color.settings_tile_blue);
		tile("main_voice", R.drawable.ic_action_volume_up, R.color.settings_tile_red);
		tile(settings.AUTO_DRIVING.getId(), R.drawable.ic_action_car_dark, R.color.settings_tile_blue);
		AutoDrivingSettings.setup(this);
		tile("main_travel", R.drawable.ic_action_bus_dark, R.color.settings_tile_indigo);
		tile(settings.SMOOTH_ZOOM.getId(), R.drawable.ic_action_layers, R.color.settings_tile_teal);
		tile("main_backtrack", R.drawable.ic_action_undo_dark, R.color.settings_tile_red);
		tile("main_modes", R.drawable.ic_action_mixed_transport, R.color.settings_tile_orange);
		tile("main_live", R.drawable.ic_action_map_update, R.color.settings_tile_green);
		tile("main_travel_guides", R.drawable.ic_action_travel, R.color.settings_tile_purple);
		tile(settings.SHOW_OSMAND_OFFERS.getId(), R.drawable.ic_action_alert_circle, R.color.settings_tile_gray);
		tile("main_about", R.drawable.ic_action_info_dark, R.color.settings_tile_gray);
		showAbout();
		tile("main_map_look", R.drawable.ic_action_layers, R.color.settings_tile_green);
		tile("main_buttons", R.drawable.ic_configure_screen_dark, R.color.settings_tile_indigo);
		tile(settings.MAP_SEARCH_PANEL.getId(), R.drawable.ic_action_search_dark, R.color.settings_tile_gray);
		tile("main_downloads", R.drawable.ic_action_import, R.color.settings_tile_teal);
		tile("main_display", R.drawable.ic_action_sun, R.color.settings_tile_blue);
		tile("global_settings", R.drawable.ic_action_settings, R.color.settings_tile_gray);
		tile("main_menu_items", R.drawable.ic_action_ui_customization, R.color.settings_tile_purple);
		tile("main_plugins", R.drawable.ic_extension_dark, R.color.settings_tile_green);
		tile(PURCHASES_SETTINGS, R.drawable.ic_action_purchases, R.color.settings_tile_orange);
		tile("main_help", R.drawable.ic_action_help, R.color.settings_tile_blue);
		tile(BACKUP_AND_RESTORE, R.drawable.ic_action_cloud_upload, R.color.settings_tile_teal);
		tile("main_mode_page", R.drawable.ic_action_car_dark, R.color.settings_tile_blue);
		tile("main_map", R.drawable.ic_action_layers, R.color.settings_tile_green);
		tile("main_backup", R.drawable.ic_action_save_to_file, R.color.settings_tile_teal);
		tile("main_osmand", R.drawable.ic_action_cloud_upload, R.color.settings_tile_orange);
		for (String category : new String[] {"group_auto", APP_PROFILES}) {
			Preference preference = findPreference(category);
			if (preference != null) {
				preference.setIconSpaceReserved(false);
			}
		}
		Preference modes = findPreference("main_mode_page");
		if (modes != null) {
			modes.setSummary(settings.getApplicationMode().toHumanString());
			showValues();
		}
		setupBackupAndRestorePref();
		PreferenceCategory profiles = findPreference(APP_PROFILES);
		if (profiles != null) {
			setupAppProfiles(profiles);
		}
		int active = ColorUtilities.getActiveColorId(isNightMode());
		icon(CREATE_PROFILE, R.drawable.ic_action_plus, active);
		icon(REORDER_PROFILES, R.drawable.ic_action_edit_dark, active);
		icon(EXPORT_TO_FILE, R.drawable.ic_action_save_to_file, active);
		icon(IMPORT_FROM_FILE, R.drawable.ic_action_read_from_file, active);
	}

	/** What is set now, next to the topics of the front page. */
	private void showValues() {
		ApplicationMode mode = SettingsMode.forRoutes(app);
		String name = mode.toHumanString();
		requirePreference("main_routes").setSummary(name);
		int voice = settings.VOICE_MUTE.getModeValue(mode) ? R.string.settings_voice_off
				: !mode.supportsDrivingAlerts() ? R.string.settings_voice_on
				: settings.DRIVING_TONES.getModeValue(mode) ? R.string.settings_voice_and_beeps : R.string.settings_voice_only;
		requirePreference("main_voice").setSummary(getString(voice) + " · " + name);
		requirePreference("main_display").setSummary(settings.getApplicationMode().toHumanString());
		requirePreference("main_backtrack").setSummary(settings.BACKTRACK_ON.get() ? R.string.shared_string_on : R.string.shared_string_off);
		requirePreference("main_backup").setSummary(settings.WEEKLY_BACKUP.get() ? R.string.settings_weekly : R.string.shared_string_off);
	}

	private void tile(@NonNull String key, @DrawableRes int iconId, @ColorRes int colorId) {
		Preference preference = findPreference(key);
		if (preference != null) {
			preference.setIcon(SettingsCards.tile(requireContext(), iconId, getColor(colorId)));
		}
	}

	private void icon(@NonNull String key, @DrawableRes int iconId, @ColorRes int colorId) {
		Preference preference = findPreference(key);
		if (preference != null) {
			preference.setIcon(getIcon(iconId, colorId));
		}
	}

	@Override
	protected void onBindPreferenceViewHolder(@NonNull Preference preference, @NonNull PreferenceViewHolder holder) {
		super.onBindPreferenceViewHolder(preference, holder);

		String key = preference.getKey();
		boolean visible = !ApplicationMode.DEFAULT.getStringKey().equals(key);
		AndroidUiHelper.updateVisibility(holder.findViewById(R.id.switchWidget), visible);
	}

	@Override
	public boolean onPreferenceChange(Preference preference, Object newValue) {
		ApplicationMode applicationMode = ApplicationMode.valueOfStringKey(preference.getKey(), null);
		if (applicationMode != null) {
			if (newValue instanceof Boolean) {
				boolean isChecked = (Boolean) newValue;
				onProfileSelected(applicationMode, isChecked);
				preference.setIcon(getAppProfilesIcon(applicationMode, isChecked));
			}
		}
		return super.onPreferenceChange(preference, newValue);
	}

	@Override
	public boolean onPreferenceClick(Preference preference) {
		String prefId = preference.getKey();
		if (openPage(prefId)) {
			return true;
		}
		if (preference.getParent() != null && APP_PROFILES.equals(preference.getParent().getKey())) {
			callActivity(activity -> {
				ApplicationMode appMode = ApplicationMode.valueOfStringKey(prefId, null);
				BaseSettingsFragment.showInstance(activity, SettingsScreenType.CONFIGURE_PROFILE, appMode);
			});
			return true;
		} else if (CREATE_PROFILE.equals(prefId)) {
			callActivity(activity -> SelectBaseProfileBottomSheet.showInstance(activity,
					this, getSelectedAppMode(), null, false));
		} else if (PURCHASES_SETTINGS.equals(prefId)) {
			MapActivity mapActivity = getMapActivity();
			if (mapActivity != null) {
				FragmentManager fragmentManager = mapActivity.getSupportFragmentManager();
				PurchasesFragment.showInstance(fragmentManager);
			}
		} else if (BACKUP_AND_RESTORE.equals(prefId)) {
			MapActivity mapActivity = getMapActivity();
			if (mapActivity != null) {
				if (app.getBackupHelper().isRegistered()) {
					BackupCloudFragment.showInstance(mapActivity.getSupportFragmentManager());
				} else {
					BackupAuthorizationFragment.showInstance(mapActivity.getSupportFragmentManager());
				}
			}
		} else if (EXPORT_TO_FILE.equals(prefId)) {
			MapActivity mapActivity = getMapActivity();
			if (mapActivity != null) {
				ApplicationMode mode = getSelectedAppMode();
				FragmentManager fragmentManager = mapActivity.getSupportFragmentManager();
				ExportSettingsFragment.showInstance(fragmentManager, mode, null, true);
				return true;
			}
		} else if (IMPORT_FROM_FILE.equals(prefId)) {
			MapActivity mapActivity = getMapActivity();
			if (mapActivity != null) {
				mapActivity.getImportHelper().chooseFileToImport(SETTINGS);
				return true;
			}
		}

		return super.onPreferenceClick(preference);
	}

	/** Runs the action of a main menu entry that is shown here instead of in the menu. */
	private void clickMenuItem(@NonNull MapActivity activity, @NonNull String id) {
		ContextMenuItem item = activity.getMapActions().createNormalOptionsMenu().getItemById(id);
		if (item != null && item.getItemClickListener() != null) {
			item.getItemClickListener().onContextMenuClick(null, requireView(), item, false);
		}
	}

	public void openSearchResult(@NonNull SettingsSearchItem item) {
		MapActivity activity = getMapActivity();
		if (activity == null) {
			return;
		}
		String key = item.getKey();
		switch (item.getTarget()) {
			case MAP_APPEARANCE -> openPage("main_map_look");
			case WIDGETS -> openPage("main_buttons");
			case SCREEN -> {
				boolean topic = item.getScreen() == SettingsScreenType.MODES || item.getScreen() == SettingsScreenType.MAP_PAGE
						|| item.getScreen() == SettingsScreenType.BACKUP_PAGE || item.getScreen() == SettingsScreenType.OSMAND_SERVICES;
				if (topic && key != null && !key.startsWith("auto_driving") && openPage(key)) {
					return;
				}
				if (item.getScreen() == SettingsScreenType.MAIN_SETTINGS && key != null) {
					revealPreference(key);
					Preference preference = findPreference(key);
					if (preference != null && !(preference instanceof TwoStatePreference)) {
						preference.performClick();
					}
				} else if (item.getScreen() != null) {
					Bundle args = new Bundle();
					args.putString(SCROLL_TO_KEY, key);
					BaseSettingsFragment.showInstance(activity, item.getScreen(), item.getMode(), args, null);
				}
			}
		}
	}

	@Override
	public void onPreferenceChanged(@NonNull String prefId) {
		super.onPreferenceChanged(prefId);
		if (settings.SMOOTH_ZOOM.getId().equals(prefId)) {
			app.getOsmandMap().getMapView().applyDrawingSpeed();
		}
	}

	private boolean openPage(@Nullable String prefId) {
		MapActivity activity = getMapActivity();
		if (activity == null || prefId == null) {
			return false;
		}
		if (AutoDrivingSettings.click(this, prefId)) {
			return true;
		}
		ApplicationMode mode = settings.getApplicationMode();
		FragmentManager manager = activity.getSupportFragmentManager();
		switch (prefId) {
			case "main_mode_page" -> BaseSettingsFragment.showInstance(activity, SettingsScreenType.MODES);
			case "main_map" -> BaseSettingsFragment.showInstance(activity, SettingsScreenType.MAP_PAGE);
			case "main_backup" -> BaseSettingsFragment.showInstance(activity, SettingsScreenType.BACKUP_PAGE);
			case "main_osmand" -> BaseSettingsFragment.showInstance(activity, SettingsScreenType.OSMAND_SERVICES);
			case "main_routes" -> BaseSettingsFragment.showInstance(activity, SettingsScreenType.NAVIGATION, SettingsMode.forRoutes(app));
			case "main_voice" -> BaseSettingsFragment.showInstance(activity, SettingsScreenType.VOICE_ANNOUNCES, SettingsMode.forRoutes(app));
			case "main_display" -> BaseSettingsFragment.showInstance(activity, SettingsScreenType.GENERAL_PROFILE, mode);
			case "settings_search" -> SettingsSearchDialog.show(getChildFragmentManager());
			case "main_travel" -> BaseSettingsFragment.showInstance(activity, SettingsScreenType.TRAVEL_SETTINGS);
			case "main_backtrack" -> BaseSettingsFragment.showInstance(activity, SettingsScreenType.BACKTRACK);
			case "main_modes" -> RouteIconOrder.show(activity);
			case "main_live" -> LiveUpdatesFragment.showInstance(manager, null);
			case "main_travel_guides" -> clickMenuItem(activity, DRAWER_TRAVEL_GUIDES_ID);
			case "main_about" -> BaseSettingsFragment.showInstance(activity, SettingsScreenType.ABOUT);
			case "main_map_look" -> {
				activity.getFragmentsHelper().dismissSettingsScreens();
				activity.getDashboard().setDashboardVisibility(true, DashboardType.CONFIGURE_MAP);
			}
			case "main_buttons" -> ConfigureScreenFragment.showInstance(activity);
			case "main_downloads" -> activity.startActivity(new Intent(activity, app.getAppCustomization().getDownloadActivity())
					.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
			case "main_menu_items" -> ConfigureMenuRootFragment.showInstance(manager, mode, this);
			case "main_plugins" -> PluginsFragment.showInstance(manager);
			case "main_help" -> activity.startActivity(new Intent(activity, HelpActivity.class)
					.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
			default -> {
				return false;
			}
		}
		return true;
	}

	private void setupBackupAndRestorePref() {
		Preference backupSettings = findPreference(BACKUP_AND_RESTORE);
		if (backupSettings != null && app.getBackupHelper().isRegistered()) {
			String time = getLastBackupTimeDescription(app, "");
			if (!Algorithms.isEmpty(time)) {
				String summary = getString(R.string.last_sync);
				backupSettings.setSummary(getString(R.string.ltr_or_rtl_combine_via_colon, summary, time));
			}
		}
	}

	private void setupAppProfiles(PreferenceCategory preferenceCategory) {
		for (ApplicationMode applicationMode : allAppModes) {
			boolean isAppProfileEnabled = availableAppModes.contains(applicationMode);
			SwitchPreferenceEx pref = new SwitchPreferenceEx(app);
			pref.setPersistent(false);
			pref.setKey(applicationMode.getStringKey());
			preferenceCategory.addPreference(pref);

			pref.setIcon(getAppProfilesIcon(applicationMode, isAppProfileEnabled));
			pref.setTitle(applicationMode.toHumanString());
			pref.setSummary(ProfileDataUtils.getAppModeDescription(getContext(), applicationMode));
			pref.setChecked(isAppProfileEnabled);
			pref.setLayoutResource(R.layout.preference_with_descr_dialog_and_switch);
			pref.setFragment(ConfigureProfileFragment.class.getName());
		}
	}

	public void onProfileSelected(ApplicationMode item, boolean isChecked) {
		if (isChecked) {
			availableAppModes.add(item);
		} else {
			availableAppModes.remove(item);
		}
		ApplicationMode.changeProfileAvailability(item, isChecked, app);
		AutoDrivingSettings.setup(this);
	}

	private Drawable getAppProfilesIcon(ApplicationMode applicationMode, boolean appProfileEnabled) {
		int iconResId = applicationMode.getIconRes();
		return appProfileEnabled ? getPaintedIcon(applicationMode.getIconRes(), applicationMode.getProfileColor(isNightMode()))
				: getIcon(iconResId, ColorUtilities.getSecondaryIconColorId(isNightMode()));
	}

	@Override
	public void onPause() {
		updateRouteInfoMenu();
		super.onPause();
	}

	@Override
	public void onProfileSelected(Bundle args) {
		FragmentActivity activity = getActivity();
		if (activity != null) {
			String profileKey = args.getString(PROFILE_KEY_ARG);
			boolean imported = args.getBoolean(PROFILES_LIST_UPDATED_ARG);
			ProfileAppearanceFragment.showInstance(activity, profileKey, imported);
		}
	}

	@Override
	public String getAnalyticsScreen() {
		return "main_settings";
	}
}