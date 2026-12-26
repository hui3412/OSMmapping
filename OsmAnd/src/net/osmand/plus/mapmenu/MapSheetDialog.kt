package net.osmand.plus.mapmenu

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.view.View
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.shape.MaterialShapeDrawable
import net.osmand.plus.R
import net.osmand.plus.utils.AndroidUtils
import net.osmand.plus.utils.ColorUtilities
import net.osmand.plus.utils.UiUtilities

/** A sheet over the map. It has the theme of the map, and its colour goes on behind the bars of the phone. */
class MapSheetDialog(context: Context, private var night: Boolean) :
	BottomSheetDialog(UiUtilities.getThemedContext(context, night), R.style.MapSheet) {

	private var sheet: NestedScrollView? = null

	/** Closes the sheet its own way, false when it cannot. Not for a sheet that was swiped down: that one is gone already. */
	var closeSheet: (() -> Boolean)? = null

	init {
		behavior.peekHeight = (context.resources.displayMetrics.heightPixels * 0.75f).toInt()
		behavior.maxWidth = AndroidUtils.dpToPx(context, 560f)
	}

	fun setSheet(sheet: NestedScrollView) {
		this.sheet = sheet
		// The last row stays above the navigation bar and the keyboard
		ViewCompat.setOnApplyWindowInsetsListener(sheet) { view, insets ->
			view.setPadding(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()).bottom)
			insets
		}
		window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
		setContentView(sheet)
		// Lying down, a part of the height is too little
		if (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
			setOnShowListener { behavior.state = BottomSheetBehavior.STATE_EXPANDED }
		}
	}

	override fun onStart() {
		super.onStart()
		updateBars()
	}

	override fun cancel() {
		if (behavior.state == BottomSheetBehavior.STATE_HIDDEN || closeSheet?.invoke() != true) super.cancel()
	}

	/** The dark map was turned on or off while the sheet is open. */
	fun setNight(night: Boolean) {
		if (this.night == night) return
		this.night = night
		val shape = (sheet?.parent as? View)?.background as? MaterialShapeDrawable
		shape?.fillColor = ColorStateList.valueOf(ColorUtilities.getActivityBgColor(context, night))
		updateBars()
	}

	private fun updateBars() {
		window?.let { WindowCompat.getInsetsController(it, it.decorView).isAppearanceLightNavigationBars = !night }
	}
}
