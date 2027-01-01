package com.example

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Multi-window floating mini-apps engine using Android WindowManager overlays.
 * Clean "Floating Apps" window design:
 * - Sleek Top Title Bar: Left Hamburger Menu (☰) + Icon + Title on left;
 *   Minimize (_), Maximize (□), Close (✕) on right.
 * - Left Hamburger (☰) Dropdown Side Menu with per-window tools + bottom Opacity Slider.
 * - Bottom-right corner drag resize grip & minimize-to-bubble support.
 */
class FloatingWindowManager(
    private val context: Context,
    private val windowManager: WindowManager
) {
    data class WindowBounds(
        var x: Int,
        var y: Int,
        var width: Int,
        var height: Int
    )

    data class WindowMenuItem(
        val id: String,
        val label: String,
        val tag: String? = null,
        val closeOnTap: Boolean = true,
        val textColor: Int? = null,
        val onClick: () -> Unit
    )

    enum class EdgeDockSide { NONE, LEFT, RIGHT }

    data class ManagedWindow(
        val windowId: String,
        var title: String,
        val accentColor: Int,
        val iconRes: Int,
        val rootView: LinearLayout,
        val contentHost: FrameLayout,
        val titleView: TextView,
        val menuButton: TextView,
        val menuDrawer: LinearLayout,
        val menuItemsContainer: LinearLayout,
        val opacitySeekBar: SeekBar,
        val opacityValueLabel: TextView,
        val layoutParams: WindowManager.LayoutParams,
        val savedBounds: WindowBounds,
        var isMaximized: Boolean = false,
        var isMinimized: Boolean = false,
        var edgeDockSide: EdgeDockSide = EdgeDockSide.NONE,
        var isRemovedForShield: Boolean = false,
        var windowAlpha: Float = 1.0f,
        var bubbleView: FrameLayout? = null,
        var bubbleParams: WindowManager.LayoutParams? = null,
        var onCloseCleanup: (() -> Unit)? = null,
        var onBackPressed: (() -> Boolean)? = null,
        var onMinimizeChanged: ((Boolean) -> Unit)? = null,
        internal var menuHeaderContainer: LinearLayout? = null,
        internal var menuBackdrop: View? = null,
        internal var titleAccessoryContainer: LinearLayout? = null,
        internal var bodyOverlay: FrameLayout? = null,
        internal var selectionToolbarView: View? = null,
        internal var lastTouchOverlayX: Float = 0f,
        internal var lastTouchOverlayY: Float = 0f,
        internal var lastToolbarShownMs: Long = 0L,
        internal var lastAppliedX: Int = layoutParams.x,
        internal var lastAppliedY: Int = layoutParams.y,
        internal var lastAppliedWidth: Int = layoutParams.width,
        internal var lastAppliedHeight: Int = layoutParams.height,
        internal var isKeyboardShifted: Boolean = false,
        internal var preKeyboardY: Int = layoutParams.y
    ) {
        private val density = rootView.resources.displayMetrics.density.coerceAtLeast(1f)

        fun dismissSelectionToolbar() {
            val pill = selectionToolbarView ?: return
            selectionToolbarView = null
            pill.visibility = View.GONE
            (pill.parent as? ViewGroup)?.removeView(pill)
        }

        fun updateTitle(newTitle: String) {
            title = newTitle
            titleView.text = newTitle
        }

        fun toggleMenu() {
            dismissSelectionToolbar()
            val opening = menuDrawer.visibility != View.VISIBLE
            menuDrawer.visibility = if (opening) View.VISIBLE else View.GONE
            menuBackdrop?.visibility = if (opening) View.VISIBLE else View.GONE
            if (opening) {
                menuBackdrop?.bringToFront()
                menuDrawer.bringToFront()
            }
        }

        fun closeMenu() {
            menuDrawer.visibility = View.GONE
            menuBackdrop?.visibility = View.GONE
        }

        fun setWindowOpacityPercent(percent: Int) {
            val clamped = percent.coerceIn(25, 100)
            windowAlpha = clamped / 100f
            rootView.alpha = windowAlpha
            opacityValueLabel.text = "Opacity: $clamped%"
            val targetProgress = clamped - 25
            if (opacitySeekBar.progress != targetProgress) {
                opacitySeekBar.progress = targetProgress
            }
        }

        private val menuViewItemIds = WeakHashMap<View, String>()

        private fun baseMenuOrderWindowId(): String =
            windowId.replace(Regex("_\\d+$"), "")

        private fun menuOrderPrefKey(): String =
            "fw_menu_order_${baseMenuOrderWindowId()}"

        fun getMenuItemOrderIds(): List<String> {
            val out = ArrayList<String>(menuItemsContainer.childCount)
            for (i in 0 until menuItemsContainer.childCount) {
                val id = menuViewItemIds[menuItemsContainer.getChildAt(i)]
                if (!id.isNullOrBlank()) out.add(id)
            }
            return out
        }

        private fun persistMenuItemOrder() {
            val ids = getMenuItemOrderIds()
            menuItemsContainer.context
                .getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(menuOrderPrefKey(), ids.joinToString(","))
                .apply()
        }

        fun moveMenuItem(fromIndex: Int, toIndex: Int): Boolean {
            val count = menuItemsContainer.childCount
            if (fromIndex !in 0 until count || toIndex !in 0 until count || fromIndex == toIndex) {
                return false
            }
            val view = menuItemsContainer.getChildAt(fromIndex) ?: return false
            menuItemsContainer.removeViewAt(fromIndex)
            menuItemsContainer.addView(view, toIndex)
            persistMenuItemOrder()
            return true
        }

        @SuppressLint("ClickableViewAccessibility")
        fun setMenuItems(items: List<WindowMenuItem>) {
            menuItemsContainer.removeAllViews()
            menuViewItemIds.clear()
            val ctx = menuItemsContainer.context
            val prefs = ctx.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            val savedRaw = prefs.getString(menuOrderPrefKey(), null).orEmpty()
            val orderedItems = if (savedRaw.isNotBlank()) {
                val savedIds = savedRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                val byId = items.associateBy { it.id }
                val seen = HashSet<String>()
                val merged = ArrayList<WindowMenuItem>(items.size)
                savedIds.forEach { id ->
                    val match = byId[id]
                    if (match != null && seen.add(id)) {
                        merged.add(match)
                    }
                }
                items.forEach { item ->
                    if (seen.add(item.id)) {
                        merged.add(item)
                    }
                }
                merged
            } else {
                items
            }
            val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()

            orderedItems.forEach { item ->
                val tv = TextView(ctx).apply {
                    tag = item.tag ?: "fw_menu_item_${windowId}_${item.id}"
                    text = item.label
                    textSize = 12.5f
                    setTextColor(item.textColor ?: Color.parseColor("#F8FAFC"))
                    gravity = Gravity.CENTER_VERTICAL
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    minHeight = (38 * density).toInt()
                    setPadding(
                        (12 * density).toInt(),
                        (8 * density).toInt(),
                        (12 * density).toInt(),
                        (8 * density).toInt()
                    )
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 8f * density
                        setColor(Color.parseColor("#1E293B"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = (4 * density).toInt()
                    }
                    setOnClickListener {
                        if (item.closeOnTap) {
                            closeMenu()
                        }
                        item.onClick()
                    }
                }
                menuViewItemIds[tv] = item.id

                var downRawX = 0f
                var downRawY = 0f
                var dragAnchorRawY = 0f
                var isDragging = false
                val smoothInterpolator = DecelerateInterpolator(1.6f)
                val longPressRunnable = Runnable {
                    if (menuItemsContainer.childCount > 1) {
                        isDragging = true
                        dragAnchorRawY = downRawY
                        tv.parent?.requestDisallowInterceptTouchEvent(true)
                        tv.animate().cancel()
                        tv.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        tv.elevation = 8f * density
                        tv.animate()
                            .alpha(0.92f)
                            .scaleX(1.035f)
                            .scaleY(1.035f)
                            .setDuration(110L)
                            .setInterpolator(smoothInterpolator)
                            .start()
                    }
                }

                fun animateDisplacedRow(displacedIdx: Int, startOffsetY: Float) {
                    val neighbor = menuItemsContainer.getChildAt(displacedIdx) ?: return
                    neighbor.animate().cancel()
                    neighbor.translationY = startOffsetY
                    neighbor.animate()
                        .translationY(0f)
                        .setDuration(120L)
                        .setInterpolator(smoothInterpolator)
                        .start()
                }

                tv.setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downRawX = ev.rawX
                            downRawY = ev.rawY
                            dragAnchorRawY = ev.rawY
                            isDragging = false
                            v.removeCallbacks(longPressRunnable)
                            v.postDelayed(longPressRunnable, 240L)
                            false
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (!isDragging) {
                                val dx = abs(ev.rawX - downRawX)
                                val dy = abs(ev.rawY - downRawY)
                                if (dx > touchSlop || dy > touchSlop) {
                                    v.removeCallbacks(longPressRunnable)
                                }
                                false
                            } else {
                                val rowStep = (v.height.takeIf { it > 0 } ?: (38 * density).toInt()) + (4 * density)
                                var deltaY = ev.rawY - dragAnchorRawY
                                var swapped = false
                                while (true) {
                                    val curIdx = menuItemsContainer.indexOfChild(v)
                                    if (curIdx > 0 && deltaY < -rowStep * 0.5f) {
                                        if (moveMenuItem(curIdx, curIdx - 1)) {
                                            animateDisplacedRow(curIdx, -rowStep)
                                            dragAnchorRawY -= rowStep
                                            deltaY = ev.rawY - dragAnchorRawY
                                            swapped = true
                                        } else break
                                    } else if (curIdx >= 0 && curIdx < menuItemsContainer.childCount - 1 && deltaY > rowStep * 0.5f) {
                                        if (moveMenuItem(curIdx, curIdx + 1)) {
                                            animateDisplacedRow(curIdx, rowStep)
                                            dragAnchorRawY += rowStep
                                            deltaY = ev.rawY - dragAnchorRawY
                                            swapped = true
                                        } else break
                                    } else {
                                        break
                                    }
                                }
                                if (swapped) {
                                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                v.translationY = deltaY
                                true
                            }
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            v.removeCallbacks(longPressRunnable)
                            if (isDragging) {
                                isDragging = false
                                v.isPressed = false
                                v.elevation = 0f
                                v.parent?.requestDisallowInterceptTouchEvent(false)
                                v.animate().cancel()
                                v.animate()
                                    .translationY(0f)
                                    .alpha(1.0f)
                                    .scaleX(1.0f)
                                    .scaleY(1.0f)
                                    .setDuration(120L)
                                    .setInterpolator(smoothInterpolator)
                                    .start()
                                persistMenuItemOrder()
                                true
                            } else {
                                false
                            }
                        }
                        else -> false
                    }
                }

                menuItemsContainer.addView(tv)
            }
        }

        fun setMenuHeaderView(view: View?) {
            val container = menuHeaderContainer ?: return
            container.removeAllViews()
            if (view != null) {
                container.visibility = View.VISIBLE
                container.addView(view)
            } else {
                container.visibility = View.GONE
            }
        }

        fun setTitleAccessoryView(view: View?) {
            val container = titleAccessoryContainer ?: return
            container.removeAllViews()
            if (view != null) {
                container.visibility = View.VISIBLE
                container.addView(view)
            } else {
                container.visibility = View.GONE
            }
        }

        fun updateMenuItemLabel(tag: String, newLabel: String, newColor: Int? = null) {
            val tv = menuItemsContainer.findViewWithTag<TextView>(tag) ?: return
            tv.text = newLabel
            if (newColor != null) {
                tv.setTextColor(newColor)
            }
        }
    }

    private val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
    private val activeWindows = LinkedHashMap<String, ManagedWindow>()
    private val attachedSelectionWebViews = WeakHashMap<WebView, Boolean>()
    @Volatile
    private var isShieldHidden = false

    fun getOpenWindowIds(): List<String> = activeWindows.keys.toList()

    fun getWindow(windowId: String): ManagedWindow? = activeWindows[windowId]

    fun hasWindow(windowId: String): Boolean = activeWindows.containsKey(windowId)

    fun countWindowsWithPrefix(prefix: String): Int {
        return activeWindows.keys.count { it == prefix || it.startsWith("${prefix}_") }
    }

    fun allocateStackedWindowId(baseId: String): String {
        if (!activeWindows.containsKey(baseId)) return baseId
        var index = 2
        while (activeWindows.containsKey("${baseId}_$index")) {
            index++
        }
        return "${baseId}_$index"
    }

    fun getTopMostVisibleWebView(): WebView? {
        if (isShieldHidden) return null
        val snapshot = activeWindows.values.toList().asReversed()
        for (win in snapshot) {
            if (win.isMinimized || win.isRemovedForShield) continue
            if (win.rootView.visibility != View.VISIBLE) continue
            val hit = findVisibleWebView(win.contentHost)
            if (hit != null) return hit
        }
        return null
    }

    @SuppressLint("ClickableViewAccessibility")
    fun openOrFocusWindow(
        windowId: String,
        title: String,
        accentColor: Int,
        iconRes: Int,
        requiresTextInput: Boolean = true,
        contentBuilder: (ManagedWindow) -> Pair<View, (() -> Unit)?>
    ): ManagedWindow? {
        if (isShieldHidden) return null
        activeWindows[windowId]?.let { existing ->
            if (existing.isMinimized) {
                restoreFromBubble(existing)
            } else {
                bringToFront(existing)
            }
            return existing
        }

        val dm = context.resources.displayMetrics
        val screenW = dm.widthPixels.coerceAtLeast((360 * density).toInt())
        val screenH = dm.heightPixels.coerceAtLeast((520 * density).toInt())

        val defaultW = (310 * density).toInt().coerceIn((220 * density).toInt(), (screenW * 0.92f).toInt())
        val defaultH = (430 * density).toInt().coerceIn((240 * density).toInt(), (screenH * 0.78f).toInt())
        val cascadeOffset = ((activeWindows.size % 6) * 24 * density).toInt()
        val initialX = (((screenW - defaultW) / 2) + cascadeOffset).coerceIn(8, (screenW - defaultW - 8).coerceAtLeast(8))
        val initialY = (((screenH - defaultH) / 3) + cascadeOffset).coerceIn(24, (screenH - defaultH - 24).coerceAtLeast(24))

        @Suppress("UNUSED_VARIABLE")
        val unusedFocusArg = requiresTextInput
        // Always omit FLAG_NOT_FOCUSABLE so Back key events, WebView selection, and text inputs work across all floating windows
        val lpFlags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        val lp = WindowManager.LayoutParams(
            defaultW,
            defaultH,
            initialX,
            initialY,
            overlayWindowType(),
            lpFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            setTitle("SmartDot:$windowId")
        }

        var outsideMenuDismissHandler: ((MotionEvent) -> Unit)? = null
        var managedRef: ManagedWindow? = null
        val root = BottomEdgeSwipeLinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "fw_window_$windowId"
            isFocusable = true
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            clipToOutline = true
            setLayerType(View.LAYER_TYPE_NONE, null)
            bottomSwipeThresholdPx = 22f * density
            diagonalShrinkThresholdPx = 22f * density
            bottomLeftCornerZonePx = 48f * density
            minClickSlopPx = 8f * density
            bottomEdgeZoneHeightPx = 28f * density
            excludedRightCornerPx = 36f * density
            onBeforeTouchDispatch = { ev ->
                if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE || ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    outsideMenuDismissHandler?.invoke(ev)
                }
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    managedRef?.let { m ->
                        ensureInputFocusFlags(m)
                        m.bodyOverlay?.let { overlay ->
                            val overlayLoc = IntArray(2)
                            overlay.getLocationOnScreen(overlayLoc)
                            m.lastTouchOverlayX = ev.rawX - overlayLoc[0]
                            m.lastTouchOverlayY = ev.rawY - overlayLoc[1]
                        }
                        m.selectionToolbarView?.let { pill ->
                            val pillLoc = IntArray(2)
                            pill.getLocationOnScreen(pillLoc)
                            val rx = ev.rawX.toInt()
                            val ry = ev.rawY.toInt()
                            val insidePill = rx >= pillLoc[0] && rx <= pillLoc[0] + pill.width &&
                                ry >= pillLoc[1] && ry <= pillLoc[1] + pill.height
                            if (!insidePill) {
                                m.dismissSelectionToolbar()
                            }
                        }
                    }
                } else if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    managedRef?.dismissSelectionToolbar()
                }
            }
            onBottomSwipeUpClose = {
                closeWindow(windowId)
            }
            onBottomSwipeDownMaximize = {
                managedRef?.let { toggleMaximize(it) }
            }
            isMaximizedProvider = { managedRef?.isMaximized == true }
            onMaximizedRestoreGesture = {
                managedRef?.let { m ->
                    if (m.isMaximized) toggleMaximize(m)
                }
            }
            onBottomLeftDiagonalShrink = {
                managedRef?.let { m ->
                    minimizeToBubble(m, EdgeDockSide.LEFT)
                }
            }
            onWindowBackKey = {
                val m = managedRef
                if (m != null) {
                    if (m.selectionToolbarView != null) {
                        m.dismissSelectionToolbar()
                    } else if (m.menuDrawer.visibility == View.VISIBLE) {
                        m.closeMenu()
                    } else if (m.onBackPressed?.invoke() != true) {
                        closeWindow(m.windowId)
                    }
                    true
                } else {
                    false
                }
            }
            val thinBorderPx = (0.5f * density).toInt().coerceAtLeast(1)
            setPadding(thinBorderPx, thinBorderPx, thinBorderPx, 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * density
                setColor(Color.parseColor("#161822"))
            }
            elevation = 14f * density
        }

        // 1. Top Title Bar: [☰] [Icon] [Title]   [_] [□] [✕] (edge-to-edge on top/left/right, no black border)
        val headerHeightPx = (34 * density).toInt().coerceAtLeast(34)
        val titleBar = LinearLayout(context).apply {
            tag = "fw_title_bar_$windowId"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                headerHeightPx
            )
            setPadding((2 * density).toInt(), 0, (4 * density).toInt(), 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                val r = 14f * density
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setColor(accentColor)
            }
        }

        val headerTextColor = if (isColorLight(accentColor)) Color.parseColor("#0F172A") else Color.WHITE

        val btnMenu = TextView(context).apply {
            tag = "fw_btn_menu_$windowId"
            text = "☰"
            textSize = 17f
            setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(headerTextColor)
            contentDescription = "Menu $title"
            layoutParams = LinearLayout.LayoutParams((34 * density).toInt(), (34 * density).toInt()).apply {
                marginEnd = (2 * density).toInt()
            }
        }

        val iconView = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((12 * density).toInt(), (12 * density).toInt()).apply {
                marginEnd = (4 * density).toInt()
            }
            setImageResource(iconRes)
            setColorFilter(headerTextColor, PorterDuff.Mode.SRC_IN)
            contentDescription = null
        }

        val titleView = TextView(context).apply {
            tag = "fw_title_text_$windowId"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            text = title
            textSize = 11f
            setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            setTextColor(headerTextColor)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        fun createChromeBtn(symbol: String, btnTag: String, desc: String, marginEndDp: Int): ImageButton {
            val sizePx = (32 * density).toInt()
            val padPx = (7 * density).toInt() // 32 - 14 = 18dp inner icon
            return ImageButton(context).apply {
                tag = btnTag
                contentDescription = desc
                layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                    if (marginEndDp > 0) {
                        marginEnd = (marginEndDp * density).toInt()
                    }
                }
                setBackgroundColor(Color.TRANSPARENT)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(padPx, padPx, padPx, padPx)
                setColorFilter(headerTextColor, PorterDuff.Mode.SRC_IN)
                val res = when (symbol) {
                    "min" -> R.drawable.ic_fw_minimize
                    "max" -> R.drawable.ic_fw_maximize
                    else -> R.drawable.ic_fw_close
                }
                setImageResource(res)
            }
        }

        val titleAccessoryContainer = LinearLayout(context).apply {
            tag = "fw_title_accessory_$windowId"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }

        val btnMinimize = createChromeBtn("min", "fw_btn_minimize_$windowId", "Minimize $title", marginEndDp = 6)
        val btnMaximize = createChromeBtn("max", "fw_btn_maximize_$windowId", "Maximize or restore $title", marginEndDp = 6)
        val btnClose = createChromeBtn("close", "fw_btn_close_$windowId", "Close $title", marginEndDp = 0)

        titleBar.addView(btnMenu)
        titleBar.addView(iconView)
        titleBar.addView(titleView)
        titleBar.addView(titleAccessoryContainer)
        titleBar.addView(btnMinimize)
        titleBar.addView(btnMaximize)
        titleBar.addView(btnClose)

        // 2. Content Host + Left Hamburger Dropdown Drawer + Bottom-Right Corner Resize Grip
        val bodyOverlay = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val bottomHandleHeightPx = (14 * density).toInt().coerceAtLeast(1)
        val contentHost = FrameLayout(context).apply {
            tag = "fw_content_$windowId"
            setBackgroundColor(Color.WHITE)
            setLayerType(View.LAYER_TYPE_NONE, null)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ).apply {
                bottomMargin = bottomHandleHeightPx
            }
        }

        val menuItemsContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val menuItemsScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            addView(menuItemsContainer)
        }

        val opacityValueLabel = TextView(context).apply {
            tag = "fw_opacity_label_$windowId"
            text = "Opacity: 100%"
            textSize = 11f
            setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            setTextColor(accentColor)
        }

        val opacitySeekBar = SeekBar(context).apply {
            tag = "fw_opacity_slider_$windowId"
            contentDescription = "Window opacity slider"
            max = 75 // 25%..100%
            progress = 75
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (2 * density).toInt()
            }
        }

        val opacityFooter = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 8f * density
                setColor(Color.parseColor("#1E293B"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
            }
            addView(opacityValueLabel)
            addView(opacitySeekBar)
        }

        val menuHeaderContainer = LinearLayout(context).apply {
            tag = "fw_menu_header_$windowId"
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (4 * density).toInt()
            }
        }

        val menuDrawer = LinearLayout(context).apply {
            tag = "fw_menu_drawer_$windowId"
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            elevation = 10f * density
            setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                val r = 12f * density
                cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
                setColor(Color.parseColor("#0F172A"))
                setStroke((1.2f * density).toInt().coerceAtLeast(1), accentColor)
            }
            layoutParams = FrameLayout.LayoutParams(
                (212 * density).toInt(),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply {
                bottomMargin = (18 * density).toInt()
            }
            addView(menuHeaderContainer)
            addView(menuItemsScroll)
            addView(opacityFooter)
        }

        val gripSize = (36 * density).toInt()
        val resizeGrip = ImageView(context).apply {
            tag = "fw_resize_grip_$windowId"
            contentDescription = "Resize $title"
            layoutParams = FrameLayout.LayoutParams(gripSize, gripSize, Gravity.BOTTOM or Gravity.END)
            minimumWidth = gripSize
            minimumHeight = gripSize
            setImageResource(R.drawable.ic_fw_resize)
            setColorFilter(accentColor, PorterDuff.Mode.SRC_IN)
            setPadding((10 * density).toInt(), (10 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
            alpha = 0.9f
        }

        val menuBackdrop = View(context).apply {
            tag = "fw_menu_backdrop_$windowId"
            visibility = View.GONE
            setBackgroundColor(Color.argb(60, 2, 6, 23))
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val bottomHandlePill = View(context).apply {
            tag = "fw_bottom_handle_pill_$windowId"
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 1.5f * density
                setColor(Color.argb(150, 148, 163, 184))
            }
            layoutParams = FrameLayout.LayoutParams(
                (40 * density).toInt(),
                (3 * density).toInt().coerceAtLeast(2),
                Gravity.CENTER
            )
        }

        val bottomHandleBar = FrameLayout(context).apply {
            tag = "fw_bottom_handle_$windowId"
            contentDescription = "Swipe up to close or down to maximize $title"
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                val r = 14f * density
                cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)
                setColor(Color.parseColor("#161822"))
            }
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                bottomHandleHeightPx,
                Gravity.BOTTOM
            )
            // Absorb raw touches inside the bottom handle strip so inner WebViews never steal swipes
            setOnTouchListener { _, _ -> true }
            addView(bottomHandlePill)
        }

        bodyOverlay.addView(contentHost)
        bodyOverlay.addView(bottomHandleBar)
        bodyOverlay.addView(menuBackdrop)
        bodyOverlay.addView(menuDrawer)
        bodyOverlay.addView(resizeGrip)

        root.addView(titleBar)
        root.addView(bodyOverlay)

        val managed = ManagedWindow(
            windowId = windowId,
            title = title,
            accentColor = accentColor,
            iconRes = iconRes,
            rootView = root,
            contentHost = contentHost,
            titleView = titleView,
            menuButton = btnMenu,
            menuDrawer = menuDrawer,
            menuItemsContainer = menuItemsContainer,
            opacitySeekBar = opacitySeekBar,
            opacityValueLabel = opacityValueLabel,
            layoutParams = lp,
            savedBounds = WindowBounds(initialX, initialY, defaultW, defaultH),
            menuHeaderContainer = menuHeaderContainer,
            menuBackdrop = menuBackdrop,
            titleAccessoryContainer = titleAccessoryContainer,
            bodyOverlay = bodyOverlay
        )
        managedRef = managed

        var lastImeVisible = false
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime()) ||
                insets.getInsets(WindowInsetsCompat.Type.ime()).bottom > 0
            if (imeVisible != lastImeVisible) {
                lastImeVisible = imeVisible
                handleKeyboardVisibilityChanged(managed, imeVisible)
            }
            insets
        }

        menuBackdrop.setOnClickListener { managed.closeMenu() }
        outsideMenuDismissHandler = { ev ->
            if (menuDrawer.visibility == View.VISIBLE) {
                if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    managed.closeMenu()
                } else {
                    val tx = ev.x.toInt()
                    val ty = ev.y.toInt()
                    val drawerLoc = IntArray(2)
                    val btnLoc = IntArray(2)
                    val rootLoc = IntArray(2)
                    root.getLocationOnScreen(rootLoc)
                    menuDrawer.getLocationOnScreen(drawerLoc)
                    btnMenu.getLocationOnScreen(btnLoc)
                    val dLeft = drawerLoc[0] - rootLoc[0]
                    val dTop = drawerLoc[1] - rootLoc[1]
                    val inDrawer = tx in dLeft..(dLeft + menuDrawer.width) &&
                        ty in dTop..(dTop + menuDrawer.height)
                    val bLeft = btnLoc[0] - rootLoc[0]
                    val bTop = btnLoc[1] - rootLoc[1]
                    val inBtn = tx in bLeft..(bLeft + btnMenu.width) &&
                        ty in bTop..(bTop + btnMenu.height)
                    if (!inDrawer && !inBtn) {
                        managed.closeMenu()
                    }
                }
            }
        }

        opacitySeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = (25 + progress).coerceIn(25, 100)
                managed.windowAlpha = pct / 100f
                managed.rootView.alpha = managed.windowAlpha
                managed.opacityValueLabel.text = "Opacity: $pct%"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // Default minimal menu (always has Opacity slider footer; mini-apps customize items via setMenuItems)
        managed.setMenuItems(emptyList())

        val (innerView, cleanup) = contentBuilder(managed)
        managed.onCloseCleanup = cleanup
        innerView.setLayerType(View.LAYER_TYPE_NONE, null)
        contentHost.addView(
            innerView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Wire Chrome & Hamburger Controls
        btnMenu.setOnClickListener { managed.toggleMenu() }
        btnClose.setOnClickListener { closeWindow(windowId) }
        btnMinimize.setOnClickListener { minimizeToBubble(managed) }
        btnMaximize.setOnClickListener { toggleMaximize(managed) }

        // Title Bar Drag-to-Move (requires intentional >=48dp overhang past left/right edge to minimize)
        titleBar.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var downRawX = 0f
            private var downRawY = 0f
            private var moved = false
            private var rawTargetX = 0
            private val minEdgeOverhangPx = (48 * density).toInt()
            private val maxVisualOverhangPx = (120 * density).toInt()

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = lp.x
                        startY = lp.y
                        rawTargetX = lp.x
                        downRawX = event.rawX
                        downRawY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (managed.isMaximized) return true
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (abs(dx) > 5 * density || abs(dy) > 5 * density) {
                            moved = true
                        }
                        val metrics = context.resources.displayMetrics
                        val screenW = metrics.widthPixels
                        val insets = getSystemBarInsets(managed.rootView)
                        rawTargetX = startX + dx.toInt()
                        val dragMinX = insets.left - maxVisualOverhangPx
                        val dragMaxX = (screenW - insets.right - lp.width + maxVisualOverhangPx)
                            .coerceAtLeast(insets.left)
                        val minY = insets.top
                        val maxY = (metrics.heightPixels - insets.bottom - lp.height).coerceAtLeast(minY)
                        lp.x = rawTargetX.coerceIn(dragMinX, dragMaxX)
                        lp.y = (startY + dy.toInt()).coerceIn(minY, maxY)
                        managed.savedBounds.x = lp.x.coerceIn(
                            insets.left,
                            (screenW - insets.right - lp.width).coerceAtLeast(insets.left)
                        )
                        managed.savedBounds.y = lp.y
                        updateWindowLayoutIfChanged(managed, minDeltaPx = 0)
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved && !managed.isMaximized) {
                            val metrics = context.resources.displayMetrics
                            val screenW = metrics.widthPixels
                            val insets = getSystemBarInsets(managed.rootView)
                            if (rawTargetX <= insets.left - minEdgeOverhangPx) {
                                minimizeToBubble(managed, EdgeDockSide.LEFT)
                            } else if (rawTargetX + lp.width >= screenW - insets.right + minEdgeOverhangPx) {
                                minimizeToBubble(managed, EdgeDockSide.RIGHT)
                            } else {
                                val clampMinX = insets.left
                                val clampMaxX = (screenW - insets.right - lp.width).coerceAtLeast(clampMinX)
                                val clampedX = lp.x.coerceIn(clampMinX, clampMaxX)
                                if (lp.x != clampedX) {
                                    lp.x = clampedX
                                    managed.savedBounds.x = clampedX
                                    updateWindowLayoutIfChanged(managed, minDeltaPx = 0)
                                }
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        if (!managed.isMaximized) {
                            val screenW = context.resources.displayMetrics.widthPixels
                            val insets = getSystemBarInsets(managed.rootView)
                            val clampMinX = insets.left
                            val clampMaxX = (screenW - insets.right - lp.width).coerceAtLeast(clampMinX)
                            val clampedX = lp.x.coerceIn(clampMinX, clampMaxX)
                            if (lp.x != clampedX) {
                                lp.x = clampedX
                                managed.savedBounds.x = clampedX
                                updateWindowLayoutIfChanged(managed, minDeltaPx = 0)
                            }
                        }
                        return true
                    }
                }
                return false
            }
        })

        // Bottom-Right Corner Drag-to-Resize
        resizeGrip.setOnTouchListener(object : View.OnTouchListener {
            private var startW = 0
            private var startH = 0
            private var downRawX = 0f
            private var downRawY = 0f

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startW = if (lp.width > 0) lp.width else managed.rootView.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
                        startH = if (lp.height > 0) lp.height else managed.rootView.height.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
                        downRawX = event.rawX
                        downRawY = event.rawY
                        managed.isMaximized = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val metrics = context.resources.displayMetrics
                        val insets = getSystemBarInsets(managed.rootView)
                        val minW = (210 * density).toInt()
                        val minH = (220 * density).toInt()
                        val maxW = (metrics.widthPixels - insets.right - lp.x - 8).coerceAtLeast(minW)
                        val maxH = (metrics.heightPixels - insets.bottom - lp.y - 8).coerceAtLeast(minH)
                        lp.width = (startW + (event.rawX - downRawX).toInt()).coerceIn(minW, maxW)
                        lp.height = (startH + (event.rawY - downRawY).toInt()).coerceIn(minH, maxH)
                        managed.savedBounds.width = lp.width
                        managed.savedBounds.height = lp.height
                        updateWindowLayoutIfChanged(managed, minDeltaPx = 0)
                        return true
                    }
                }
                return false
            }
        })

        return try {
            root.setLayerType(View.LAYER_TYPE_NONE, null)
            windowManager.addView(root, lp)
            root.requestFocus()
            activeWindows[windowId] = managed
            attachSelectionToolbarToChildWebViews(managed, contentHost)
            onWindowOrderChanged?.invoke()
            managed
        } catch (e: Exception) {
            Log.e(TAG, "Failed adding floating mini-app window $windowId", e)
            runCatching { cleanup?.invoke() }
            null
        }
    }

    private fun attachSelectionToolbarToChildWebViews(managed: ManagedWindow, view: View) {
        if (view is WebView) {
            attachWebViewSelectionToolbar(managed, view)
            return
        }
        if (view is ViewGroup) {
            view.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View?, child: View?) {
                    if (child != null) {
                        attachSelectionToolbarToChildWebViews(managed, child)
                    }
                }

                override fun onChildViewRemoved(parent: View?, child: View?) {}
            })
            for (i in 0 until view.childCount) {
                attachSelectionToolbarToChildWebViews(managed, view.getChildAt(i))
            }
        }
    }

    @SuppressLint("JavascriptInterface")
    fun attachWebViewSelectionToolbar(managed: ManagedWindow, webView: WebView) {
        if (attachedSelectionWebViews[webView] == true) return
        attachedSelectionWebViews[webView] = true
        val mainHandler = Handler(Looper.getMainLooper())
        val bridge = object {
            @JavascriptInterface
            fun onInputLongPressed(xCss: Float, yCss: Float, hasSelection: Boolean, isEditable: Boolean) {
                if (!isEditable && !hasSelection) return
                mainHandler.post {
                    val d = webView.resources.displayMetrics.density.coerceAtLeast(1f)
                    val overlay = managed.bodyOverlay ?: return@post
                    val fallbackLoc = IntArray(2)
                    val wvLoc = IntArray(2)
                    overlay.getLocationOnScreen(fallbackLoc)
                    webView.getLocationOnScreen(wvLoc)
                    val anchorX = if (managed.lastTouchOverlayX > 1f) {
                        managed.lastTouchOverlayX
                    } else {
                        (wvLoc[0] - fallbackLoc[0]) + xCss * d
                    }
                    val anchorY = if (managed.lastTouchOverlayY > 1f) {
                        managed.lastTouchOverlayY
                    } else {
                        (wvLoc[1] - fallbackLoc[1]) + yCss * d
                    }
                    showCustomWebViewSelectionToolbar(
                        managed = managed,
                        webView = webView,
                        anchorX = anchorX,
                        anchorY = anchorY,
                        hasSelection = hasSelection,
                        isEditable = isEditable
                    )
                }
            }

            @JavascriptInterface
            fun onPointerDownDismiss() {
                mainHandler.post {
                    managed.dismissSelectionToolbar()
                }
            }

            @JavascriptInterface
            fun onCopiedText(text: String) {
                if (text.isEmpty()) return
                mainHandler.post {
                    runCatching {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("SmartDot", text))
                    }
                }
            }
        }
        runCatching {
            webView.addJavascriptInterface(bridge, "SmartDotSelectionBridge")
        }
        webView.isLongClickable = true
        webView.setOnLongClickListener {
            val hitType = runCatching { webView.hitTestResult.type }.getOrDefault(WebView.HitTestResult.UNKNOWN_TYPE)
            val hitEditable = hitType == WebView.HitTestResult.EDIT_TEXT_TYPE
            val checkJs = """
                (function() {
                    var el = window.__smartDotLastTarget || document.activeElement;
                    var isEd = !!el && (
                        el.tagName === 'TEXTAREA' ||
                        el.tagName === 'INPUT' ||
                        el.isContentEditable ||
                        (el.closest && !!el.closest('textarea, input, [contenteditable="true"]'))
                    );
                    var sel = '';
                    if (el && typeof el.selectionStart === 'number' && typeof el.selectionEnd === 'number' && el.selectionStart !== el.selectionEnd) {
                        sel = (el.value || '').substring(el.selectionStart, el.selectionEnd);
                    } else if (window.getSelection) {
                        sel = window.getSelection().toString();
                    }
                    return JSON.stringify({ ed: isEd, sel: (sel && sel.trim().length > 0) });
                })();
            """.trimIndent()
            webView.evaluateJavascript(checkJs) { raw ->
                val obj = runCatching {
                    val unwrapped = if (raw != null && raw.startsWith("\"")) JSONObject("{\"v\":$raw}").getString("v") else raw.orEmpty()
                    JSONObject(unwrapped)
                }.getOrNull()
                val isEd = hitEditable || obj?.optBoolean("ed", false) == true
                val hasSel = obj?.optBoolean("sel", false) == true
                if (isEd || hasSel) {
                    showCustomWebViewSelectionToolbar(
                        managed = managed,
                        webView = webView,
                        anchorX = managed.lastTouchOverlayX.takeIf { it > 1f } ?: (webView.width * 0.5f),
                        anchorY = managed.lastTouchOverlayY.takeIf { it > 1f } ?: (webView.height * 0.5f),
                        hasSelection = hasSel,
                        isEditable = isEd
                    )
                }
            }
            // Block Android's broken TYPE_FLOATING ActionMode inside WindowManager overlays
            hitEditable
        }
        webView.evaluateJavascript(WEBVIEW_SELECTION_LONG_PRESS_JS, null)
    }

    private fun showCustomWebViewSelectionToolbar(
        managed: ManagedWindow,
        webView: WebView,
        anchorX: Float,
        anchorY: Float,
        hasSelection: Boolean,
        isEditable: Boolean
    ) {
        val now = System.currentTimeMillis()
        if (now - managed.lastToolbarShownMs < 280L && managed.selectionToolbarView != null) {
            return
        }
        managed.lastToolbarShownMs = now
        managed.dismissSelectionToolbar()

        val overlay = managed.bodyOverlay ?: return
        val d = density
        val hasImage = isEditable && FloatingMiniApps.hasClipboardImageQuick(context)

        val pillRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((6 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
            isFocusable = false
            isFocusableInTouchMode = false
        }

        fun addActionChip(label: String, textColor: Int = Color.WHITE, onTap: () -> Unit) {
            val tv = TextView(context).apply {
                text = label
                textSize = 12f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(textColor)
                gravity = Gravity.CENTER
                isSingleLine = true
                isFocusable = false
                isFocusableInTouchMode = false
                minHeight = (34 * d).toInt()
                setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
                setOnClickListener {
                    managed.dismissSelectionToolbar()
                    onTap()
                }
            }
            pillRow.addView(tv)
        }

        fun addDivider() {
            pillRow.addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    (1 * d).toInt().coerceAtLeast(1),
                    (16 * d).toInt()
                ).apply {
                    marginStart = (1 * d).toInt()
                    marginEnd = (1 * d).toInt()
                }
                setBackgroundColor(Color.argb(90, 148, 163, 184))
            })
        }

        fun runCopyOrCutJs(isCut: Boolean) {
            val cmd = if (isCut) "cut" else "copy"
            val js = """
                (function() {
                    var el = window.__smartDotLastTarget || document.activeElement;
                    var s = '';
                    if (el && typeof el.selectionStart === 'number' && typeof el.selectionEnd === 'number' && el.selectionStart !== el.selectionEnd) {
                        var st = el.selectionStart, en = el.selectionEnd;
                        s = (el.value || '').substring(st, en);
                        if (s && window.SmartDotSelectionBridge) window.SmartDotSelectionBridge.onCopiedText(s);
                        if ('$cmd' === 'cut') {
                            var ok = document.execCommand('cut');
                            if (!ok) {
                                var nextVal = el.value.slice(0, st) + el.value.slice(en);
                                var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                                var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                                if (desc && desc.set) desc.set.call(el, nextVal); else el.value = nextVal;
                                el.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'deleteByCut' }));
                                el.dispatchEvent(new Event('change', { bubbles: true }));
                            }
                        } else {
                            document.execCommand('copy');
                        }
                    } else {
                        s = window.getSelection ? window.getSelection().toString() : '';
                        if (s && window.SmartDotSelectionBridge) window.SmartDotSelectionBridge.onCopiedText(s);
                        document.execCommand('$cmd');
                    }
                    return s || '';
                })();
            """.trimIndent()
            webView.evaluateJavascript(js, null)
            Toast.makeText(context, if (isCut) "Cut" else "Copied", Toast.LENGTH_SHORT).show()
        }

        fun runPasteTextJs() {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = runCatching {
                cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
            }.getOrNull().orEmpty()
            if (clipText.isEmpty()) {
                if (FloatingMiniApps.hasClipboardImageQuick(context)) {
                    val b64 = FloatingMiniApps.readClipboardImageBase64(context)
                    if (!b64.isNullOrEmpty()) {
                        webView.evaluateJavascript(FloatingMiniApps.getBase64ClipboardPasteScript(b64), null)
                        return
                    }
                }
                Toast.makeText(context, "Clipboard empty", Toast.LENGTH_SHORT).show()
                return
            }
            val safeTxt = JSONObject.quote(clipText)
            val js = """
                (function() {
                    var t = $safeTxt;
                    var el = window.__smartDotLastTarget || document.activeElement;
                    if (el && el.closest && !(el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.isContentEditable)) {
                        var inner = el.closest('textarea, input, [contenteditable="true"]');
                        if (inner) el = inner;
                    }
                    if (el && typeof el.focus === 'function') el.focus();
                    var inserted = false;
                    try { inserted = document.execCommand('insertText', false, t); } catch (_) {}
                    if (!inserted && el && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA')) {
                        var s = typeof el.selectionStart === 'number' ? el.selectionStart : el.value.length;
                        var e = typeof el.selectionEnd === 'number' ? el.selectionEnd : el.value.length;
                        var nextVal = el.value.slice(0, s) + t + el.value.slice(e);
                        var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                        var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                        if (desc && desc.set) desc.set.call(el, nextVal); else el.value = nextVal;
                        try { el.setSelectionRange(s + t.length, s + t.length); } catch (_) {}
                    }
                    if (el) {
                        try {
                            el.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertFromPaste', data: t }));
                        } catch (_) {
                            el.dispatchEvent(new Event('input', { bubbles: true }));
                        }
                        el.dispatchEvent(new Event('change', { bubbles: true }));
                    }
                    return inserted ? 'exec' : 'fallback';
                })();
            """.trimIndent()
            webView.evaluateJavascript(js, null)
        }

        if (isEditable && hasSelection) {
            addActionChip("Cut") { runCopyOrCutJs(isCut = true) }
            addDivider()
        }
        if (hasSelection) {
            addActionChip("Copy") { runCopyOrCutJs(isCut = false) }
            addDivider()
        }
        if (isEditable) {
            addActionChip("Paste", textColor = Color.parseColor("#38BDF8")) { runPasteTextJs() }
            addDivider()
        }
        if (hasImage) {
            addActionChip("Paste Image", textColor = Color.parseColor("#34D399")) {
                val b64 = FloatingMiniApps.readClipboardImageBase64(context)
                if (!b64.isNullOrEmpty()) {
                    webView.evaluateJavascript(FloatingMiniApps.getBase64ClipboardPasteScript(b64), null)
                } else {
                    Toast.makeText(context, "No image in clipboard", Toast.LENGTH_SHORT).show()
                }
            }
            addDivider()
        }
        addActionChip("Select All") {
            val js = """
                (function() {
                    var el = window.__smartDotLastTarget || document.activeElement;
                    if (el && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA') && typeof el.select === 'function') {
                        el.focus();
                        el.select();
                    } else {
                        document.execCommand('selectAll');
                    }
                })();
            """.trimIndent()
            webView.evaluateJavascript(js, null)
        }

        val hScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            isFocusableInTouchMode = false
            addView(pillRow)
        }
        val pillContainer = FrameLayout(context).apply {
            tag = "fw_selection_toolbar_${managed.windowId}"
            isFocusable = false
            isFocusableInTouchMode = false
            elevation = 16f * d
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * d
                setColor(Color.parseColor("#0F172A"))
                setStroke((1.2f * d).toInt().coerceAtLeast(1), managed.accentColor)
            }
            addView(hScroll)
        }

        val maxW = (overlay.width - (16 * d).toInt()).coerceAtLeast((180 * d).toInt())
        pillContainer.measure(
            View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(overlay.height.coerceAtLeast(100), View.MeasureSpec.AT_MOST)
        )
        val pillW = pillContainer.measuredWidth.coerceAtMost(maxW)
        val pillH = pillContainer.measuredHeight.coerceAtLeast((40 * d).toInt())
        val marginPx = (8 * d).toInt()
        val leftPx = (anchorX - pillW / 2f).toInt().coerceIn(marginPx, (overlay.width - pillW - marginPx).coerceAtLeast(marginPx))
        val aboveY = (anchorY - pillH - (18 * d).toInt()).toInt()
        val topPx = if (aboveY >= marginPx) {
            aboveY
        } else {
            (anchorY + (24 * d).toInt()).toInt().coerceIn(marginPx, (overlay.height - pillH - (54 * d).toInt()).coerceAtLeast(marginPx))
        }

        pillContainer.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        ).apply {
            leftMargin = leftPx
            topMargin = topPx
        }
        managed.selectionToolbarView = pillContainer
        overlay.addView(pillContainer)
        pillContainer.bringToFront()
        runCatching { webView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
    }

    var onWindowOrderChanged: (() -> Unit)? = null

    private fun updateWindowLayoutIfChanged(managed: ManagedWindow, minDeltaPx: Int = 0): Boolean {
        val lp = managed.layoutParams
        val dx = abs(lp.x - managed.lastAppliedX)
        val dy = abs(lp.y - managed.lastAppliedY)
        val dw = abs(lp.width - managed.lastAppliedWidth)
        val dh = abs(lp.height - managed.lastAppliedHeight)
        if (dx <= minDeltaPx && dy <= minDeltaPx && dw <= minDeltaPx && dh <= minDeltaPx) {
            return false
        }
        managed.lastAppliedX = lp.x
        managed.lastAppliedY = lp.y
        managed.lastAppliedWidth = lp.width
        managed.lastAppliedHeight = lp.height
        runCatching { windowManager.updateViewLayout(managed.rootView, lp) }
        return true
    }

    fun ensureInputFocusFlags(managed: ManagedWindow) {
        val lp = managed.layoutParams
        val updatedFlags = (lp.flags and
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() and
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM.inv()) or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (lp.flags != updatedFlags) {
            lp.flags = updatedFlags
            runCatching { windowManager.updateViewLayout(managed.rootView, lp) }
        }
    }

    fun handleKeyboardVisibilityChanged(managed: ManagedWindow, imeVisible: Boolean) {
        if (imeVisible) {
            if (managed.isMaximized) {
                // Maximized: never mutate WindowManager.LayoutParams (zero jitter/freeze); scroll focused element in WebView.
                findVisibleWebView(managed.contentHost)?.evaluateJavascript(
                    "(function(){try{var el=document.activeElement;if(el&&el!==document.body&&typeof el.scrollIntoView==='function'){el.scrollIntoView({behavior:'smooth',block:'center'});}}catch(e){}})();",
                    null
                )
            } else if (!managed.isKeyboardShifted) {
                managed.preKeyboardY = managed.layoutParams.y
                managed.isKeyboardShifted = true
                val targetY = getSystemBarInsets(managed.rootView).top + (8 * density).toInt()
                if (managed.layoutParams.y != targetY) {
                    managed.layoutParams.y = targetY
                    updateWindowLayoutIfChanged(managed, minDeltaPx = 0)
                }
            }
        } else {
            if (managed.isKeyboardShifted) {
                managed.isKeyboardShifted = false
                if (!managed.isMaximized) {
                    managed.layoutParams.y = managed.preKeyboardY
                    updateWindowLayoutIfChanged(managed, minDeltaPx = 0)
                }
            }
        }
    }

    private fun findVisibleWebView(view: View): WebView? {
        if (view.visibility != View.VISIBLE) return null
        if (view is WebView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findVisibleWebView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    fun getSystemBarInsets(anchor: View? = null): Rect {
        var left = 0
        var top = 0
        var right = 0
        var bottom = 0

        val rootCompat = anchor?.let { ViewCompat.getRootWindowInsets(it) }
        if (rootCompat != null) {
            val nav = rootCompat.getInsets(WindowInsetsCompat.Type.navigationBars())
            val status = rootCompat.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            )
            left = maxOf(nav.left, status.left)
            top = maxOf(nav.top, status.top)
            right = maxOf(nav.right, status.right)
            bottom = maxOf(nav.bottom, status.bottom)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val wmInsets = windowManager.currentWindowMetrics.windowInsets
                val nav = wmInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.navigationBars())
                val status = wmInsets.getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.displayCutout()
                )
                left = maxOf(left, nav.left, status.left)
                top = maxOf(top, nav.top, status.top)
                right = maxOf(right, nav.right, status.right)
                bottom = maxOf(bottom, nav.bottom, status.bottom)
            }
        }
        if (top <= 0) {
            val statusResId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
            if (statusResId > 0) {
                top = runCatching { context.resources.getDimensionPixelSize(statusResId) }.getOrDefault(0)
            }
        }
        if (bottom <= 0) {
            val navResId = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            if (navResId > 0) {
                bottom = runCatching { context.resources.getDimensionPixelSize(navResId) }.getOrDefault(0)
            }
        }
        return Rect(left, top, right, bottom)
    }

    fun toggleMaximize(managed: ManagedWindow) {
        val metrics = context.resources.displayMetrics
        val insets = getSystemBarInsets(managed.rootView)
        val lp = managed.layoutParams
        managed.isKeyboardShifted = false
        if (!managed.isMaximized) {
            managed.savedBounds.x = lp.x
            managed.savedBounds.y = lp.y
            managed.savedBounds.width = lp.width
            managed.savedBounds.height = lp.height
            val statusBarH = insets.top
            val navBarH = insets.bottom
            lp.x = 0
            lp.y = statusBarH
            lp.width = WindowManager.LayoutParams.MATCH_PARENT
            lp.height = (metrics.heightPixels - statusBarH - navBarH).coerceAtLeast(320)
            managed.isMaximized = true
        } else {
            lp.x = managed.savedBounds.x
            lp.y = managed.savedBounds.y
            lp.width = managed.savedBounds.width
            lp.height = managed.savedBounds.height
            managed.isMaximized = false
        }
        updateWindowLayoutIfChanged(managed, minDeltaPx = 0)
        onWindowOrderChanged?.invoke()
    }

    fun toggleFullscreen(managed: ManagedWindow) {
        val metrics = context.resources.displayMetrics
        val insets = getSystemBarInsets(managed.rootView)
        val lp = managed.layoutParams
        managed.isKeyboardShifted = false
        val statusBarH = insets.top
        val navBarH = insets.bottom
        val scrH = (metrics.heightPixels - statusBarH - navBarH).coerceAtLeast(320)
        val alreadyFull = managed.isMaximized &&
            lp.x == 0 &&
            lp.y == statusBarH &&
            lp.width == WindowManager.LayoutParams.MATCH_PARENT &&
            lp.height >= scrH
        if (!alreadyFull) {
            if (!managed.isMaximized) {
                managed.savedBounds.x = lp.x
                managed.savedBounds.y = lp.y
                managed.savedBounds.width = lp.width
                managed.savedBounds.height = lp.height
            }
            lp.x = 0
            lp.y = statusBarH
            lp.width = WindowManager.LayoutParams.MATCH_PARENT
            lp.height = scrH
            managed.isMaximized = true
        } else {
            lp.x = managed.savedBounds.x
            lp.y = managed.savedBounds.y
            lp.width = managed.savedBounds.width
            lp.height = managed.savedBounds.height
            managed.isMaximized = false
        }
        updateWindowLayoutIfChanged(managed, minDeltaPx = 0)
        onWindowOrderChanged?.invoke()
    }

    @SuppressLint("ClickableViewAccessibility")
    @JvmOverloads
    fun minimizeToBubble(
        managed: ManagedWindow,
        dockSide: EdgeDockSide = EdgeDockSide.NONE
    ) {
        if (managed.isMinimized) return
        managed.dismissSelectionToolbar()
        managed.closeMenu()
        managed.isMinimized = true
        managed.edgeDockSide = dockSide
        runCatching { managed.onMinimizeChanged?.invoke(true) }
        // Keep rootView attached as View.GONE so WebView / MediaPlayer audio continues cleanly!
        managed.rootView.visibility = View.GONE

        val metrics = context.resources.displayMetrics
        val screenW = metrics.widthPixels.coerceAtLeast((360 * density).toInt())
        val bubbleSizePx = (52 * density).toInt()
        val halfBubblePx = bubbleSizePx / 2

        val initialBubbleX = when (dockSide) {
            EdgeDockSide.LEFT -> -halfBubblePx
            EdgeDockSide.RIGHT -> screenW - halfBubblePx
            EdgeDockSide.NONE -> managed.layoutParams.x.coerceIn(16, (screenW - bubbleSizePx - 16).coerceAtLeast(16))
        }
        val initialBubbleY = managed.layoutParams.y.coerceAtLeast(80)

        val bubble = FrameLayout(context).apply {
            tag = "fw_bubble_${managed.windowId}"
            contentDescription = "Restore ${managed.title}"
            setLayerType(View.LAYER_TYPE_NONE, null)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#161822"))
                setStroke((2f * density).toInt().coerceAtLeast(2), managed.accentColor)
            }
            elevation = 12f * density
        }
        val icon = ImageView(context).apply {
            val pad = (12 * density).toInt()
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setPadding(pad, pad, pad, pad)
            setImageResource(managed.iconRes)
            setColorFilter(managed.accentColor, PorterDuff.Mode.SRC_IN)
            contentDescription = "Restore ${managed.title}"
        }
        bubble.addView(icon)

        var bubbleFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (dockSide != EdgeDockSide.NONE) {
            bubbleFlags = bubbleFlags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }

        val bParams = WindowManager.LayoutParams(
            bubbleSizePx,
            bubbleSizePx,
            initialBubbleX,
            initialBubbleY,
            overlayWindowType(),
            bubbleFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        bubble.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var rawX0 = 0f
            private var rawY0 = 0f
            private var moved = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = bParams.x
                        startY = bParams.y
                        rawX0 = event.rawX
                        rawY0 = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - rawX0
                        val dy = event.rawY - rawY0
                        if (kotlin.math.hypot(dx.toDouble(), dy.toDouble()) >= 15.0) {
                            moved = true
                        }
                        if (moved) {
                            val scrW = context.resources.displayMetrics.widthPixels
                            val scrH = context.resources.displayMetrics.heightPixels
                            val minX = if (managed.edgeDockSide != EdgeDockSide.NONE) -halfBubblePx else 0
                            val maxX = if (managed.edgeDockSide != EdgeDockSide.NONE) {
                                scrW - halfBubblePx
                            } else {
                                (scrW - bubbleSizePx).coerceAtLeast(0)
                            }
                            bParams.x = (startX + dx.toInt()).coerceIn(minX, maxX)
                            bParams.y = (startY + dy.toInt()).coerceIn(0, (scrH - bubbleSizePx).coerceAtLeast(0))
                            runCatching { windowManager.updateViewLayout(bubble, bParams) }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            restoreFromBubble(managed)
                        }
                        return true
                    }
                }
                return false
            }
        })

        managed.bubbleView = bubble
        managed.bubbleParams = bParams
        if (!isShieldHidden) {
            runCatching { windowManager.addView(bubble, bParams) }
        } else {
            bubble.visibility = View.GONE
            managed.isRemovedForShield = true
        }
    }

    fun restoreFromBubble(managed: ManagedWindow) {
        managed.bubbleView?.let { bubble ->
            runCatching { windowManager.removeView(bubble) }
        }
        managed.bubbleView = null
        managed.bubbleParams = null
        val wasEdgeDocked = managed.edgeDockSide != EdgeDockSide.NONE
        managed.edgeDockSide = EdgeDockSide.NONE
        managed.isMinimized = false
        runCatching { managed.onMinimizeChanged?.invoke(false) }
        if (wasEdgeDocked) {
            val scrW = context.resources.displayMetrics.widthPixels
            if (!managed.isMaximized && managed.layoutParams.width > 0) {
                val maxX = (scrW - managed.layoutParams.width - 8).coerceAtLeast(8)
                managed.layoutParams.x = managed.layoutParams.x.coerceIn((12 * density).toInt(), maxX)
                managed.savedBounds.x = managed.layoutParams.x
            } else if (managed.isMaximized) {
                managed.layoutParams.x = 0
            }
            runCatching { windowManager.updateViewLayout(managed.rootView, managed.layoutParams) }
        }
        managed.rootView.visibility = View.VISIBLE
        bringToFront(managed)
        managed.rootView.requestFocus()
    }

    fun bringToFront(managed: ManagedWindow) {
        if (!activeWindows.containsKey(managed.windowId)) return
        if (activeWindows.size > 1) {
            runCatching {
                windowManager.removeView(managed.rootView)
                windowManager.addView(managed.rootView, managed.layoutParams)
            }
        }
        activeWindows.remove(managed.windowId)
        activeWindows[managed.windowId] = managed
        onWindowOrderChanged?.invoke()
    }

    fun closeWindow(windowId: String) {
        val managed = activeWindows.remove(windowId) ?: return
        managed.dismissSelectionToolbar()
        managed.bubbleView?.let { bubble ->
            runCatching { windowManager.removeView(bubble) }
        }
        managed.bubbleView = null
        managed.bubbleParams = null
        runCatching { windowManager.removeView(managed.rootView) }
        runCatching { managed.onCloseCleanup?.invoke() }
        managed.onCloseCleanup = null
        destroyChildWebViews(managed.rootView)
    }

    fun closeAllWindows() {
        val keys = activeWindows.keys.toList()
        keys.forEach { closeWindow(it) }
    }

    fun setShieldHidden(hidden: Boolean) {
        isShieldHidden = hidden
        activeWindows.values.forEach { managed ->
            if (hidden) {
                if (!managed.isRemovedForShield) {
                    managed.rootView.visibility = View.GONE
                    runCatching { windowManager.removeView(managed.rootView) }
                    managed.bubbleView?.let { bubble ->
                        bubble.visibility = View.GONE
                        runCatching { windowManager.removeView(bubble) }
                    }
                    managed.isRemovedForShield = true
                }
            } else {
                if (managed.isRemovedForShield) {
                    managed.rootView.setLayerType(View.LAYER_TYPE_NONE, null)
                    runCatching { windowManager.addView(managed.rootView, managed.layoutParams) }
                    val bParams = managed.bubbleParams
                    val bubble = managed.bubbleView
                    if (bubble != null && bParams != null) {
                        bubble.setLayerType(View.LAYER_TYPE_NONE, null)
                        runCatching { windowManager.addView(bubble, bParams) }
                    }
                    managed.isRemovedForShield = false
                }
                managed.rootView.visibility = if (managed.isMinimized) View.GONE else View.VISIBLE
                managed.bubbleView?.visibility = if (managed.isMinimized) View.VISIBLE else View.GONE
            }
        }
        if (!hidden) {
            onWindowOrderChanged?.invoke()
        }
    }

    private fun destroyChildWebViews(view: View) {
        if (view is WebView) {
            runCatching {
                view.stopLoading()
                view.destroy()
            }
            return
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                destroyChildWebViews(view.getChildAt(i))
            }
        }
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun isColorLight(color: Int): Boolean {
        val luminance = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0
        return luminance > 0.65
    }

    companion object {
        private const val TAG = "FloatingWindowManager"

        val WEBVIEW_SELECTION_LONG_PRESS_JS: String = """
            (function() {
                if (window.__smartDotSelToolbarInstalled) return;
                window.__smartDotSelToolbarInstalled = true;
                function resolveEditable(el) {
                    if (!el) return null;
                    if (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT' || el.isContentEditable) return el;
                    if (el.closest) {
                        var hit = el.closest('textarea, input, [contenteditable="true"]');
                        if (hit) return hit;
                    }
                    return null;
                }
                function getSelectedText(el) {
                    try {
                        if (el && typeof el.selectionStart === 'number' && typeof el.selectionEnd === 'number' && el.selectionStart !== el.selectionEnd) {
                            return (el.value || '').substring(el.selectionStart, el.selectionEnd);
                        }
                        return window.getSelection ? window.getSelection().toString() : '';
                    } catch (_) {
                        return '';
                    }
                }
                document.addEventListener('pointerdown', function(e) {
                    var ed = resolveEditable(e.target);
                    if (ed) window.__smartDotLastTarget = ed;
                    if (window.SmartDotSelectionBridge && window.SmartDotSelectionBridge.onPointerDownDismiss) {
                        window.SmartDotSelectionBridge.onPointerDownDismiss();
                    }
                }, true);
                document.addEventListener('contextmenu', function(e) {
                    try {
                        var rawTarget = e.target;
                        var editable = resolveEditable(rawTarget) || resolveEditable(document.activeElement);
                        var selText = getSelectedText(editable || rawTarget);
                        var hasSelection = !!(selText && selText.trim().length > 0);
                        var isEditable = !!editable;
                        if (!isEditable && !hasSelection) return;
                        if (editable) window.__smartDotLastTarget = editable;
                        e.preventDefault();
                        e.stopPropagation();
                        var rect = (rawTarget && rawTarget.getBoundingClientRect) ? rawTarget.getBoundingClientRect() : null;
                        var cx = (typeof e.clientX === 'number' && e.clientX > 0) ? e.clientX : (rect ? rect.left + rect.width / 2 : 120);
                        var cy = (typeof e.clientY === 'number' && e.clientY > 0) ? e.clientY : (rect ? rect.top : 120);
                        if (window.SmartDotSelectionBridge && window.SmartDotSelectionBridge.onInputLongPressed) {
                            window.SmartDotSelectionBridge.onInputLongPressed(cx, cy, hasSelection, isEditable);
                        }
                    } catch (_) {}
                }, true);
            })();
        """.trimIndent()
    }
}
