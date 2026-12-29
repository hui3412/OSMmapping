package net.osmand.plus.resources;


import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.osmand.PlatformUtil;
import net.osmand.data.RotatedTileBox;

import org.apache.commons.logging.Log;

import java.io.File;
import java.util.Stack;

/**
 * Thread to load map objects (POI, transport stops) async
 */
public class AsyncLoadingThread extends Thread {

	private static final int TILES_INTERVAL_MS = 50;
	private static final int CACHE_LAYER_SIZE_EXPIRE_TIME_MS = 30 * 1000;

	private static final int CACHE_UPDATE_DELAY_MS = 750;

	private static final Log log = PlatformUtil.getLog(AsyncLoadingThread.class);

	private final Stack<Object> requests = new Stack<>();
	private final ResourceManager resourceManger;
	private boolean mapRequested;
	private volatile int mapRequests;
	private int mapNumber;

	public AsyncLoadingThread(ResourceManager resourceManger) {
		super("Loader map objects (synchronizer)");
		this.resourceManger = resourceManger;
	}

	@Override
	public void run() {
		int cacheCounter = 0;
		long lastRequestTimestamp = 0;
		int lastMap = 0;
		while (true) {
			try {
				if (lastRequestTimestamp != 0 && System.currentTimeMillis() - lastRequestTimestamp > CACHE_UPDATE_DELAY_MS) {
					lastRequestTimestamp = 0;
					updateBitmapTilesCache();
				}
				boolean tileLoaded = false;
				boolean mapLoaded = false;
				while (!requests.isEmpty()) {
					cacheCounter++;
					Object req = requests.pop();
					if (req instanceof TileLoadDownloadRequest request) {
						tileLoaded |= resourceManger.hasRequestedTile(request);
					} else if (req instanceof MapLoadRequest request) {
						// the newest comes first, an older one is of no use after it
						boolean load = request.number > lastMap || request.forceLoadMap;
						lastMap = Math.max(lastMap, request.number);
						try {
							if (load) {
								resourceManger.getRenderer().loadMap(request.tileBox, resourceManger.getMapTileDownloader());
								mapLoaded = !resourceManger.getRenderer().wasInterrupted();
							}
						} finally {
							synchronized (requests) {
								mapRequests--;
							}
						}
						if (load && request.listener != null) {
							request.listener.onMapLoaded(!mapLoaded);
						}
					}
					if (cacheCounter == 10) {
						cacheCounter = 0;
						updateBitmapTilesCache();
					}
					lastRequestTimestamp = System.currentTimeMillis();
				}
				if (tileLoaded || mapLoaded) {
					// use downloader callback
					resourceManger.getMapTileDownloader().fireLoadCallback(null);
				}
				waitForRequest(lastRequestTimestamp != 0);
			} catch (InterruptedException | RuntimeException e) {
				log.error(e, e);
			}
		}
	}

	// Looking for requests all the time would keep the processor busy, also with the map closed.
	// Tiles are collected for a moment, a map is drawn at once.
	private void waitForRequest(boolean cacheUpdateNeeded) throws InterruptedException {
		synchronized (requests) {
			long end = SystemClock.uptimeMillis() + TILES_INTERVAL_MS;
			long left;
			while (!mapRequested && (left = end - SystemClock.uptimeMillis()) > 0) {
				requests.wait(left);
			}
			if (requests.isEmpty()) {
				requests.wait(cacheUpdateNeeded ? CACHE_UPDATE_DELAY_MS : 0);
			}
			mapRequested = false;
		}
	}

	private void addRequest(@NonNull Object req) {
		synchronized (requests) {
			requests.push(req);
			if (req instanceof MapLoadRequest map) {
				map.number = ++mapNumber;
				mapRequests++;
				mapRequested = true;
			}
			requests.notifyAll();
		}
	}

	public void requestToLoadTile(TileLoadDownloadRequest req) {
		addRequest(req);
	}

	public void requestToLoadMap(MapLoadRequest req) {
		addRequest(req);
	}

	/** Whether a map is being drawn or waits for it. */
	public boolean isLoadingMap() {
		return mapRequests > 0;
	}

	public boolean isFilePendingToDownload(File fileToSave) {
		return resourceManger.getMapTileDownloader().isFilePendingToDownload(fileToSave);
	}
	
	public boolean isFileCurrentlyDownloaded(File fileToSave) {
		return resourceManger.getMapTileDownloader().isFileCurrentlyDownloaded(fileToSave);
	}

	public void requestToDownload(TileLoadDownloadRequest req) {
		resourceManger.getMapTileDownloader().requestToDownload(req);
	}

	private void updateBitmapTilesCache() {
		int maxCacheSize = 0;
		long currentTime = System.currentTimeMillis();
		for (MapTileLayerSize layerSize : resourceManger.getMapTileLayerSizes()) {
			if (layerSize.markToGCTimestamp != null && currentTime - layerSize.markToGCTimestamp > CACHE_LAYER_SIZE_EXPIRE_TIME_MS) {
				resourceManger.removeMapTileLayerSize(layerSize.layer);
			} else if (currentTime - layerSize.activeTimestamp > CACHE_LAYER_SIZE_EXPIRE_TIME_MS) {
				layerSize.markToGCTimestamp = currentTime + CACHE_LAYER_SIZE_EXPIRE_TIME_MS;
			} else if (layerSize.markToGCTimestamp == null) {
				maxCacheSize += layerSize.tiles;
			}
		}
		BitmapTilesCache bitmapTilesCache = resourceManger.getBitmapTilesCache();
		int oldCacheSize = bitmapTilesCache.getMaxCacheSize();
		if (maxCacheSize != 0 && maxCacheSize * 1.2 < oldCacheSize || maxCacheSize > oldCacheSize) {
			if (maxCacheSize / 2.5 > oldCacheSize) {
				bitmapTilesCache.clearTiles();
			}
			log.info("Bitmap tiles to load in memory : " + maxCacheSize);
			bitmapTilesCache.setMaxCacheSize(maxCacheSize);
		}
	}

	public interface OnMapLoadedListener {
		void onMapLoaded(boolean interrupted);
	}

	protected static class MapLoadRequest {

		public final RotatedTileBox tileBox;
		public final OnMapLoadedListener listener;
		public final boolean forceLoadMap;
		private int number;

		public MapLoadRequest(@NonNull RotatedTileBox tileBox) {
			this(tileBox, null, false);
		}

		public MapLoadRequest(@NonNull RotatedTileBox tileBox, @Nullable OnMapLoadedListener listener, boolean forceLoadMap) {
			this.tileBox = tileBox;
			this.listener = listener;
			this.forceLoadMap = forceLoadMap;
		}
	}
}