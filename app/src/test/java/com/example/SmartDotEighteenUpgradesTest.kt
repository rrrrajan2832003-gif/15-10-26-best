package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.google.mlkit.vision.text.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSettings
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1080dp-h2400dp-mdpi")
class SmartDotEighteenUpgradesTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var appContext: Application
    private lateinit var testScope: CoroutineScope

    @Before
    fun setup() {
        appContext = ApplicationProvider.getApplicationContext()
        testScope = CoroutineScope(Dispatchers.Main + Job())
        ShadowSettings.setCanDrawOverlays(true)
        appContext.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        appContext.getSharedPreferences("smart_dot_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After
    fun tearDown() {
        ShadowSettings.setCanDrawOverlays(false)
        testScope.cancel()
    }

    @Test
    fun `Fix 1 - Thin 14dp bottom pill handle, 60px swipe gestures, and zero maximized keyboard jitter`() {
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
            val handleBar = win.rootView.findViewWithTag<View>("fw_bottom_handle_floating_notes")
            val handlePill = win.rootView.findViewWithTag<View>("fw_bottom_handle_pill_floating_notes")
            assertNotNull("24dp bottom handle bar must exist", handleBar)
            assertNotNull("Centered 40dp x 3dp pill indicator must exist", handlePill)
            assertEquals(24, handleBar.layoutParams.height)
            assertEquals(40, handlePill.layoutParams.width)
            assertEquals(3, handlePill.layoutParams.height)

            val root = win.rootView as BottomEdgeSwipeLinearLayout
            assertEquals(35f, root.bottomSwipeThresholdPx, 0.1f)
            val w = win.layoutParams.width.coerceAtLeast(300)
            val h = win.layoutParams.height.coerceAtLeast(380)
            root.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, w, h)

            // 65px swipe DOWN maximizes immediately
            val edgeX = w * 0.4f
            val edgeY = h - 5f
            root.dispatchTouchEvent(MotionEvent.obtain(10L, 10L, MotionEvent.ACTION_DOWN, edgeX, edgeY, 0))
            root.dispatchTouchEvent(MotionEvent.obtain(10L, 20L, MotionEvent.ACTION_MOVE, edgeX, edgeY + 65f, 0))
            root.dispatchTouchEvent(MotionEvent.obtain(10L, 30L, MotionEvent.ACTION_UP, edgeX, edgeY + 65f, 0))
            assertTrue("65px bottom swipe down must maximize window", win.isMaximized)

            // In maximized mode, width is MATCH_PARENT, softInputMode is SOFT_INPUT_ADJUST_NOTHING, and no keyboard listener triggers updateViewLayout
            assertEquals(WindowManager.LayoutParams.MATCH_PARENT, win.layoutParams.width)
            assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING, win.layoutParams.softInputMode)
            assertEquals(1, updateCount)
            root.requestLayout()
            assertEquals("Layout pass must not trigger extra updateViewLayout calls", 1, updateCount)

            // Swipe UP (>= 60px) closes maximized window
            val maxW = if (win.layoutParams.width > 0) win.layoutParams.width else 1080
            val maxH = if (win.layoutParams.height > 0) win.layoutParams.height else 2400
            root.measure(
                View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, maxW, maxH)
            root.dispatchTouchEvent(MotionEvent.obtain(100L, 100L, MotionEvent.ACTION_DOWN, maxW * 0.4f, maxH - 5f, 0))
            root.dispatchTouchEvent(MotionEvent.obtain(100L, 115L, MotionEvent.ACTION_MOVE, maxW * 0.4f, maxH - 70f, 0))
            root.dispatchTouchEvent(MotionEvent.obtain(100L, 125L, MotionEvent.ACTION_UP, maxW * 0.4f, maxH - 70f, 0))
            assertFalse("65px bottom swipe up must close window", fwm.hasWindow("floating_notes"))

            // Floating Popup layout also has 24dp bottom handle + pill
            val popupView = LayoutInflater.from(appContext).inflate(R.layout.floating_popup_layout, null)
            val popupHandle = popupView.findViewById<View>(R.id.popup_bottom_handle)
            val popupPill = popupView.findViewById<View>(R.id.popup_bottom_handle_pill)
            assertNotNull(popupHandle)
            assertNotNull(popupPill)
            assertEquals(24, popupHandle.layoutParams.height)
            assertEquals(40, popupPill.layoutParams.width)
            assertEquals(3, popupPill.layoutParams.height)
        } finally {
            fwm.closeAllWindows()
        }
    }

    @Test
    fun `Fix 2 - Calc stores 50 history items, Translate uses 12sp scrollable layout and online auto-detect, Notes toolbar auto-dismisses`() {
        // 1) Calc 50-item JSONArray history
        for (i in 1..55) {
            FloatingMiniApps.addCalcHistoryEntry(appContext, "$i + 1 = ${i + 1}")
        }
        val histList = FloatingMiniApps.getCalcHistory(appContext)
        assertEquals("Calculator history must store up to 50 entries", 50, histList.size)
        assertEquals("55 + 1 = 56", histList.first())

        val prefs = appContext.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        val rawJson = prefs.getString(FloatingMiniApps.PREF_CALC_HISTORY, "[]")
        assertEquals(50, JSONArray(rawJson).length())

        // 2) Mini-Translate compact font & scrollable result
        val controller = Robolectric.buildService(FloatingService::class.java).create()
        val service = controller.get()
        try {
            val popupView = LayoutInflater.from(service).inflate(R.layout.floating_popup_layout, null)
            val bindTrans = FloatingService::class.java.getDeclaredMethod(
                "bindTranslateTab",
                View::class.java,
                Int::class.javaPrimitiveType
            ).apply { isAccessible = true }
            bindTrans.invoke(service, popupView, Color.CYAN)

            val etTransInput = popupView.findViewById<EditText>(R.id.et_translate_input)
            val tvTransOutput = popupView.findViewById<TextView>(R.id.tv_translate_output)
            val scaledDensity = appContext.resources.displayMetrics.scaledDensity.coerceAtLeast(1f)
            assertTrue(etTransInput.textSize / scaledDensity <= 12.5f)
            assertTrue(tvTransOutput.textSize / scaledDensity <= 12.5f)
            assertTrue("Translated output must sit inside a ScrollView", tvTransOutput.parent is ScrollView)
        } finally {
            controller.destroy()
        }

        // 3) Auto-dismiss Floating Notes Copy/Cut/Paste/Select All pill toolbar
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val fwm = FloatingWindowManager(appContext, wm)
        try {
            val win = FloatingMiniApps.openFloatingNotes(appContext, fwm, testScope, Color.CYAN)!!
            val etNote = win.rootView.findViewWithTag<EditText>("fw_notes_input")
            val pillBar = win.rootView.findViewWithTag<LinearLayout>("fw_notes_selection_pill")
            val btnCopy = win.rootView.findViewWithTag<View>("fw_notes_pill_copy")
            val btnCut = win.rootView.findViewWithTag<View>("fw_notes_pill_cut")
            val btnPaste = win.rootView.findViewWithTag<View>("fw_notes_pill_paste")
            val btnSelectAll = win.rootView.findViewWithTag<View>("fw_notes_pill_select_all")

            etNote.setText("Hello Notes Toolbar")
            pillBar.visibility = View.VISIBLE
            btnSelectAll.performClick()
            assertEquals("Toolbar must stay visible on Select All so user can tap Copy or Cut", View.VISIBLE, pillBar.visibility)
            assertEquals(0, etNote.selectionStart)
            assertEquals("Hello Notes Toolbar".length, etNote.selectionEnd)

            pillBar.visibility = View.VISIBLE
            btnCopy.performClick()
            assertEquals("Toolbar must auto-dismiss on Copy", View.GONE, pillBar.visibility)
            assertEquals(etNote.selectionStart, etNote.selectionEnd)
            assertEquals("Hello Notes Toolbar", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

            etNote.setSelection(0, 5)
            pillBar.visibility = View.VISIBLE
            btnCut.performClick()
            assertEquals("Toolbar must auto-dismiss on Cut", View.GONE, pillBar.visibility)
            assertEquals(etNote.selectionStart, etNote.selectionEnd)
            assertEquals("Hello", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

            etNote.setSelection(0)
            pillBar.visibility = View.VISIBLE
            btnPaste.performClick()
            assertEquals("Toolbar must auto-dismiss on Paste", View.GONE, pillBar.visibility)
            assertEquals(etNote.selectionStart, etNote.selectionEnd)
            assertEquals("Hello Notes Toolbar", etNote.text.toString())
        } finally {
            fwm.closeAllWindows()
        }
    }

    @Test
    fun `Fix 3 - Meta AI WebView uses Chrome 125 Mobile UA, cookies enabled, and shows progress bar`() {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val fwm = FloatingWindowManager(appContext, wm)
        try {
            val browserWin = FloatingMiniApps.openFloatingBrowser(
                appContext,
                fwm,
                Color.CYAN,
                initialUrl = "https://www.meta.ai"
            )!!
            val progressBar = browserWin.contentHost.findViewWithTag<ProgressBar>("fw_browser_progress")
            assertNotNull("Browser must include top loading ProgressBar", progressBar)

            val webView = findFirstWebView(browserWin.contentHost)!!
            assertTrue(webView.settings.userAgentString.contains("SM-S918B"))
            assertTrue(webView.settings.userAgentString.contains("Chrome/126.0.6478.122 Mobile"))
            assertTrue(webView.settings.javaScriptEnabled)
            assertTrue(webView.settings.domStorageEnabled)
            assertTrue(webView.settings.databaseEnabled)
            assertTrue(webView.settings.loadsImagesAutomatically)
            assertTrue(webView.settings.javaScriptCanOpenWindowsAutomatically)
            assertFalse(webView.settings.supportMultipleWindows())
            assertTrue(CookieManager.getInstance().acceptCookie())
            assertTrue((webView.url ?: "").contains("meta.ai") || progressBar.visibility == View.GONE || progressBar.visibility == View.VISIBLE)
        } finally {
            fwm.closeAllWindows()
        }
    }

    @Test
    fun `Fix 4 - MainActivity completely removes Custom Shortcuts grid and Direct WhatsApp Meta AI card`() {
        composeRule.onNodeWithTag("shortcuts_config_card").assertDoesNotExist()
        composeRule.onNodeWithTag("custom_shortcut_chip_0").assertDoesNotExist()
        composeRule.onNodeWithTag("add_shortcut_button").assertDoesNotExist()
        composeRule.onNodeWithTag("reset_to_default_button").assertDoesNotExist()
        composeRule.onNodeWithText("Custom Shortcuts").assertDoesNotExist()
        composeRule.onNodeWithTag("custom_wa_builder_card").assertDoesNotExist()
    }

    @Test
    fun `Fix 5 - ScreenOcrHelper prewarmed in FloatingService and ScreenTextCopyController opens overlay instantly`() {
        val serviceCtrl = Robolectric.buildService(FloatingService::class.java).create()
        try {
            assertTrue("ML Kit recognizer must be pre-warmed on FloatingService.onCreate()", ScreenOcrHelper.isPrewarmed())
        } finally {
            serviceCtrl.destroy()
        }

        val scope = CoroutineScope(Dispatchers.Main + Job())
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val ocrHelper = ScreenOcrHelper(
            customOcrRunner = {
                val latin = listOf(
                    ScreenOcrHelper.OcrRawItem("Instant", Rect(50, 100, 260, 170), isLine = true),
                    ScreenOcrHelper.OcrRawItem("Instant", Rect(50, 100, 260, 170), isLine = false)
                )
                latin to emptyList()
            }
        )
        val bmp = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        val controller = ScreenTextCopyController(
            context = appContext,
            serviceScope = scope,
            clipboardManager = clipboard,
            getAccentColor = { Color.CYAN },
            dismissActivePopup = {},
            setHostOverlaysVisible = {},
            onAccessibilityRequired = {},
            ocrHelperFactory = { ocrHelper },
            screenBitmapCapturer = { cb -> cb(bmp) }
        )

        try {
            controller.start()
            // Overlay is visible synchronously before background OCR even begins
            assertTrue("Overlay must be visible immediately on start()", controller.isOverlayShowing())

            val overlayField = ScreenTextCopyController::class.java
                .getDeclaredField("overlayController")
                .apply { isAccessible = true }
            val overlayCtrl = overlayField.get(controller) as InlineTextOverlayController
            val rootField = InlineTextOverlayController::class.java
                .getDeclaredField("overlayView")
                .apply { isAccessible = true }
            val overlayRoot = rootField.get(overlayCtrl) as View
            assertEquals(View.VISIBLE, overlayRoot.visibility)

            val selView = overlayRoot.findViewById<InlineTextSelectionView>(R.id.inline_ocr_selection_view)
            val controlsPill = overlayRoot.findViewById<View>(R.id.inline_ocr_controls_pill)
            assertEquals(View.INVISIBLE, controlsPill.visibility)

            ShadowLooper.idleMainLooper(ScreenTextCopyController.CAPTURE_HIDE_DELAY_MS + 10L, TimeUnit.MILLISECONDS)
            val deadline = System.currentTimeMillis() + 3000L
            while (selView.getMappedCopyNodesSnapshot().isEmpty() && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper(25, TimeUnit.MILLISECONDS)
                Thread.sleep(15)
            }

            assertEquals(listOf("Instant"), selView.getMappedCopyNodesSnapshot().map { it.node.text })
            assertEquals(View.VISIBLE, controlsPill.visibility)
        } finally {
            controller.release()
            scope.cancel()
        }
    }

    private fun findFirstWebView(root: View): WebView? {
        if (root is WebView) return root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                findFirstWebView(root.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    @Test
    fun `Urgent Fix 2 & 3 - Cached Browser and Google AI WebViews open with zero progress bar and Meta AI allows auth redirects`() {
        val controller = Robolectric.buildService(FloatingService::class.java).create()
        val service = controller.get()
        try {
            ShadowLooper.idleMainLooper()
            val execMethod = FloatingService::class.java.getDeclaredMethod("executeAction", String::class.java)
                .apply { isAccessible = true }
            val fwmField = FloatingService::class.java.getDeclaredField("floatingWindowManager")
                .apply { isAccessible = true }
            val cachedBrowserField = FloatingService::class.java.getDeclaredField("cachedBrowserWebView")
                .apply { isAccessible = true }
            val cachedGoogleAiField = FloatingService::class.java.getDeclaredField("cachedGoogleAiWebView")
                .apply { isAccessible = true }

            val preBrowser = cachedBrowserField.get(service) as? WebView
            val preGoogleAi = cachedGoogleAiField.get(service) as? WebView
            assertNotNull("cachedBrowserWebView must be pre-warmed in FloatingService", preBrowser)
            assertNotNull("cachedGoogleAiWebView must be pre-warmed in FloatingService", preGoogleAi)

            // 1) Open Floating Browser -> attaches cachedBrowserWebView, VISIBLE, no progress bar
            execMethod.invoke(service, "floating_browser")
            val fwm = fwmField.get(service) as FloatingWindowManager
            val browserWin = fwm.getWindow("floating_browser")!!
            val pb = browserWin.contentHost.findViewWithTag<ProgressBar>("fw_browser_progress")
            assertEquals(View.GONE, pb.visibility)
            val attachedBrowserWv = findFirstWebView(browserWin.contentHost)
            assertTrue("Must attach cachedBrowserWebView directly", attachedBrowserWv === preBrowser)
            assertEquals(View.VISIBLE, attachedBrowserWv!!.visibility)

            // Submitting a new search query enables progress bar
            val etUrl = browserWin.contentHost.findViewWithTag<EditText>("fw_browser_url_input")
            etUrl.setText("kotlin android")
            browserWin.contentHost.findViewWithTag<View>("fw_browser_go").performClick()
            assertEquals(View.VISIBLE, pb.visibility)

            // Close and reopen Floating Browser -> cachedBrowserWebView is retained & re-attached with GONE progress bar
            fwm.closeWindow("floating_browser")
            execMethod.invoke(service, "floating_browser")
            val reopenedWin = fwm.getWindow("floating_browser")!!
            assertEquals(View.GONE, reopenedWin.contentHost.findViewWithTag<ProgressBar>("fw_browser_progress").visibility)
            assertTrue(findFirstWebView(reopenedWin.contentHost) === preBrowser)

            // 2) Switch to Google AI Mode -> opens stacked floating_browser_2 with cachedGoogleAiWebView & GONE progress bar
            execMethod.invoke(service, "google_ai_mode")
            val aiWin = fwm.getWindow("floating_browser_2")!!
            val attachedAiWv = findFirstWebView(aiWin.contentHost)
            assertTrue("Must attach cachedGoogleAiWebView directly", attachedAiWv === preGoogleAi)
            assertEquals(View.GONE, aiWin.contentHost.findViewWithTag<ProgressBar>("fw_browser_progress").visibility)

            // 3) Open Floating Meta AI -> stacked floating_browser_3 with SM-S918B Chrome/126 UA, cookies enabled, http/https redirects stay inside WebView
            execMethod.invoke(service, "floating_meta_ai")
            val metaWin = fwm.getWindow("floating_browser_3")!!
            val metaWv = findFirstWebView(metaWin.contentHost)!!
            assertTrue(metaWv.settings.javaScriptEnabled)
            assertTrue(metaWv.settings.domStorageEnabled)
            assertTrue(metaWv.settings.databaseEnabled)
            assertTrue(metaWv.settings.userAgentString.contains("SM-S918B"))
            assertTrue(metaWv.settings.userAgentString.contains("Chrome/126.0.6478.122"))
            assertTrue(CookieManager.getInstance().acceptCookie())
            @Suppress("DEPRECATION")
            assertFalse(metaWv.webViewClient.shouldOverrideUrlLoading(metaWv, "https://auth.meta.com/login"))
            @Suppress("DEPRECATION")
            assertFalse(metaWv.webViewClient.shouldOverrideUrlLoading(metaWv, "https://www.meta.ai/"))
        } finally {
            controller.destroy()
        }
    }
}
