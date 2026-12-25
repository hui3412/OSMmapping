package net.osmand.plus.routepreparationmenu.cards;


import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import net.osmand.data.LatLon;
import net.osmand.data.TransportRoute;
import net.osmand.plus.R;
import net.osmand.plus.stm.ScheduledResult;
import net.osmand.plus.stm.ScheduledLeg;
import net.osmand.plus.stm.StmPlanner;
import net.osmand.plus.stm.StopVisit;
import net.osmand.plus.stops.StopStays;
import net.osmand.plus.activities.MapActivity;
import net.osmand.plus.routepreparationmenu.DestinationHours;
import net.osmand.plus.routepreparationmenu.RouteScreenStyle;
import net.osmand.plus.routepreparationmenu.TripInfo;
import net.osmand.plus.routing.RouteCalculationResult;
import net.osmand.plus.routing.TransportRoutingHelper;
import net.osmand.plus.transport.TransportStopRoute;
import net.osmand.plus.utils.AndroidUtils;
import net.osmand.plus.utils.ColorUtilities;
import net.osmand.plus.utils.FontCache;
import net.osmand.plus.utils.OsmAndFormatter;
import net.osmand.plus.widgets.FlowLayout;
import net.osmand.plus.widgets.style.CustomTypefaceSpan;
import net.osmand.router.TransportRoutePlanner.TransportRouteResultSegment;
import net.osmand.router.TransportRouteResult;
import net.osmand.util.Algorithms;

import java.util.Iterator;
import java.util.List;

public class PublicTransportCard extends MapBaseCard {

	private static final int MAX_STOP_NAME = 18;
	private static final int MIN_WALK_TIME = 120;
	public static final int DETAILS_BUTTON_INDEX = 0;
	public static final int SHOW_BUTTON_INDEX = 1;

	private final LatLon startLocation;
	private final LatLon endLocation;
	private TransportRouteResult routeResult;
	private PublicTransportCardListener transportCardListener;

	private int routeId;
	private List<Integer> departures;
	private List<TransportRouteResult> options;

	public static List<List<Integer>> groupedDepartures(List<TransportRouteResult> routes) {
		List<List<Integer>> groups = new java.util.ArrayList<>();
		java.util.Map<String, List<List<Integer>>> paths = new java.util.HashMap<>();
		for (int i = 0; i < routes.size(); ++i) {
			List<Integer> group = null;
			if (routes.get(i) instanceof ScheduledResult r && r.getDaily()) {
				StringBuilder path = new StringBuilder();
				for (TransportRouteResultSegment leg : r.getSegments()) {
					path.append(leg.route.getOperator()).append('/').append(leg.route.getRef())
							.append('/').append(leg.route.getName()).append('/').append(leg.getStart().getId())
							.append('/').append(leg.getEnd().getId()).append(';');
				}
				List<List<Integer>> matches = paths.computeIfAbsent(path.toString(), k -> new java.util.ArrayList<>());
				int minutes = (r.getFinish() - r.getLeave()) / 60;
				for (List<Integer> ids : matches) {
					boolean fits = true;
					for (int id : ids) {
						ScheduledResult other = (ScheduledResult) routes.get(id);
						if (Math.abs(minutes - (other.getFinish() - other.getLeave()) / 60) > 2) {
							fits = false;
							break;
						}
					}
					if (fits) { group = ids; break; }
				}
				if (group == null) {
					group = new java.util.ArrayList<>();
					matches.add(group);
					groups.add(group);
				}
			} else {
				group = new java.util.ArrayList<>();
				groups.add(group);
			}
			group.add(i);
		}
		return groups;
	}

	public void setDepartures(List<TransportRouteResult> routes, List<Integer> ids) {
		if (ids.size() < 2) return;
		options = routes;
		departures = new java.util.ArrayList<>(ids);
		departures.sort(java.util.Comparator.comparingInt(id -> ((ScheduledResult) routes.get(id)).getLeave()));
	}

	private void updateDepartureTimes() {
		LinearLayout row = view.findViewById(R.id.departure_times_row);
		if (departures == null) return;
		if (row.getChildCount() != departures.size()) {
			row.removeAllViews();
			for (int id : departures) {
				ScheduledResult trip = (ScheduledResult) options.get(id);
				TextView button = new TextView(row.getContext());
				button.setText(StmPlanner.clock(trip.getLeave()));
				button.setContentDescription(trip.summary());
				button.setTextSize(15);
				button.setGravity(android.view.Gravity.CENTER);
				button.setMinHeight(AndroidUtils.dpToPx(app, 48));
				button.setMinWidth(AndroidUtils.dpToPx(app, 48));
				button.setOnClickListener(v -> {
					routeId = id;
					routeResult = trip;
					updateContent();
				});
				row.addView(button);
			}
		}
		int padding = AndroidUtils.dpToPx(app, 10);
		for (int i = 0; i < departures.size(); ++i) {
			TextView button = (TextView) row.getChildAt(i);
			boolean active = departures.get(i) == routeId;
			button.setSelected(active);
			button.setTextColor(active ? getActiveColor() : ColorUtilities.getSecondaryTextColor(app, nightMode));
			button.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
			if (active) {
				RouteScreenStyle.applyChip(button, nightMode);
			} else {
				button.setBackground(null);
			}
			button.setPadding(padding, 0, padding, 0);
		}
	}

	private String showButtonCustomTitle;
	private boolean routeInfoVisible = true;
	private boolean routeButtonsVisible = true;

	public interface PublicTransportCardListener {
		void onPublicTransportCardBadgePressed(@NonNull PublicTransportCard card, @NonNull TransportRouteResultSegment segment);
		void onPublicTransportCardBadgePressed(@NonNull PublicTransportCard card, @NonNull RouteCalculationResult result);
		void onPublicTransportCardBadgePressed(@NonNull PublicTransportCard card, @NonNull LatLon start, @NonNull LatLon end);
	}

	public PublicTransportCard(@NonNull MapActivity mapActivity, LatLon startLocation, LatLon endLocation,
							   @NonNull TransportRouteResult routeResult, int routeId) {
		super(mapActivity);
		this.startLocation = startLocation;
		this.endLocation = endLocation;
		this.routeResult = routeResult;
		this.routeId = routeId;
	}

	@Override
	public int getCardLayoutId() {
		return R.layout.transport_route_card;
	}

	public PublicTransportCardListener getTransportCardListener() {
		return transportCardListener;
	}

	public void setTransportCardListener(PublicTransportCardListener listener) {
		this.transportCardListener = listener;
	}

	public String getShowButtonCustomTitle() {
		return showButtonCustomTitle;
	}

	public void setShowButtonCustomTitle(String showButtonCustomTitle) {
		this.showButtonCustomTitle = showButtonCustomTitle;
	}

	public boolean isRouteInfoVisible() {
		return routeInfoVisible;
	}

	public void setRouteInfoVisible(boolean routeInfoVisible) {
		this.routeInfoVisible = routeInfoVisible;
	}

	public boolean isRouteButtonsVisible() {
		return routeButtonsVisible;
	}

	public void setRouteButtonsVisible(boolean routeButtonsVisible) {
		this.routeButtonsVisible = routeButtonsVisible;
	}

	@Override
	protected void updateContent() {
		List<TransportRouteResultSegment> segments = routeResult.getSegments();
		boolean badgesRowClickable = !routeInfoVisible && !routeButtonsVisible;
		createRouteBadges(segments, badgesRowClickable);

		view.findViewById(R.id.route_header).setVisibility(routeInfoVisible ? View.VISIBLE : View.GONE);
		view.findViewById(R.id.route_info).setVisibility(routeInfoVisible ? View.VISIBLE : View.GONE);
		view.findViewById(R.id.route_buttons).setVisibility(routeButtonsVisible ? View.VISIBLE : View.GONE);
		if (badgesRowClickable) {
			view.findViewById(R.id.badges_padding).setVisibility(View.VISIBLE);
			view.setBackgroundResource(AndroidUtils.resolveAttribute(view.getContext(), R.attr.card_and_list_background_basic));
			View info = view.findViewById(R.id.routes_info_container);
			int paddingLeft = info.getPaddingLeft();
			int paddingTop = info.getPaddingTop();
			int paddingRight = info.getPaddingRight();
			int paddingBottom = info.getPaddingBottom();
			info.setBackgroundResource(AndroidUtils.resolveAttribute(view.getContext(), android.R.attr.selectableItemBackground));
			info.setPadding(paddingLeft, paddingTop, paddingRight, paddingBottom);
			info.setOnClickListener(v -> notifyCardPressed());
		} else {
			view.findViewById(R.id.badges_padding).setVisibility(View.GONE);
		}

		TextView durationLine = view.findViewById(R.id.route_duration);
		TextView fromLine = view.findViewById(R.id.from_line);
		TextView timesText = view.findViewById(R.id.trip_times);

		durationLine.setText(OsmAndFormatter.getFormattedDuration(getTravelTime(segments), app));
		CharSequence way = getSecondLineDescrSpan(segments);
		if (routeResult instanceof ScheduledResult) {
			ScheduledResult result = (ScheduledResult) routeResult;
			String duration = StmPlanner.duration(result.getFinish() - result.getLeave());
			durationLine.setText(duration);
			timesText.setText(StmPlanner.clock(result.getLeave()) + " → " + StmPlanner.clock(result.getFinish()));
			ScheduledLeg first = (ScheduledLeg) segments.get(0);
			ScheduledLeg last = (ScheduledLeg) segments.get(segments.size() - 1);
			if (first.getEntryMode() != net.osmand.plus.stm.AccessMode.WALK || last.getExitMode() != net.osmand.plus.stm.AccessMode.WALK) {
				way = (first.getStayOn() != null ? "" : first.getEntryMode().getLabel() + " "
						+ StmPlanner.duration((int) first.walkTime) + " · ") + last.getExitMode().getLabel() + " " + StmPlanner.duration(last.getFinalWalk());
			}
			String leaveIn = result.getHome() >= 60 ? "Leave in " + StmPlanner.duration(result.getHome()) : "";
			CharSequence note = net.osmand.plus.stm.StmStyle.warn(app, result.note(), segments);
			boolean warned = segments.stream().anyMatch(leg -> !((ScheduledLeg) leg).getWarnings().isEmpty());
			fromLine.setText(joined(leaveIn, way, warned ? "" : note));
			TextView noteLine = view.findViewById(R.id.note_line);
			noteLine.setText(note);
			noteLine.setVisibility(warned ? View.VISIBLE : View.GONE);
		} else {
			fromLine.setText(joined(getFirstLineDescrSpan(), way, hasInterval(segments) ? getIntervalDescr(segments) : ""));
		}
		timesText.setVisibility(routeResult instanceof ScheduledResult ? View.VISIBLE : View.GONE);

		updateHoursLine(segments);
		updateDepartureTimes();
		updateButtons();

		view.findViewById(R.id.bottom_shadow).setVisibility(showBottomShadow ? View.VISIBLE : View.GONE);
		view.findViewById(R.id.card_divider).setVisibility(showTopShadow ? View.VISIBLE : View.GONE);
		view.findViewById(R.id.top_divider).setVisibility(!showTopShadow && showDivider ? View.VISIBLE : View.GONE);
		if (transparentBackground) {
			view.findViewById(R.id.routes_info_container).setBackground(null);
		}
	}

	/** Closed on arrival: only for the chosen trip, or the first one. */
	private void updateHoursLine(@NonNull List<TransportRouteResultSegment> segments) {
		TextView line = view.findViewById(R.id.hours_line);
		int chosen = Math.max(0, app.getTransportRoutingHelper().getCurrentRoute());
		if (transportCardListener == null && routeId != chosen && (departures == null || !departures.contains(chosen))) {
			line.setVisibility(View.GONE);
		} else if (routeResult instanceof ScheduledResult trip) {
			DestinationHours.show(line, trip, this::setLayoutNeeded);
		} else {
			DestinationHours.show(line, (int) getTravelTime(segments), this::setLayoutNeeded);
		}
	}

	/** One line of facts. Keeps the colours and bold names in them. */
	private CharSequence joined(CharSequence... parts) {
		android.text.SpannableStringBuilder line = new android.text.SpannableStringBuilder();
		for (CharSequence part : parts) {
			if (part.length() == 0) continue;
			if (line.length() > 0) line.append(" · ");
			line.append(part);
		}
		return line;
	}

	private boolean hasInterval(List<TransportRouteResultSegment> segments) {
		for (TransportRouteResultSegment segment : segments) {
			if (segment.route.hasInterval()) {
				return true;
			}
		}
		return false;
	}

	public void updateButtons() {
		int color = getActiveColor();
		// The page of one route has large buttons, the list of results a row of small ones beside the departure times
		boolean page = transportCardListener != null;
		LinearLayout buttons = view.findViewById(R.id.route_buttons);
		FrameLayout detailsButton = view.findViewById(R.id.details_button);
		FrameLayout showButton = view.findViewById(R.id.show_button);
		ImageView copyButton = view.findViewById(R.id.copy_trip_button);
		ImageView shareButton = view.findViewById(R.id.share_trip_button);
		if (page && buttons.indexOfChild(detailsButton) != 0) {
			view.findViewById(R.id.departure_times).setVisibility(View.GONE);
			buttons.removeView(detailsButton);
			buttons.addView(detailsButton, 0);
			buttons.removeView(copyButton);
			buttons.addView(copyButton);
			buttons.removeView(shareButton);
			buttons.addView(shareButton);
			int gap = AndroidUtils.dpToPx(app, 12);
			detailsButton.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
			LinearLayout.LayoutParams wide = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
			wide.setMarginStart(gap);
			wide.setMarginEnd(gap);
			showButton.setLayoutParams(wide);
			((ViewGroup.MarginLayoutParams) shareButton.getLayoutParams()).setMarginStart(gap);
			((ViewGroup.MarginLayoutParams) buttons.getLayoutParams()).bottomMargin = gap;
		}

		styleButton(detailsButton, page);
		detailsButton.setOnClickListener(v -> {
			app.getTransportRoutingHelper().setCurrentRoute(routeId);
			getMapActivity().refreshMap();
			notifyButtonPressed(DETAILS_BUTTON_INDEX);
		});

		copyButton.setImageDrawable(getActiveIcon(R.drawable.ic_action_copy));
		styleButton(copyButton, page);
		copyButton.setOnClickListener(v -> TripInfo.copy(getMapActivity(), routeResult));
		shareButton.setImageDrawable(getActiveIcon(R.drawable.ic_action_gshare_dark));
		styleButton(shareButton, page);
		shareButton.setOnClickListener(v -> TripInfo.share(getMapActivity(), routeResult));

		TextView showButtonDescr = view.findViewById(R.id.show_button_descr);
		ImageView showIcon = view.findViewById(R.id.show_button_icon);
		boolean current = isCurrentRoute();
		if (!page) {
			RouteScreenStyle.applyChosen(view, current, nightMode);
			view.setSelected(current);
		}
		String title = !Algorithms.isEmpty(showButtonCustomTitle) ? showButtonCustomTitle
				: app.getString(current ? R.string.shared_string_control_start : R.string.shared_string_show_on_map);
		showButtonDescr.setText(title);
		showButton.setContentDescription(title);
		showButtonDescr.setVisibility(page ? View.VISIBLE : View.GONE);
		showIcon.setVisibility(page ? View.GONE : View.VISIBLE);
		if (current) {
			// Also tells which trip is on the map
			color = ContextCompat.getColor(app, R.color.card_and_list_background_light);
			RouteScreenStyle.applyButton(showButton, true, nightMode);
			showButton.setOnClickListener(v -> notifyButtonPressed(SHOW_BUTTON_INDEX));
		} else {
			styleButton(showButton, page);
			showButton.setOnClickListener(v -> {
				app.getTransportRoutingHelper().setCurrentRoute(routeId);
				getMapActivity().refreshMap();
				notifyButtonPressed(SHOW_BUTTON_INDEX);
			});
		}
		showButtonDescr.setTextColor(color);
		showIcon.setImageDrawable(app.getUIUtilities().getPaintedIcon(R.drawable.ic_map, color));
		if (page) {
			net.osmand.plus.stm.GetOffReminder.updateButton(buttons, getMapActivity(), routeResult, nightMode);
		}
	}

	private void styleButton(@NonNull View button, boolean filled) {
		if (filled) {
			RouteScreenStyle.applyButton(button, false, nightMode);
		} else {
			button.setBackgroundResource(AndroidUtils.resolveAttribute(view.getContext(), android.R.attr.selectableItemBackground));
		}
	}

	public int getRouteId() {
		return routeId;
	}

	public boolean isCurrentRoute() {
		return routeId == app.getTransportRoutingHelper().getCurrentRoute();
	}

	private SpannableString getFirstLineDescrSpan() {
		String preferredMapLang = app.getSettings().MAP_PREFERRED_LOCALE.get();
		boolean transliterateNames = app.getSettings().MAP_TRANSLITERATE_NAMES.get();

		List<TransportRouteResultSegment> segments = routeResult.getSegments();
		String name = segments.get(0).getStart().getName(preferredMapLang, transliterateNames);
		String firstLine = Algorithms.capitalizeFirstLetter(app.getString(R.string.shared_string_from)) + " " + name;

		if (segments.size() > 1) {
			firstLine += " · " + app.getString(R.string.transfers_size, (segments.size() - 1));
		}

		SpannableString firstLineDesc = new SpannableString(firstLine);
		firstLineDesc.setSpan(new CustomTypefaceSpan(FontCache.getMediumFont()), firstLine.indexOf(name), firstLine.indexOf(name) + name.length(), 0);
		firstLineDesc.setSpan(new ForegroundColorSpan(getMainFontColor()), firstLine.indexOf(name), firstLine.indexOf(name) + name.length(), 0);

		return firstLineDesc;
	}

	private int getWalkTime(@NonNull List<TransportRouteResultSegment> segments) {
		int walkTimeReal = app.getTransportRoutingHelper().getWalkingTime(segments);
		return walkTimeReal > 0 ? walkTimeReal : (int) routeResult.getWalkTime();
	}

	private int getTravelTime(@NonNull List<TransportRouteResultSegment> segments) {
		return (int) routeResult.getTravelTime() + getWalkTime(segments);
	}

	private SpannableString getSecondLineDescrSpan(List<TransportRouteResultSegment> segments) {
		TransportRoutingHelper transportRoutingHelper = app.getTransportRoutingHelper();
		Typeface typeface = FontCache.getMediumFont();
		int walkTime = getWalkTime(segments);
		String walkTimeStr = OsmAndFormatter.getFormattedDuration(walkTime, app);
		int walkDistanceReal = transportRoutingHelper.getWalkingDistance(segments);
		int walkDistancePT = (int) routeResult.getWalkDist();
		int walkDistance = walkDistanceReal > 0 ? walkDistanceReal : walkDistancePT;
		String walkDistanceStr = OsmAndFormatter.getFormattedDistance(walkDistance, app);
		int travelDist = (int) routeResult.getTravelDist() + walkDistance;
		String travelDistStr = OsmAndFormatter.getFormattedDistance(travelDist, app);

		// The length of the whole trip says little when the timetable gives its duration
		String secondLine = (routeResult instanceof ScheduledResult ? "" : travelDistStr + " · ") + app.getString(R.string.shared_string_walk) + " " + walkTimeStr + ", " + walkDistanceStr;

		SpannableString secondLineDesc = new SpannableString(secondLine);

		int mainFontColor = getMainFontColor();
		int startWalkTime = secondLine.lastIndexOf(walkTimeStr);
		secondLineDesc.setSpan(new ForegroundColorSpan(mainFontColor), startWalkTime, startWalkTime + walkTimeStr.length(), 0);
		secondLineDesc.setSpan(new CustomTypefaceSpan(typeface), startWalkTime, startWalkTime + walkTimeStr.length(), 0);

		return secondLineDesc;
	}

	private String getIntervalDescr(List<TransportRouteResultSegment> segments) {
		String interval = Algorithms.capitalizeFirstLetter(app.getString(R.string.shared_string_interval));
		Iterator<TransportRouteResultSegment> iterator = segments.iterator();
		boolean firstInterval = true;
		while (iterator.hasNext()) {
			TransportRouteResultSegment segment = iterator.next();
			if (segment.route.hasInterval()) {
				if (firstInterval) {
					interval = app.getString(R.string.ltr_or_rtl_combine_via_space, interval,
							app.getString(R.string.ltr_or_rtl_combine_via_dash,
									segment.route.getRef(), segment.route.getInterval()));
					firstInterval = false;
				} else {
					interval = app.getString(R.string.ltr_or_rtl_combine_via_comma, interval,
							app.getString(R.string.ltr_or_rtl_combine_via_dash,
									segment.route.getRef(), segment.route.getInterval()));
				}
			}
		}
		return interval;
	}

	private void createRouteBadges(List<TransportRouteResultSegment> segments, boolean badgesRowClickable) {
		int itemsSpacing = AndroidUtils.dpToPx(app, 6);
		FlowLayout routesBadges = view.findViewById(R.id.routes_badges);
		routesBadges.removeAllViews();
		if (routeResult instanceof ScheduledResult) {
			TransportRouteResultSegment previous = null;
			for (TransportRouteResultSegment segment : segments) {
				ScheduledLeg leg = (ScheduledLeg) segment;
				LatLon start = appendVisits(routesBadges, leg.getBefore(),
						previous == null ? startLocation : previous.getEnd().getLocation(), badgesRowClickable, itemsSpacing);
				if (leg.walkTime > 0) {
					appendBadge(routesBadges, createAccessBadge(leg.getEntryMode(), leg.walkTime, start, leg.getStart().getLocation(), badgesRowClickable), itemsSpacing);
				}
				if (leg.getWaiting() > 0) {
					View wait = createWalkRouteBadge(leg.getWaiting(), null, null, false);
					((ImageView) wait.findViewById(R.id.transport_stop_route_icon)).setImageDrawable(getActiveIcon(R.drawable.ic_action_time));
					wait.setContentDescription("Wait " + StmPlanner.duration(leg.getWaiting()));
					appendBadge(routesBadges, wait, itemsSpacing);
				}
				appendBadge(routesBadges, createRouteBadge(leg, badgesRowClickable), itemsSpacing);
				previous = segment;
			}
			if (previous instanceof ScheduledLeg && ((ScheduledLeg) previous).getExitBuffer() > 0) {
				int buffer = ((ScheduledLeg) previous).getExitBuffer();
				View badge = createWalkRouteBadge(buffer, null, null, false);
				((ImageView) badge.findViewById(R.id.transport_stop_route_icon)).setImageDrawable(getActiveIcon(R.drawable.ic_action_time));
				badge.setContentDescription(app.getString(R.string.nav_extra_time, StmPlanner.duration(buffer)));
				appendBadge(routesBadges, badge, itemsSpacing);
			}
			LatLon lastPlace = previous == null ? null : appendVisits(routesBadges, ((ScheduledLeg) previous).getAfter(),
					previous.getEnd().getLocation(), badgesRowClickable, itemsSpacing);
			if (previous != null && routeResult.getFinishWalkDist() > 0) {
				appendBadge(routesBadges, createAccessBadge(((ScheduledLeg) previous).getExitMode(), ((ScheduledLeg) previous).getFinalWalk(),
						lastPlace, endLocation, badgesRowClickable), itemsSpacing);
			}
			return;
		}

		TransportRoutingHelper transportRoutingHelper = app.getTransportRoutingHelper();
		Iterator<TransportRouteResultSegment> iterator = segments.iterator();
		TransportRouteResultSegment prevSegment = null;
		while (iterator.hasNext()) {
			TransportRouteResultSegment s = iterator.next();
			RouteCalculationResult walkingSegment = transportRoutingHelper.getWalkingRouteSegment(prevSegment, s);
			if (walkingSegment != null) {
				double walkTime = walkingSegment.getRoutingTime();
				if (walkTime > MIN_WALK_TIME) {
					routesBadges.addView(createWalkRouteBadge(walkingSegment, badgesRowClickable), new FlowLayout.LayoutParams(itemsSpacing, itemsSpacing));
					routesBadges.addView(createArrow(), new FlowLayout.LayoutParams(itemsSpacing, itemsSpacing));
				}
			} else if (s.walkDist > 0) {
				double walkTime = getWalkTime(s.walkDist, routeResult.getWalkSpeed());
				if (walkTime > MIN_WALK_TIME) {
					LatLon start;
					LatLon end = s.getStart().getLocation();
					if (prevSegment != null) {
						start = prevSegment.getEnd().getLocation();
					} else {
						start = this.startLocation;
					}
					routesBadges.addView(createWalkRouteBadge(walkTime, start, end, badgesRowClickable), new FlowLayout.LayoutParams(itemsSpacing, itemsSpacing));
					routesBadges.addView(createArrow(), new FlowLayout.LayoutParams(itemsSpacing, itemsSpacing));
				}
			}
			routesBadges.addView(createRouteBadge(s, badgesRowClickable), new FlowLayout.LayoutParams(itemsSpacing, itemsSpacing));
			for (TransportRouteResultSegment a : s.alternatives) {
				routesBadges.addView(createRouteBadge(a, badgesRowClickable), new FlowLayout.LayoutParams(itemsSpacing, itemsSpacing));
			}

			if (iterator.hasNext()) {
				routesBadges.addView(createArrow(), new FlowLayout.LayoutParams(itemsSpacing, itemsSpacing));
			} else {
				walkingSegment = transportRoutingHelper.getWalkingRouteSegment(s, null);
				if (walkingSegment != null) {
					double walkTime = walkingSegment.getRoutingTime();
					if (walkTime > MIN_WALK_TIME) {
						routesBadges.addView(createArrow(), new FlowLayout.LayoutParams(itemsSpacing, itemsSpacing));
						routesBadges.addView(createWalkRouteBadge(walkingSegment, badgesRowClickable), new FlowLayout.LayoutParams(itemsSpacing, itemsSpacing));
					}
				} else {
					double finishWalkDist = routeResult.getFinishWalkDist();
					if (finishWalkDist > 0) {
						double walkTime = getWalkTime(finishWalkDist, routeResult.getWalkSpeed());
						if (walkTime > MIN_WALK_TIME) {
							LatLon start = s.getEnd().getLocation();
							LatLon end = this.endLocation;
							routesBadges.addView(createArrow(), new FlowLayout.LayoutParams(itemsSpacing, itemsSpacing));
							routesBadges.addView(createWalkRouteBadge(walkTime, start, end, badgesRowClickable));
						}
					}
				}
			}
			prevSegment = s;
		}
	}

	/** The stops of a trip with the walk to each of them. Returns where the last one is, or the starting point. */
	private LatLon appendVisits(FlowLayout row, List<StopVisit> visits, LatLon start, boolean badgesRowClickable, int spacing) {
		LatLon place = start;
		for (StopVisit visit : visits) {
			if (visit.getWalk() > 0) {
				appendBadge(row, createAccessBadge(net.osmand.plus.stm.AccessMode.WALK, visit.getWalk(), place, visit.getLocation(),
						badgesRowClickable), spacing);
			}
			String name = visit.name(app);
			View badge = createWalkRouteBadge(visit.getStay(), null, null, false);
			((ImageView) badge.findViewById(R.id.transport_stop_route_icon)).setImageDrawable(getActiveIcon(R.drawable.ic_action_intermediate));
			String shortName = name.length() > MAX_STOP_NAME ? name.substring(0, MAX_STOP_NAME).trim() + "…" : name;
			((TextView) badge.findViewById(R.id.transport_stop_route_text)).setText(visit.getStay() > 0
					? shortName + " · " + StopStays.label(app, visit.getStay()) : shortName);
			badge.setContentDescription(visit.title(app) + ", " + name);
			appendBadge(row, badge, spacing);
			place = visit.getLocation();
		}
		return place;
	}

	private void appendBadge(FlowLayout row, View badge, int spacing) {
		if (row.getChildCount() > 0) {
			row.addView(createArrow(), new FlowLayout.LayoutParams(spacing, spacing));
		}
		row.addView(badge, new FlowLayout.LayoutParams(spacing, spacing));
	}

	private View createRouteBadge(@NonNull TransportRouteResultSegment segment, boolean badgesRowClickable) {
		LinearLayout bageView = (LinearLayout) themedInflater.inflate(R.layout.transport_stop_route_item_with_icon, null, false);
		TransportRoute transportRoute = segment.route;
		TransportStopRoute transportStopRoute = TransportStopRoute.getTransportStopRoute(transportRoute, segment.getStart());

		String routeRef = segment.route.getAdjustedRouteRef(true);
		if (segment instanceof ScheduledLeg) {
			routeRef = ("subway".equals(segment.route.getType()) ? "Métro " : "") + segment.route.getRef();
		}
		int bgColor = transportStopRoute.getColor(app, nightMode);

		TextView transportStopRouteTextView = bageView.findViewById(R.id.transport_stop_route_text);
		ImageView transportStopRouteImageView = bageView.findViewById(R.id.transport_stop_route_icon);

		int drawableResId = transportStopRoute.type == null ? R.drawable.ic_action_bus_dark : transportStopRoute.type.getResourceId();
		transportStopRouteImageView.setImageDrawable(app.getUIUtilities().getPaintedIcon(drawableResId, ColorUtilities.getContrastColor(app, bgColor, true)));
		transportStopRouteTextView.setText(routeRef);
		GradientDrawable gradientDrawableBg = (GradientDrawable) bageView.getBackground();
		gradientDrawableBg.setColor(bgColor);
		transportStopRouteTextView.setTextColor(ColorUtilities.getContrastColor(app, bgColor, true));
		net.osmand.plus.stm.StmStyle.badge(transportRoute, gradientDrawableBg, transportStopRouteImageView, transportStopRouteTextView);

		if (transportCardListener != null && !badgesRowClickable) {
			bageView.findViewById(R.id.button).setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					transportCardListener.onPublicTransportCardBadgePressed(PublicTransportCard.this, segment);
				}
			});
		} else {
			bageView.findViewById(R.id.button).setBackground(null);
		}
		if (!badgesRowClickable) {
			// In the list of results a tap does nothing else
			net.osmand.plus.stm.AvoidChoices.attach(bageView.findViewById(R.id.button), getMapActivity(), segment, nightMode, transportCardListener == null);
		}
		return bageView;
	}

	private View createWalkRouteBadge(@NonNull RouteCalculationResult result, boolean badgesRowClickable) {
		View v = createWalkRouteBadge(result.getRoutingTime(), null, null, badgesRowClickable);
		if (transportCardListener != null && !badgesRowClickable) {
			v.setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					transportCardListener.onPublicTransportCardBadgePressed(PublicTransportCard.this, result);
				}
			});
		}
		return v;
	}

	private View createAccessBadge(net.osmand.plus.stm.AccessMode mode, double time, LatLon start, LatLon end, boolean clickable) {
		View badge = createWalkRouteBadge(time, start, end, clickable);
		((ImageView) badge.findViewById(R.id.transport_stop_route_icon)).setImageDrawable(getActiveIcon(mode.getIcon()));
		badge.setContentDescription(mode.getLabel() + " " + StmPlanner.duration((int) time));
		return badge;
	}

	private View createWalkRouteBadge(double walkTime, @Nullable LatLon start, @Nullable LatLon end, boolean badgesRowClickable) {
		LinearLayout bageView = (LinearLayout) getMapActivity().getLayoutInflater().inflate(R.layout.transport_stop_route_item_with_icon, null, false);
		int activeColor = getActiveColor();

		TextView transportStopRouteTextView = bageView.findViewById(R.id.transport_stop_route_text);
		ImageView transportStopRouteImageView = bageView.findViewById(R.id.transport_stop_route_icon);

		Drawable icPedestrian = getActiveIcon(R.drawable.ic_action_pedestrian_dark);
		transportStopRouteImageView.setImageDrawable(AndroidUtils.getDrawableForDirection(app, icPedestrian));
		transportStopRouteTextView.setText(OsmAndFormatter.getFormattedDuration((int) walkTime, app));
		GradientDrawable gradientDrawableBg = (GradientDrawable) bageView.getBackground();
		gradientDrawableBg.setColor(activeColor);
		transportStopRouteTextView.setTextColor(activeColor);

		AndroidUtils.setBackground(app, bageView, nightMode, R.drawable.btn_border_active_light, R.drawable.btn_border_active_dark);

		if (transportCardListener != null && start != null && end != null && !badgesRowClickable) {
			bageView.findViewById(R.id.button).setOnClickListener(new View.OnClickListener() {
				@Override
				public void onClick(View v) {
					transportCardListener.onPublicTransportCardBadgePressed(PublicTransportCard.this, start, end);
				}
			});
		} else {
			bageView.findViewById(R.id.button).setBackground(null);
		}
		return bageView;
	}

	private View createArrow() {
		MapActivity mapActivity = getMapActivity();
		LinearLayout container = new LinearLayout(mapActivity);
		ImageView arrow = new ImageView(mapActivity);
		Drawable icArrow = getContentIcon(R.drawable.ic_action_arrow_forward_16);
		arrow.setImageDrawable(AndroidUtils.getDrawableForDirection(app, icArrow));
		container.addView(arrow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, AndroidUtils.dpToPx(app, 28)));
		return container;
	}

	private double getWalkTime(double walkDist, double walkSpeed) {
		return walkDist / walkSpeed;
	}
}