package com.example

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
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
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.WeakHashMap
import kotlin.math.abs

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
        internal var ownerWindowManager: WindowManager? = null,
        internal var bubbleOwnerWindowManager: WindowManager? = null,
        internal var lastAppliedX: Int = layoutParams.x,
        internal var lastAppliedY: Int = layoutParams.y,
        internal var lastAppliedWidth: Int = layoutParams.width,
        internal var lastAppliedHeight: Int = layoutParams.height,
        internal var isKeyboardShifted: Boolean = false,
        internal var preKeyboardY: Int = layoutParams.y,
        internal var isImeVisible: Boolean = false,
        internal var cachedImeBottomPx: Int = 0
    ) {
        private val density = rootView.resources.displayMetrics.density.coerceAtLeast(1f)

        fun updateTitle(newTitle: String) {
            title = newTitle
            titleView.text = newTitle
        }

        fun toggleMenu() {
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
        val usableH = getUsableAppHeightPx(null).coerceAtLeast(240)

        val defaultW = (310 * density).toInt().coerceIn((220 * density).toInt(), (screenW * 0.92f).toInt())
        val defaultH = (430 * density).toInt().coerceIn(
            minOf((240 * density).toInt(), usableH),
            minOf((usableH * 0.85f).toInt().coerceAtLeast(minOf((240 * density).toInt(), usableH)), usableH)
        )
        val cascadeOffset = ((activeWindows.size % 6) * 24 * density).toInt()
        val initialX = (((screenW - defaultW) / 2) + cascadeOffset).coerceIn(8, (screenW - defaultW - 8).coerceAtLeast(8))
        // Without FLAG_LAYOUT_IN_SCREEN, y = 0 already starts immediately below the top status bar.
        val maxInitialY = (usableH - defaultH).coerceAtLeast(0)
        val initialY = (((usableH - defaultH) / 3) + cascadeOffset).coerceIn(0, maxInitialY)

        @Suppress("UNUSED_VARIABLE")
        val unusedFocusArg = requiresTextInput
        // Strictly omit FLAG_LAYOUT_IN_SCREEN, FLAG_LAYOUT_NO_LIMITS, and FLAG_FULLSCREEN so
        // system navigation bars always remain visible and the window sits strictly between
        // the status bar and bottom navigation bar.
        val lpFlags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED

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
            @Suppress("DEPRECATION")
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            applyOverlaySystemBarFlags(this)
            setTitle("SmartDotWindow_$windowId")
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
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            bottomSwipeThresholdPx = 35f * density
            minClickSlopPx = 12f * density
            bottomEdgeZoneHeightPx = 24f * density
            excludedRightCornerPx = 36f * density
            onBeforeTouchDispatch = { ev ->
                if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE || ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    outsideMenuDismissHandler?.invoke(ev)
                }
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    managedRef?.let { ensureInputFocusFlags(it) }
                }
            }
            onBottomSwipeUpClose = {
                closeWindow(windowId)
            }
            onBottomSwipeDownMaximize = {
                managedRef?.let { toggleMaximize(it) }
            }
            onSideEdgeSwipeMinimize = { isLeftEdge ->
                managedRef?.let { m ->
                    minimizeToBubble(m, if (isLeftEdge) EdgeDockSide.LEFT else EdgeDockSide.RIGHT)
                }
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
                    if (m.menuDrawer.visibility == View.VISIBLE) {
                        m.closeMenu()
                    } else if (m.onBackPressed?.invoke() != true) {
                        closeWindow(m.windowId)
                    }
                    true
                } else {
                    false
                }
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16f * density
                setColor(Color.parseColor("#161822"))
            }
            elevation = 14f * density
        }

        // 1. Sleek Top Title Bar: [☰] [Icon] [Title]   [_] [□] [✕]
        val headerHeightPx = (32 * density).toInt()
        val titleBar = LinearLayout(context).apply {
            tag = "fw_title_bar_$windowId"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                headerHeightPx
            )
            setPadding((4 * density).toInt(), 0, (4 * density).toInt(), 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                val r = 15f * density
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setColor(accentColor)
            }
        }

        val headerTextColor = if (isColorLight(accentColor)) Color.parseColor("#0F172A") else Color.WHITE

        val btnMenu = TextView(context).apply {
            tag = "fw_btn_menu_$windowId"
            text = "☰"
            textSize = 14.5f
            gravity = Gravity.CENTER
            setTextColor(headerTextColor)
            contentDescription = "Menu $title"
            layoutParams = LinearLayout.LayoutParams((30 * density).toInt(), (30 * density).toInt()).apply {
                marginEnd = (2 * density).toInt()
            }
        }

        val iconView = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((14 * density).toInt(), (14 * density).toInt()).apply {
                marginEnd = (5 * density).toInt()
            }
            setImageResource(iconRes)
            setColorFilter(headerTextColor, PorterDuff.Mode.SRC_IN)
            contentDescription = null
        }

        val titleView = TextView(context).apply {
            tag = "fw_title_text_$windowId"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            text = title
            textSize = 12.5f
            setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            setTextColor(headerTextColor)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        fun createChromeBtn(symbol: String, btnTag: String, desc: String): ImageButton {
            val sizePx = (28 * density).toInt()
            return ImageButton(context).apply {
                tag = btnTag
                contentDescription = desc
                layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
                setBackgroundColor(Color.TRANSPARENT)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding((5 * density).toInt(), (5 * density).toInt(), (5 * density).toInt(), (5 * density).toInt())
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

        val btnMinimize = createChromeBtn("min", "fw_btn_minimize_$windowId", "Minimize $title")
        val btnMaximize = createChromeBtn("max", "fw_btn_maximize_$windowId", "Maximize or restore $title")
        val btnClose = createChromeBtn("close", "fw_btn_close_$windowId", "Close $title")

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

        val bottomHandleHeightPx = (24 * density).toInt().coerceAtLeast(1)
        val contentHost = FrameLayout(context).apply {
            tag = "fw_content_$windowId"
            setBackgroundColor(Color.parseColor("#161822"))
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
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
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                bottomHandleHeightPx,
                Gravity.BOTTOM
            )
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
            titleAccessoryContainer = titleAccessoryContainer
        )
        managedRef = managed

        var lastImeVisible = false
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime()) || imeBottom > 0
            applySystemBarVisibility(v)
            managed.isImeVisible = imeVisible
            // Handle keyboard clearance purely inside the content container padding when
            // WindowManager leaves any remaining overlap between the window frame and the IME.
            // NEVER call windowManager.updateViewLayout(...) from inset callbacks to avoid jitter loops.
            val appliedPad = applyInternalImePadding(
                managed = managed,
                imeVisible = imeVisible,
                imeBottom = imeBottom,
                navBottom = navBottom
            )
            if (imeVisible != lastImeVisible) {
                lastImeVisible = imeVisible
                if (imeVisible) {
                    root.post {
                        if (hasWindow(windowId) && managed.isImeVisible) {
                            scrollActiveWebInputIntoView(managed)
                        }
                    }
                }
            }
            if (appliedPad > 0) {
                WindowInsetsCompat.Builder(insets)
                    .setInsets(WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.NONE)
                    .build()
            } else {
                insets
            }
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
        innerView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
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

        // Title Bar Drag-to-Move (snaps cleanly to edge bubble on edge drag or quick horizontal flick)
        titleBar.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var downRawX = 0f
            private var downRawY = 0f
            private var lastUnclampedX = 0
            private var moved = false
            private var velocityTracker: VelocityTracker? = null
            private var rawCopyEvent: MotionEvent? = null

            private fun trackRaw(event: MotionEvent) {
                val vt = velocityTracker ?: VelocityTracker.obtain().also { velocityTracker = it }
                rawCopyEvent?.recycle()
                val copy = MotionEvent.obtain(event)
                copy.setLocation(event.rawX, event.rawY)
                vt.addMovement(copy)
                rawCopyEvent = copy
            }

            private fun clearTracker() {
                rawCopyEvent?.recycle()
                rawCopyEvent = null
                velocityTracker?.recycle()
                velocityTracker = null
            }

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        startX = lp.x
                        startY = lp.y
                        lastUnclampedX = lp.x
                        downRawX = event.rawX
                        downRawY = event.rawY
                        moved = false
                        clearTracker()
                        trackRaw(event)
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (managed.isMaximized) return true
                        trackRaw(event)
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (abs(dx) > 6 * density || abs(dy) > 6 * density) {
                            moved = true
                        }
                        val metrics = context.resources.displayMetrics
                        val insets = getSystemBarInsets(managed.rootView)
                        val usableH = getUsableAppHeightPx(managed.rootView)
                        val minX = insets.left
                        val minY = 0
                        val maxX = (metrics.widthPixels - insets.right - lp.width).coerceAtLeast(minX)
                        val maxY = (usableH - lp.height).coerceAtLeast(minY)
                        val unclampedX = startX + dx.toInt()
                        lastUnclampedX = unclampedX
                        val edgeOverhangPx = (28 * density).toInt()
                        lp.x = unclampedX.coerceIn(minX - edgeOverhangPx, maxX + edgeOverhangPx)
                        lp.y = (startY + dy.toInt()).coerceIn(minY, maxY)
                        managed.savedBounds.x = lp.x.coerceIn(minX, maxX)
                        managed.savedBounds.y = lp.y
                        updateWindowLayoutIfChanged(managed, minDeltaPx = 0)
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        trackRaw(event)
                        var vx = 0f
                        velocityTracker?.let { vt ->
                            vt.computeCurrentVelocity(1000)
                            vx = vt.xVelocity
                        }
                        val dx = event.rawX - downRawX
                        clearTracker()

                        if (moved && !managed.isMaximized) {
                            val metrics = context.resources.displayMetrics
                            val screenW = metrics.widthPixels
                            val insets = getSystemBarInsets(managed.rootView)
                            val edgeThresholdPx = (14 * density).toInt()
                            val flickVelThreshold = 520f * density
                            val flickMinDx = 36f * density
                            val minVisibleX = insets.left + (12 * density).toInt()
                            val maxVisibleX = (screenW - insets.right - lp.width - (12 * density).toInt()).coerceAtLeast(minVisibleX)

                            val minimizeLeft = lastUnclampedX <= insets.left + edgeThresholdPx ||
                                lp.x <= insets.left + edgeThresholdPx ||
                                (dx < -flickMinDx && vx <= -flickVelThreshold)
                            val minimizeRight = lastUnclampedX + lp.width >= screenW - insets.right - edgeThresholdPx ||
                                lp.x + lp.width >= screenW - insets.right - edgeThresholdPx ||
                                (dx > flickMinDx && vx >= flickVelThreshold)

                            when {
                                minimizeLeft -> {
                                    managed.savedBounds.x = minVisibleX
                                    lp.x = minVisibleX
                                    minimizeToBubble(managed, EdgeDockSide.LEFT)
                                }
                                minimizeRight -> {
                                    managed.savedBounds.x = maxVisibleX
                                    lp.x = maxVisibleX
                                    minimizeToBubble(managed, EdgeDockSide.RIGHT)
                                }
                                else -> {
                                    // Snap cleanly back inside safe screen bounds if partially overhung
                                    val safeX = lp.x.coerceIn(insets.left, (screenW - insets.right - lp.width).coerceAtLeast(insets.left))
                                    if (safeX != lp.x) {
                                        lp.x = safeX
                                        managed.savedBounds.x = safeX
                                        updateWindowLayoutIfChanged(managed, minDeltaPx = 0)
                                    }
                                    if (managed.isImeVisible) {
                                        val dragRootInsets = ViewCompat.getRootWindowInsets(managed.rootView)
                                        val dragImeBottom = dragRootInsets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
                                        applyInternalImePadding(
                                            managed = managed,
                                            imeVisible = true,
                                            imeBottom = dragImeBottom,
                                            navBottom = insets.bottom
                                        )
                                    }
                                }
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        clearTracker()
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
                        val usableH = getUsableAppHeightPx(managed.rootView)
                        val minW = (210 * density).toInt()
                        val minH = (220 * density).toInt()
                        val maxW = (metrics.widthPixels - insets.right - lp.x - 8).coerceAtLeast(minW)
                        val maxH = (usableH - lp.y).coerceAtLeast(minH)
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
            root.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            val actualWm = SmartDotAccessibilityService.addViewOnTopWithFallback(
                fallbackWindowManager = windowManager,
                view = root,
                params = lp
            )
            managed.ownerWindowManager = actualWm
            root.requestFocus()
            activeWindows[windowId] = managed
            onWindowOrderChanged?.invoke()
            managed
        } catch (e: Exception) {
            Log.e(TAG, "Failed adding floating mini-app window $windowId", e)
            runCatching { cleanup?.invoke() }
            null
        }
    }

    var onWindowOrderChanged: (() -> Unit)? = null

    private fun resolveOwnerWm(managed: ManagedWindow): WindowManager =
        managed.ownerWindowManager ?: windowManager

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
        runCatching { resolveOwnerWm(managed).updateViewLayout(managed.rootView, lp) }
        return true
    }

    @Suppress("DEPRECATION")
    private fun applySystemBarVisibility(view: View?) {
        view ?: return
        val forbiddenFlags = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_FULLSCREEN
        val cleaned = view.systemUiVisibility and forbiddenFlags.inv()
        if (view.systemUiVisibility != cleaned) {
            view.systemUiVisibility = cleaned
        }
    }

    private fun applyOverlaySystemBarFlags(lp: WindowManager.LayoutParams, anchorView: View? = null) {
        lp.flags = (lp.flags and
            WindowManager.LayoutParams.FLAG_FULLSCREEN.inv() and
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN.inv() and
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS.inv()) or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        @Suppress("DEPRECATION")
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lp.fitInsetsTypes = WindowInsets.Type.statusBars() or
                WindowInsets.Type.navigationBars() or
                WindowInsets.Type.ime()
        }
        applySystemBarVisibility(anchorView)
    }

    private fun getFullScreenHeightPx(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wmH = runCatching { windowManager.currentWindowMetrics.bounds.height() }.getOrDefault(0)
            if (wmH > 0) return wmH
        }
        return context.resources.displayMetrics.heightPixels.coerceAtLeast(320)
    }

    /**
     * Exact usable app height strictly between the top status bar and bottom 3-button
     * navigation bar. Without FLAG_LAYOUT_IN_SCREEN, WindowManager places y = 0 right
     * below the status bar, so maximized height must equal this usable height to stop
     * cleanly above the bottom navigation bar.
     */
    internal fun getUsableAppHeightPx(anchor: View? = null): Int {
        val fallbackInsets = getSystemBarInsets(anchor)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wmMetrics = runCatching { windowManager.currentWindowMetrics }.getOrNull()
            if (wmMetrics != null) {
                val boundsH = wmMetrics.bounds.height()
                val sysBars = wmMetrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.statusBars() or
                        WindowInsets.Type.navigationBars() or
                        WindowInsets.Type.displayCutout()
                )
                val statusTop = maxOf(sysBars.top, fallbackInsets.top)
                val navBottom = maxOf(sysBars.bottom, fallbackInsets.bottom)
                val usable = boundsH - statusTop - navBottom
                if (usable > 0) return usable.coerceAtLeast(320)
            }
        }
        val dmH = context.resources.displayMetrics.heightPixels.coerceAtLeast(320)
        return (dmH - fallbackInsets.top - fallbackInsets.bottom).coerceAtLeast(320)
    }

    private fun applyInternalImePadding(
        managed: ManagedWindow,
        imeVisible: Boolean,
        imeBottom: Int,
        @Suppress("UNUSED_PARAMETER") navBottom: Int
    ): Int {
        if (imeVisible && imeBottom > 0) {
            managed.cachedImeBottomPx = imeBottom
        }
        // In Android's WindowInsets dispatch, Type.ime().bottom is already relative to this
        // window's bottom edge. When WindowManager already shrinks the window via
        // SOFT_INPUT_ADJUST_RESIZE + fitInsetsTypes(statusBars | navigationBars | ime),
        // imeBottom is 0 (zero double-padding). If an OEM ROM leaves any overlap between the
        // window frame and the IME, pad contentHost by that exact remaining overlap without
        // subtracting navBottom or bottomHandleHeightPx again.
        val targetBottomPad = if (imeVisible && imeBottom > 0) {
            imeBottom.coerceAtLeast(0)
        } else {
            0
        }
        if (managed.rootView.paddingBottom != 0) {
            managed.rootView.setPadding(
                managed.rootView.paddingLeft,
                managed.rootView.paddingTop,
                managed.rootView.paddingRight,
                0
            )
        }
        val host = managed.contentHost
        if (host.paddingBottom != targetBottomPad) {
            host.setPadding(host.paddingLeft, host.paddingTop, host.paddingRight, targetBottomPad)
        }
        return targetBottomPad
    }

    private fun scrollActiveWebInputIntoView(managed: ManagedWindow) {
        findVisibleWebView(managed.contentHost)?.evaluateJavascript(
            "(function(){try{var el=document.activeElement;if(el&&el!==document.body&&typeof el.scrollIntoView==='function'){el.scrollIntoView({behavior:'smooth',block:'center'});}}catch(e){}})();",
            null
        )
    }

    internal fun computeAvailableVisibleFrameHeightPx(
        managed: ManagedWindow,
        imeVisible: Boolean,
        imeBottomOverride: Int? = null,
        navBottomOverride: Int? = null
    ): Int {
        val sysInsets = getSystemBarInsets(managed.rootView)
        val statusBarH = sysInsets.top
        val navBarH = maxOf(sysInsets.bottom, navBottomOverride ?: 0)
        val rootInsets = ViewCompat.getRootWindowInsets(managed.rootView)
        val imeBottom = imeBottomOverride ?: rootInsets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        val screenH = getFullScreenHeightPx()

        var safeBottom = screenH - navBarH
        if (imeVisible && imeBottom > 0) {
            safeBottom = minOf(safeBottom, screenH - imeBottom)
        }
        val visibleFrame = Rect()
        managed.rootView.getWindowVisibleDisplayFrame(visibleFrame)
        if (visibleFrame.bottom > statusBarH && visibleFrame.bottom < screenH) {
            safeBottom = minOf(safeBottom, visibleFrame.bottom)
        }
        val minHeight = if (imeVisible) 180 else 320
        return (safeBottom - statusBarH).coerceAtLeast(minHeight)
    }

    fun ensureInputFocusFlags(managed: ManagedWindow) {
        val lp = managed.layoutParams
        val prevFlags = lp.flags
        val prevSoftInput = lp.softInputMode
        val prevFitTypes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) lp.fitInsetsTypes else 0
        lp.flags = lp.flags and
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() and
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM.inv()
        applyOverlaySystemBarFlags(lp, managed.rootView)
        val fitChanged = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && lp.fitInsetsTypes != prevFitTypes
        if (lp.flags != prevFlags || lp.softInputMode != prevSoftInput || fitChanged) {
            runCatching { resolveOwnerWm(managed).updateViewLayout(managed.rootView, lp) }
        }
    }

    fun handleKeyboardVisibilityChanged(managed: ManagedWindow, imeVisible: Boolean) {
        // ZERO WindowManager.updateViewLayout() calls during keyboard open/close!
        // Window bounds stay 100% locked between status bar and navigation bar;
        // internal contentHost bottom padding keeps inputs visible above the keyboard.
        managed.isImeVisible = imeVisible
        managed.isKeyboardShifted = false
        val rootInsets = ViewCompat.getRootWindowInsets(managed.rootView)
        val imeBottom = rootInsets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        val navBottom = rootInsets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        applyInternalImePadding(
            managed = managed,
            imeVisible = imeVisible,
            imeBottom = imeBottom,
            navBottom = navBottom
        )
        if (imeVisible) {
            scrollActiveWebInputIntoView(managed)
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
        val insets = getSystemBarInsets(managed.rootView)
        val usableH = getUsableAppHeightPx(managed.rootView)
        val lp = managed.layoutParams
        managed.isKeyboardShifted = false
        if (!managed.isMaximized) {
            managed.savedBounds.x = lp.x
            managed.savedBounds.y = lp.y
            managed.savedBounds.width = lp.width
            managed.savedBounds.height = lp.height
            // FLAG_LAYOUT_IN_SCREEN is omitted, so y = 0 already sits flush below the top status bar.
            lp.x = 0
            lp.y = 0
            lp.width = WindowManager.LayoutParams.MATCH_PARENT
            lp.height = usableH
            managed.isMaximized = true
        } else {
            lp.x = managed.savedBounds.x
            lp.y = managed.savedBounds.y
            lp.width = managed.savedBounds.width
            lp.height = managed.savedBounds.height
            managed.isMaximized = false
            if (managed.rootView.paddingBottom != 0) {
                managed.rootView.setPadding(
                    managed.rootView.paddingLeft,
                    managed.rootView.paddingTop,
                    managed.rootView.paddingRight,
                    0
                )
            }
        }
        applyOverlaySystemBarFlags(lp, managed.rootView)
        updateWindowLayoutIfChanged(managed, minDeltaPx = 0)
        val maxRootInsets = ViewCompat.getRootWindowInsets(managed.rootView)
        val maxImeBottom = maxRootInsets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        applyInternalImePadding(
            managed = managed,
            imeVisible = managed.isImeVisible,
            imeBottom = maxImeBottom,
            navBottom = insets.bottom
        )
        onWindowOrderChanged?.invoke()
    }

    fun toggleFullscreen(managed: ManagedWindow) {
        val insets = getSystemBarInsets(managed.rootView)
        val usableH = getUsableAppHeightPx(managed.rootView)
        val lp = managed.layoutParams
        managed.isKeyboardShifted = false
        val alreadyFull = managed.isMaximized &&
            lp.x == 0 &&
            lp.y == 0 &&
            lp.width == WindowManager.LayoutParams.MATCH_PARENT &&
            lp.height >= usableH
        if (!alreadyFull) {
            if (!managed.isMaximized) {
                managed.savedBounds.x = lp.x
                managed.savedBounds.y = lp.y
                managed.savedBounds.width = lp.width
                managed.savedBounds.height = lp.height
            }
            // FLAG_LAYOUT_IN_SCREEN is omitted, so y = 0 already sits flush below the top status bar.
            lp.x = 0
            lp.y = 0
            lp.width = WindowManager.LayoutParams.MATCH_PARENT
            lp.height = usableH
            managed.isMaximized = true
        } else {
            lp.x = managed.savedBounds.x
            lp.y = managed.savedBounds.y
            lp.width = managed.savedBounds.width
            lp.height = managed.savedBounds.height
            managed.isMaximized = false
            if (managed.rootView.paddingBottom != 0) {
                managed.rootView.setPadding(
                    managed.rootView.paddingLeft,
                    managed.rootView.paddingTop,
                    managed.rootView.paddingRight,
                    0
                )
            }
        }
        applyOverlaySystemBarFlags(lp, managed.rootView)
        updateWindowLayoutIfChanged(managed, minDeltaPx = 0)
        val fullRootInsets = ViewCompat.getRootWindowInsets(managed.rootView)
        val fullImeBottom = fullRootInsets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
        applyInternalImePadding(
            managed = managed,
            imeVisible = managed.isImeVisible,
            imeBottom = fullImeBottom,
            navBottom = insets.bottom
        )
        onWindowOrderChanged?.invoke()
    }

    @SuppressLint("ClickableViewAccessibility")
    @JvmOverloads
    fun minimizeToBubble(
        managed: ManagedWindow,
        dockSide: EdgeDockSide = EdgeDockSide.NONE
    ) {
        if (managed.isMinimized) return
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
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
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
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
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
            setTitle("SmartDotBubble_${managed.windowId}")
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
                            runCatching {
                                (managed.bubbleOwnerWindowManager ?: resolveOwnerWm(managed))
                                    .updateViewLayout(bubble, bParams)
                            }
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
            runCatching {
                managed.bubbleOwnerWindowManager = SmartDotAccessibilityService.addViewOnTopWithFallback(
                    fallbackWindowManager = windowManager,
                    view = bubble,
                    params = bParams
                )
            }
        } else {
            bubble.visibility = View.GONE
            managed.isRemovedForShield = true
        }
    }

    fun restoreFromBubble(managed: ManagedWindow) {
        managed.bubbleView?.let { bubble ->
            val bWm = managed.bubbleOwnerWindowManager ?: resolveOwnerWm(managed)
            runCatching { bWm.removeView(bubble) }
        }
        managed.bubbleView = null
        managed.bubbleParams = null
        managed.bubbleOwnerWindowManager = null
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
            applyOverlaySystemBarFlags(managed.layoutParams, managed.rootView)
            runCatching { resolveOwnerWm(managed).updateViewLayout(managed.rootView, managed.layoutParams) }
        }
        managed.rootView.visibility = View.VISIBLE
        bringToFront(managed)
        managed.rootView.requestFocus()
    }

    fun bringToFront(managed: ManagedWindow) {
        if (!activeWindows.containsKey(managed.windowId)) return
        val (targetWm, targetType) = SmartDotAccessibilityService.resolveTopOverlayTarget(windowManager)
        val currentOwner = resolveOwnerWm(managed)
        if (activeWindows.size > 1 || currentOwner !== targetWm || managed.layoutParams.type != targetType) {
            runCatching {
                currentOwner.removeView(managed.rootView)
                managed.ownerWindowManager = SmartDotAccessibilityService.addViewOnTopWithFallback(
                    fallbackWindowManager = windowManager,
                    view = managed.rootView,
                    params = managed.layoutParams
                )
            }
        }
        activeWindows.remove(managed.windowId)
        activeWindows[managed.windowId] = managed
        onWindowOrderChanged?.invoke()
    }

    fun closeWindow(windowId: String) {
        val managed = activeWindows.remove(windowId) ?: return
        managed.bubbleView?.let { bubble ->
            val bWm = managed.bubbleOwnerWindowManager ?: resolveOwnerWm(managed)
            runCatching { bWm.removeView(bubble) }
        }
        managed.bubbleView = null
        managed.bubbleParams = null
        managed.bubbleOwnerWindowManager = null
        runCatching { resolveOwnerWm(managed).removeView(managed.rootView) }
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
                    runCatching { resolveOwnerWm(managed).removeView(managed.rootView) }
                    managed.bubbleView?.let { bubble ->
                        bubble.visibility = View.GONE
                        val bWm = managed.bubbleOwnerWindowManager ?: resolveOwnerWm(managed)
                        runCatching { bWm.removeView(bubble) }
                    }
                    managed.isRemovedForShield = true
                }
            } else {
                if (managed.isRemovedForShield) {
                    managed.rootView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    runCatching {
                        managed.ownerWindowManager = SmartDotAccessibilityService.addViewOnTopWithFallback(
                            fallbackWindowManager = windowManager,
                            view = managed.rootView,
                            params = managed.layoutParams
                        )
                    }
                    val bParams = managed.bubbleParams
                    val bubble = managed.bubbleView
                    if (bubble != null && bParams != null) {
                        bubble.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                        runCatching {
                            managed.bubbleOwnerWindowManager = SmartDotAccessibilityService.addViewOnTopWithFallback(
                                fallbackWindowManager = windowManager,
                                view = bubble,
                                params = bParams
                            )
                        }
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
        return SmartDotAccessibilityService.resolveTopOverlayTarget(windowManager).second
    }

    private fun isColorLight(color: Int): Boolean {
        val luminance = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0
        return luminance > 0.65
    }

    companion object {
        private const val TAG = "FloatingWindowManager"
    }
}
