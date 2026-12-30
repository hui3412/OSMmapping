# Local Map Navigation: project guide

A personal Android app built on OsmAnd, for one owner in Montréal. App ID `com.localmap.navigation`, ARM64 only.
Read this first when picking up the work.

## Branches in `hui3412/OSMmapping` (public)

| Branch | What it is |
| --- | --- |
| `main` | Current app. Work from here. |
| `kokoro-navigation` | The app as it was in version 5660, before the redesign. Keep for comparison. |
| `gh-pages` | The published update page and its data. Generated, never edited by hand. |
| `osmand-handoff` | Original transfer from the first machine. Archive only. |

The history starts from one snapshot of OsmAnd commit `c135f251e26f27695a0f73ac1a9aaa95b303eecd`, without OsmAnd's
own history. `git show 290e94d` is every change made before the redesign (63 files).

## What this app adds to OsmAnd

| Feature | Where (under `OsmAnd/src/net/osmand/plus/` unless noted) |
| --- | --- |
| Offline Kokoro voice, with Montréal street names | `voice/KokoroSpeech.kt`, `voice/MontrealSpeech.kt`, `voice/JsTtsCommandPlayer.java`, `assets/en_prompts.js` (our wording, read after OsmAnd's `en_tts.js`), `assets/montreal-lexicon.txt`, `voice/WordSounds.kt` (spells out words in no lexicon, which the engine would skip), `tools/voice/`; checks in `tools/local-map/tests/VoicePromptsTest.kt` |
| STM bus/metro, exo and REM timetables | `stm/`, `assets/{stm,exo,rem}.bin`, `tools/stm/` |
| Mixed transport (walk, car, bike or e-bike at each end of transit) | `stm/StmPlanner.kt`, `stm/TravelSettings.kt` |
| Next departures on the map card and "Nearby" sheet | `stm/NearbySection.kt`, `stm/NearbySheet.kt`, `stm/StmBoard.kt`; `stm/StmTimetable.kt` keeps the one copy in memory |
| Departures on a stop's page, "All times" sheet | `stm/StopDepartures.kt`, `stm/StopTimesSheet.kt`; no Android in `stm/StopMatch.kt` (finds a stop of the map in the timetable); checks in `tools/local-map/tests/StopDeparturesTest.kt` |
| Line page: all stops of one run, drawn on the map | `stm/LineSheet.kt`, `stm/LineLayer.kt`; no Android in `stm/LineRuns.kt`; checks in `tools/local-map/tests/LineRunsTest.kt` |
| "Last 24 tonight" on trips | `stm/LastRide.kt` (no Android), shown by `ScheduledResult.note()` and `ScheduledLeg.boardingText()`; checks in `tools/local-map/tests/LastRideTest.kt` |
| How a public transport trip is chosen | `stm/StmRouter.kt` searches for the lowest cost of `stm/TripCost.kt` (arrival + 4 min a ride + half of the walking; then which trips are worth showing). Change the cost, do not add rules for single odd trips. `tools/local-map/tests/SensibleTripsTest.java` counts what looks strange (SEED, RUNS, DAYS, SHOW), `TransitFuzzTest.java` compares with a simple full search |
| Avoided lines and types, tight transfers | `stm/AvoidChoices.kt` (screens); no Android in `stm/AvoidedRides.kt`, `stm/TightTransfer.kt`; checks in `tools/local-map/tests/` |
| Get-off reminder, also with the screen off | `stm/GetOffRules.kt` (when, no Android), `stm/GetOffReminder.kt`, `stm/GetOffService.kt`; checks in `tools/local-map/tests/` |
| Stops in every mode, time at a stop, best order | `stops/` (rows, stays, search; `StopOrder.kt` has no Android), `stm/StmTrips.kt` (timetable trips leg by leg, no Android), `stm/StopTrips.kt`; checks in `tools/local-map/tests/` |
| Search along the route: the search button while driving, or Add stop | `alongroute/` (`AlongRouteSheet.kt` the screen, `AlongSearch.kt` places close to the rest of the route with their real detour through `SideRoads.kt`, `AlongRank.kt` order and name matching, no Android); check in `tools/local-map/tests/AlongRankTest.kt` |
| Street search: short words, closest house number | `rules_fr_CA.xml` in the resources patch ("av", "boul"…); `search/core/ClosestHouse.java`, new search `search/core/spatial/ClosestHouses.java`, old search `ClosestHouse.filter()` and `Abbreviations.replaceFrench()`; check in `tools/local-map/tests/ClosestHouseTest.java`, and OsmAnd's own search tests run with every build |
| Battery saver | `batterysaver/` (`BatterySaverRules.kt` has no Android); check in `tools/local-map/tests/BatterySaverRulesTest.kt` |
| Names on the map that are in each other's way | `render/LabelShape.java` (no Android), used by `render/TextRenderer.java`; check in `tools/local-map/tests/LabelShapeTest.java` |
| "I'm on board": start a trip inside a bus, train or métro | `stm/OnBoard.kt` (state, planning), `stm/OnBoardSheet.kt`; no Android in `stm/RideFinder.kt` (guesses), `stm/OnBoardRide.kt`, `stm/OnBoardTrips.kt`; checks in `tools/local-map/tests/OnBoardTest.kt` |
| Travel times under each mode, on the Directions button and in the menu | `times/`: `TravelTimes.kt` (one queue beside the real route, which always goes first), `TimeQueue.kt` (no Android, checks in `tools/local-map/tests/`), `ModeTimes.kt`, `DirectionsTime.kt` |
| Gas, Coffee and Bike shop along the route | `routepreparationmenu/AlongRouteShortcuts.kt` |
| Parking near the destination, then a walk | `parkwalk/` (`ParkRules.kt` has no Android); the opening state of places along the route is in `routepreparationmenu/OpenNow.kt` |
| Other routes to choose from on the route screen | `routing/OtherRoutes.kt`, `views/layers/OtherRoutesLayer.kt`; no Android in `routing/OtherRoutesRules.kt`; checks in `tools/local-map/tests/OtherRoutesTest.kt` |
| "Road closed" button while navigating | `avoidroads/RoadClosed.kt`, `quickaction/actions/RoadClosedAction.kt`; closed stretches are forgotten when the trip ends; checks in `tools/local-map/tests/RoadClosedTest.java` |
| Closing time on arrival, share of bike paths, Share arrival | `routepreparationmenu/`: `ArrivalCheck.kt`, `DestinationHours.kt`, `BikeShare.kt`, `TripInfo.kt` |
| Parked bike, parking meter, visits on a place's page | `backtrack/`: `ParkingLink.kt`, `ParkedMenuController.kt`, `MeterAlarms.kt`, `MeterRules.kt`, `Visits.kt`, `PlaceSearch.kt`; checks in `tools/local-map/tests/ParkedBikeTest.kt` |
| E-bike profile and routing | `stm/TravelSettings.kt`, `settings/backend/ApplicationMode.java`, `routing/routing.xml` in the resources patch |
| Driving tones, stop signs, speed alerts | `routing/DrivingTones.kt`, `routing/DrivingStopSigns.kt`, `activities/AdditionalFeatures.kt` |
| Automatic driving mode from Browse map | `routing/AutoDrivingMode.kt`, `settings/fragments/AutoDrivingSettings.kt`; checks in `tools/local-map/tests/AutoDrivingTest.java` |
| Backtrack: exact line you start by hand, and background dots | `backtrack/` (own service and database); `StayDots.kt` makes one dark red dot of a place where the user stayed, and holds dots back there; the exact line uses OsmAnd trip recording. After a phone restart or app update `BacktrackRestartReceiver` goes on, or shows a notification when Android does not allow it |
| Updating inside the app, About page | `update/`: `AppUpdate.kt` (check, download, install), `UpdateService.kt` (keeps it running), `AboutFragment.kt`; no Android in `UpdateManifest.kt`, `OldApk.kt`, `UpdateBuilder.kt`; checks in `tools/local-map/tests/UpdateTest.kt` |
| Weekly backup to a folder | `weeklybackup/` (`BackupRules.kt` has no Android), rows in `res/xml/settings_backup.xml` |
| Problem reports | `feedback/`: made on the phone and shared by the user. **Nothing is sent by itself**, not to OsmAnd either |
| Loading the map while zooming | `OsmandMapTileView.applyDrawingSpeed()`, setting `SMOOTH_ZOOM` |
| Reordering of route icons | `profiles/RouteIconOrder.kt` |
| One-tap place buttons and "All places" at the top of Search | `search/places/`: `PlaceGroups.kt` (everyday groups, default buttons, no Android), `PlaceCatalog.kt`, `PlaceTiles.kt`, `PlacePages.kt`; check in `tools/local-map/tests/PlaceGroupsTest.kt` |
| Clean map screen, menu and settings | See the next section |

## Design

The owner wants it to look and feel like Apple Maps: minimal and clean, no liquid-glass effects, while settings
still expose *everything*. **Never remove a feature or a setting**; moving and regrouping is fine. Extra quick buttons and switches are welcome.
How the map itself is drawn has been left alone so far.

- **Map screen:** `mapmenu/MapSearchPanel.kt` is the bottom card (search, directions, menu). It is placed by
  `views/controls/MapHudLayout.java`, and `views/layers/MapControlsLayer.java` decides when it shows. It hides during
  navigation and route planning, when OsmAnd's separate buttons return. Layers, location and compass are top right.
  `map_hud_layout.xml` exists three times (`layout`, `layout-land`, `layout-sw600dp`): a view the code looks up must be
  in all of them, or the app crashes when the phone is turned.
- **One search bar:** `mapmenu/CardRise.kt` moves the card's search bar into Search and the menu, and back. Swiping the card up opens Search.
- **Menu:** `mapmenu/MapMenuSheet.kt` replaces the side drawer. `MapActivity.openDrawer()` opens it (also by swiping in
  from the screen edge). Rows come from `MapActivityActions.createNormalOptionsMenu()`, so hidden and reordered items
  still work. *Library* groups favorites, markers, tracks, notes and edits. *Extras* holds everything added by plugins.
  OsmAnd's own services (cloud, purchases, live updates, help, version) are in Settings only. Offers and "free backup"
  cards are off unless `SHOW_OSMAND_OFFERS` is turned on.
- **Settings:** like the iPhone: every setting has one home, inside Settings. The front page is a short list of big topics
  (`res/xml/settings_main_screen.xml`); each opens a page (`settings_modes`, `settings_map`, `settings_backup`,
  `settings_osmand`, or an existing screen). All these pages are `MainSettingsFragment` and its small subclasses. `preference_value_row` shows a short value on the right. `SettingsMode.kt` decides which travel mode a page opens for, `SettingsWords.kt` has
  the everyday words of the search. Never add
  settings to the menu sheet or a second place. Pages for one travel mode show its icon at the top right, which switches mode.
  `SettingsCards.kt` turns *every* preference screen into rounded cards. Rows that open a page use
  `@layout/preference_page_row`. `SettingsSearch.kt` reads the screens' XML: add a new screen to its `screens` list.
- **Detailed options:** the owner wants very fine control, but not in view at first. Put detailed rows right after the
  setting they belong to, under a row with a `details_…` key and `@layout/preference_details_row`
  (`settings/fragments/SettingsDetails.kt`). It opens in place. Examples: the time of each warning and each beep's
  switch and volume (`settings/fragments/voice/WarningDetails.kt`, `routing/WarningTime.kt`).
- **Compact but calm:** one-line rows 48-52 dp, two-line rows about 60 dp, page margins 16 dp. The most important fact is the biggest and
  always at the same place; the others share one grey line, separated by " · ". Measures are in `res/values/local_measures.xml`. Sheets over
  the map use `mapmenu/MapSheetDialog.kt`.
- **Words:** short and plain. No technical notes, data dates or disclaimers on everyday screens; those go under a details
  row in Settings. The timetable mode is called "Public".
- **Place page:** `mapcontextmenu/MapContextMenuFragment.java`. One action row: Directions, Save, Marker, Share, More.
- **Route screen:** `routepreparationmenu/MapRouteInfoMenu.java` with styling in `RouteScreenStyle.java`. Default travel
  modes are Car, E-bike, Bus with timetable, Walking, Biking and Mixed, set once by `RouteIconOrder.applyDefaults()`.
  A saved choice always wins.
- **Colours:** changed centrally in `res/values/colors.xml`. Toolbars use the page background, so their titles and icons
  must use `ColorUtilities.getAppBarContentColor()` or `?attr/app_bar_primary_item_color`, never white.
  `osmand_orange` keeps its name but is now the blue accent.

- **Dark mode:** one rule in `helpers/DayNightHelper.isNightMode`: all screens are dark when the map or the app theme is. The moon button and
  the quick action use `setNightMode`.

- **End of a trip:** `tripend/TripEnd.kt` ends navigation when the app is swiped away or stopped, after an hour in one place
  in the background (15 minutes after arrival, 3 hours with the map open, 4 hours paused), and never brings back an old trip.

## Speed

`OsmAnd/libs/arm64-v8a/libosmand.so` is OsmAnd's own C++ engine (source: github.com/osmandapp/OsmAnd-core-legacy). The software map
("Version 1") is drawn by it. Without it the map is silently drawn in Java, much slower: versions up to 5675 did.
Routes stay in Java on purpose (`RouteProvider`, `TransportRoutingHelper`): measured 3 to 4 times faster than the C++ routing with the same
routes. The roads read are kept between the stages of a calculation (`RoutingContext.keepRoads`), and points for fast routing that lie
outside the maps on the phone are left out (`HHRoutePlanner.excludePointsOutsideMaps`).
It comes from the official nightly APK (`https://download.osmand.net/latest-night-build/OsmAnd-default.apk`, `lib/arm64-v8a`). When you update OsmAnd's
sources, take the library of the same week too. "Version 2" in Settings > General draws with the graphics chip and scrolls smoothest.

The released variant is called Debug but must not be *debuggable* (`OsmAnd/build-common.gradle`): Android runs a debuggable app without
its optimisations and checks every JNI call. Versions up to 5675 were. `OsmAnd/baseline-profile` lists the code that is compiled ahead of
time (`tools/local-map/make_profile.py` writes it from a built app).

## Build

Linux, JDK 21, about 15 GB of free disk and 12 GB of memory (the build runs `-Xmx8g`).

```
tools/local-map/setup.sh        # once: resources, Android SDK, voice model (put next to this checkout)
tools/local-map/build.sh 5663   # version number must be higher than the last release
```

- `setup.sh` pins OsmAnd-resources to a commit and applies `tools/local-map/resources.patch` (e-bike routing and
  English voice). When you change files in `../resources`, regenerate that patch and commit it.
- Build variant: `nightlyFreeOpenglArm64Debug`. The legacy variants need native sources that are not here.
- If Maven Central answers 404 at random, point Gradle at `https://maven-central.storage-download.googleapis.com/maven2/`
  with an init script. This happened on a cloud machine.

## Release

First add what changed to `OsmAnd/res/raw/whats_new.txt`: the new version number on its own line at the top, then one short
plain line for each change. Settings > About > What's new shows it.

```
tools/local-map/publish.sh path/to/signed.apk
```

This rebuilds the update page and replaces the `gh-pages` branch. The page (`tools/local-map/updater/web/`) reads the old
APK on the phone, downloads only the pieces that changed and puts the new APK together; `updater/make_update.py` makes
its data. The public address is `https://hui3412.github.io/OSMmapping/`. Use a new version number every time. Never
publish a build signed with another key: the page would refuse everyone's old file.

The app itself (Settings > About) reads the same `manifest.json` and pieces, and installs over itself after Android has asked.
So when the format in `make_update.py` changes, change `web/app.js` **and** `update/UpdateManifest.kt`, and remember that
installed versions still read the old format.

## How much to test

The owner wants speed. Read the code carefully, compile (about 2 minutes), and use the emulator only for larger changes,
opening just the screens that changed. The owner does the final test on a phone. Say plainly what was not tested.

`tools/local-map/run_tests.sh` runs every check in `tools/local-map/tests` against the compiled app in about a minute; give
names to run only some. Run it before each release.

## Checking on an emulator without KVM (cloud machines)

It works but is slow: Android 11 `google_apis` x86_64 image (it runs ARM apps), started with
`ANDROID_I_WANT_MY_TCG=yes emulator -accel off -gpu swiftshader_indirect`. Do not build at the same time, or Android's
watchdog restarts the system. Install a copy without `assets/kokoro-multi-lang-v1_1` and the sherpa/onnx libraries, signed
with the debug key. Run `am set-debug-app --persistent com.localmap.navigation` so slow screens are not killed. The
map engine needs about 5 minutes to start.
- The emulator lacks one ARM instruction and ends the app when a map is drawn. Run `tools/local-map/patch_for_emulator.py in.so out.so` over
  `libosmand.so`, `libOsmAndCoreWithJNI.so` and `libQt5Core.so` of the copy for the emulator, never of a release.
- Start-up takes minutes there; lists such as the Search buttons stay empty until the "Initializing app" thread is gone.
- Turn the screen with `settings put system accelerometer_rotation 0` and `user_rotation 1`, and check that `dumpsys window
  displays` really shows the new size.

## Signing key: never commit it

Android only installs an update signed with the same key. The key is **not** in this repository, which is public.
The owner has it as `local-map-signing-key-PRIVATE.zip` (`kokoro-personal.p12` and `signing.pass`). Ask them for it, then:

```
LOCAL_MAP_KEYSTORE=/path/kokoro-personal.p12 LOCAL_MAP_KEYSTORE_PASS_FILE=/path/signing.pass tools/local-map/build.sh 5663
```

Certificate SHA-256: `20e14c8c1303c986537a1a94ea25fe8133b12861ab8faf0d6ffc8e8f304e424e`

## Working with the owner

- Student on an iPad or phone, not comfortable with a terminal. Give links and buttons, not commands.
- Short replies, answer first.
- They install through Settings > About, or before 5668 through the update page, on a test phone that has no other tools: pick the old APK, then download the new one.
