package net.osmand.plus.routing.data;

import android.graphics.Typeface;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.StyleSpan;

import androidx.annotation.NonNull;

import net.osmand.Location;
import net.osmand.plus.OsmAndLocationProvider;
import net.osmand.plus.OsmandApplication;
import net.osmand.plus.R;
import net.osmand.plus.routing.WarningTime;
import net.osmand.plus.settings.backend.ApplicationMode;
import net.osmand.plus.settings.backend.OsmandSettings;
import net.osmand.plus.voice.CommandPlayer;
import net.osmand.router.TurnType;

public class AnnounceTimeDistances {
	// Avoids false negatives: Pre-pone close announcements by this distance to allow for the possible over-estimation of the 'true' lead distance due to positioning error.
	// A smaller value will increase the timing precision, but at the risk of missing prompts which do not meet the precision limit.
	// We can research if a flexible value like min(12, x * gps-hdop) has advantages over a constant (x could be 2 or so).
	private static final int POSITIONING_TOLERANCE = 12;

	public static final int STATE_TURN_NOW = 0;
	public static final int STATE_TURN_IN = 1;
	public static final int STATE_PREPARE_TURN = 2;
	public static final int STATE_LONG_PREPARE_TURN = 3;
	public static final int STATE_SHORT_ALARM_ANNOUNCE = 4;
	public static final int STATE_LONG_ALARM_ANNOUNCE = 5;
	public static final int STATE_SHORT_PNT_APPROACH = 6;
	public static final int STATE_LONG_PNT_APPROACH = 7;

	private static final int LANES_MAX_METERS_NOT_SPOKEN_TURN = 800;
	private static final int LANES_MAX_METERS_SPOKEN_TURN = 1200;


	private final ApplicationMode appMode;
	// Default speed to have comfortable announcements (m/s)
	// initial value is updated from default speed settings anyway
	private float DEFAULT_SPEED = 10;
	private double voicePromptDelayTimeSec = 0;

	private float ARRIVAL_DISTANCE;
	private float OFF_ROUTE_DISTANCE;

	private final int PREPARE_LONG_DISTANCE;
	private int PREPARE_LONG_DISTANCE_END;
	private int PREPARE_DISTANCE;
	private int PREPARE_DISTANCE_END;
	private int TURN_IN_DISTANCE;
	private int TURN_IN_DISTANCE_END;
	private int TURN_NOW_DISTANCE;
	private int LONG_PNT_ANNOUNCE_RADIUS;
	private int SHORT_PNT_ANNOUNCE_RADIUS;
	private int LONG_ALARM_ANNOUNCE_RADIUS;
	private int SHORT_ALARM_ANNOUNCE_RADIUS;
	private float STOP_SIGN_SECONDS;
	private final OsmandSettings settings;
	OsmAndLocationProvider locationProvider;

	public AnnounceTimeDistances(ApplicationMode appMode, OsmandApplication app) {
		this.appMode = appMode;
		settings = app.getSettings();
		locationProvider = app.getLocationProvider();
		if (appMode.isDerivedRoutingFrom(ApplicationMode.CAR)) {
			// keep it as minimum 30 km/h for voice announcement
			DEFAULT_SPEED = Math.max(8, appMode.getDefaultSpeed());
		} else {
			// minimal is 1 meter for turn now
			DEFAULT_SPEED = (float) Math.max(0.3, appMode.getDefaultSpeed());
		}

		// 300 s: car 3750 m (113 s @ 120 km/h)
		PREPARE_LONG_DISTANCE = (int) (DEFAULT_SPEED * 300);
		// 250 s: car 3125 m (94 s @ 120 km/h)
		PREPARE_LONG_DISTANCE_END = (int) (DEFAULT_SPEED * 250);
		if (DEFAULT_SPEED < 30) {
			// Play only for high speed vehicle with speed > 110 km/h
			// [issue 1411] - used only for goAhead prompt
			PREPARE_LONG_DISTANCE_END = PREPARE_LONG_DISTANCE * 2;
		}

		setArrivalDistances(settings.ARRIVAL_DISTANCE_FACTOR.getModeValue(appMode));

		// Trigger close prompts earlier to allow BT SCO link being established, or when VOICE_PROMPT_DELAY is set >0 for the other stream types
		int ams = settings.AUDIO_MANAGER_STREAM.getModeValue(appMode);
		if ((ams == 0 && !CommandPlayer.isBluetoothScoRunning()) || ams > 0) {
			if (settings.VOICE_PROMPT_DELAY[ams] != null) {
				voicePromptDelayTimeSec = (double) settings.VOICE_PROMPT_DELAY[ams].get() / 1000;
			}
		}
	}

	public void setArrivalDistances(float arrivalDistanceFactor) {
		arrivalDistanceFactor = Math.max(arrivalDistanceFactor, 0.1f);

		// The first two turn prompts keep their times unless the general setting or their own one is changed
		// 115 s: car 1438 m (45 s @ 120 km/h), bicycle 319 m (46 s @ 25 km/h), pedestrian 128 m
		PREPARE_DISTANCE = getLeadDistance(WarningTime.PREPARE, DEFAULT_SPEED * 115 * arrivalDistanceFactor);
		// 22 s: car 275 m, bicycle 61 m, pedestrian 24 m
		TURN_IN_DISTANCE = getLeadDistance(WarningTime.TURN_IN, DEFAULT_SPEED * 22 * arrivalDistanceFactor);
		PREPARE_DISTANCE = Math.max(PREPARE_DISTANCE, TURN_IN_DISTANCE);
		// 90 s: car 1136 m, bicycle 250 m (36 s @ 25 km/h)
		PREPARE_DISTANCE_END = PREPARE_DISTANCE * 90 / 115;
		// 15 s: car 189 m, bicycle 42 m, pedestrian 17 m
		TURN_IN_DISTANCE_END = TURN_IN_DISTANCE * 15 / 22;

		// Do not play prepare: for pedestrian and slow transport
		// same check as speed < 150/(90-22) m/s = 2.2 m/s = 8 km/h
		if (WarningTime.PREPARE.isOff(settings, appMode)
				|| getCustomSeconds(WarningTime.PREPARE) == 0 && DEFAULT_SPEED * (90 - 22) < 150) {
			PREPARE_DISTANCE_END = PREPARE_DISTANCE * 2;
		}
		// The stop sign prompt scales with the current speed: 6 s ahead
		STOP_SIGN_SECONDS = stopSignSeconds(settings, appMode, arrivalDistanceFactor);

		// TURN_NOW lead time heuristically: Math.min(Math.sqrt(DEFAULT_SPEED * 3.6), 8)
		// car: 6.7 s * 45 km/h = 83 m, bicycle 3.2s * 10 km/h = 8 m -> 12 m,
		// pedestrian 2 s * 4 km/h = 2 m -> 12 m, 1 km/h - 1 s (all floored by POSITIONING_TOLERANCE)
		TURN_NOW_DISTANCE = (int) (Math.max(POSITIONING_TOLERANCE, 
				DEFAULT_SPEED * (float) Math.min(Math.sqrt(DEFAULT_SPEED * 3.6), 8)) * arrivalDistanceFactor);
		TURN_NOW_DISTANCE = getLeadDistance(WarningTime.TURN_NOW, TURN_NOW_DISTANCE);

		// 5 s: car 63 m, bicycle 14 m, pedestrian 6 m -> 12 m (floored by POSITIONING_TOLERANCE)
		ARRIVAL_DISTANCE = (int) (Math.max(POSITIONING_TOLERANCE, DEFAULT_SPEED * 5.) * arrivalDistanceFactor);
		ARRIVAL_DISTANCE = getLeadDistance(WarningTime.ARRIVAL, ARRIVAL_DISTANCE);

		// 20 s: car 250 m, bicycle 56 m, pedestrian 22 m
		OFF_ROUTE_DISTANCE = DEFAULT_SPEED * 20 * (2.0f - arrivalDistanceFactor); // 20 seconds
		OFF_ROUTE_DISTANCE = getLeadDistance(WarningTime.OFF_ROUTE, OFF_ROUTE_DISTANCE);

		// assume for backward compatibility speed - 10 m/s
		SHORT_ALARM_ANNOUNCE_RADIUS = (int) (7 * DEFAULT_SPEED * arrivalDistanceFactor); // 70 m
		LONG_ALARM_ANNOUNCE_RADIUS = (int) (12 * DEFAULT_SPEED * arrivalDistanceFactor); // 120 m
		SHORT_PNT_ANNOUNCE_RADIUS = (int) (15 * DEFAULT_SPEED * arrivalDistanceFactor); // 150 m
		LONG_PNT_ANNOUNCE_RADIUS = (int) (60 * DEFAULT_SPEED * arrivalDistanceFactor); // 600 m
		SHORT_PNT_ANNOUNCE_RADIUS = getLeadDistance(WarningTime.POINT_NOW, SHORT_PNT_ANNOUNCE_RADIUS);
		LONG_PNT_ANNOUNCE_RADIUS = getLeadDistance(WarningTime.POINT_AHEAD, LONG_PNT_ANNOUNCE_RADIUS);
	}

	public static float stopSignSeconds(@NonNull OsmandSettings settings, @NonNull ApplicationMode mode,
	                                    float arrivalDistanceFactor) {
		int seconds = WarningTime.STOP_SIGN.custom(settings, mode);
		return seconds > 0 ? seconds : 6 * Math.max(arrivalDistanceFactor, 0.1f);
	}

	private int getCustomSeconds(@NonNull WarningTime warning) {
		return warning.custom(settings, appMode);
	}

	/** Distance for a warning's own time, or the automatic distance when it has none. */
	private int getLeadDistance(@NonNull WarningTime warning, float automatic) {
		int seconds = getCustomSeconds(warning);
		return seconds > 0 ? (int) Math.max(POSITIONING_TOLERANCE, DEFAULT_SPEED * seconds) : (int) automatic;
	}

	public float getDefaultSpeed() {
		return DEFAULT_SPEED;
	}

	public float getStopSignSeconds() {
		return STOP_SIGN_SECONDS;
	}

	/** False when a prompt is never played at this profile's speed. */
	public boolean isUsed(@NonNull WarningTime warning) {
		return !warning.isOff(settings, appMode)
				&& (warning != WarningTime.PREPARE || PREPARE_DISTANCE_END <= PREPARE_DISTANCE);
	}

	/** True when a second turn comes so soon that both are announced together. Always 15 s, whatever the prompt times are. */
	public boolean isFollowingTurnClose(float currentSpeed, double dist) {
		return isDistanceLess(currentSpeed, dist, DEFAULT_SPEED * 15);
	}

	/** Seconds before the event at the profile's usual speed. */
	public int getSeconds(@NonNull WarningTime warning) {
		float distance = switch (warning) {
			case PREPARE -> PREPARE_DISTANCE;
			case TURN_IN -> TURN_IN_DISTANCE;
			case TURN_NOW -> TURN_NOW_DISTANCE;
			case ARRIVAL -> ARRIVAL_DISTANCE;
			case OFF_ROUTE -> OFF_ROUTE_DISTANCE;
			case STOP_SIGN -> STOP_SIGN_SECONDS * DEFAULT_SPEED;
			case POINT_AHEAD -> LONG_PNT_ANNOUNCE_RADIUS;
			case POINT_NOW -> SHORT_PNT_ANNOUNCE_RADIUS;
		};
		return Math.max(1, Math.round(distance / DEFAULT_SPEED));
	}

	public int getImminentTurnStatus(float dist, Location loc) {
		float speed = getSpeed(loc);
		if (isTurnStateActive(speed, dist, STATE_TURN_NOW)) {
			return 0;
		} else if (isTurnStateActive(speed, dist, STATE_PREPARE_TURN)) {
			// STATE_TURN_IN included
			return 1;
		} else {
			return -1;
		}
	}

	public boolean isTurnStateActive(float currentSpeed, double dist, int turnType) {
		switch (turnType) {
			case STATE_TURN_NOW:
				if (currentSpeed < DEFAULT_SPEED) {
					// Issue #17376: low speed adjustment for TURN_NOW timing
					return dist <= Math.max(POSITIONING_TOLERANCE, currentSpeed / DEFAULT_SPEED * TURN_NOW_DISTANCE)
							+ currentSpeed * voicePromptDelayTimeSec;
				}
				return isDistanceLess(currentSpeed, dist, TURN_NOW_DISTANCE);
			case STATE_TURN_IN:
				return isDistanceLess(currentSpeed, dist, TURN_IN_DISTANCE);
			case STATE_PREPARE_TURN:
				return isDistanceLess(currentSpeed, dist, PREPARE_DISTANCE);
			case STATE_LONG_PREPARE_TURN:
				return isDistanceLess(currentSpeed, dist, PREPARE_LONG_DISTANCE);
			case STATE_SHORT_ALARM_ANNOUNCE:
				return isDistanceLess(currentSpeed, dist, SHORT_ALARM_ANNOUNCE_RADIUS);
			case STATE_LONG_ALARM_ANNOUNCE:
				return isDistanceLess(currentSpeed, dist, LONG_ALARM_ANNOUNCE_RADIUS);
			case STATE_SHORT_PNT_APPROACH:
				return isDistanceLess(currentSpeed, dist, SHORT_PNT_ANNOUNCE_RADIUS);
			case STATE_LONG_PNT_APPROACH:
				return isDistanceLess(currentSpeed, dist, LONG_PNT_ANNOUNCE_RADIUS);
		}
		return false;
	}

	public boolean isTurnStateNotPassed(float currentSpeed, double dist, int turnType) {
		switch (turnType) {
			case STATE_TURN_IN:
				return !isDistanceLess(currentSpeed, dist, TURN_IN_DISTANCE_END);
			case STATE_PREPARE_TURN:
				return !isDistanceLess(currentSpeed, dist, PREPARE_DISTANCE_END);
			case STATE_LONG_PREPARE_TURN:
				return !isDistanceLess(currentSpeed, dist, PREPARE_LONG_DISTANCE_END);
			case STATE_LONG_PNT_APPROACH:
				return !isDistanceLess(currentSpeed, dist, LONG_PNT_ANNOUNCE_RADIUS * 0.5);
			case STATE_LONG_ALARM_ANNOUNCE:
				return !isDistanceLess(currentSpeed, dist, LONG_ALARM_ANNOUNCE_RADIUS * 0.5);
		}
		return true;
	}

	private boolean isDistanceLess(float currentSpeed, double dist, double leadDist) {
		// Check trigger. Lead distance is scaled up for high speeds. (For cases without such scaling we pass currentSpeed=0.)
		return dist <= Math.max(leadDist, currentSpeed / DEFAULT_SPEED * leadDist) + currentSpeed * voicePromptDelayTimeSec;
	}

	public ApplicationMode getAppMode() {
		return appMode;
	}

	public float getSpeed(Location loc) {
		float speed = DEFAULT_SPEED;
		if (loc != null && loc.hasSpeed()) {
			speed = loc.getSpeed();
		}
		return speed;
	}

	public float getOffRouteDistance() {
		return OFF_ROUTE_DISTANCE;
	}

	public float getArrivalDistance() {
		return ARRIVAL_DISTANCE;
	}

	public int predictedTurnInDistance(float speed) {
		return (int) (Math.max(1f, speed / DEFAULT_SPEED) * TURN_IN_DISTANCE);
	}

	public int calcDistanceWithoutDelay(float speed, int dist) {
		return (int) (dist - voicePromptDelayTimeSec * speed);
	}

	private void appendTurnDesc(OsmandApplication app, SpannableStringBuilder builder, String name, int dist, String meter, String second) {
		appendTurnDesc(app, builder, name, dist, (int) (dist / DEFAULT_SPEED), meter, second);
	}

	private void appendTurnDesc(OsmandApplication app, SpannableStringBuilder builder, String name, int dist, int time, String meter, String second) {
		int minDist = (dist / 5) * 5;
		if (time > 15) {
			// round to 5
			time = (time / 5) * 5;
		}
		String distStr = String.format("\n%s: %d - %d %s", name, minDist, minDist + 5, meter);
		String timeStr = String.format("%d %s.", time, second);
		builder.append(app.getString(R.string.ltr_or_rtl_combine_via_comma, distStr, timeStr));

	}

	public Spannable getIntervalsDescription(OsmandApplication app) {
		String meter = app.getString(R.string.m);
		String second = app.getString(R.string.shared_string_sec);
		String turn = app.getString(R.string.shared_string_turn);
		String arrive = app.getString(R.string.announcement_time_arrive);
		String offRoute = app.getString(R.string.announcement_time_off_route);
		String traffic = "\n" + app.getString(R.string.way_alarms);
		String point = "\n" + String.format(
				"%s / %s / %s", app.getString(R.string.shared_string_waypoint),
				app.getString(R.string.favorite), app.getString(R.string.poi)
		);

		String prepare = "   • " + app.getString(R.string.announcement_time_prepare);
		String longPrepare = "   • " + app.getString(R.string.announcement_time_prepare_long);
		String approach = "   • " + app.getString(R.string.announcement_time_approach);
		String passing = "   • " + app.getString(R.string.announcement_time_passing);

		SpannableStringBuilder builder = new SpannableStringBuilder();

		// Turn
		builder.append(turn);
		makeBold(builder, turn);
		if (PREPARE_DISTANCE_END <= PREPARE_DISTANCE) {
			appendTurnDesc(app, builder, prepare, PREPARE_DISTANCE, meter, second);
		}
		if (PREPARE_LONG_DISTANCE_END <= PREPARE_LONG_DISTANCE) {
			appendTurnDesc(app, builder, longPrepare, PREPARE_LONG_DISTANCE, meter, second);
		}
		appendTurnDesc(app, builder, approach, TURN_IN_DISTANCE, meter, second);
		appendTurnDesc(app, builder, passing, TURN_NOW_DISTANCE, (int) (TURN_NOW_DISTANCE / DEFAULT_SPEED), meter, second);

		// Arrive at destination
		appendTurnDesc(app, builder, arrive, (int) (getArrivalDistance()), meter, second);
		makeBoldFormatted(builder, arrive);

		// Off-route
		if (getOffRouteDistance() > 0) {
			appendTurnDesc(app, builder, offRoute, (int) getOffRouteDistance(), meter, second);
			makeBoldFormatted(builder, offRoute);
		}

		// Traffic warnings
		builder.append(traffic);
		makeBold(builder, traffic);
		appendTurnDesc(app, builder, approach, LONG_ALARM_ANNOUNCE_RADIUS, meter, second);
		appendTurnDesc(app, builder, passing, SHORT_ALARM_ANNOUNCE_RADIUS, meter, second);

		// Waypoint / Favorite / POI
		builder.append(point);
		makeBold(builder, point);
		appendTurnDesc(app, builder, approach, LONG_PNT_ANNOUNCE_RADIUS, meter, second);
		appendTurnDesc(app, builder, passing, SHORT_PNT_ANNOUNCE_RADIUS, meter, second);

		return builder;
	}

	private void makeBold(SpannableStringBuilder b, String word) {
		int end = b.length();
		int start = end - word.length();
		b.setSpan(new StyleSpan(Typeface.BOLD), start, end,
				SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE);
	}

	private void makeBoldFormatted(SpannableStringBuilder b, String word) {
		int start = b.toString().indexOf(word);
		int end = start + word.length() + 1;
		b.setSpan(new StyleSpan(Typeface.BOLD), start, end,
				SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE);
	}

	public boolean tooFarToDisplayLanes(@NonNull TurnType turnType, int distanceTo) {
		return (distanceTo > LANES_MAX_METERS_NOT_SPOKEN_TURN && turnType.isSkipToSpeak()
				|| distanceTo > LANES_MAX_METERS_SPOKEN_TURN);
	}
}
