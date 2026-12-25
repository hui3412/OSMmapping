package net.osmand.plus.routing;

import static net.osmand.plus.notifications.OsmandNotification.NotificationType.NAVIGATION;

import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.osmand.Location;
import net.osmand.PlatformUtil;
import net.osmand.data.LatLon;
import net.osmand.map.WorldRegion;
import net.osmand.plus.OsmandApplication;
import net.osmand.plus.R;
import net.osmand.plus.onlinerouting.engine.OnlineRoutingEngine;
import net.osmand.plus.routing.GPXRouteParams.GPXRouteParamsBuilder;
import net.osmand.plus.routing.RouteCalculationParams.RouteCalculationResultListener;
import net.osmand.plus.settings.backend.ApplicationMode;
import net.osmand.plus.settings.backend.OsmandSettings;
import net.osmand.router.FastRoutingState;
import net.osmand.router.MissingMapsCalculationResult;
import net.osmand.router.RouteCalculationProgress;
import net.osmand.util.Algorithms;

import org.apache.commons.logging.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

class RouteRecalculationHelper {
	private static final Log LOG = PlatformUtil.getLog(RouteRecalculationHelper.class);

	private static final int RECALCULATE_THRESHOLD_COUNT_CAUSING_FULL_RECALCULATE = 3;
	private static final int RECALCULATE_THRESHOLD_CAUSING_FULL_RECALCULATE_INTERVAL = 2 * 60 * 1000;
	private static final long SUGGEST_MAPS_ONLINE_SEARCH_WAITING_TIME = 60000;

	private final OsmandApplication app;
	private final RoutingHelper routingHelper;

	private final ExecutorService executor = new RouteRecalculationExecutor();
	private final Map<Future<?>, RouteRecalculationTask> tasksMap = new LinkedHashMap<>();
	private final SuppressedRecalculationPrompt suppressedRecalculationPrompt = new SuppressedRecalculationPrompt();
	private RouteRecalculationTask lastTask;
	private volatile RouteCalculationProgress sideProgress;

	private long lastTimeEvaluatedRoute;
	private String lastRouteCalcError;
	private String lastRouteCalcErrorShort;
	private long recalculateCountInInterval;
	private int evalWaitInterval;
	private boolean memoryLimitExceeded; // the last navigation calculation was stopped by NativeRoutingMemoryGuard

	private Set<RouteCalculationProgressListener> calculationProgressListeners = new HashSet<>();

	RouteRecalculationHelper(@NonNull RoutingHelper routingHelper) {
		this.routingHelper = routingHelper;
		this.app = routingHelper.getApplication();
	}

	String getLastRouteCalcError() {
		return lastRouteCalcError;
	}

	String getLastRouteCalcErrorShort() {
		return lastRouteCalcErrorShort;
	}

	public void addCalculationProgressListener(@NonNull RouteCalculationProgressListener listener) {
		Set<RouteCalculationProgressListener> listeners = new HashSet<>(this.calculationProgressListeners);
		listeners.add(listener);
		this.calculationProgressListeners = listeners;
	}

	public void removeCalculationProgressListener(@NonNull RouteCalculationProgressListener listener) {
		Set<RouteCalculationProgressListener> listeners = new HashSet<>(this.calculationProgressListeners);
		listeners.remove(listener);
		this.calculationProgressListeners = listeners;
	}

	boolean isRouteBeingCalculated() {
		synchronized (routingHelper) {
			for (Future<?> future : tasksMap.keySet()) {
				if (!future.isDone()) {
					return true;
				}
			}
		}
		return false;
	}

	void resetEvalWaitInterval() {
		evalWaitInterval = 0;
		memoryLimitExceeded = false;
	}

	void stopCalculationIfParamsNotChanged() {
		synchronized (routingHelper) {
			//boolean hasPendingTasks = tasksMap.isEmpty();
			for (Entry<Future<?>, RouteRecalculationTask> taskFuture : tasksMap.entrySet()) {
				RouteRecalculationTask task = taskFuture.getValue();
				if (!task.isParamsChanged()) {
					taskFuture.getKey().cancel(false);
					task.stopCalculation();
				}
			}
			// Avoid offRoute/onRoute loop, #16571
			//if (hasPendingTasks) {
			//	if (isFollowingMode()) {
			//		getVoiceRouter().announceBackOnRoute();
			//	}
			//}
		}
	}

	void stopCalculation() {
		synchronized (routingHelper) {
			for (Entry<Future<?>, RouteRecalculationTask> taskFuture : tasksMap.entrySet()) {
				taskFuture.getValue().stopCalculation();
				taskFuture.getKey().cancel(false);
			}
		}
	}

	private OsmandSettings getSettings() {
		return routingHelper.getSettings();
	}

	private ApplicationMode getAppMode() {
		return routingHelper.getAppMode();
	}

	private boolean isFollowingMode() {
		return routingHelper.isFollowingMode();
	}

	private VoiceRouter getVoiceRouter() {
		return routingHelper.getVoiceRouter();
	}

	private Location getLastFixedLocation() {
		return routingHelper.getLastFixedLocation();
	}

	private boolean isDeviatedFromRoute() {
		return routingHelper.isDeviatedFromRoute();
	}

	private Location getLastProjection() {
		return routingHelper.getLastProjection();
	}

	private void setNewRoute(RouteCalculationResult prevRoute, RouteCalculationResult res, Location start) {
		boolean newRoute = !prevRoute.isCalculated();
		if (isFollowingMode()) {
			Location lastFixedLocation = getLastFixedLocation();
			if (lastFixedLocation != null) {
				start = lastFixedLocation;
			}
			// try remove false route-recalculated prompts by checking direction to second route node
			boolean wrongMovementDirection = false;
			boolean askedFor = routingHelper.getRoadClosed().takeAnnouncement();
			List<Location> routeNodes = res.getImmutableAllLocations();
			if (routeNodes != null && res.currentRoute + 1 < routeNodes.size()) {
				wrongMovementDirection = SuppressedRecalculationPrompt.isRouteAgainstMovement(start, res);
				// set/reset evalWaitInterval only if new route is in forward direction
				if (wrongMovementDirection) {
					evalWaitInterval = 3000;
				} else {
					evalWaitInterval = Math.max(3000, evalWaitInterval * 3 / 2);
					evalWaitInterval = Math.min(evalWaitInterval, 120000);
				}
			}
			// trigger voice prompt only if new route is in forward direction
			// If route is in wrong direction after one more setLocation it will be recalculated
			if (shouldAnnounceNewRoute(res)) {
				if (newRoute) {
					suppressedRecalculationPrompt.reset();
					getVoiceRouter().newRouteIsCalculated(true);
				} else if (suppressedRecalculationPrompt.shouldAnnounce(System.currentTimeMillis(), wrongMovementDirection)
						|| askedFor) {
					getVoiceRouter().newRouteIsCalculated(false);
				}
			}
		}
		app.getWaypointHelper().setNewRoute(res);
		routingHelper.newRouteCalculated(newRoute, res);
		if (res.initialCalculation) {
			app.runInUIThread(() -> routingHelper.recalculateRouteDueToSettingsChange(false));
		}
	}

	void onRouteFollowed(long now) {
		suppressedRecalculationPrompt.onRouteFollowed(now);
	}

	void onRouteNotFollowed() {
		suppressedRecalculationPrompt.onRouteNotFollowed();
	}

	void onRouteCleared() {
		suppressedRecalculationPrompt.onRouteCleared();
	}

	private boolean shouldAnnounceNewRoute(RouteCalculationResult res) {
		if (res.getAppMode().getRouteService() == RouteService.ONLINE) {
			OnlineRoutingEngine engine = app.getOnlineRoutingHelper().getEngineByKey(res.getAppMode().getRoutingProfile());
			if (engine != null && engine.isOnlineEngineWithApproximation()) {
				return res.initialCalculation; // announce at 1st phase (before approximation)
			}
		}
		return !res.initialCalculation; // announce at final
	}

	/**
	 * Calculates a route that has nothing to do with the navigation: it is not in tasksMap, so nobody sees it as
	 * "being calculated", and its result goes to the listener only. It shares the thread of the real calculations,
	 * because native routing should not run twice at once, and is cancelled as soon as a real one starts.
	 * The listener is called on that thread, but not when the calculation was cancelled.
	 */
	boolean startSideCalculation(@NonNull RouteCalculationParams params, @NonNull RouteCalculationResultListener listener) {
		RouteCalculationProgress progress = params.calculationProgress;
		return startSideWork(progress, () -> {
			RouteCalculationResult result;
			try {
				result = routingHelper.getProvider().calculateRouteImpl(params);
			} catch (RuntimeException | OutOfMemoryError e) {
				LOG.error("Side calculation failed", e);
				result = new RouteCalculationResult(e.getMessage());
			}
			if (!progress.isCancelled || progress.memoryLimitExceeded) {
				listener.onRouteCalculated(result);
			}
		});
	}

	/** The same for any work that ends soon after the progress was cancelled. It must not throw. */
	boolean startSideWork(@NonNull RouteCalculationProgress progress, @NonNull Runnable work) {
		synchronized (routingHelper) {
			if (isRouteBeingCalculated()) {
				return false;
			}
			stopSideCalculation();
			sideProgress = progress;
			executor.execute(() -> {
				if (!progress.isCancelled) {
					work.run();
				}
			});
		}
		return true;
	}

	/** What the route of the navigation was calculated with, or null when that is not known. */
	@Nullable
	RouteCalculationParams copyRouteParams(@NonNull RouteCalculationProgress progress) {
		synchronized (routingHelper) {
			RouteCalculationParams last = lastTask != null ? lastTask.params : null;
			if (last == null || last.alternateResultListener != null || last.gpxRoute != null || last.mode != getAppMode()
					|| last.end == null || !last.end.equals(routingHelper.getFinalLocation())) {
				return null;
			}
			RouteCalculationParams params = new RouteCalculationParams();
			params.ctx = app;
			params.mode = last.mode;
			params.start = last.start;
			params.end = last.end;
			params.intermediates = last.intermediates;
			params.fast = last.fast;
			params.leftSide = last.leftSide;
			params.silent = true;
			params.calculationProgress = progress;
			return params;
		}
	}

	/** After {@link RoutingHelper#chooseRoute}: the places along the route may take a moment to find. */
	void updateWaypoints(@NonNull RouteCalculationResult route) {
		executor.execute(() -> {
			if (routingHelper.getRoute() == route) {
				app.getWaypointHelper().setNewRoute(route);
				RouteCalculationResult now = routingHelper.getRoute();
				if (now != route) {
					app.getWaypointHelper().setNewRoute(now); // it changed in the meantime
				}
			}
		});
	}

	/** Takes no lock: it is also called with the lock of TransportRoutingHelper held. */
	void stopSideCalculation() {
		RouteCalculationProgress progress = sideProgress;
		if (progress != null) {
			progress.isCancelled = true;
		}
	}

	void startRouteCalculationThread(RouteCalculationParams params, boolean paramsChanged, boolean updateProgress) {
		synchronized (routingHelper) {
			stopSideCalculation();
			getSettings().LAST_ROUTE_APPLICATION_MODE.set(getAppMode());
			RouteRecalculationTask newTask = new RouteRecalculationTask(this,
					params, paramsChanged, updateProgress);
			lastTask = newTask;
			onRouteCalculationStart(params);
			if (updateProgress) {
				updateProgressWithDelay(params);
			}
			Future<?> future = executor.submit(newTask);
			tasksMap.put(future, newTask);
		}
	}

	public void recalculateRouteInBackground(Location start, LatLon end, List<LatLon> intermediates,
	                                         GPXRouteParamsBuilder gpxRoute, RouteCalculationResult previousRoute,
	                                         boolean paramsChanged, boolean onlyStartPointChanged) {
		if (start == null || end == null) {
			return;
		}
		if (memoryLimitExceeded && onlyStartPointChanged) {
			return; // the same route would be stopped again: wait for the target points or the settings to change
		}
		try {
			if (PlatformUtil.getOsmandRegions() == null || !app.getAppInitializer().isRoutingConfigInitialized()) {
				app.showToastMessage(R.string.waiting_for_route_calculation);
				LOG.warn("recalculateRouteInBackground is waiting for initialization");
				return; // will be retried automatically
			}
		} catch (IOException e) {
			LOG.warn("getOsmandRegions", e);
		}
		// do not evaluate very often
		if ((!isRouteBeingCalculated() && System.currentTimeMillis() - lastTimeEvaluatedRoute > evalWaitInterval)
				|| paramsChanged || !onlyStartPointChanged) {
			if (System.currentTimeMillis() - lastTimeEvaluatedRoute < RECALCULATE_THRESHOLD_CAUSING_FULL_RECALCULATE_INTERVAL) {
				recalculateCountInInterval++;
			}
			ApplicationMode mode = getAppMode();
			RouteCalculationParams params = new RouteCalculationParams();
			params.start = start;
			params.end = end;
			params.intermediates = intermediates;
			if (gpxRoute != null) {
				params.gpxRoute = gpxRoute.build(app, end);
			} else {
				params.gpxRoute = null;
			}
			params.onlyStartPointChanged = onlyStartPointChanged;
			if (recalculateCountInInterval < RECALCULATE_THRESHOLD_COUNT_CAUSING_FULL_RECALCULATE
					|| (gpxRoute != null && isDeviatedFromRoute())) {
				params.previousToRecalculate = previousRoute;
			} else {
				recalculateCountInInterval = 0;
			}
			params.leftSide = getSettings().DRIVING_REGION.get().leftHandDriving;
			params.fast = getSettings().FAST_ROUTE_MODE.getModeValue(mode);
			params.mode = mode;
			params.ctx = app;
			params.closedRoads = routingHelper.getRoadClosed().getClosedRoads();
			boolean updateProgress = false;
			if (params.mode.getRouteService() == RouteService.OSMAND) {
				params.calculationProgress = new RouteCalculationProgress();
				updateProgress = true;
			}
			if (getLastProjection() != null) {
				params.currentLocation = getLastFixedLocation();
			}
			if (params.mode.getRouteService() == RouteService.ONLINE) {
				OnlineRoutingEngine engine = app.getOnlineRoutingHelper().getEngineByKey(params.mode.getRoutingProfile());
				if (engine != null) {
					engine.updateRouteParameters(params, paramsChanged ? previousRoute : null);
				}
			}
			startRouteCalculationThread(params, paramsChanged, updateProgress);
		}
	}

	void updateProgressWithDelay(RouteCalculationParams params) {
		app.runInUIThread(() -> {
			updateProgressInUIThread(params);
		}, 300);
	}

	private void updateProgressInUIThread(RouteCalculationParams params) {
		Collection<RouteCalculationProgressListener> listeners = params.calculationProgressListener != null
				? Collections.singletonList(params.calculationProgressListener)
				: calculationProgressListeners;
		boolean isRouteBeingCalculated = !Algorithms.isEmpty(listeners);
		for (RouteCalculationProgressListener listener : listeners) {
			isRouteBeingCalculated &= onRouteCalculationUpdate(listener, params);
		}
		if (isRouteBeingCalculated) {
			updateProgressWithDelay(params);
		}
	}

	private void onRouteCalculationStart(@NonNull RouteCalculationParams params) {
		if (params.calculationProgressListener != null) {
			params.calculationProgressListener.onCalculationStart();
		} else {
			for (RouteCalculationProgressListener listener : calculationProgressListeners) {
				listener.onCalculationStart();
			}
		}
	}

	private boolean onRouteCalculationUpdate(@NonNull RouteCalculationProgressListener progressRoute,
	                                         @NonNull RouteCalculationParams params) {
		RouteCalculationProgress calculationProgress = params.calculationProgress;
		if (isRouteBeingCalculated()) {
			if (lastTask != null && lastTask.params == params) {
				progressRoute.onUpdateCalculationProgress((int) calculationProgress.getLinearProgress());
				if (calculationProgress.requestPrivateAccessRouting) {
					progressRoute.onRequestPrivateAccessRouting();
				}
				return true;
			}
		} else {
			if (calculationProgress.requestPrivateAccessRouting) {
				progressRoute.onRequestPrivateAccessRouting();
			}
			progressRoute.onCalculationFinish();
		}
		return false;
	}

	private void onRouteCalculationFinish(@NonNull RouteCalculationParams params) {
		if (params.calculationProgressListener != null) {
			params.calculationProgressListener.onCalculationFinish();
		} else {
			for (RouteCalculationProgressListener listener : calculationProgressListeners) {
				listener.onCalculationFinish();
			}
		}
	}

	protected boolean isCurrentSlowRoutingActive() {
		return lastTask != null
				&& lastTask.params.calculationProgress != null
				&& lastTask.params.calculationProgress.isSlowRoutingActive();
	}

	protected boolean hasCurrentMissingMaps() {
		return lastTask != null
				&& lastTask.params.calculationProgress != null
				&& lastTask.params.calculationProgress.hasMixedOrMissingMaps();
	}

	@Nullable
	protected FastRoutingState.Status getCurrentFastRoutingComplication() {
		return lastTask != null && lastTask.params.calculationProgress != null
				? lastTask.params.calculationProgress.getFastRoutingStatus() : null;
	}

	@Nullable
	protected MissingMapsCalculationResult getCurrentMissingMapsCalculationResult() {
		return lastTask != null && lastTask.params.calculationProgress != null ?
				lastTask.params.calculationProgress.missingMapsCalculationResult : null;
	}

	private class RouteRecalculationTask implements Runnable {

		private final RouteRecalculationHelper routingThreadHelper;
		private final RoutingHelper routingHelper;
		private final RouteCalculationParams params;
		private final boolean paramsChanged;
		private final boolean updateProgress;

		String routeCalcError;
		String routeCalcErrorShort;
		int evalWaitInterval;

		public RouteRecalculationTask(@NonNull RouteRecalculationHelper routingThreadHelper,
									  @NonNull RouteCalculationParams params, boolean paramsChanged,
									  boolean updateProgress) {
			this.routingThreadHelper = routingThreadHelper;
			this.routingHelper = routingThreadHelper.routingHelper;
			this.params = params;
			this.paramsChanged = paramsChanged;
			this.updateProgress = updateProgress;
			if (params.calculationProgress == null) {
				params.calculationProgress = new RouteCalculationProgress();
			}
		}

		public boolean isParamsChanged() {
			return paramsChanged;
		}

		public void stopCalculation() {
			params.calculationProgress.isCancelled = true;
			params.calculationProgress.memoryLimitExceeded = false; // a stop requested here wins over a stop by the memory guard
		}

		private OsmandSettings getSettings() {
			return routingHelper.getSettings();
		}

		private void showMixedMapsWarning(@NonNull OsmandApplication app, @Nullable RouteCalculationResult prev,
		                                  @NonNull RouteCalculationResult res) {
			List<WorldRegion> maps = getMapsToUpdate(res);
			if (res.isCalculated() && params.calculationProgress.getFastRoutingStatus() == FastRoutingState.Status.SUCCESS
					&& !Algorithms.isEmpty(maps) && !maps.equals(getMapsToUpdate(prev))) {
				List<String> names = new ArrayList<>();
				for (WorldRegion region : maps) {
					names.add(region.getLocaleName());
				}
				app.showToastMessage(R.string.route_calculation_fast_mixed_maps_warning, TextUtils.join(", ", names));
			}
		}

		@Nullable
		private List<WorldRegion> getMapsToUpdate(@Nullable RouteCalculationResult route) {
			MissingMapsCalculationResult result = route != null ? route.getMissingMapsCalculationResult() : null;
			return result != null ? result.getMapsToUpdate() : null;
		}

		@Override
		public void run() {
			if (!updateProgress) {
				updateProgressWithDelay(params);
			}
			RouteProvider provider = routingHelper.getProvider();
			OsmandSettings settings = getSettings();
			RouteCalculationResult res = provider.calculateRouteImpl(params);
			routingHelper.getApplication().getMemoryLog().onRouteCalculated();
			if (params.calculationProgress.isCancelled && !params.calculationProgress.memoryLimitExceeded) {
				return; // stopped by stopCalculation() or the caller; a stop by NativeRoutingMemoryGuard is an error to show
			}
			boolean onlineSourceWithoutInternet = !res.isCalculated() &&
					params.mode.getRouteService().isOnline() && !settings.isInternetConnectionAvailable();
			if (onlineSourceWithoutInternet && settings.GPX_ROUTE_CALC_OSMAND_PARTS.get()) {
				if (params.previousToRecalculate != null && params.previousToRecalculate.isCalculated()) {
					res = provider.recalculatePartOfflineRoute(res, params);
				}
			}
			RouteCalculationResult prev = routingHelper.getRoute();
			OsmandApplication app = routingHelper.getApplication();
			if (params.alternateResultListener == null && params.closedRoads != null
					&& !routingHelper.getRoadClosed().acceptRoute(params.closedRoads, res)) {
				if (!updateProgress) {
					app.runInUIThread(() -> routingThreadHelper.onRouteCalculationFinish(params));
				}
				return; // the old route stays
			}
			if (res.isCalculated() || res.hasMissingMaps()) {
				if (params.alternateResultListener != null) {
					params.alternateResultListener.onRouteCalculated(res);
				} else {
					if (!routingHelper.setRoute(res, params.calculationProgress)) {
						return; // stopped while waiting for a location update, e.g. one that reached the destination
					}
					routingThreadHelper.setNewRoute(prev, res, params.start);
					showMixedMapsWarning(app, prev, res);
				}
			} else {
				if (params.alternateResultListener == null) { // only the navigation route is recalculated on location updates
					routingThreadHelper.memoryLimitExceeded = params.calculationProgress.memoryLimitExceeded;
				}
				evalWaitInterval = Math.max(3000, routingThreadHelper.evalWaitInterval * 3 / 2); // for Issue #3899
				evalWaitInterval = Math.min(evalWaitInterval, 120000);
				if (onlineSourceWithoutInternet) {
					routeCalcError = app.getString(R.string.error_calculating_route)
							+ ":\n" + app.getString(R.string.internet_connection_required_for_online_route);
					routeCalcErrorShort = app.getString(R.string.error_calculating_route);
					app.showToastMessage(routeCalcError);
				} else {
					if (res.getErrorMessage() != null) {
						routeCalcError = app.getString(R.string.error_calculating_route) + ":\n" + res.getErrorMessage();
						routeCalcErrorShort = app.getString(R.string.error_calculating_route);
					} else {
						routeCalcError = app.getString(R.string.empty_route_calculated);
						routeCalcErrorShort = app.getString(R.string.empty_route_calculated);
					}
					app.getSettings().IGNORE_MISSING_MAPS = false; // reset on routing error
					app.showToastMessage(routeCalcError);
				}
			}
			if (!updateProgress) {
				app.runInUIThread(() -> routingThreadHelper.onRouteCalculationFinish(params));
			}
			app.getNotificationHelper().refreshNotification(NAVIGATION);
		}
	}

	private class RouteRecalculationExecutor extends ThreadPoolExecutor {

		public RouteRecalculationExecutor() {
			super(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
		}

		protected void afterExecute(Runnable r, Throwable t) {
			super.afterExecute(r, t);
			if (!(r instanceof Future<?>)) {
				return; // a side calculation
			}
			RouteRecalculationTask task = null;
			synchronized (routingHelper) {
				task = tasksMap.remove(r);
			}
			if (t == null && task != null) {
				evalWaitInterval = task.evalWaitInterval;
				lastRouteCalcError = task.routeCalcError;
				lastRouteCalcErrorShort = task.routeCalcErrorShort;
			}
			lastTimeEvaluatedRoute = System.currentTimeMillis();
		}
	}
}
