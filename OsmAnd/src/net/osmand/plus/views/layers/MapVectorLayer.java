package net.osmand.plus.views.layers;

import static net.osmand.core.android.MapRendererContext.OBF_RASTER_LAYER;
import static net.osmand.core.android.MapRendererContext.OBF_SYMBOL_SECTION;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PointF;
import android.graphics.RectF;
import android.os.SystemClock;

import androidx.annotation.NonNull;

import net.osmand.core.android.MapRendererContext;
import net.osmand.core.android.MapRendererContext.ProviderType;
import net.osmand.core.android.MapRendererView;
import net.osmand.core.jni.MapLayerConfiguration;
import net.osmand.core.jni.PointI;
import net.osmand.core.jni.SymbolSubsectionConfiguration;
import net.osmand.data.QuadPointDouble;
import net.osmand.data.RotatedTileBox;
import net.osmand.plus.OsmandApplication;
import net.osmand.plus.batterysaver.BatterySaver;
import net.osmand.plus.render.MapPicturePlan;
import net.osmand.plus.render.MapRenderRepositories.Picture;
import net.osmand.plus.resources.ResourceManager;
import net.osmand.plus.views.OsmandMapTileView;
import net.osmand.plus.views.corenative.NativeCoreContext;
import net.osmand.plus.views.layers.base.BaseMapLayer;

public class MapVectorLayer extends BaseMapLayer {

	private final ResourceManager resourceManager;
	private Paint paintImg;

	private final RectF destImage = new RectF();
	private final MapPicturePlan picturePlan = new MapPicturePlan();
	private boolean visible;
	private boolean cachedVisible = true;
	private int cachedAlpha = -1;
	private int cachedSymbolsAlpha = -1;
	private int symbolsAlpha = 255;
	private boolean cachedLabelsVisible;

	public MapVectorLayer(@NonNull Context context) {
		super(context);
		resourceManager = getApplication().getResourceManager();
	}

	@Override
	protected void cleanupResources() {
		super.cleanupResources();
		resetLayerProvider();
	}

	@Override
	public boolean drawInScreenPixels() {
		// the pictures are turned here: turned twice they would never be copied pixel by pixel
		return true;
	}

	@Override
	public void initLayer(@NonNull OsmandMapTileView view) {
		super.initLayer(view);

		paintImg = new Paint();
		paintImg.setFilterBitmap(true);
		paintImg.setAlpha(getAlpha());
		cachedLabelsVisible = view.getSettings().KEEP_MAP_LABELS_VISIBLE.get();
	}

	public boolean isVectorDataVisible() {
		return visible && view != null && view.getZoom() >= view.getSettings().LEVEL_TO_SWITCH_VECTOR_RASTER.get();
	}

	public boolean isVisible() {
		return visible;
	}

	public void setVisible(boolean visible) {
		this.visible = visible;

		if (!visible) {
			resourceManager.getRenderer().clearCache();
		}
	}

	@Override
	public int getMaximumShownMapZoom() {
		return 22;
	}

	@Override
	public int getMinimumShownMapZoom() {
		return 1;
	}

	@Override
	public void onDraw(Canvas canvas, RotatedTileBox tilesRect, DrawSettings drawSettings) {
	}

	private void recreateLayerProvider() {
		MapRendererContext mapContext = NativeCoreContext.getMapRendererContext();
		if (mapContext != null) {
			mapContext.recreateRasterAndSymbolsProvider(ProviderType.MAIN);
		}
	}

	private void resetLayerProvider() {
		MapRendererContext mapContext = NativeCoreContext.getMapRendererContext();
		if (mapContext != null) {
			mapContext.resetRasterAndSymbolsProvider(ProviderType.MAIN);
		}
	}

	private void updateLayerProviderAlpha(int alpha, int symbolsAlpha) {
		MapRendererView mapRenderer = getMapRenderer();
		if (mapRenderer != null) {
			MapLayerConfiguration mapLayerConfiguration = new MapLayerConfiguration();
			mapLayerConfiguration.setOpacityFactor(((float) alpha) / 255.0f);
			mapRenderer.setMapLayerConfiguration(OBF_RASTER_LAYER, mapLayerConfiguration);

			boolean keepLabels = getApplication().getSettings().KEEP_MAP_LABELS_VISIBLE.get();
			SymbolSubsectionConfiguration symbolSubsectionConfiguration = new SymbolSubsectionConfiguration();
			symbolSubsectionConfiguration.setOpacityFactor(keepLabels ? 1.0f : ((float) symbolsAlpha) / 255.0f);
			mapRenderer.setSymbolSubsectionConfiguration(OBF_SYMBOL_SECTION, symbolSubsectionConfiguration);
		}
	}

	@Override
	public void onPrepareBufferImage(Canvas canvas, RotatedTileBox tilesRect, DrawSettings drawSettings) {
		super.onPrepareBufferImage(canvas, tilesRect, drawSettings);
		if (view == null) {
			return;
		}
		boolean visible = isVisible();
		boolean visibleChanged = cachedVisible != visible;
		cachedVisible = visible;

		int alpha = getAlpha();
		boolean alphaChanged = cachedAlpha != alpha;
		cachedAlpha = alpha;

		int symbolsAlpha = getSymbolsAlpha();
		boolean symbolsAlphaChanged = cachedSymbolsAlpha != symbolsAlpha;
		cachedSymbolsAlpha = symbolsAlpha;

		boolean labelsVisible = view.getSettings().KEEP_MAP_LABELS_VISIBLE.get();
		boolean labelsVisibleChanged = cachedLabelsVisible != labelsVisible;
		this.cachedLabelsVisible = labelsVisible;

		MapRendererView mapRenderer = getMapRenderer();
		if (mapRenderer != null) {
			// opengl renderer
			if (visibleChanged || mapRendererChanged) {
				if (visible) {
					recreateLayerProvider();
				} else {
					resetLayerProvider();
				}
			}
			if (visible) {
				MapRendererContext mapRendererContext = NativeCoreContext.getMapRendererContext();
				if (mapRendererContext != null) {
					boolean nightMode;
					OsmandApplication app = getApplication();
					if (view.isCarView() && app.getCarNavigationSession() != null) {
						nightMode = app.getDaynightHelper().isNightModeForCar(app.getCarNavigationSession().getCarContext());
					} else {
						nightMode = drawSettings.isNightMode();
					}
					mapRendererContext.setNightMode(nightMode);
					mapRendererContext.updateLocalization();
				}
			}
			if ((mapRendererChanged || alphaChanged || symbolsAlphaChanged || visibleChanged || labelsVisibleChanged) && visible) {
				updateLayerProviderAlpha(alpha, symbolsAlpha);
			}

			if (mapActivityInvalidated || mapRendererChanged) {
				mapRenderer.setTarget(new PointI(tilesRect.getCenter31X(), tilesRect.getCenter31Y()));
				mapRenderer.setAzimuth(-tilesRect.getRotate());
				mapRenderer.setZoom((float) (tilesRect.getZoom() + tilesRect.getZoomAnimation() + tilesRect
						.getZoomFloatPart()));
				float zoomMagnifier = getMapDensity();
				mapRenderer.setVisualZoomShift(zoomMagnifier - 1.0f);
			}
			mapRendererChanged = false;
			mapActivityInvalidated = false;
		} else if (visible) {
			drawNextPicture(drawSettings);
			Picture[] pictures = resourceManager.getRenderer().getPictures();
			int last = pictures.length - 1;
			// the lower one is not seen if the upper one is all over it
			int first = last > 0 && getAlpha() == 255 && pictures[last].opaque && coversAll(pictures[last], tilesRect) ? last : 0;
			for (int i = first; i <= last; i++) {
				drawPicture(canvas, pictures[i], tilesRect);
			}
		}
	}

	private void drawNextPicture(@NonNull DrawSettings drawSettings) {
		RotatedTileBox viewBox = view.getRotatedTileBox();
		RotatedTileBox drawn = resourceManager.getRenderer().getRequestedBox();
		boolean drawing = resourceManager.isLoadingMap();
		boolean force = drawSettings.isUpdateVectorRendering();
		boolean ahead = !BatterySaver.isOn();
		long now = SystemClock.uptimeMillis();

		RotatedTileBox next = null;
		RotatedTileBox zoomTarget = ahead && view.getSettings().SMOOTH_ZOOM.get()
				? view.getAnimatedDraggingThread().getZoomTarget(viewBox) : null;
		if (zoomTarget != null) {
			next = picturePlan.next(zoomTarget, drawn, drawing, force, false, now);
		} else if (!viewBox.isZoomAnimated()) {
			next = picturePlan.next(viewBox, drawn, drawing, force, ahead, now);
		} else if (ahead && view.getSettings().SMOOTH_ZOOM.get()) {
			next = picturePlan.nextWhileZooming(viewBox, drawn, drawing, now);
		}
		if (next != null) {
			resourceManager.updateRendererMap(next, interrupted -> {
				if (!interrupted) {
					picturePlan.drawn(SystemClock.uptimeMillis());
				}
				view.refreshMap();
			}, false);
		}
	}

	private boolean coversAll(@NonNull Picture picture, @NonNull RotatedTileBox tileBox) {
		return !picture.bitmap.isRecycled() && picture.box.containsLatLon(tileBox.getLatLonFromPixel(0, 0))
				&& picture.box.containsLatLon(tileBox.getLatLonFromPixel(tileBox.getPixWidth(), 0))
				&& picture.box.containsLatLon(tileBox.getLatLonFromPixel(0, tileBox.getPixHeight()))
				&& picture.box.containsLatLon(tileBox.getLatLonFromPixel(tileBox.getPixWidth(), tileBox.getPixHeight()));
	}

	private void drawPicture(@NonNull Canvas canvas, @NonNull Picture picture, @NonNull RotatedTileBox tileBox) {
		if (picture.bitmap.isRecycled()) {
			return;
		}
		RotatedTileBox box = picture.box;
		if (box.getRotate() == tileBox.getRotate() && MapPicturePlan.isSameSize(box, tileBox)) {
			// whole pixels are copied, which is much faster than a scaled picture, and stay sharp
			int left = Math.round(MapPicturePlan.offsetX(box, tileBox));
			int top = Math.round(MapPicturePlan.offsetY(box, tileBox));
			destImage.set(left, top, left + picture.bitmap.getWidth(), top + picture.bitmap.getHeight());
			canvas.drawBitmap(picture.bitmap, null, destImage, paintImg);
			return;
		}
		int centerX = tileBox.getCenterPixelX();
		int centerY = tileBox.getCenterPixelY();
		float rotation = tileBox.getRotate() - box.getRotate();
		RotatedTileBox calc = tileBox.copy();
		calc.setRotate(box.getRotate());
		QuadPointDouble lt = box.getLeftTopTile(box.getZoom());
		QuadPointDouble rb = box.getRightBottomTile(box.getZoom());
		destImage.set(calc.getPixXFromTile(lt.x, lt.y, box.getZoom()), calc.getPixYFromTile(lt.x, lt.y, box.getZoom()),
				calc.getPixXFromTile(rb.x, rb.y, box.getZoom()), calc.getPixYFromTile(rb.x, rb.y, box.getZoom()));
		canvas.rotate(rotation, centerX, centerY);
		canvas.drawBitmap(picture.bitmap, null, destImage, paintImg);
		canvas.rotate(-rotation, centerX, centerY);
	}

	@Override
	public void setAlpha(int alpha) {
		super.setAlpha(alpha);
		setSymbolsAlpha(alpha);

		if (paintImg != null) {
			paintImg.setAlpha(alpha);
		}
	}

	public int getSymbolsAlpha() {
		return symbolsAlpha;
	}

	public void setSymbolsAlpha(int symbolsAlpha) {
		this.symbolsAlpha = symbolsAlpha;
	}

	@Override
	public boolean onLongPressEvent(@NonNull PointF point, @NonNull RotatedTileBox tileBox) {
		return false;
	}

	@Override
	public boolean onSingleTap(@NonNull PointF point, @NonNull RotatedTileBox tileBox) {
		return false;
	}
}
