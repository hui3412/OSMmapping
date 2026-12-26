package net.osmand.plus.render;


import static net.osmand.plus.views.mapwidgets.widgets.NextTurnBaseWidget.SHIELD_HEIGHT_DP;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Paint.Align;
import android.graphics.Paint.Style;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import net.osmand.binary.BinaryMapDataObject;
import net.osmand.binary.BinaryMapIndexReader.TagValuePair;
import net.osmand.data.QuadRect;
import net.osmand.data.QuadTree;
import net.osmand.plus.OsmandApplication;
import net.osmand.plus.render.OsmandRenderer.RenderingContext;
import net.osmand.plus.utils.AndroidUtils;
import net.osmand.render.RenderingRuleSearchRequest;
import net.osmand.render.RenderingRulesStorage;
import net.osmand.util.Algorithms;
import net.osmand.util.TransliterationHelper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import gnu.trove.map.hash.TIntObjectHashMap;
import gnu.trove.procedure.TIntObjectProcedure;

public class TextRenderer {

	private static final String NAME_TAG = "name";
	private static final String LOCALIZED_NAME_PREFIX = NAME_TAG + ":";

	public static final String DROID_SERIF = "Droid Serif";

	private final Context context;
	private final OsmandApplication app;

	private final Paint paintText = new Paint();

	private final Typeface defaultTypeface;
	private final Typeface boldItalicTypeface;
	private final Typeface italicTypeface;
	private final Typeface boldTypeface;

	public TextRenderer(@NonNull Context context) {
		this.context = context;
		this.app = (OsmandApplication)context.getApplicationContext();

		defaultTypeface = Typeface.create(DROID_SERIF, Typeface.NORMAL);
		boldItalicTypeface = Typeface.create(DROID_SERIF, Typeface.BOLD_ITALIC);
		italicTypeface = Typeface.create(DROID_SERIF, Typeface.ITALIC);
		boldTypeface = Typeface.create(DROID_SERIF, Typeface.BOLD);

		paintText.setStyle(Style.FILL);
		paintText.setStrokeWidth(1);
		paintText.setColor(Color.BLACK);
		paintText.setTextAlign(Align.CENTER);
		paintText.setTypeface(defaultTypeface);
		paintText.setAntiAlias(true);
	}

	public Paint getPaintText() {
		return paintText;
	}

	private float fsqr(float a) {
		return a * a;
	}

	private final List<TextDrawInfo> tempSearch = new ArrayList<>();

	private boolean findTextIntersection(RenderingContext rc, QuadTree<TextDrawInfo> drawn, TextDrawInfo text) {
		LabelShape shape = text.shape;
		float gapX = rc.getDensityValue(6);
		float gapY = rc.getDensityValue(20);
		drawn.queryInBox(around(shape, gapX, gapY), tempSearch);
		for (TextDrawInfo t : tempSearch) {
			if (shape.overlaps(t.shape, gapX, gapY, rc.getDensityValue(3))) {
				return true;
			}
		}
		if (text.minDistance > 0) {
			float along = Math.max(rc.getDensityValue(5), text.minDistance) + gapX;
			float beside = rc.getDensityValue(35);
			float reach = Math.max(along, beside);
			drawn.queryInBox(around(shape, reach, reach), tempSearch);
			for (TextDrawInfo t : tempSearch) {
				if (t.minDistance > 0 && t.text.equals(text.text) && shape.repeats(t.shape, along, beside)) {
					return true;
				}
			}
		}
		drawn.insert(text, shape.bounds);
		return false;
	}

	private static QuadRect around(LabelShape shape, float x, float y) {
		QuadRect rect = new QuadRect(shape.bounds);
		rect.inset(-x, -y);
		return rect;
	}

	private void drawTextOnCanvas(Canvas cv, String text, float centerX, float centerY, Paint paint,
	                              int shadowColor, float textShadow) {
		if (textShadow > 0) {
			int c = paintText.getColor();
			paintText.setStyle(Style.STROKE);
			paintText.setColor(shadowColor);
			paintText.setStrokeWidth(2 + textShadow);
			cv.drawText(text, centerX, centerY, paint);
			// reset
			paintText.setStrokeWidth(2);
			paintText.setStyle(Style.FILL);
			paintText.setColor(c);
		}
		cv.drawText(text, centerX, centerY, paint);
	}

	public void drawTextOverCanvas(RenderingContext rc, Canvas cv) {
		int size = rc.textToDraw.size();

		// 1. Sort text using text order
		Collections.sort(rc.textToDraw, new Comparator<TextDrawInfo>() {
			@Override
			public int compare(TextDrawInfo object1, TextDrawInfo object2) {
				return object1.textOrder - object2.textOrder;
			}
		});
		QuadRect r = new QuadRect(0, 0, rc.width, rc.height);
		r.inset(-100, -100);
		QuadTree<TextDrawInfo> nonIntersectedBounds = new QuadTree<TextDrawInfo>(r, 4, 0.6f);

		for (int i = 0; i < size; i++) {
			TextDrawInfo text = rc.textToDraw.get(i);
			if (text.text != null && text.text.length() > 0) {
				boolean intersects = findTextIntersection(rc, nonIntersectedBounds, text);
				if (!intersects) {
					updateTextPaint(text, rc);
					// align center y
					text.centerY += (-paintText.ascent());
					if (text.drawOnPath != null) {
						if (text.textShadow > 0) {
							paintText.setColor(text.textShadowColor);
							paintText.setStyle(Style.STROKE);
							paintText.setStrokeWidth(2 + text.textShadow);
							cv.drawTextOnPath(text.text, text.drawOnPath, 0,
									text.vOffset - (paintText.ascent() / 2 + paintText.descent()), paintText);
							// reset
							paintText.setStyle(Style.FILL);
							paintText.setStrokeWidth(2);
							paintText.setColor(text.textColor);
						}
						cv.drawTextOnPath(text.text, text.drawOnPath, 0,
								text.vOffset - (paintText.ascent() / 2 + paintText.descent()), paintText);
					} else {
						drawShieldIcon(rc, cv, text, text.shieldRes);
						drawShieldIcon(rc, cv, text, text.shieldResIcon);
						drawWrappedText(cv, text, paintText.getTextSize());
					}
				}
			}
		}
	}

	public void updateTextPaint(TextDrawInfo text, RenderingContext rc) {
		// set text size before finding intersection (it is used there)
		float textSize = text.textSize * rc.textScale;
		paintText.setTextSize(textSize);
		if (text.bold && text.italic) {
			paintText.setTypeface(boldItalicTypeface);
		} else if (text.bold) {
			paintText.setTypeface(boldTypeface);
		} else if (text.italic) {
			paintText.setTypeface(italicTypeface);
		} else {
			paintText.setTypeface(defaultTypeface);
		}
		paintText.setFakeBoldText(text.bold);
		paintText.setColor(text.textColor);
	}

	public void drawShieldIcon(RenderingContext rc, Canvas cv, TextDrawInfo text, String sr) {
		if (sr != null) {
			float coef = rc.getDensityValue(rc.screenDensityRatio * rc.textScale);
			Drawable ico = RenderingIcons.getDrawableIcon(context, sr, true);
			if (ico != null) {
				int viewHeightPx = AndroidUtils.dpToPx(rc.ctx, SHIELD_HEIGHT_DP);
				int viewWidthPx = getShieldWidth(ico, viewHeightPx);

				float left = text.centerX - viewWidthPx / 2f * coef - 0.5f;
				float top = text.centerY - viewHeightPx / 2f * coef - paintText.descent() * 1.5f;
				cv.save();
				cv.translate(left, top);
				if (rc.screenDensityRatio != 1f) {
					ico.setBounds(0, 0, (int) (viewWidthPx * coef), (int) (viewHeightPx * coef));
				} else {
					ico.setBounds(0, 0, viewWidthPx, viewHeightPx);
				}
				ico.draw(cv);
				cv.restore();
			}
		}
	}

	private static int getShieldWidth(@NonNull Drawable shield, int height) {
		return (int) (height * ((float) shield.getIntrinsicWidth() / shield.getIntrinsicHeight()));
	}

	public void drawAutoDownScaleText(Canvas cv, TextDrawInfo text) {
		Paint tmpPaint = new Paint(paintText);
		float density = app.getOsmandMap().getMapView().getDensity();
		while (tmpPaint.measureText(text.text) > cv.getWidth() - 6 * density && tmpPaint.getTextSize() > 1) {
			tmpPaint.setTextSize(tmpPaint.getTextSize() - 1);
		}
		Rect textBounds = new Rect();
		tmpPaint.getTextBounds(text.text, 0, text.text.length(), textBounds);
		float centerY = cv.getHeight() - (cv.getHeight() - textBounds.height() - 6 * density) / 2f;
		drawTextOnCanvas(cv, text.text, text.centerX, centerY, tmpPaint, text.textShadowColor, text.textShadow);
	}

	public void drawWrappedText(Canvas cv, TextDrawInfo text, float textSize) {
		List<String> lines = getLines(text);
		for (int line = 0; line < lines.size(); line++) {
			drawTextOnCanvas(cv, lines.get(line), text.centerX, text.centerY + line * (textSize + 2),
					paintText, text.textShadowColor, text.textShadow);
		}
	}

	@NonNull
	private List<String> getLines(@NonNull TextDrawInfo text) {
		if (text.textWrap == 0) {
			// set maximum for all text
			text.textWrap = 40;
		}
		List<String> lines = new ArrayList<>();
		if (text.text.length() > text.textWrap) {
			int start = 0;
			int end = text.text.length();
			int pos = 0;
			int limit = 0;
			while (pos < end) {
				int lastSpace = -1;
				limit += text.textWrap;
				while (pos < limit && pos < end) {
					if (!Character.isLetterOrDigit(text.text.charAt(pos))) {
						lastSpace = pos;
					}
					pos++;
				}
				if (lastSpace == -1 || pos == end) {
					lines.add(text.text.substring(start, pos));
					start = pos;
				} else {
					lines.add(text.text.substring(start, lastSpace));
					start = lastSpace + 1;
					limit += (start - pos) - 1;
				}
			}
		} else {
			lines.add(text.text);
		}
		return lines;
	}

	private void createTextDrawInfo(BinaryMapDataObject o, RenderingRuleSearchRequest render,
	                                RenderingContext rc, TagValuePair pair, float xMid, float yMid,
	                                Path path, PointF[] points, String name, String tagName) {
		render.setInitialTagValueZoom(pair.tag, pair.value, rc.zoom, o);
		render.setIntFilter(render.ALL.R_TEXT_LENGTH, name.length());
		render.setStringFilter(render.ALL.R_NAME_TAG, tagName);
		if (render.search(RenderingRulesStorage.TEXT_RULES)) {
			if (render.getFloatPropertyValue(render.ALL.R_TEXT_SIZE) > 0) {
				TextDrawInfo text = new TextDrawInfo(name);
				text.fillProperties(rc, render, xMid, yMid);
				String tagName2 = render.getStringPropertyValue(render.ALL.R_NAME_TAG2);
				if (!Algorithms.isBlank(tagName2)) {
					String extraName = getPreferredName(o, rc, tagName2, getObjectName(o, tagName2));
					if (extraName != null && !extraName.equals(text.text)) {
						text.text += " (" + extraName + ")";
					}
				}
				// As it is drawn later, or a bigger text would be cut at the end of its road
				updateTextPaint(text, rc);
				Rect bs = new Rect();
				paintText.getTextBounds(text.text, 0, text.text.length(), bs);
				text.bounds = new QuadRect(bs.left, bs.top, bs.right, bs.bottom);
				text.bounds.inset(-rc.getDensityValue(3), -rc.getDensityValue(10));
				boolean display = true;
				if (path != null) {
					text.drawOnPath = path;
					display = calculatePathToRotate(rc, text, points,
							render.getIntPropertyValue(render.ALL.R_TEXT_ON_PATH, 0) != 0);
				}
				if (display) {
					text.shape = createShape(rc, text, bs);
				}
				if (display) {
					rc.textToDraw.add(text);
				}
			}
		}
	}

	@NonNull
	private LabelShape createShape(@NonNull RenderingContext rc, @NonNull TextDrawInfo text, @NonNull Rect measured) {
		if (text.drawOnPath != null) {
			return LabelShape.onLine(text.line, measured.width(), measured.height(), text.vOffset);
		}
		List<String> lines = getLines(text);
		float width = measured.width();
		float height = measured.height();
		if (lines.size() > 1) {
			width = 0;
			for (String line : lines) {
				width = Math.max(width, paintText.measureText(line));
			}
			height += (lines.size() - 1) * (paintText.getTextSize() + 2);
		}
		float top = text.centerY - paintText.ascent() + measured.top;
		Drawable shield = text.shieldRes != null ? RenderingIcons.getDrawableIcon(context, text.shieldRes, true) : null;
		if (shield != null) {
			// The sign around a road number takes more room than the number
			float scale = rc.screenDensityRatio == 1f ? 1 : rc.getDensityValue(rc.screenDensityRatio * rc.textScale);
			int shieldHeight = AndroidUtils.dpToPx(rc.ctx, SHIELD_HEIGHT_DP);
			width = Math.max(width, getShieldWidth(shield, shieldHeight) * scale);
			top -= Math.max(0, shieldHeight * scale - height) / 2;
			height = Math.max(height, shieldHeight * scale);
		}
		return LabelShape.box(text.centerX - width / 2, top, text.centerX + width / 2, top + height, text.pathRotate);
	}

	public void renderText(BinaryMapDataObject obj, RenderingRuleSearchRequest render,
	                       RenderingContext rc, TagValuePair pair, float xMid,
	                       float yMid, Path path, PointF[] points) {
		TIntObjectHashMap<String> map = obj.getObjectNames();
		if (map != null) {
			map.forEachEntry(new TIntObjectProcedure<String>() {
				@Override
				public boolean execute(int tag, String name) {
					String nameTag = obj.getMapIndex().decodeType(tag).tag;
					if (!Algorithms.isBlank(name) && !nameTag.startsWith(LOCALIZED_NAME_PREFIX)) {
						String text = getPreferredName(obj, rc, nameTag, name);
						if (text != null) {
							createTextDrawInfo(obj, render, rc, pair, xMid, yMid, path, points, text,
									tag == obj.getMapIndex().nameEncodingType ? "" : nameTag);
						}
					}
					return true;
				}
			});
			if (Algorithms.isBlank(obj.getName())) {
				String text = getPreferredName(obj, rc, NAME_TAG, null);
				if (text != null) {
					createTextDrawInfo(obj, render, rc, pair, xMid, yMid, path, points, text, "");
				}
			}
		}
	}

	@Nullable
	private String getPreferredName(BinaryMapDataObject obj, RenderingContext rc, String tag, @Nullable String name) {
		if (!Algorithms.isEmpty(rc.preferredLocale)) {
			String localizedName = getObjectName(obj, tag + ":" + rc.preferredLocale);
			if (localizedName != null) {
				return localizedName;
			}
			if (rc.transliterate) {
				String enName = getObjectName(obj, tag + ":en");
				if (enName != null) {
					return enName;
				}
				if (!Algorithms.isBlank(name)) {
					return TransliterationHelper.transliterate(name, obj.getMapIndex().getName());
				}
			}
		}
		return Algorithms.isBlank(name) ? null : name;
	}

	@Nullable
	private String getObjectName(BinaryMapDataObject obj, String tag) {
		Integer type = obj.getMapIndex().getRule(tag, null);
		String name = type != null ? obj.getNameByType(type) : null;
		return Algorithms.isBlank(name) ? null : name;
	}

	boolean calculatePathToRotate(RenderingContext rc, TextDrawInfo p, PointF[] points, boolean drawOnPath) {
		int len = points.length;
		if (!drawOnPath) {
			p.drawOnPath = null;
			// simply calculate rotation of path used for shields
			float px = 0;
			float py = 0;
			for (int i = 1; i < len; i++) {
				px += points[i].x - points[i - 1].x;
				py += points[i].y - points[i - 1].y;
			}
			if (px != 0 || py != 0) {
				p.pathRotate = (float) (-Math.atan2(px, py) + Math.PI / 2);
			}
			return true;
		}

		boolean inverse = false;
		float roadLength = 0;
		boolean prevInside = false;
		float visibleRoadLength = 0;
		float textw = (float) p.bounds.width();
		int last = 0;
		int startVisible = 0;
		float[] distances = new float[points.length - 1];

		float normalTextLen = 1.5f * textw;
		for (int i = 0; i < len; i++, last++) {
			boolean inside = points[i].x >= 0 && points[i].x <= rc.width &&
					points[i].y >= 0 && points[i].y <= rc.height;
			if (i > 0) {
				float d = (float) Math.sqrt(fsqr(points[i].x - points[i - 1].x) +
						fsqr(points[i].y - points[i - 1].y));
				distances[i - 1] = d;
				roadLength += d;
				if (inside) {
					visibleRoadLength += d;
					if (!prevInside) {
						startVisible = i - 1;
					}
				} else if (prevInside) {
					if (visibleRoadLength >= normalTextLen) {
						break;
					}
					visibleRoadLength = 0;
				}

			}
			prevInside = inside;
		}
		if (textw >= roadLength) {
			return false;
		}
		int startInd = 0;
		int endInd = len;

		if (textw < visibleRoadLength && last - startVisible > 1) {
			startInd = startVisible;
			endInd = last;
			// display long road name in center
			if (visibleRoadLength > 3 * textw) {
				boolean ch;
				do {
					ch = false;
					if (endInd - startInd > 2 && visibleRoadLength - distances[startInd] > normalTextLen) {
						visibleRoadLength -= distances[startInd];
						startInd++;
						ch = true;
					}
					if (endInd - startInd > 2 && visibleRoadLength - distances[endInd - 2] > normalTextLen) {
						visibleRoadLength -= distances[endInd - 2];
						endInd--;
						ch = true;
					}
				} while (ch);
			}
		}
		// shrink path to display more text
		if (startInd > 0 || endInd < len) {
			// find subpath
			Path path = new Path();
			for (int i = startInd; i < endInd; i++) {
				if (i == startInd) {
					path.moveTo(points[i].x, points[i].y);
				} else {
					path.lineTo(points[i].x, points[i].y);
				}
			}
			p.drawOnPath = path;
		}
		// calculate vector of the road (px, py) to proper rotate it
		float px = 0;
		float py = 0;
		for (int i = startInd + 1; i < endInd; i++) {
			px += points[i].x - points[i - 1].x;
			py += points[i].y - points[i - 1].y;
		}
		float scale = 0.5f;
		float plen = (float) Math.sqrt(px * px + py * py);
		// vector ox,oy orthogonal to px,py to measure height
		float ox = -py;
		float oy = px;
		if (plen > 0) {
			float rot = (float) (-Math.atan2(px, py) + Math.PI / 2);
			if (rot < 0) rot += Math.PI * 2;
			if (rot > Math.PI / 2f && rot < 3 * Math.PI / 2f) {
				rot += Math.PI;
				inverse = true;
				ox = -ox;
				oy = -oy;
			}
			p.pathRotate = rot;
			ox *= (p.bounds.height() / plen) / 2;
			oy *= (p.bounds.height() / plen) / 2;
		}

		p.centerX = points[startInd].x + scale * px + ox;
		p.centerY = points[startInd].y + scale * py + oy;
		p.line = new float[(endInd - startInd) * 2];
		for (int i = startInd; i < endInd; i++) {
			int k = inverse ? endInd - 1 - i : i - startInd;
			p.line[k * 2] = points[i].x;
			p.line[k * 2 + 1] = points[i].y;
		}

		if (inverse) {
			Path path = new Path();
			for (int i = endInd - 1; i >= startInd; i--) {
				if (i == endInd - 1) {
					path.moveTo(points[i].x, points[i].y);
				} else {
					path.lineTo(points[i].x, points[i].y);
				}
			}
			p.drawOnPath = path;
		}
		return true;
	}
}
