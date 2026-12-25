package net.osmand.plus.routepreparationmenu;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;

import androidx.annotation.ColorInt;
import androidx.annotation.ColorRes;
import androidx.annotation.NonNull;

import net.osmand.plus.R;
import net.osmand.plus.utils.AndroidUtils;
import net.osmand.plus.utils.ColorUtilities;

/**
 * Rounded shapes shared by the route planning card, its result cards and its buttons.
 */
public class RouteScreenStyle {

	private static final int CARD_RADIUS_DP = 14;
	private static final int BUTTON_RADIUS_DP = 12;
	private static final int PILL_RADIUS_DP = 18;
	private static final int TOUCH_INSET_DP = 4;

	private RouteScreenStyle() {
	}

	@ColorRes
	public static int getFillColorId(boolean nightMode) {
		return nightMode ? R.color.route_screen_fill_dark : R.color.route_screen_fill_light;
	}

	@ColorRes
	public static int getSeparatorColorId(boolean nightMode) {
		return nightMode ? R.color.route_screen_separator_dark : R.color.route_screen_separator_light;
	}

	/** White card on the grey page, content is clipped to the rounded corners. */
	public static void applyCard(@NonNull View view, boolean nightMode) {
		applyGroup(view, ColorUtilities.getCardAndListBackgroundColor(view.getContext(), nightMode));
	}

	/** An outline in the accent colour around the card of what is chosen. */
	public static void applyChosen(@NonNull View view, boolean chosen, boolean nightMode) {
		if (!chosen) {
			view.setForeground(null);
			return;
		}
		Context ctx = view.getContext();
		GradientDrawable outline = rounded(ctx, android.graphics.Color.TRANSPARENT, CARD_RADIUS_DP);
		outline.setStroke(AndroidUtils.dpToPx(ctx, 2), ColorUtilities.getActiveColor(ctx, nightMode));
		view.setForeground(outline);
	}

	/** Grey group on the white card, content is clipped to the rounded corners. */
	public static void applyFieldGroup(@NonNull View view, boolean nightMode) {
		applyGroup(view, ColorUtilities.getColor(view.getContext(), getFillColorId(nightMode)));
	}

	private static void applyGroup(@NonNull View view, @ColorInt int color) {
		view.setBackground(rounded(view.getContext(), color, CARD_RADIUS_DP));
		view.setClipToOutline(true);
	}

	/** Large rounded button: accent colour when primary, grey otherwise. */
	public static void applyButton(@NonNull View view, boolean primary, boolean nightMode) {
		Context ctx = view.getContext();
		int color = primary ? ColorUtilities.getActiveColor(ctx, nightMode)
				: ColorUtilities.getColor(ctx, getFillColorId(nightMode));
		int ripple = primary ? ColorUtilities.getActiveButtonsAndLinksTextColor(ctx, nightMode)
				: ColorUtilities.getActiveColor(ctx, nightMode);
		view.setBackground(ripple(ripple, rounded(ctx, color, BUTTON_RADIUS_DP)));
		view.setClipToOutline(true);
	}

	/** Grey pill drawn 4dp inside the touch area. */
	public static void applyChip(@NonNull View view, boolean nightMode) {
		applyChip(view, false, nightMode);
	}

	/** The same pill, in the accent colour when it is on. */
	public static void applyChip(@NonNull View view, boolean on, boolean nightMode) {
		Context ctx = view.getContext();
		int activeColor = ColorUtilities.getActiveColor(ctx, nightMode);
		Drawable pill = rounded(ctx, on ? activeColor : ColorUtilities.getColor(ctx, getFillColorId(nightMode)), PILL_RADIUS_DP);
		int inset = AndroidUtils.dpToPx(ctx, TOUCH_INSET_DP);
		int ripple = on ? ColorUtilities.getActiveButtonsAndLinksTextColor(ctx, nightMode) : activeColor;
		view.setBackground(new InsetDrawable(ripple(ripple, pill), 0, inset, 0, inset));
		// The insets are only visual, the content uses the full height
		view.setPadding(0, 0, 0, 0);
	}

	/** White round button on the grey From / To group, drawn 4dp inside the touch area. */
	public static void applyFieldButton(@NonNull View view, boolean nightMode) {
		Context ctx = view.getContext();
		Drawable pill = rounded(ctx, ColorUtilities.getCardAndListBackgroundColor(ctx, nightMode), PILL_RADIUS_DP);
		int inset = AndroidUtils.dpToPx(ctx, TOUCH_INSET_DP);
		view.setBackground(new InsetDrawable(ripple(ColorUtilities.getActiveColor(ctx, nightMode), pill), inset));
	}

	@NonNull
	private static Drawable ripple(@ColorInt int color, @NonNull Drawable content) {
		return new RippleDrawable(ColorStateList.valueOf(ColorUtilities.getColorWithAlpha(color, 0.25f)), content, null);
	}

	@NonNull
	public static GradientDrawable rounded(@NonNull Context ctx, @ColorInt int color, int radiusDp) {
		GradientDrawable drawable = new GradientDrawable();
		drawable.setColor(color);
		drawable.setCornerRadius(AndroidUtils.dpToPx(ctx, radiusDp));
		return drawable;
	}
}
