package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.view.ActionMode
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1080dp-h2400dp-mdpi")
class SmartDotSeventeenUpgradesTest {

    private lateinit var appContext: Application
    private lateinit var testScope: CoroutineScope

    @Before
    fun setup() {
        appContext = ApplicationProvider.getApplicationContext()
        testScope = CoroutineScope(Dispatchers.Main + Job())
        appContext.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        appContext.getSharedPreferences("smart_dot_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After
    fun tearDown() {
        testScope.cancel()
    }

    @Test
    fun `Fix 1 - Invisible 16dp bottom-edge swipe down maximizes and swipe up closes floating windows without blocking resize corner`() {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val fwm = FloatingWindowManager(appContext, wm)
        try {
            val win = FloatingMiniApps.openFloatingNotes(appContext, fwm, testScope, Color.CYAN)!!
            assertTrue(win.rootView is BottomEdgeSwipeLinearLayout)
            val root = win.rootView as BottomEdgeSwipeLinearLayout
            val w = win.layoutParams.width.coerceAtLeast(300)
            val h = win.layoutParams.height.coerceAtLeast(380)
            root.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, w, h)

            // 1) Swipe started inside the 36dp x 36dp bottom-right resize corner must NOT trigger bottom swipe close/max
            val cornerX = w - 10f
            val cornerY = h - 6f
            root.dispatchTouchEvent(MotionEvent.obtain(10L, 10L, MotionEvent.ACTION_DOWN, cornerX, cornerY, 0))
            root.dispatchTouchEvent(MotionEvent.obtain(10L, 20L, MotionEvent.ACTION_MOVE, cornerX, cornerY - 120f, 0))
            root.dispatchTouchEvent(MotionEvent.obtain(10L, 30L, MotionEvent.ACTION_UP, cornerX, cornerY - 120f, 0))
            assertTrue("Bottom-right resize corner must stay excluded from bottom-edge swipe close", fwm.hasWindow("floating_notes"))
            assertFalse(win.isMaximized)

            // 2) Swipe DOWN (>= 75px) from invisible 16dp bottom edge toggles maximize
            val edgeX = w * 0.4f
            val edgeY = h - 6f
            root.dispatchTouchEvent(MotionEvent.obtain(100L, 100L, MotionEvent.ACTION_DOWN, edgeX, edgeY, 0))
            root.dispatchTouchEvent(MotionEvent.obtain(100L, 115L, MotionEvent.ACTION_MOVE, edgeX, edgeY + 95f, 0))
            root.dispatchTouchEvent(MotionEvent.obtain(100L, 125L, MotionEvent.ACTION_UP, edgeX, edgeY + 95f, 0))
            assertTrue("Bottom-edge swipe down must maximize floating window", win.isMaximized)
            assertTrue("Maximized window must preserve navigation bar clearance", win.layoutParams.height > h)

            // Re-layout to maximized bounds before swipe up
            val maxW = win.layoutParams.width
            val maxH = win.layoutParams.height
            root.measure(
                View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, maxW, maxH)

            // 3) Swipe UP (dy <= -75px) from invisible 16dp bottom edge closes the floating window completely
            val maxEdgeX = maxW * 0.4f
            val maxEdgeY = maxH - 6f
            root.dispatchTouchEvent(MotionEvent.obtain(200L, 200L, MotionEvent.ACTION_DOWN, maxEdgeX, maxEdgeY, 0))
            root.dispatchTouchEvent(MotionEvent.obtain(200L, 215L, MotionEvent.ACTION_MOVE, maxEdgeX, maxEdgeY - 95f, 0))
            root.dispatchTouchEvent(MotionEvent.obtain(200L, 225L, MotionEvent.ACTION_UP, maxEdgeX, maxEdgeY - 95f, 0))
            assertFalse("Bottom-edge swipe up must close floating window", fwm.hasWindow("floating_notes"))

            // 4) Popup root container uses BottomEdgeSwipeLinearLayout
            val popupView = LayoutInflater.from(appContext).inflate(R.layout.floating_popup_layout, null)
            assertTrue(popupView is BottomEdgeSwipeLinearLayout)
            var popupClosed = false
            var popupMaxToggled = false
            (popupView as BottomEdgeSwipeLinearLayout).apply {
                onBottomSwipeUpClose = { popupClosed = true }
                onBottomSwipeDownMaximize = { popupMaxToggled = true }
                measure(
                    View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(460, View.MeasureSpec.EXACTLY)
                )
                layout(0, 0, 300, 460)
                dispatchTouchEvent(MotionEvent.obtain(300L, 300L, MotionEvent.ACTION_DOWN, 100f, 454f, 0))
                dispatchTouchEvent(MotionEvent.obtain(300L, 315L, MotionEvent.ACTION_MOVE, 100f, 545f, 0))
                dispatchTouchEvent(MotionEvent.obtain(300L, 325L, MotionEvent.ACTION_UP, 100f, 545f, 0))
                assertTrue(popupMaxToggled)

                dispatchTouchEvent(MotionEvent.obtain(400L, 400L, MotionEvent.ACTION_DOWN, 100f, 454f, 0))
                dispatchTouchEvent(MotionEvent.obtain(400L, 415L, MotionEvent.ACTION_MOVE, 100f, 360f, 0))
                dispatchTouchEvent(MotionEvent.obtain(400L, 425L, MotionEvent.ACTION_UP, 100f, 360f, 0))
                assertTrue(popupClosed)
            }
        } finally {
            fwm.closeAllWindows()
        }
    }

    @Test
    fun `Fix 2 - Hardware layer acceleration enabled and redundant WindowManager updateViewLayout calls suppressed`() {
        val realWm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        var updateCount = 0
        val countingWm = Proxy.newProxyInstance(
            WindowManager::class.java.classLoader,
            arrayOf(WindowManager::class.java)
        ) { _, method, args ->
            if (method.name == "updateViewLayout") {
                updateCount++
            }
            if (args == null) method.invoke(realWm) else method.invoke(realWm, *args)
        } as WindowManager

        val fwm = FloatingWindowManager(appContext, countingWm)
        try {
            val win = FloatingMiniApps.openFloatingNotes(appContext, fwm, testScope, Color.CYAN)!!
            assertEquals(View.LAYER_TYPE_HARDWARE, win.rootView.layerType)

            updateCount = 0
            // Already has focusable flags cleared by openFloatingNotes; redundant ensureInputFocusFlags must be a no-op
            fwm.ensureInputFocusFlags(win)
            assertEquals("Redundant ensureInputFocusFlags must not call updateViewLayout", 0, updateCount)

            // Maximizing uses MATCH_PARENT width and SOFT_INPUT_ADJUST_NOTHING with a single updateViewLayout
            assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING, win.layoutParams.softInputMode)
            fwm.toggleMaximize(win)
            assertEquals(WindowManager.LayoutParams.MATCH_PARENT, win.layoutParams.width)
            assertEquals("Maximize must trigger exactly one updateViewLayout", 1, updateCount)
        } finally {
            fwm.closeAllWindows()
        }
    }

    @Test
    fun `Fix 3 - FloatingService pre-caches edge gestures, swipe gestures, shortcuts, and refreshes immediately via listener`() {
        val controller = Robolectric.buildService(FloatingService::class.java).create()
        val service = controller.get()
        try {
            val edgeField = FloatingService::class.java.getDeclaredField("cachedEdgeGestures").apply { isAccessible = true }
            val swipeField = FloatingService::class.java.getDeclaredField("cachedSwipeGestures").apply { isAccessible = true }
            val pagesField = FloatingService::class.java.getDeclaredField("cachedShortcutPages").apply { isAccessible = true }
            val widthField = FloatingService::class.java.getDeclaredField("cachedPopupWidthDp").apply { isAccessible = true }
            val animField = FloatingService::class.java.getDeclaredField("cachedMenuAnimSpeedMs").apply { isAccessible = true }

            @Suppress("UNCHECKED_CAST")
            val edgeCache = edgeField.get(service) as ConcurrentHashMap<EdgeGestureDetector.EdgeGesture, String>
            @Suppress("UNCHECKED_CAST")
            val swipeCache = swipeField.get(service) as ConcurrentHashMap<SwipeGestureHelper.SwipeDirection, String>
            @Suppress("UNCHECKED_CAST")
            val pagesCache = pagesField.get(service) as List<List<String>>

            assertFalse("Edge gesture cache must be populated on onCreate", edgeCache.isEmpty())
            assertFalse("Swipe gesture cache must be populated on onCreate", swipeCache.isEmpty())
            assertFalse("Shortcut pages cache must be populated on onCreate", pagesCache.isEmpty())
            assertEquals(250, widthField.getInt(service))
            assertEquals("Default menu animation speed must be 0ms for instant reveal", 0L, animField.getLong(service))

            // Mutate SharedPreferences and confirm OnSharedPreferenceChangeListener updates RAM cache synchronously
            val prefs = appContext.getSharedPreferences("smart_dot_prefs", Context.MODE_PRIVATE)
            prefs.edit()
                .putInt("menu_width_dp", 320)
                .putInt("menu_anim_speed_ms", 30)
                .putString(EdgeGestureDetector.EdgeGesture.SWIPE_UP.prefKey, "calculator")
                .commit()

            assertEquals(320, widthField.getInt(service))
            assertEquals(30L, animField.getLong(service))
            assertEquals("calculator", edgeCache[EdgeGestureDetector.EdgeGesture.SWIPE_UP])
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `Fix 4 - Floating Notes and Notes Tab support native ActionMode selection and inline Copy, Cut, Paste, Select All pill`() {
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val fwm = FloatingWindowManager(appContext, wm)
        try {
            val win = FloatingMiniApps.openFloatingNotes(appContext, fwm, testScope, Color.CYAN)!!
            assertEquals(
                0,
                win.layoutParams.flags and (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            )

            val etNote = win.rootView.findViewWithTag<EditText>("fw_notes_input")
            val btnCopy = win.rootView.findViewWithTag<View>("fw_notes_pill_copy")
            val btnCut = win.rootView.findViewWithTag<View>("fw_notes_pill_cut")
            val btnPaste = win.rootView.findViewWithTag<View>("fw_notes_pill_paste")
            val btnSelectAll = win.rootView.findViewWithTag<View>("fw_notes_pill_select_all")

            assertTrue(etNote.customSelectionActionModeCallback is ActionMode.Callback2)
            assertTrue(etNote.customInsertionActionModeCallback is ActionMode.Callback2)

            etNote.setText("Hello SmartDot Notes")
            btnSelectAll.performClick()
            assertEquals(0, etNote.selectionStart)
            assertEquals("Hello SmartDot Notes".length, etNote.selectionEnd)

            btnCopy.performClick()
            assertEquals("Hello SmartDot Notes", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

            etNote.setSelection(6, 14) // "SmartDot"
            btnCut.performClick()
            assertEquals("SmartDot", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertEquals("Hello  Notes", etNote.text.toString())

            etNote.setSelection(6)
            btnPaste.performClick()
            assertEquals("Hello SmartDot Notes", etNote.text.toString())
        } finally {
            fwm.closeAllWindows()
        }

        // Also verify popup Notes tab inline pill actions wired by FloatingService.bindNotesTab
        val controller = Robolectric.buildService(FloatingService::class.java).create()
        val service = controller.get()
        try {
            val popupView = LayoutInflater.from(service).inflate(R.layout.floating_popup_layout, null)
            val bindNotes = FloatingService::class.java.getDeclaredMethod(
                "bindNotesTab",
                View::class.java,
                Int::class.javaPrimitiveType
            ).apply { isAccessible = true }
            bindNotes.invoke(service, popupView, Color.CYAN)

            val tabNote = popupView.findViewById<EditText>(R.id.et_note_input)
            assertTrue(tabNote.customSelectionActionModeCallback is ActionMode.Callback2)
            tabNote.setText("Quick Tab Note")
            popupView.findViewById<View>(R.id.btn_tab_notes_select_all).performClick()
            popupView.findViewById<View>(R.id.btn_tab_notes_copy).performClick()
            assertEquals("Quick Tab Note", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

            clipboard.setPrimaryClip(ClipData.newPlainText("test", "Replaced"))
            popupView.findViewById<View>(R.id.btn_tab_notes_select_all).performClick()
            popupView.findViewById<View>(R.id.btn_tab_notes_paste).performClick()
            assertEquals("Replaced", tabNote.text.toString())
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `Fix 5 - Meta AI WebView pre-warmed with cache and Floating WhatsApp opens in Mobile View by default with Desktop toggle`() {
        FloatingMiniApps.prewarmMetaAiWebView(appContext)
        assertTrue("Meta AI WebView must be pre-warmed in RAM", FloatingMiniApps.isMetaAiPrewarmed())

        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val fwm = FloatingWindowManager(appContext, wm)
        try {
            val browserWin = FloatingMiniApps.openFloatingBrowser(
                appContext,
                fwm,
                Color.CYAN,
                initialUrl = "https://www.meta.ai"
            )!!
            // Consumed pre-warmed instance for instant Meta AI launch
            assertFalse(FloatingMiniApps.isMetaAiPrewarmed())
            val browserWeb = findFirstWebView(browserWin.contentHost)
            assertNotNull(browserWeb)
            assertEquals(WebSettings.LOAD_DEFAULT, browserWeb!!.settings.cacheMode)
            assertTrue(browserWeb.settings.domStorageEnabled)
            assertTrue(browserWeb.settings.userAgentString.contains("SM-S918B"))

            val waWin = FloatingMiniApps.openFloatingSocialApp(appContext, fwm, Color.GREEN, "whatsapp")!!
            val waWeb = waWin.contentHost.findViewWithTag<WebView>("fw_social_webview_whatsapp")
            assertNotNull(waWeb)
            assertFalse("WhatsApp must default to Mobile Responsive View (useWideViewPort=false)", waWeb.settings.useWideViewPort)
            assertFalse("WhatsApp must default to Mobile Responsive View (loadWithOverviewMode=false)", waWeb.settings.loadWithOverviewMode)
            assertEquals(FloatingMiniApps.WHATSAPP_CHROME_DESKTOP_UA, waWeb.settings.userAgentString)

            // Toggle to Desktop mode inside ☰ menu
            waWin.rootView.findViewWithTag<View>("fw_social_mode_toggle_whatsapp").performClick()
            assertTrue(waWeb.settings.useWideViewPort)
            assertTrue(waWeb.settings.loadWithOverviewMode)
            assertEquals(FloatingMiniApps.WHATSAPP_CHROME_DESKTOP_UA, waWeb.settings.userAgentString)
        } finally {
            fwm.closeAllWindows()
        }
    }

    @Test
    fun `Fix 6 - Mini-Calculator saves history to both prefs and renders immediately, and Mini-Translate uses compact 12sp typography`() {
        val controller = Robolectric.buildService(FloatingService::class.java).create()
        val service = controller.get()
        try {
            val popupView = LayoutInflater.from(service).inflate(R.layout.floating_popup_layout, null)
            val bindCalc = FloatingService::class.java.getDeclaredMethod(
                "bindCalculatorTab",
                View::class.java,
                Int::class.javaPrimitiveType
            ).apply { isAccessible = true }
            val bindTrans = FloatingService::class.java.getDeclaredMethod(
                "bindTranslateTab",
                View::class.java,
                Int::class.javaPrimitiveType
            ).apply { isAccessible = true }

            bindCalc.invoke(service, popupView, Color.CYAN)
            bindTrans.invoke(service, popupView, Color.CYAN)

            // Compute 56 * 6 = 336 on Mini-Calculator tab
            popupView.findViewById<Button>(R.id.btn_calc_5).performClick()
            popupView.findViewById<Button>(R.id.btn_calc_6).performClick()
            popupView.findViewById<Button>(R.id.btn_calc_mul).performClick()
            popupView.findViewById<Button>(R.id.btn_calc_6).performClick()
            popupView.findViewById<Button>(R.id.btn_calc_eq).performClick()

            assertEquals("336", popupView.findViewById<TextView>(R.id.tv_calc_screen).text.toString())

            val historyList = popupView.findViewById<LinearLayout>(R.id.calc_history_list)
            val firstRow = historyList.findViewWithTag<TextView>("tab_calc_history_row_0")
            assertNotNull("Calc history row must render immediately after =", firstRow)
            assertEquals("56 × 6 = 336", firstRow.text.toString())

            val miniPrefs = appContext.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            val smartPrefs = appContext.getSharedPreferences("smart_dot_prefs", Context.MODE_PRIVATE)
            assertTrue(
                (miniPrefs.getString(FloatingMiniApps.PREF_CALC_HISTORY, "") ?: "").contains("56 × 6 = 336")
            )
            assertTrue(
                (smartPrefs.getString(FloatingMiniApps.PREF_SMART_DOT_CALC_HISTORY_LIST, "") ?: "").contains("56 × 6 = 336")
            )

            // Verify compact 12sp / 11.5sp text sizes in Mini-Translate tab
            val scaledDensity = appContext.resources.displayMetrics.scaledDensity.coerceAtLeast(1f)
            val etInput = popupView.findViewById<EditText>(R.id.et_translate_input)
            val tvOutput = popupView.findViewById<TextView>(R.id.tv_translate_output)
            val btnTranslate = popupView.findViewById<Button>(R.id.btn_trigger_translate)
            val spinner = popupView.findViewById<Spinner>(R.id.sp_lang_target)

            assertEquals(12f, etInput.textSize / scaledDensity, 0.5f)
            assertEquals(12f, tvOutput.textSize / scaledDensity, 0.5f)
            assertEquals(11.5f, btnTranslate.textSize / scaledDensity, 0.5f)
            val spView = spinner.adapter.getView(0, null, spinner) as TextView
            assertEquals(12f, spView.textSize / scaledDensity, 0.5f)

            // Also verify Floating Translator window compact 12sp typography
            val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val fwm = FloatingWindowManager(appContext, wm)
            try {
                val trWin = FloatingMiniApps.openFloatingTranslator(appContext, fwm, testScope, Color.CYAN)!!
                val fwInput = trWin.rootView.findViewWithTag<EditText>("fw_translate_input")
                val fwOutput = trWin.rootView.findViewWithTag<TextView>("fw_translate_result")
                assertEquals(12f, fwInput.textSize / scaledDensity, 0.5f)
                assertEquals(12f, fwOutput.textSize / scaledDensity, 0.5f)
            } finally {
                fwm.closeAllWindows()
            }
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `Urgent Fix - Floating Shortcut Menu wraps card in full-screen backdrop, consumes inside clicks, and guards bottom swipe slop`() {
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        val controller = Robolectric.buildService(FloatingService::class.java).create().startCommand(0, 1)
        val service = controller.get()
        try {
            val showPopup = FloatingService::class.java.getDeclaredMethod("showAssistantSidebar")
                .apply { isAccessible = true }
            showPopup.invoke(service)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()

            val popupField = FloatingService::class.java.getDeclaredField("activePopupWindow")
                .apply { isAccessible = true }
            val popup = popupField.get(service) as? android.widget.PopupWindow
            assertNotNull(popup)
            assertTrue(popup!!.isShowing)

            val interceptorField = android.widget.PopupWindow::class.java.getDeclaredField("mTouchInterceptor")
                .apply { isAccessible = true }
            assertEquals(null, interceptorField.get(popup))

            val backdrop = popup.contentView as? android.widget.FrameLayout
            assertNotNull("Root contentView must be full-screen transparent FrameLayout backdrop", backdrop)
            assertEquals("popup_root_backdrop", backdrop!!.tag)
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, popup.width)
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, popup.height)

            val menuCard = backdrop.findViewById<BottomEdgeSwipeLinearLayout>(R.id.ll_popup_container)
            assertNotNull(menuCard)
            assertTrue(menuCard.isClickable)
            assertTrue(menuCard.isFocusable)

            // 1) Tapping inside menu card background keeps menu open
            menuCard.performClick()
            assertTrue("Tapping inside menu card background must NOT close menu", popup.isShowing)

            // 2) Tapping a tab button inside menu card executes tab switch and keeps menu open
            val tabBar = menuCard.findViewById<LinearLayout>(R.id.tab_bar)
            assertTrue(tabBar.childCount > 0)
            tabBar.getChildAt(0).performClick()
            assertTrue("Tapping tab button inside menu must NOT close menu before click completes", popup.isShowing)

            // 3) Small click/jitter near bottom 16dp edge (abs(dy) = 15px < 25px) must NOT close or maximize menu
            val cardLp = menuCard.layoutParams as android.widget.FrameLayout.LayoutParams
            val cw = cardLp.width.coerceAtLeast(280)
            val ch = cardLp.height.coerceAtLeast(460)
            menuCard.measure(
                View.MeasureSpec.makeMeasureSpec(cw, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(ch, View.MeasureSpec.EXACTLY)
            )
            menuCard.layout(0, 0, cw, ch)
            menuCard.dispatchTouchEvent(MotionEvent.obtain(10L, 10L, MotionEvent.ACTION_DOWN, 100f, ch - 6f, 0))
            menuCard.dispatchTouchEvent(MotionEvent.obtain(10L, 20L, MotionEvent.ACTION_MOVE, 100f, ch - 21f, 0))
            menuCard.dispatchTouchEvent(MotionEvent.obtain(10L, 30L, MotionEvent.ACTION_UP, 100f, ch - 21f, 0))
            assertTrue("Normal click/jitter < 25px near bottom edge must keep menu open", popup.isShowing)

            // 4) Tapping outer transparent backdrop dismisses menu
            backdrop.performClick()
            assertFalse("Tapping outer rootBackdrop must hideFloatingMenu()", popup.isShowing)
        } finally {
            controller.destroy()
        }
    }

    private fun findFirstWebView(root: View): WebView? {
        if (root is WebView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findFirstWebView(root.getChildAt(i))?.let { return it }
            }
        }
        return null
    }
}
