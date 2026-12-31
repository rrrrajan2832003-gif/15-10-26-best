package com.example

import android.content.Context
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Ultra-smooth edge & restore gesture container used by all floating windows and the Floating Shortcuts popup:
 * - Taps and clicks pass cleanly to children (`minClickSlopPx = 8.dp`).
 * - Swipe Up from bottom handle (`dy < -22.dp`) immediately closes/dismisses on the very first swipe.
 * - Swipe Down from bottom handle (`dy > 22.dp`) immediately maximizes/restores on the very first swipe.
 * - Prevents inner WebViews from stealing bottom-edge swipe events via immediate child cancellation.
 * - Bottom-left corner diagonal swipe up-right collapses the window into the left edge mini-bubble.
 * - Double-tap on title bar / non-input area restores a maximized window.
 */
class BottomEdgeSwipeLinearLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : android.widget.LinearLayout(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density.coerceAtLeast(1f)

    var bottomSwipeThresholdPx: Float = 22f * density
    var horizontalRestoreThresholdPx: Float = 72f * density
    var horizontalMaxVerticalDriftPx: Float = 50f * density
    var diagonalShrinkThresholdPx: Float = 22f * density
    var minClickSlopPx: Float = 8f * density
    var bottomEdgeZoneHeightPx: Float = 28f * density
    var bottomLeftCornerZonePx: Float = 48f * density
    var excludedRightCornerPx: Float = 36f * density
    var bottomFlickVelocityThresholdPx: Float = 420f * density

    var onBottomSwipeUpClose: (() -> Unit)? = null
    var onBottomSwipeDownMaximize: (() -> Unit)? = null
    var onBottomLeftDiagonalShrink: (() -> Unit)? = null
    var isMaximizedProvider: (() -> Boolean)? = null
    var onMaximizedRestoreGesture: (() -> Unit)? = null
    var onBeforeTouchDispatch: ((MotionEvent) -> Unit)? = null
    var onWindowBackKey: (() -> Boolean)? = null

    private var armedBottomBand = false
    private var armedBottomLeftCorner = false
    private var childrenCanceledForSwipe = false
    private var handled = false
    private var downRawX = 0f
    private var downRawY = 0f
    private var ignoreDoubleTapForCurrentGesture = false
    private var velocityTracker: VelocityTracker? = null

    private val doubleTapDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = false

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (ignoreDoubleTapForCurrentGesture) return false
                if (isMaximizedProvider?.invoke() == true && onMaximizedRestoreGesture != null) {
                    onMaximizedRestoreGesture?.invoke()
                    return true
                }
                return false
            }
        }
    )

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        onBeforeTouchDispatch?.invoke(ev)

        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            ignoreDoubleTapForCurrentGesture = isInteractiveInputOrChromeTarget(ev.x, ev.y)
        }
        val dblHandled = if (onMaximizedRestoreGesture != null) {
            doubleTapDetector.onTouchEvent(ev)
        } else {
            false
        }
        if (dblHandled && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            return true
        }

        val hasEdgeOrShrink = onBottomSwipeUpClose != null ||
            onBottomSwipeDownMaximize != null ||
            onBottomLeftDiagonalShrink != null

        if (hasEdgeOrShrink) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val effH = if (height > 0) height else (layoutParams?.height ?: 0)
                    val effW = if (width > 0) width else (layoutParams?.width ?: 0)
                    val inBottomBand = effH > 0 && ev.y >= (effH - bottomEdgeZoneHeightPx)
                    val inResizeCorner = effW > 0 && effH > 0 &&
                        ev.x >= (effW - excludedRightCornerPx) &&
                        ev.y >= (effH - excludedRightCornerPx)
                    val inBottomLeftCorner = effW > 0 && effH > 0 &&
                        ev.x < bottomLeftCornerZonePx &&
                        ev.y > (effH - bottomLeftCornerZonePx)

                    armedBottomBand = (onBottomSwipeUpClose != null || onBottomSwipeDownMaximize != null) &&
                        inBottomBand && !inResizeCorner
                    armedBottomLeftCorner = (onBottomLeftDiagonalShrink != null) && inBottomLeftCorner
                    childrenCanceledForSwipe = false
                    handled = false
                    downRawX = ev.rawX
                    downRawY = ev.rawY

                    if (armedBottomBand || armedBottomLeftCorner) {
                        if (armedBottomLeftCorner) {
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        recycleVelocityTracker()
                        velocityTracker = VelocityTracker.obtain()?.also { it.addMovement(rawScreenEvent(ev)) }
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if ((armedBottomBand || armedBottomLeftCorner) && !handled) {
                        velocityTracker?.addMovement(rawScreenEvent(ev))
                        val dy = ev.rawY - downRawY
                        val dx = ev.rawX - downRawX
                        val dist = hypot(dx, dy)

                        // Cancel child WebView/scroll tracking immediately for bottom-left diagonal shrink OR vertical bottom-edge swipe
                        val startingDiagonalShrink = armedBottomLeftCorner &&
                            dx > minClickSlopPx * 0.5f &&
                            dy < -minClickSlopPx * 0.5f
                        val startingVerticalSwipe = armedBottomBand &&
                            abs(dy) >= minClickSlopPx &&
                            abs(dy) > abs(dx) * 0.8f
                        if (!childrenCanceledForSwipe && (startingDiagonalShrink || startingVerticalSwipe)) {
                            childrenCanceledForSwipe = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                            sendCancelToChildren(ev)
                        }

                        // 1. Bottom-left diagonal shrink to mini edge bubble (instant 22dp trigger)
                        val diagonalTriggered = armedBottomLeftCorner && (
                            (dx >= diagonalShrinkThresholdPx && dy <= -diagonalShrinkThresholdPx * 0.65f) ||
                                (dy <= -diagonalShrinkThresholdPx && dx >= diagonalShrinkThresholdPx * 0.65f) ||
                                (dist >= diagonalShrinkThresholdPx * 1.2f && dx > 10f * density && dy < -10f * density)
                            )
                        if (diagonalTriggered) {
                            handled = true
                            disarmAll()
                            onBottomLeftDiagonalShrink?.invoke()
                            if (!childrenCanceledForSwipe) {
                                sendCancelToChildren(ev)
                            }
                            return true
                        }

                        // 2. Bottom edge vertical swipe up (close) / down (maximize) — effortless 22dp trigger
                        // Keep close gesture from hijacking an inward/up-right diagonal shrink started in bottom-left 48dp corner
                        val waitingForDiagonal = armedBottomLeftCorner && dx > 6f * density && dy < 0f
                        if (armedBottomBand &&
                            !waitingForDiagonal &&
                            abs(dy) >= minClickSlopPx &&
                            abs(dy) >= bottomSwipeThresholdPx &&
                            abs(dy) > abs(dx) * 0.85f
                        ) {
                            handled = true
                            disarmAll()
                            if (dy < 0f) {
                                onBottomSwipeUpClose?.invoke()
                            } else {
                                onBottomSwipeDownMaximize?.invoke()
                            }
                            if (!childrenCanceledForSwipe) {
                                sendCancelToChildren(ev)
                            }
                            return true
                        }

                        if (childrenCanceledForSwipe) {
                            return true
                        }
                    } else if (handled) {
                        return true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val wasHandled = handled
                    val wasArmedBottom = armedBottomBand
                    val wasArmedCorner = armedBottomLeftCorner
                    val dy = ev.rawY - downRawY
                    val dx = ev.rawX - downRawX
                    val (vx, vy) = velocityTracker?.let { vt ->
                        vt.addMovement(rawScreenEvent(ev))
                        vt.computeCurrentVelocity(1000)
                        vt.xVelocity to vt.yVelocity
                    } ?: (0f to 0f)
                    disarmAll()

                    if (wasHandled) {
                        return true
                    }

                    // Support crisp, short fast diagonal flicks from bottom-left 48dp corner
                    if (wasArmedCorner &&
                        dx >= 12f * density &&
                        dy <= -12f * density &&
                        hypot(vx, vy) >= bottomFlickVelocityThresholdPx &&
                        onBottomLeftDiagonalShrink != null
                    ) {
                        onBottomLeftDiagonalShrink?.invoke()
                        return true
                    }

                    // Support crisp, short fast vertical flicks on the bottom handle on the very first swipe
                    if (wasArmedBottom &&
                        abs(dy) >= 12f * density &&
                        abs(vy) >= bottomFlickVelocityThresholdPx &&
                        abs(dy) > abs(dx) * 0.8f
                    ) {
                        if (dy < 0f && onBottomSwipeUpClose != null) {
                            onBottomSwipeUpClose?.invoke()
                            return true
                        } else if (dy > 0f && onBottomSwipeDownMaximize != null) {
                            onBottomSwipeDownMaximize?.invoke()
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    disarmAll()
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun rawScreenEvent(ev: MotionEvent): MotionEvent {
        return MotionEvent.obtain(ev).apply {
            setLocation(ev.rawX, ev.rawY)
        }
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun disarmAll() {
        armedBottomBand = false
        armedBottomLeftCorner = false
        childrenCanceledForSwipe = false
        handled = false
        recycleVelocityTracker()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        recycleVelocityTracker()
    }

    private fun sendCancelToChildren(ev: MotionEvent) {
        val cancelEv = MotionEvent.obtain(ev).apply {
            action = MotionEvent.ACTION_CANCEL
        }
        super.dispatchTouchEvent(cancelEv)
        cancelEv.recycle()
    }

    private fun isInteractiveInputOrChromeTarget(x: Float, y: Float): Boolean {
        return findTargetMatch(this, x, y)
    }

    private fun findTargetMatch(view: View, localX: Float, localY: Float): Boolean {
        if (view.visibility != View.VISIBLE) return false
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(i)
                if (child.visibility != View.VISIBLE) continue
                val cx = localX - child.left
                val cy = localY - child.top
                if (cx >= 0f && cx < child.width && cy >= 0f && cy < child.height) {
                    if (findTargetMatch(child, cx, cy)) return true
                }
            }
        }
        if (view is EditText || view is android.webkit.WebView) return true
        val tagStr = view.tag as? String ?: return false
        return tagStr.startsWith("fw_btn_")
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val handler = onWindowBackKey
        if (handler != null && event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0) event.startTracking()
                return true
            }
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                if (handler.invoke()) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
