package net.osmand.plus.routepreparationmenu.cards;

import static net.osmand.plus.charts.ChartUtils.createGPXElevationDataSet;
import static net.osmand.plus.charts.ChartUtils.createGPXSlopeDataSet;
import static net.osmand.plus.charts.GPXDataSetAxisType.DISTANCE;
import static net.osmand.plus.settings.enums.TrackApproximationType.MANUAL;
import static net.osmand.plus.utils.OsmAndFormatter.getFormattedAlt;
import static net.osmand.plus.utils.OsmAndFormatter.getFormattedDistance;
import static net.osmand.plus.utils.OsmAndFormatter.getFormattedDuration;
import static net.osmand.plus.utils.OsmAndFormatter.getFormattedTimeShort;

import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.github.mikephil.charting.charts.ElevationChart;
import com.github.mikephil.charting.data.LineData;
import com.github.mikephil.charting.interfaces.datasets.ILineDataSet;

import net.osmand.plus.R;
import net.osmand.plus.activities.MapActivity;
import net.osmand.plus.charts.ChartUtils;
import net.osmand.plus.charts.ElevationChartAppearance;
import net.osmand.plus.charts.GPXDataSetType;
import net.osmand.plus.charts.OrderedLineDataSet;
import net.osmand.plus.helpers.AndroidUiHelper;
import net.osmand.plus.routepreparationmenu.EmissionHelper;
import net.osmand.plus.routepreparationmenu.EmissionHelper.MotorType;
import net.osmand.plus.routepreparationmenu.RouteScreenStyle;
import net.osmand.plus.routepreparationmenu.TripInfo;
import net.osmand.plus.routing.RoutingHelper;
import net.osmand.plus.stops.StopStays;
import net.osmand.plus.settings.backend.ApplicationMode;
import net.osmand.plus.widgets.dialogbutton.DialogButton;
import net.osmand.shared.gpx.GpxFile;
import net.osmand.shared.gpx.GpxTrackAnalysis;

import java.util.ArrayList;
import java.util.List;

public class SimpleRouteCard extends MapBaseCard {

	private final GpxFile gpxFile;
	private final RoutingHelper routingHelper;

	private LineData lineData;

	public SimpleRouteCard(@NonNull MapActivity mapActivity, @NonNull GpxFile gpxFile) {
		super(mapActivity);
		this.gpxFile = gpxFile;
		routingHelper = mapActivity.getRoutingHelper();
	}

	@Override
	public int getCardLayoutId() {
		return R.layout.route_info_statistic;
	}

	@Override
	protected void updateContent() {
		setupChart();
		setupInfoRows();
		setupDetailsButton();
		setupAttachToRoadsCard();
		view.findViewById(R.id.route_info_controls).setOnClickListener(v -> notifyCardPressed());
	}

	private void setupInfoRows() {
		setupFirstRow();
		setupSecondRow();
	}

	private void setupSecondRow() {
		GpxTrackAnalysis analysis = gpxFile.getAnalysis(0);
		boolean hasElevationData = analysis.hasElevationData();
		if (hasElevationData) {
			TextView uphill = view.findViewById(R.id.uphill);
			TextView downhill = view.findViewById(R.id.downhill);

			uphill.setText(getFormattedAlt(analysis.getDiffElevationUp(), app));
			downhill.setText(getFormattedAlt(analysis.getDiffElevationDown(), app));
		}
		AndroidUiHelper.updateVisibility(view.findViewById(R.id.uphill_container), hasElevationData);
		AndroidUiHelper.updateVisibility(view.findViewById(R.id.downhill_container), hasElevationData);
		setupEmission();
	}

	private void setupEmission() {
		EmissionHelper emissionHelper = new EmissionHelper(app);
		MotorType motorType = emissionHelper.getMotorTypeForMode(routingHelper.getAppMode());
		if (motorType != null) {
			emissionHelper.getEmission(motorType, routingHelper.getLeftDistance(), result -> {
				TextView textView = view.findViewById(R.id.emission);
				textView.setText(result);
				AndroidUiHelper.updateVisibility(view.findViewById(R.id.emission_container), true);
				return true;
			});
		}
	}

	private void setupChart() {
		ElevationChart chart = view.findViewById(R.id.chart);
		GpxTrackAnalysis analysis = gpxFile.getAnalysis(0);

		if (analysis.hasElevationData()) {
			ElevationChartAppearance appearance = new ElevationChartAppearance();
			appearance.setTopOffset(10f);
			appearance.setBottomOffset(4f);
			appearance.setUseGesturesAndScale(false);
			ChartUtils.setupElevationChart(chart, appearance);

			LineData data = lineData;
			if (data == null) {
				List<ILineDataSet> dataSets = new ArrayList<>();
				OrderedLineDataSet slopeDataSet;
				OrderedLineDataSet elevationDataSet = createGPXElevationDataSet(app, chart, analysis,
						GPXDataSetType.ALTITUDE, DISTANCE, false, true, false);
				dataSets.add(elevationDataSet);
				slopeDataSet = createGPXSlopeDataSet(app, chart, analysis, GPXDataSetType.SLOPE, DISTANCE,
						elevationDataSet.getEntries(), true, true, false);
				if (slopeDataSet != null) {
					dataSets.add(slopeDataSet);
				}
				data = new LineData(dataSets);
				lineData = data;
			}
			chart.setData(data);
		}
		AndroidUiHelper.updateVisibility(chart, analysis.hasElevationData());
	}

	private void setupDetailsButton() {
		DialogButton button = view.findViewById(R.id.details_button);
		button.setOnClickListener(v -> notifyCardPressed());
		RouteScreenStyle.applyButton(button.getButtonView(), false, nightMode);

		DialogButton copyButton = view.findViewById(R.id.copy_trip_button);
		copyButton.setOnClickListener(v -> TripInfo.copy(mapActivity));
		RouteScreenStyle.applyButton(copyButton.getButtonView(), false, nightMode);
	}

	private void setupFirstRow() {
		int leftTime = routingHelper.getLeftTime();
		TextView duration = view.findViewById(R.id.firstRow);
		duration.setText(getFormattedDuration(leftTime, app));

		int stays = StopStays.total(app);
		String distance = getFormattedDistance(routingHelper.getLeftDistance(), app);
		String time = getFormattedTimeShort(leftTime + stays, true);
		TextView distanceAndArrival = view.findViewById(R.id.distance_and_arrival);
		distanceAndArrival.setText(distance + " · " + time);
		distanceAndArrival.setContentDescription(distance + ", " + app.getString(R.string.arrive_at_time, time));
		// The duration is only the time on the way
		TextView included = view.findViewById(R.id.stops_included);
		included.setText(app.getString(R.string.stops_included, StopStays.label(app, stays)));
		AndroidUiHelper.updateVisibility(included, stays > 0);
	}

	private void setupAttachToRoadsCard() {
		FrameLayout container = view.findViewById(R.id.attach_to_roads_banner_container);
		container.removeAllViews();

		GpxFile gpxFile = routingHelper.getCurrentGPX();
		ApplicationMode appMode = routingHelper.getAppMode();
		if (gpxFile != null && !gpxFile.isAttachedToRoads() && settings.DETAILED_TRACK_GUIDANCE.getModeValue(appMode) == MANUAL) {
			AttachTrackToRoadsBannerCard card = new AttachTrackToRoadsBannerCard(mapActivity);
			card.setListener(getListener());
			container.addView(card.build(mapActivity));
			AndroidUiHelper.updateVisibility(container, true);
		} else {
			AndroidUiHelper.updateVisibility(container, false);
		}
	}
}
