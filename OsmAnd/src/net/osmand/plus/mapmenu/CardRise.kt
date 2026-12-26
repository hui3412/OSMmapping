package net.osmand.plus.mapmenu

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.Window
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.RequiresApi
import androidx.core.graphics.ColorUtils
import androidx.core.util.Consumer
import net.osmand.plus.OsmandApplication
import net.osmand.plus.helpers.AndroidUiHelper
import net.osmand.plus.utils.AndroidUtils
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Lets [sheet], a screen in its own window, grow out of the card at the bottom of the map and go back into it. The search
 * bar of the sheet starts exactly on the one of the card, so it looks like one bar that moves.
 *
 * [solid] is the colour of a sheet that fills its window, null for one that leaves a part of the map in view.
 */
class CardRise(
	private val sheet: ViewGroup,
	private val window: Window,
	private val solid: Int?,
	private val findBar: () -> View?
) {

	/** Where the sheet comes from, on the screen. [card] moves along while the two change places. */
	class Origin(val area: Rect, val bar: Rect, val card: View?, val onCovered: () -> Unit = {})

	/** The sheet lies on the card again and cannot be seen: its window can go. */
	var onClosed: Runnable? = null

	/** A finger let go of the sheet, and it goes on to be open (true) or closed. */
	var onReleased: Consumer<Boolean>? = null

	val isMoving get() = origin != null
	var isHeld = false
		private set

	private var origin: Origin? = null
	private var bar: View? = null
	private var barRight = 0
	private var progress = 1f
	private var target = 1f
	private var travel = 0f
	private var pulled = 0f
	private var ready = true
	private var animator: ValueAnimator? = null

	private var windowAnimations = 0
	private var sheetOutline: ViewOutlineProvider? = null
	private var sheetClipped = false
	private var barClipped = false
	private val faded = ArrayList<Pair<View, Float>>()
	private val unclipped = ArrayList<Triple<ViewGroup, Boolean, Boolean>>()

	private val shape = Rect()
	private var shapeRadius = 0f
	private val lastShape = Rect()
	private var strip = -1f
	private val end = Rect()
	private val at = IntArray(2)

	private val pull = Pull(sheet.context)
	private var pullable = false

	private val barLayout = View.OnLayoutChangeListener { _, _, _, right, _, _, _, _, _ -> barRight = right }

	// A layout in between, as when the keyboard comes, puts back what is moved here
	private val beforeDraw = ViewTreeObserver.OnPreDrawListener {
		apply()
		if (!ready && sheet.width > 0) {
			ready = true
			pullTo(pulled)
			// The first frame takes long; the motion starts after it, so none of it is lost
			sheet.postOnAnimation { if (isMoving && !isHeld && animator == null) settle(target) }
		}
		true
	}

	/** Before the window is shown. [held]: it follows a finger, see [pullTo] and [release]. */
	fun open(from: Origin, held: Boolean) {
		stop()
		val bar = findBar() ?: return
		begin(from, bar, 0f)
		isHeld = held
		ready = false
		sheet.alpha = 0f
	}

	/** False when there is nothing to go back into: then the window just closes. */
	fun close(from: Origin?): Boolean {
		if (!isMoving && !beginClosing(from)) return false
		settle(0f)
		return true
	}

	/** Ends a motion at once, with the sheet open. */
	fun stop() {
		if (isMoving) finish(true)
	}

	/** The finger has moved the bar by [distance] pixels from where it was. */
	fun pullTo(distance: Float) {
		pulled = distance
		if (!isHeld || travel <= 0) return
		val part = (distance / travel).coerceIn(0f, 1f)
		progress = if (target == 0f) 1 - part else part
		apply()
	}

	/** [speed] in pixels a second, up is more than 0. */
	fun release(speed: Float) {
		if (!isHeld) return
		val open = when {
			abs(speed) > dp(FLING) -> speed > 0
			// So quick that nothing is drawn yet
			!ready -> true
			else -> progress > if (target == 0f) 0.7f else 0.3f
		}
		letGo(open, speed)
	}

	private fun letGo(open: Boolean, speed: Float) {
		onReleased?.accept(open)
		settle(if (open) 1f else 0f, speed)
	}

	/** For all touches of the window: a pull down on [handle] takes the sheet along. Other touches go to [pass]. */
	fun touch(event: MotionEvent, handle: View, from: () -> Origin?, pass: (MotionEvent) -> Boolean): Boolean {
		if (isMoving && !isHeld && target == 0f) return true
		pull.add(event)
		if (event.actionMasked == MotionEvent.ACTION_DOWN) {
			handle.getLocationOnScreen(at)
			pullable = !isMoving && findBar()?.isShown == true && handle.isShown
					&& event.rawY >= at[1] && event.rawY < at[1] + handle.height
		} else if (pullable && isHeld) {
			pullTo(pull.down - pull.slop)
			if (pull.isEnd(event)) {
				pullable = false
				release(if (event.actionMasked == MotionEvent.ACTION_CANCEL) 0f else pull.speedUp())
			}
			return true
		} else if (pullable && pull.goes(up = false, event)) {
			if (beginClosing(from())) {
				isHeld = true
				val cancel = MotionEvent.obtain(event)
				cancel.action = MotionEvent.ACTION_CANCEL
				pass(cancel)
				cancel.recycle()
				return true
			}
			pullable = false
		}
		return pass(event)
	}

	/** The back gesture lowers the sheet a bit, before the finger decides. */
	@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
	fun followBack(dispatcher: OnBackInvokedDispatcher, from: () -> Origin?, back: Runnable) {
		dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, object : OnBackAnimationCallback {
			private var following = false

			override fun onBackStarted(event: BackEvent) {
				following = !isMoving && beginClosing(from())
				isHeld = isHeld || following
			}

			override fun onBackProgressed(event: BackEvent) {
				if (following) pullTo(travel * event.progress * 0.12f)
			}

			override fun onBackCancelled() {
				if (following && isHeld) letGo(true, 0f)
				following = false
			}

			override fun onBackInvoked() {
				if (following && isHeld) letGo(false, 0f) else back.run()
				following = false
			}
		})
	}

	private fun beginClosing(from: Origin?): Boolean {
		val bar = (if (from == null) null else findBar())?.takeIf { it.isShown } ?: return false
		begin(from!!, bar, 1f)
		ready = true
		apply()
		return true
	}

	private fun begin(from: Origin, bar: View, start: Float) {
		from.card?.animate()?.cancel()
		lastShape.setEmpty()
		strip = -1f
		origin = from
		this.bar = bar
		progress = start
		target = 1 - start
		pulled = 0f
		barRight = bar.right
		barClipped = bar.clipToOutline
		bar.clipToOutline = true
		bar.addOnLayoutChangeListener(barLayout)

		var child = bar
		while (child !== sheet) {
			val parent = child.parent as ViewGroup
			for (i in 0 until parent.childCount) {
				val other = parent.getChildAt(i)
				if (other !== child) faded.add(other to other.alpha)
			}
			unclipped.add(Triple(parent, parent.clipChildren, parent.clipToPadding))
			parent.clipChildren = false
			parent.clipToPadding = false
			child = parent
		}
		sheetOutline = sheet.outlineProvider
		sheetClipped = sheet.clipToOutline
		sheet.outlineProvider = object : ViewOutlineProvider() {
			override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(shape, shapeRadius)
		}
		sheet.clipToOutline = true
		sheet.viewTreeObserver.addOnPreDrawListener(beforeDraw)

		windowAnimations = window.attributes.windowAnimations
		if (start == 0f) window.setWindowAnimations(0)
		if (solid != null) window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
	}

	private fun settle(goal: Float, speed: Float = 0f) {
		isHeld = false
		target = goal
		if (!ready) return
		val running = animator
		animator = null
		running?.cancel()
		val next = ValueAnimator.ofFloat(progress, goal)
		if (speed == 0f && abs(goal - progress) > 0.5f) {
			next.duration = DURATION
			next.interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
		} else {
			// This curve starts at twice its mean speed, so it takes over the speed of the finger
			val time = 2000 * abs(goal - progress) * travel / abs(speed).coerceAtLeast(1f)
			next.duration = time.toLong().coerceIn(120, DURATION)
			next.interpolator = DecelerateInterpolator()
		}
		next.addUpdateListener {
			progress = it.animatedValue as Float
			apply()
		}
		next.addListener(object : AnimatorListenerAdapter() {
			override fun onAnimationEnd(animation: Animator) {
				if (animator === animation) finish(goal == 1f)
			}
		})
		animator = next
		next.start()
	}

	private fun apply() {
		val from = origin ?: return
		val bar = bar ?: return
		if (sheet.width == 0 || !sheet.isAttachedToWindow || !bar.isAttachedToWindow) return
		sheet.getLocationOnScreen(at)
		end.set(0, 0, barRight - bar.left, bar.height)
		sheet.offsetDescendantRectToMyCoords(bar, end)

		val rtl = sheet.layoutDirection == View.LAYOUT_DIRECTION_RTL
		val wayX = (if (rtl) end.right - from.bar.right else end.left - from.bar.left) + at[0].toFloat()
		travel = from.bar.exactCenterY() - at[1] - end.exactCenterY()
		val rest = 1 - progress
		for (i in 0 until sheet.childCount) sheet.getChildAt(i).translationY = travel * rest
		bar.translationX = -wayX * rest
		if (!rtl) bar.right = bar.left + mix(from.bar.width(), end.width())

		val radius = dp(RADIUS)
		shape.set(mix(from.area.left - at[0], 0), mix(from.area.top - at[1], 0),
			mix(from.area.right - at[0], sheet.width), mix(from.area.bottom - at[1], sheet.height + radius.roundToInt()))
		shapeRadius = if (solid == null) radius else radius * rest
		if (shape != lastShape) {
			lastShape.set(shape)
			sheet.invalidateOutline()
		}

		sheet.alpha = (progress / CHANGE).coerceIn(0f, 1f)
		val content = ((progress - CHANGE) / 0.5f).coerceIn(0f, 1f)
		for ((view, alpha) in faded) view.alpha = alpha * content
		from.card?.let {
			it.translationX = wayX * progress
			it.translationY = -travel * progress
			it.alpha = if (progress < CHANGE) 1f else 0f
		}
		// The strip behind the clock comes when the sheet is almost there
		if (solid != null) setStrip(((progress - 0.8f) / 0.2f).coerceIn(0f, 1f))
	}

	private fun finish(open: Boolean) {
		val from = origin ?: return
		val running = animator
		animator = null
		running?.cancel()
		origin = null
		isHeld = false
		ready = true
		progress = if (open) 1f else 0f
		sheet.viewTreeObserver.removeOnPreDrawListener(beforeDraw)
		bar?.let {
			it.removeOnLayoutChangeListener(barLayout)
			it.translationX = 0f
			it.right = barRight
			it.clipToOutline = barClipped
		}
		bar = null
		for (i in 0 until sheet.childCount) sheet.getChildAt(i).translationY = 0f
		for ((view, alpha) in faded) view.alpha = alpha
		faded.clear()
		for ((view, children, padding) in unclipped) {
			view.clipChildren = children
			view.clipToPadding = padding
		}
		unclipped.clear()
		sheet.outlineProvider = sheetOutline
		sheet.clipToOutline = sheetClipped
		sheet.alpha = if (open) 1f else 0f
		from.card?.let {
			it.translationX = 0f
			it.translationY = 0f
			// Next to a sheet that leaves a part of the map in view, there would be a second search bar
			it.alpha = if (open && solid == null) 0f else 1f
		}
		if (open) {
			window.setWindowAnimations(windowAnimations)
			if (solid != null) {
				window.setBackgroundDrawable(ColorDrawable(solid))
				setStrip(1f)
			}
			from.onCovered()
		} else {
			onClosed?.run()
		}
	}

	private fun setStrip(part: Float) {
		if (part == strip) return
		strip = part
		AndroidUiHelper.setStatusBarColor(window, ColorUtils.setAlphaComponent(solid!!, (255 * part).roundToInt()))
	}

	private fun mix(start: Int, end: Int) = (start + (end - start) * progress).roundToInt()

	private fun dp(value: Int) = AndroidUtils.dpToPx(sheet.context, value.toFloat()).toFloat()

	/** A finger that moves up or down, measured on the screen, because the views below it move. */
	class Pull(context: Context) {
		val slop = ViewConfiguration.get(context).scaledTouchSlop
		private var startX = 0f
		private var startY = 0f
		private var lastX = 0f
		private var lastY = 0f
		private var tracker: VelocityTracker? = null

		/** Pixels below the place where it started. */
		val down get() = lastY - startY

		fun add(event: MotionEvent) {
			if (event.actionMasked == MotionEvent.ACTION_DOWN) {
				startX = event.rawX
				startY = event.rawY
				tracker?.recycle()
				tracker = VelocityTracker.obtain()
			}
			if (!isEnd(event)) {
				lastX = event.rawX
				lastY = event.rawY
			}
			val onScreen = MotionEvent.obtain(event)
			onScreen.offsetLocation(event.rawX - event.x, event.rawY - event.y)
			tracker?.addMovement(onScreen)
			onScreen.recycle()
		}

		fun goes(up: Boolean, event: MotionEvent): Boolean {
			val way = if (up) -down else down
			return event.actionMasked == MotionEvent.ACTION_MOVE && way > slop && way > abs(lastX - startX)
		}

		/** The first finger is gone. */
		fun isEnd(event: MotionEvent) = when (event.actionMasked) {
			MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
			MotionEvent.ACTION_POINTER_UP -> event.actionIndex == 0
			else -> false
		}

		fun speedUp(): Float {
			val tracker = tracker ?: return 0f
			tracker.computeCurrentVelocity(1000)
			return -tracker.yVelocity
		}
	}

	companion object {
		private const val DURATION = 320L
		private const val RADIUS = 20
		private const val FLING = 300

		/** Up to this part of the way the sheet fades in over the card. */
		private const val CHANGE = 0.15f

		/** Android's "remove animations" and the setting of the app. */
		fun isWanted(app: OsmandApplication) = !app.settings.DO_NOT_USE_ANIMATIONS.get() &&
			(Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled())
	}
}
