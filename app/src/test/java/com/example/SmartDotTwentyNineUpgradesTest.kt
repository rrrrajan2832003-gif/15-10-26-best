package com.example

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.PersistableBundle
import android.media.projection.MediaProjection
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.example.SelectionToolbarHelper.ToolbarAction
import com.google.mlkit.nl.translate.TranslateLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSettings
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class SmartDotTwentyNineUpgradesTest {

    private lateinit var appContext: Application

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        ShadowSettings.setCanDrawOverlays(true)
        appContext.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        ScreenTranslateHelper.testInternetAvailableOverride = null
        SmartDotAccessibilityService.setInstanceForTest(null)
        SmartDotAccessibilityService.onReleaseIdleScreenProjectionListener = null
        FloatingAudioRecorder.release(appContext)
        FloatingMiniApps.releaseCachedWhatsAppWebView()
    }

    @After
    fun tearDown() {
        ScreenTranslateHelper.testInternetAvailableOverride = null
        SmartDotAccessibilityService.setInstanceForTest(null)
        SmartDotAccessibilityService.onReleaseIdleScreenProjectionListener = null
        FloatingAudioRecorder.release(appContext)
        FloatingMiniApps.releaseCachedWhatsAppWebView()
        ShadowSettings.setCanDrawOverlays(false)
    }

    // -------------------------------------------------------------
    // Fix 1: Rigid & Non-Wobbly Floating ChatGPT (Same as WhatsApp)
    // -------------------------------------------------------------
    @Test
    fun `Fix 1 - Floating ChatGPT WebView enforces mobile viewport lock and no horizontal wobble`() {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val fwm = FloatingWindowManager(appContext, wm)
        try {
            val win = FloatingMiniApps.openChatGptInBrowser(
                context = appContext,
                manager = fwm,
                accentColor = Color.CYAN,
                text = "Explain gravity",
                question = ""
            )
            assertNotNull("Floating ChatGPT window must open", win)
            val webView = findFirstWebView(win!!.rootView)
                ?: error("WebView not found inside ChatGPT floating window")
            assertFalse("Horizontal scroll bar must be disabled", webView.isHorizontalScrollBarEnabled)
            assertFalse("useWideViewPort must be false for rigid mobile layout", webView.settings.useWideViewPort)
            assertFalse("loadWithOverviewMode must be false for rigid mobile layout", webView.settings.loadWithOverviewMode)
            assertFalse("SupportZoom must be false for ChatGPT mobile lock", webView.settings.supportZoom())
            assertFalse("BuiltInZoomControls must be false for ChatGPT mobile lock", webView.settings.builtInZoomControls)
            assertTrue(
                "Mobile UA expected for ChatGPT floating window, got ${webView.settings.userAgentString}",
                webView.settings.userAgentString.contains("Mobile")
            )
            assertTrue(FloatingMiniApps.CHATGPT_MOBILE_LOCK_JS.contains("overflow-x: hidden"))
            assertTrue(FloatingMiniApps.CHATGPT_MOBILE_LOCK_JS.contains("touch-action: pan-y"))
        } finally {
            fwm.closeAllWindows()
        }
    }

    // -------------------------------------------------------------
    // Fix 2: Edge Sidebar & Dot Stay Above Quick Settings / Shade
    // -------------------------------------------------------------
    @Test
    fun `Fix 2 - Edge Sidebar and Dot attach via AccessibilityOverlay when AccessibilityService connected and fallback when disconnected`() {
        val controller = Robolectric.buildService(FloatingService::class.java).create()
        val service = controller.get()
        try {
            val resolveMethod = FloatingService::class.java
                .getDeclaredMethod("resolveTopOverlayTarget")
                .apply { isAccessible = true }
            val setupSidebarMethod = FloatingService::class.java
                .getDeclaredMethod("setupSidebarWidget", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
            val setupDotMethod = FloatingService::class.java
                .getDeclaredMethod("setupFloatingWidget")
                .apply { isAccessible = true }
            val sidebarParamsField = FloatingService::class.java
                .getDeclaredField("sidebarParams")
                .apply { isAccessible = true }
            val floatingParamsField = FloatingService::class.java
                .getDeclaredField("params")
                .apply { isAccessible = true }

            // 1) Disconnected: must use TYPE_APPLICATION_OVERLAY
            SmartDotAccessibilityService.setInstanceForTest(null)
            setupDotMethod.invoke(service)
            setupSidebarMethod.invoke(service, Configuration.ORIENTATION_PORTRAIT)
            val disconnectedTarget = resolveMethod.invoke(service) as Pair<*, *>
            assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, disconnectedTarget.second)
            assertEquals(
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                (sidebarParamsField.get(service) as WindowManager.LayoutParams).type
            )
            assertEquals(
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                (floatingParamsField.get(service) as WindowManager.LayoutParams).type
            )

            // 2) Connected: must use TYPE_ACCESSIBILITY_OVERLAY so notification/QS shade stays behind sidebar & dot
            val a11yController = Robolectric.buildService(SmartDotAccessibilityService::class.java).create()
            val a11yService = a11yController.get()
            SmartDotAccessibilityService.setInstanceForTest(a11yService)

            val reattachMethod = FloatingService::class.java
                .getDeclaredMethod("reattachOverlaysForAccessibilityTransition")
                .apply { isAccessible = true }
            reattachMethod.invoke(service)

            val connectedTarget = resolveMethod.invoke(service) as Pair<*, *>
            assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, connectedTarget.second)
            assertEquals(
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                (sidebarParamsField.get(service) as WindowManager.LayoutParams).type
            )
            assertEquals(
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                (floatingParamsField.get(service) as WindowManager.LayoutParams).type
            )

            SmartDotAccessibilityService.setInstanceForTest(null)
            a11yController.destroy()
        } finally {
            controller.destroy()
        }
    }

    // -------------------------------------------------------------
    // Fix 3: Email Translation Bug + Unified Full-Sentence Cropped Region Translation
    // -------------------------------------------------------------
    @Test
    fun `Fix 3 - Email addresses resolve target language to Hindi instead of misdetecting Devanagari`() {
        assertEquals("hi", ScreenTranslateHelper.resolveTargetLanguage("ssksuraj2003@gmail.com"))
        assertEquals("hi", ScreenTranslateHelper.resolveTargetLanguage("Email: ssksuraj2003@gmail.com"))
        assertEquals("hi", ScreenTranslateHelper.resolveTargetLanguage("User id 2026_test@yahoo.co.in"))
        assertEquals("hi", ScreenTranslateHelper.resolveTargetLanguage("नमस्ते how are you doing today friend?"))
        assertEquals("en", ScreenTranslateHelper.resolveTargetLanguage("आपका स्वागत है"))
    }

    @Test
    fun `Fix 3 - Cropped Region Overlay merges broken OCR lines into one complete unbroken sentence without clipped fragments`() {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val scope = CoroutineScope(Dispatchers.Main + Job())
        var translatedInputReceived = ""

        val ocrHelper = ScreenOcrHelper(
            customOcrRunner = {
                listOf(
                    ScreenOcrHelper.OcrRawItem("Please contact our support", Rect(40, 40, 460, 82), isLine = true),
                    ScreenOcrHelper.OcrRawItem("ssksuraj2003@gmail.com right away.", Rect(40, 92, 490, 134), isLine = true)
                ) to emptyList()
            }
        )
        val translateHelper = ScreenTranslateHelper(
            identifyLanguageFn = { "en" },
            onlineTranslateFn = { targetCode, text ->
                translatedInputReceived = "$targetCode::$text"
                "कृपया ssksuraj2003@gmail.com पर तुरंत संपर्क करें।" to "en"
            },
            translateBlockFn = { _, _, _, _ -> "offline-should-not-run" }
        )

        ScreenTranslateHelper.testInternetAvailableOverride = true
        val overlay = ImageRegionTranslateOverlay(
            context = appContext,
            windowManager = wm,
            clipboardManager = clipboard,
            ocrHelperProvider = { ocrHelper },
            translateHelperProvider = { translateHelper }
        )
        val bmp = Bitmap.createBitmap(540, 220, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }

        try {
            overlay.show(
                croppedBitmap = bmp,
                accentColor = Color.CYAN,
                serviceScope = scope
            )
            val deadline = System.currentTimeMillis() + 3000L
            while (translatedInputReceived.isEmpty() && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
                Thread.sleep(10)
            }
            ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)

            assertTrue("Expected unified full sentence sent at once, got '$translatedInputReceived'",
                translatedInputReceived.contains("Please contact our support ssksuraj2003@gmail.com right away."))
            assertTrue("Expected hi target language for email text", translatedInputReceived.startsWith("hi::"))

            val root = overlay.getOverlayRootView()!!
            val tvResult = root.findViewById<TextView>(R.id.tv_region_translate_result)
            val badge = root.findViewWithTag<TextView>("region_translate_mode_badge")
            assertNotNull(tvResult)
            assertEquals("कृपया ssksuraj2003@gmail.com पर तुरंत संपर्क करें।", tvResult.text.toString())
            assertEquals(Int.MAX_VALUE, tvResult.maxLines)
            assertEquals(null, tvResult.ellipsize)
            assertEquals(null, badge)
            assertTrue(overlay.isUsingOnlineEngine())
        } finally {
            overlay.dismiss()
            bmp.recycle()
            scope.cancel()
        }
    }

    // -------------------------------------------------------------
    // Fix 4: Toolbar Meta AI Replacement + Auto Online/Offline Full-Screen & Popup Translate
    // -------------------------------------------------------------
    @Test
    fun `Fix 4 - Toolbar replaces GA with Meta AI, migrates legacy pref, and auto-switches Online vs Offline Translate`() {
        assertEquals(ToolbarAction.META_AI, SelectionToolbarHelper.DEFAULT_ORDER[1])
        assertEquals(ToolbarAction.FULL_SCREEN_TRANSLATE, SelectionToolbarHelper.DEFAULT_ORDER[7])
        assertEquals(ToolbarAction.FLOATING_GOOGLE_TRANSLATE, SelectionToolbarHelper.DEFAULT_ORDER[10])

        val prefs = appContext.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(SelectionToolbarHelper.PREF_SELECTION_TOOLBAR_ORDER, "share,translate,copy").commit()
        val migratedOrder = SelectionToolbarHelper.getToolbarOrder(prefs)
        assertTrue(migratedOrder.contains(ToolbarAction.META_AI))

        // Online vs Offline auto-selection inside MiniTextTranslatePopupOverlay
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val helper = ScreenTranslateHelper(
            identifyLanguageFn = { "en" },
            onlineTranslateFn = { _, text -> "ऑनलाइन: $text" to "en" },
            translateBlockFn = { _, _, text, _ -> "ऑफ़लाइन: $text" }
        )

        val miniPopup = MiniTextTranslatePopupOverlay(
            context = appContext,
            windowManager = wm,
            clipboardManager = clipboard,
            translateHelperProvider = { helper }
        )
        try {
            // Internet ON -> Online Google Translate
            ScreenTranslateHelper.testInternetAvailableOverride = true
            miniPopup.show("ssksuraj2003@gmail.com", Color.CYAN, scope)
            var d = System.currentTimeMillis() + 3000L
            while (miniPopup.getTranslatedText().isEmpty() && System.currentTimeMillis() < d) {
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
                Thread.sleep(10)
            }
            assertTrue(miniPopup.isUsingOnlineEngine())
            assertTrue(miniPopup.getTranslatedText().startsWith("ऑनलाइन:"))
            miniPopup.dismiss()

            // Internet OFF -> Offline ML Kit fallback ONLY when disconnected
            ScreenTranslateHelper.testInternetAvailableOverride = false
            miniPopup.show("Hello offline world", Color.CYAN, scope)
            d = System.currentTimeMillis() + 3000L
            while (miniPopup.getTranslatedText().isEmpty() && System.currentTimeMillis() < d) {
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
                Thread.sleep(10)
            }
            assertFalse(miniPopup.isUsingOnlineEngine())
            assertTrue(miniPopup.getTranslatedText().startsWith("ऑफ़लाइन:"))
        } finally {
            miniPopup.dismiss()
            scope.cancel()
        }
    }

    // -------------------------------------------------------------
    // Fix 5: Main Shortcuts Full-Screen Translate Merges Sentences & Auto-Selects Online/Offline
    // -------------------------------------------------------------
    @Test
    fun `Fix 5 - ScreenTranslateController merges broken OCR lines into complete sentences and auto-selects Online or Offline`() {
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val capturedOnlineInputs = mutableListOf<String>()
        val capturedOfflineInputs = mutableListOf<String>()

        val helper = ScreenTranslateHelper(
            identifyLanguageFn = { "en" },
            onlineTranslateFn = { _, text ->
                capturedOnlineInputs.add(text)
                "ऑनलाइन अनुवाद: $text" to "en"
            },
            translateBlockFn = { _, _, text, _ ->
                capturedOfflineInputs.add(text)
                "ऑफ़लाइन अनुवाद: $text"
            }
        )
        val ocrHelper = ScreenOcrHelper(
            customOcrRunner = {
                listOf(
                    ScreenOcrHelper.OcrRawItem("This is the first half of", Rect(60, 120, 740, 165), isLine = true),
                    ScreenOcrHelper.OcrRawItem("an unbroken sentence.", Rect(60, 175, 520, 220), isLine = true)
                ) to emptyList()
            }
        )
        val bmp = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
        val controller = ScreenTranslateController(
            context = appContext,
            serviceScope = scope,
            clipboardManager = clipboard,
            getAccentColor = { Color.CYAN },
            getSavedTargetLanguage = { "Hindi" },
            saveTargetLanguage = {},
            dismissActivePopup = {},
            setHostOverlaysVisible = {},
            onAccessibilityRequired = {},
            nodeExtractor = { emptyList() },
            ocrHelperFactory = { ocrHelper },
            screenBitmapCapturer = { cb -> cb(bmp) },
            translateHelperFactory = { helper }
        )

        try {
            // Internet ON
            ScreenTranslateHelper.testInternetAvailableOverride = true
            controller.start()
            var d = System.currentTimeMillis() + 3000L
            while (capturedOnlineInputs.isEmpty() && System.currentTimeMillis() < d) {
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
                Thread.sleep(10)
            }
            assertTrue(controller.isOnlineModeActive())
            assertTrue(
                "Broken lines should merge into one full sentence before translation, got $capturedOnlineInputs",
                capturedOnlineInputs.any { it == "This is the first half of an unbroken sentence." }
            )
            controller.dismissOverlayIfShowing()

            // Internet OFF
            ScreenTranslateHelper.testInternetAvailableOverride = false
            controller.start()
            d = System.currentTimeMillis() + 3000L
            while (capturedOfflineInputs.isEmpty() && System.currentTimeMillis() < d) {
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
                Thread.sleep(10)
            }
            assertFalse(controller.isOnlineModeActive())
            assertTrue(
                "Offline fallback must also receive merged sentence, got $capturedOfflineInputs",
                capturedOfflineInputs.any { it == "This is the first half of an unbroken sentence." }
            )
        } finally {
            controller.release()
            bmp.recycle()
            scope.cancel()
        }
    }

    // -------------------------------------------------------------
    // Fix 6: Immediate MediaProjection Release on Stop / Save / Delete / Banking App Launch
    // -------------------------------------------------------------
    @Test
    fun `Fix 6 - FloatingAudioRecorder, ScreenRecorderManager, and Banking Shield immediately release MediaProjection`() {
        val unsafeCls = Class.forName("sun.misc.Unsafe")
        val theUnsafe = unsafeCls.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val alloc = unsafeCls.getMethod("allocateInstance", Class::class.java)

        fun setAudioProjection() {
            val projField = FloatingAudioRecorder::class.java.getDeclaredField("mediaProjection").apply { isAccessible = true }
            val dataField = FloatingAudioRecorder::class.java.getDeclaredField("pendingProjectionData").apply { isAccessible = true }
            val codeField = FloatingAudioRecorder::class.java.getDeclaredField("pendingProjectionResultCode").apply { isAccessible = true }
            projField.set(FloatingAudioRecorder, alloc.invoke(theUnsafe, MediaProjection::class.java) as MediaProjection)
            dataField.set(FloatingAudioRecorder, Intent("test"))
            codeField.setInt(FloatingAudioRecorder, Activity.RESULT_OK)
        }

        // 1) Delete immediately releases MediaProjection
        setAudioProjection()
        assertTrue(FloatingAudioRecorder.hasActiveProjection())
        FloatingAudioRecorder.deleteRecording(appContext)
        assertFalse("deleteRecording must immediately release MediaProjection", FloatingAudioRecorder.hasActiveProjection())

        // 2) Save immediately releases MediaProjection
        setAudioProjection()
        assertTrue(FloatingAudioRecorder.hasActiveProjection())
        FloatingAudioRecorder.saveAndStop(appContext)
        assertFalse("saveAndStop must immediately release MediaProjection", FloatingAudioRecorder.hasActiveProjection())

        // 3) Banking / Payment app in foreground immediately releases any idle MediaProjection
        setAudioProjection()
        assertTrue(FloatingAudioRecorder.hasActiveProjection())
        val screenRecorderMgr = ScreenRecorderManager(appContext)
        val mgrProjField = ScreenRecorderManager::class.java.getDeclaredField("mediaProjection").apply { isAccessible = true }
        mgrProjField.set(screenRecorderMgr, alloc.invoke(theUnsafe, MediaProjection::class.java) as MediaProjection)
        assertTrue(screenRecorderMgr.hasActiveProjection())

        var screenProjReleaseCallbackFired = false
        SmartDotAccessibilityService.onReleaseIdleScreenProjectionListener = {
            screenProjReleaseCallbackFired = true
            screenRecorderMgr.releaseProjectionIfIdle()
        }
        val a11yController = Robolectric.buildService(SmartDotAccessibilityService::class.java).create()
        val a11yService = a11yController.get()
        try {
            a11yService.updateBankingShieldForPackage("com.phonepe.app")
            assertFalse(
                "Opening a payment/UPI app must release idle audio recorder MediaProjection",
                FloatingAudioRecorder.hasActiveProjection()
            )
            assertTrue(screenProjReleaseCallbackFired)
            assertFalse(
                "Opening a payment/UPI app must release idle screen recorder MediaProjection",
                screenRecorderMgr.hasActiveProjection()
            )
        } finally {
            a11yController.destroy()
        }
    }

    @Test
    fun `Overlay windows enable FLAG_HARDWARE_ACCELERATED and SafeRippleDrawable renders cleanly on software Canvas`() {
        val ripple = PanelIconStyleHelper.buildBorderlessRippleDrawable(PanelIconStyleHelper.DEFAULT_STYLE)
        assertTrue(ripple is PanelIconStyleHelper.SafeRippleDrawable)

        val softwareBmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        val softwareCanvas = android.graphics.Canvas(softwareBmp)
        assertFalse(softwareCanvas.isHardwareAccelerated)
        ripple.setBounds(0, 0, 48, 48)
        ripple.state = intArrayOf(android.R.attr.state_pressed, android.R.attr.state_enabled)
        ripple.draw(softwareCanvas)
        softwareBmp.recycle()

        val controller = Robolectric.buildService(FloatingService::class.java).create()
        val service = controller.get()
        try {
            val setupDotMethod = FloatingService::class.java
                .getDeclaredMethod("setupFloatingWidget")
                .apply { isAccessible = true }
            val floatingParamsField = FloatingService::class.java
                .getDeclaredField("params")
                .apply { isAccessible = true }
            setupDotMethod.invoke(service)
            val lp = floatingParamsField.get(service) as WindowManager.LayoutParams
            assertTrue(
                "Overlay WindowManager.LayoutParams must include FLAG_HARDWARE_ACCELERATED",
                (lp.flags and WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED) != 0
            )
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `UX Fix 1 - 24dp bottom handle closes on 35dp first swipe and side-edge drag or flick minimizes cleanly`() {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val fwm = FloatingWindowManager(appContext, wm)
        try {
            val density = appContext.resources.displayMetrics.density
            // 1) 24dp bottom handle + 35dp upward swipe closes immediately
            val win = FloatingMiniApps.openFloatingBrowser(
                context = appContext,
                manager = fwm,
                accentColor = Color.CYAN,
                initialUrl = "https://example.com"
            )!!
            val handleBar = win.rootView.findViewWithTag<View>("fw_bottom_handle_floating_browser")
            assertNotNull(handleBar)
            assertEquals((24 * density).toInt(), handleBar.layoutParams.height)

            val root = win.rootView as BottomEdgeSwipeLinearLayout
            val w = win.layoutParams.width.coerceAtLeast((280 * density).toInt())
            val h = win.layoutParams.height.coerceAtLeast((360 * density).toInt())
            root.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, w, h)

            val startX = w * 0.5f
            val startY = h - (10f * density)
            val dyClose = -(38f * density)
            root.dispatchTouchEvent(MotionEvent.obtain(10L, 10L, MotionEvent.ACTION_DOWN, startX, startY, 0))
            root.dispatchTouchEvent(MotionEvent.obtain(10L, 28L, MotionEvent.ACTION_MOVE, startX, startY + dyClose, 0))
            root.dispatchTouchEvent(MotionEvent.obtain(10L, 40L, MotionEvent.ACTION_UP, startX, startY + dyClose, 0))
            assertFalse("First 38dp bottom upward swipe must close floating window", fwm.hasWindow("floating_browser"))

            // 2) Side-edge quick flick via title bar minimizes cleanly to RIGHT bubble
            val win2 = FloatingMiniApps.openFloatingBrowser(
                context = appContext,
                manager = fwm,
                accentColor = Color.CYAN,
                initialUrl = "https://example.com"
            )!!
            val titleBar = win2.rootView.findViewWithTag<View>("fw_title_bar_floating_browser")!!
            win2.layoutParams.x = 120
            titleBar.dispatchTouchEvent(MotionEvent.obtain(100L, 100L, MotionEvent.ACTION_DOWN, 200f, 30f, 0))
            titleBar.dispatchTouchEvent(MotionEvent.obtain(100L, 115L, MotionEvent.ACTION_MOVE, 200f + (55f * density), 30f, 0))
            titleBar.dispatchTouchEvent(MotionEvent.obtain(100L, 130L, MotionEvent.ACTION_UP, 200f + (100f * density), 30f, 0))
            assertTrue("Fast right horizontal flick on header must minimize to right edge bubble", win2.isMinimized)
            assertEquals(FloatingWindowManager.EdgeDockSide.RIGHT, win2.edgeDockSide)

            // 3) Restoring bubble then swiping outward from left edge minimizes to LEFT bubble
            fwm.restoreFromBubble(win2)
            assertFalse(win2.isMinimized)
            val root2 = win2.rootView as BottomEdgeSwipeLinearLayout
            root2.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
            )
            root2.layout(0, 0, w, h)
            val edgeX = 6f * density
            val edgeY = h * 0.4f
            root2.dispatchTouchEvent(MotionEvent.obtain(200L, 200L, MotionEvent.ACTION_DOWN, edgeX, edgeY, 0))
            root2.dispatchTouchEvent(MotionEvent.obtain(200L, 220L, MotionEvent.ACTION_MOVE, edgeX - (36f * density), edgeY, 0))
            root2.dispatchTouchEvent(MotionEvent.obtain(200L, 235L, MotionEvent.ACTION_UP, edgeX - (36f * density), edgeY, 0))
            assertTrue("Left-edge outward swipe must minimize to left edge bubble", win2.isMinimized)
            assertEquals(FloatingWindowManager.EdgeDockSide.LEFT, win2.edgeDockSide)
        } finally {
            fwm.closeAllWindows()
        }
    }

    @Test
    fun `UX Fix 2 - Floating ChatGPT uses Mobile Chrome UA, disabled wide viewport, textZoom 145, and MutationObserver 21px-18px CSS`() {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val fwm = FloatingWindowManager(appContext, wm)
        try {
            val win = FloatingMiniApps.openChatGptInBrowser(
                context = appContext,
                manager = fwm,
                accentColor = Color.CYAN,
                text = "Hello",
                question = ""
            )!!
            val webView = findFirstWebView(win.rootView)!!
            assertFalse("useWideViewPort must be false", webView.settings.useWideViewPort)
            assertFalse("loadWithOverviewMode must be false", webView.settings.loadWithOverviewMode)
            assertTrue(
                "User-Agent must be Android Mobile Chrome",
                webView.settings.userAgentString.contains("Android") &&
                    webView.settings.userAgentString.contains("Mobile")
            )
            assertEquals(145, webView.settings.textZoom)
            assertTrue(FloatingMiniApps.CHATGPT_MOBILE_LOCK_JS.contains("MutationObserver"))
            assertTrue(FloatingMiniApps.CHATGPT_MOBILE_LOCK_JS.contains("html { font-size: 21px !important"))
            assertTrue(FloatingMiniApps.CHATGPT_MOBILE_LOCK_JS.contains("font-size: 18px !important"))
            assertTrue(FloatingMiniApps.CHATGPT_MOBILE_LOCK_JS.contains("line-height: 1.55 !important"))
            assertTrue(FloatingMiniApps.CHATGPT_MOBILE_LOCK_JS.contains("overflow-x: hidden !important"))

            val aiWin = FloatingMiniApps.openFloatingAiWebWindow(
                context = appContext,
                manager = fwm,
                accentColor = Color.CYAN,
                aiModeId = "chatgpt"
            )!!
            val aiWebView = findFirstWebView(aiWin.rootView)!!
            assertEquals(145, aiWebView.settings.textZoom)
            assertFalse(aiWebView.settings.useWideViewPort)
            assertFalse(aiWebView.settings.loadWithOverviewMode)
        } finally {
            fwm.closeAllWindows()
        }
    }

    @Test
    fun `UX Fix 3 - Online Offline status badge and text indicators are completely removed across all translators`() {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val helper = ScreenTranslateHelper(
            identifyLanguageFn = { "en" },
            onlineTranslateFn = { _, text -> "ऑनलाइन: $text" to "en" },
            translateBlockFn = { _, _, text, _ -> "ऑफ़लाइन: $text" }
        )
        val ocrHelper = ScreenOcrHelper(
            customOcrRunner = {
                listOf(
                    ScreenOcrHelper.OcrRawItem("Good morning", Rect(40, 120, 360, 170), isLine = true)
                ) to emptyList()
            }
        )
        val bmp = Bitmap.createBitmap(480, 800, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }

        try {
            ScreenTranslateHelper.testInternetAvailableOverride = true

            // 1) MiniTextTranslatePopupOverlay: no Online/Offline badge
            val miniPopup = MiniTextTranslatePopupOverlay(appContext, wm, clipboard) { helper }
            miniPopup.show("Hello world", Color.CYAN, scope)
            val miniRoot = miniPopup.getOverlayRootView()!!
            assertEquals(null, miniRoot.findViewWithTag<TextView>("mini_translate_mode_badge"))
            miniPopup.dismiss()
            assertEquals(null, miniPopup.getOverlayRootView())

            // 2) ImageRegionTranslateOverlay: no Online/Offline badge
            val regionOverlay = ImageRegionTranslateOverlay(appContext, wm, clipboard, { ocrHelper }, { helper })
            regionOverlay.show(bmp, accentColor = Color.CYAN, serviceScope = scope)
            val regionRoot = regionOverlay.getOverlayRootView()!!
            assertEquals(null, regionRoot.findViewWithTag<TextView>("region_translate_mode_badge"))
            regionOverlay.dismiss()
            assertEquals(null, regionOverlay.getOverlayRootView())

            // 3) Full-Screen Translate (InlineTextOverlayController): mode pill remains View.GONE
            val screenTranslateController = ScreenTranslateController(
                context = appContext,
                serviceScope = scope,
                clipboardManager = clipboard,
                getAccentColor = { Color.CYAN },
                getSavedTargetLanguage = { "Hindi" },
                saveTargetLanguage = {},
                dismissActivePopup = {},
                setHostOverlaysVisible = {},
                onAccessibilityRequired = {},
                nodeExtractor = { emptyList() },
                ocrHelperFactory = { ocrHelper },
                screenBitmapCapturer = { cb -> cb(bmp) },
                translateHelperFactory = { helper }
            )
            screenTranslateController.start()
            val deadline = System.currentTimeMillis() + 3000L
            while (!screenTranslateController.isOverlayShowing() && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
                Thread.sleep(10)
            }
            assertTrue(screenTranslateController.isOverlayShowing())
            val overlayCtrl = ScreenTranslateController::class.java
                .getDeclaredField("overlayController")
                .apply { isAccessible = true }
                .get(screenTranslateController) as InlineTextOverlayController
            val fullRoot = InlineTextOverlayController::class.java
                .getDeclaredField("overlayView")
                .apply { isAccessible = true }
                .get(overlayCtrl) as View
            val fullModeBadge = fullRoot.findViewById<TextView>(R.id.btn_inline_translate_mode)
            assertNotNull(fullModeBadge)
            assertEquals(View.GONE, fullModeBadge.visibility)
            screenTranslateController.release()
        } finally {
            bmp.recycle()
            scope.cancel()
        }
    }

    @Test
    fun `SurfaceSyncGroup Fix - Suppresses redundant updateViewLayout, skips A11y re-stacking, prewarms WebViews, and sets overlay titles`() {
        val controller = Robolectric.buildService(FloatingService::class.java).create()
        val service = controller.get()
        try {
            ShadowLooper.idleMainLooper()
            val setupDotMethod = FloatingService::class.java
                .getDeclaredMethod("setupFloatingWidget")
                .apply { isAccessible = true }
            val setupSidebarMethod = FloatingService::class.java
                .getDeclaredMethod("setupSidebarWidget", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
            val ensureMethod = FloatingService::class.java
                .getDeclaredMethod("ensureEdgeSidebarVisibleForSystemUi")
                .apply { isAccessible = true }
            val sidebarOwnerField = FloatingService::class.java
                .getDeclaredField("sidebarViewOwnerWm")
                .apply { isAccessible = true }
            val floatingOwnerField = FloatingService::class.java
                .getDeclaredField("floatingViewOwnerWm")
                .apply { isAccessible = true }
            val sidebarParamsField = FloatingService::class.java
                .getDeclaredField("sidebarParams")
                .apply { isAccessible = true }
            val dotParamsField = FloatingService::class.java
                .getDeclaredField("params")
                .apply { isAccessible = true }
            val cachedBrowserField = FloatingService::class.java
                .getDeclaredField("cachedBrowserWebView")
                .apply { isAccessible = true }
            val cachedGoogleAiField = FloatingService::class.java
                .getDeclaredField("cachedGoogleAiWebView")
                .apply { isAccessible = true }

            // 1) Staggered WebView prewarming completed on idleMainLooper
            assertNotNull("cachedBrowserWebView must be prewarmed", cachedBrowserField.get(service))
            assertNotNull("cachedGoogleAiWebView must be prewarmed", cachedGoogleAiField.get(service))

            // 2) Attach dot and sidebar and verify explicit WindowManager titles (no anonymous VRI[])
            setupDotMethod.invoke(service)
            setupSidebarMethod.invoke(service, Configuration.ORIENTATION_PORTRAIT)
            val dotLp = dotParamsField.get(service) as WindowManager.LayoutParams
            val sidebarLp = sidebarParamsField.get(service) as WindowManager.LayoutParams
            assertEquals("SmartDotFloatingDot", dotLp.title.toString())
            assertEquals("SmartDotEdgeSidebar", sidebarLp.title.toString())

            // 3) Repeated SystemUI events with unchanged bounds must NOT call updateViewLayout
            val realWm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            var updateCount = 0
            var removeCount = 0
            var addCount = 0
            val countingWm = java.lang.reflect.Proxy.newProxyInstance(
                WindowManager::class.java.classLoader,
                arrayOf(WindowManager::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "updateViewLayout" -> updateCount++
                    "removeView" -> removeCount++
                    "addView" -> addCount++
                }
                if (args == null) method.invoke(realWm) else method.invoke(realWm, *args)
            } as WindowManager

            sidebarOwnerField.set(service, countingWm)
            ensureMethod.invoke(service)
            ensureMethod.invoke(service)
            assertEquals("Unchanged SystemUI bounds must produce 0 redundant updateViewLayout calls", 0, updateCount)

            // 4) Accessibility-overlay dot/sidebar must NOT remove/re-add during reassertSidebarAndDotOnTop()
            floatingOwnerField.set(service, countingWm)
            removeCount = 0
            addCount = 0
            service.reassertSidebarAndDotOnTop()
            ShadowLooper.idleMainLooper()
            assertEquals("Accessibility-layered dot/sidebar must not removeView on window order change", 0, removeCount)
            assertEquals("Accessibility-layered dot/sidebar must not addView on window order change", 0, addCount)

            // Restore real WM owner before destroy()
            floatingOwnerField.set(service, realWm)
            sidebarOwnerField.set(service, realWm)

            // 5) FloatingWindowManager windows carry explicit title
            val fwm = FloatingWindowManager(appContext, realWm)
            try {
                val win = FloatingMiniApps.openFloatingNotes(appContext, fwm, CoroutineScope(Dispatchers.Main + Job()), Color.CYAN)!!
                assertEquals("SmartDotWindow_floating_notes", win.layoutParams.title.toString())
            } finally {
                fwm.closeAllWindows()
            }
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `Five Fixes - Borderless windows, single-pane WhatsApp, and Notification Shade Accessibility overlays`() {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val fwm = FloatingWindowManager(appContext, wm)
        try {
            // 1) Floating windows have no outer border stroke & Floating Browser container has 0 left/top/right padding, keeping bottom handle
            val browserWin = FloatingMiniApps.openFloatingBrowser(
                context = appContext,
                manager = fwm,
                accentColor = Color.CYAN,
                initialUrl = "https://example.com"
            )!!
            val bg = browserWin.rootView.background as android.graphics.drawable.GradientDrawable
            assertEquals(Color.parseColor("#161822"), bg.color!!.defaultColor)
            val browserContainer = browserWin.contentHost.getChildAt(0)
            assertEquals(0, browserContainer.paddingLeft)
            assertEquals(0, browserContainer.paddingTop)
            assertEquals(0, browserContainer.paddingRight)
            assertNotNull(browserWin.rootView.findViewWithTag<View>("fw_bottom_handle_floating_browser"))

            // Check no stroke pixel by checking drawable intrinsic/stroke via constantState reflection
            val gdState = bg.constantState
            if (gdState != null) {
                val strokeField = runCatching {
                    gdState.javaClass.getDeclaredField("mStrokeWidth").apply { isAccessible = true }
                }.getOrNull()
                if (strokeField != null) {
                    assertTrue("Floating window border stroke must be removed (<= 0)", strokeField.getInt(gdState) <= 0)
                }
            }

            // 2) Floating WhatsApp configures mobile textZoom 125 & single-pane mobile CSS/navigation
            val waWin = FloatingMiniApps.openFloatingSocialApp(appContext, fwm, Color.GREEN, "whatsapp")!!
            val waWebView = findFirstWebView(waWin.rootView)!!
            assertEquals(125, waWebView.settings.textZoom)
            assertFalse(waWebView.settings.useWideViewPort)
            assertFalse(waWebView.settings.loadWithOverviewMode)
            assertEquals(FloatingMiniApps.WHATSAPP_CHROME_DESKTOP_UA, waWebView.settings.userAgentString)
            assertTrue(FloatingMiniApps.WHATSAPP_MOBILE_RESPONSIVE_JS.contains("data-sd-wa-pane"))
            assertTrue(FloatingMiniApps.WHATSAPP_MOBILE_RESPONSIVE_JS.contains("100vw"))
            assertTrue(FloatingMiniApps.WHATSAPP_MOBILE_RESPONSIVE_JS.contains("__sdWaMobileBackBtn"))
            assertTrue(FloatingMiniApps.WHATSAPP_MOBILE_RESPONSIVE_JS.contains("__smartDotWaGoBackToList"))
        } finally {
            fwm.closeAllWindows()
        }

        // 3) Notification Shade / Quick Settings Accessibility Overlay routing
        val a11yController = Robolectric.buildService(SmartDotAccessibilityService::class.java).create()
        val a11yService = a11yController.get()
        SmartDotAccessibilityService.setInstanceForTest(a11yService)
        val a11yFwm = FloatingWindowManager(appContext, wm)
        val inlineOverlay = InlineTextOverlayController(appContext, wm)
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val miniTranslate = MiniTextTranslatePopupOverlay(appContext, wm, clipboard) {
            ScreenTranslateHelper(
                identifyLanguageFn = { "en" },
                onlineTranslateFn = { _, t -> "नमस्ते" to "en" },
                translateBlockFn = { _, _, t, _ -> "नमस्ते" }
            )
        }
        val scope = CoroutineScope(Dispatchers.Main + Job())
        try {
            val (resolvedWm, resolvedType) = SmartDotAccessibilityService.resolveTopOverlayTarget(wm)
            assertNotNull(resolvedWm)
            assertEquals(
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                resolvedType
            )

            // Floating AI / Browser window opens with TYPE_ACCESSIBILITY_OVERLAY above Notification Shade
            val aiWin = FloatingMiniApps.openChatGptInBrowser(
                context = appContext,
                manager = a11yFwm,
                accentColor = Color.CYAN,
                text = "Summarize notification"
            )!!
            assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, aiWin.layoutParams.type)

            // Inline OCR & Mini Translate overlays also resolve TYPE_ACCESSIBILITY_OVERLAY
            inlineOverlay.showCopyOverlay(
                nodes = listOf(SmartDotAccessibilityService.ScreenTextNode(0, "Wi-Fi", Rect(20, 40, 120, 80))),
                accentColor = Color.CYAN,
                onCopyClicked = {},
                onRescanRequested = {},
                onDismiss = {}
            )
            val inlineView = InlineTextOverlayController::class.java
                .getDeclaredField("overlayView")
                .apply { isAccessible = true }
                .get(inlineOverlay) as View
            assertEquals(
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                (inlineView.layoutParams as WindowManager.LayoutParams).type
            )

            miniTranslate.show("Turn off Bluetooth", Color.CYAN, scope)
            val miniRoot = miniTranslate.getOverlayRootView()!!
            assertEquals(
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                (miniRoot.layoutParams as WindowManager.LayoutParams).type
            )
            assertTrue("isSystemUiPackage recognizes SystemUI", SmartDotAccessibilityService.isSystemUiPackage("com.android.systemui"))
        } finally {
            miniTranslate.dismiss()
            inlineOverlay.dismiss()
            a11yFwm.closeAllWindows()
            scope.cancel()
            a11yController.destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun `Non-alphabetic nodes skip ML Kit native translator to avoid unnecessary mlock loads`() {
        var mlKitTranslateCalls = 0
        var mlKitLangIdCalls = 0
        var onlineCalls = 0
        val helper = ScreenTranslateHelper(
            identifyLanguageFn = {
                mlKitLangIdCalls++
                "en"
            },
            translateBlockFn = { _, _, text, _ ->
                mlKitTranslateCalls++
                "OFF:$text"
            },
            onlineTranslateFn = { _, text ->
                onlineCalls++
                "ON:$text" to "en"
            }
        )

        val nodes = listOf(
            SmartDotAccessibilityService.ScreenTextNode(0, "18:02", Rect(10, 10, 100, 40)),
            SmartDotAccessibilityService.ScreenTextNode(1, "100%", Rect(120, 10, 200, 40)),
            SmartDotAccessibilityService.ScreenTextNode(2, "•••", Rect(220, 10, 280, 40)),
            SmartDotAccessibilityService.ScreenTextNode(3, "Hello", Rect(10, 60, 160, 100))
        )

        val onlineResults = runBlocking { helper.translateNodesBulk(nodes, "Hindi", preferOnline = true) }
        assertEquals(listOf("18:02", "100%", "•••", "ON:Hello"), onlineResults.map { it.result.translatedText })
        assertEquals("Only alphabetic nodes should hit online translator", 1, onlineCalls)
        assertEquals(0, mlKitTranslateCalls)
        assertEquals(0, mlKitLangIdCalls)

        val offlinePunctuation = runBlocking {
            helper.translateTextDetailed("98.6% | +123", "Hindi", preferOnline = false)
        }
        assertEquals("98.6% | +123", offlinePunctuation.translatedText)
        assertEquals(0, mlKitTranslateCalls)
        assertEquals(0, mlKitLangIdCalls)

        val gtxUrl = ScreenTranslateHelper.buildGtxTranslateUrl("hi", "Hello world")
        assertTrue(gtxUrl.startsWith("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=hi&dt=t&q="))

        helper.close()
    }

    @Test
    fun `Three Bug Fixes - Sidebar & Dot single taps open menu under AccessibilityService, zero dim on translate overlays`() {
        val a11yController = Robolectric.buildService(SmartDotAccessibilityService::class.java).create()
        val a11yService = a11yController.get()
        SmartDotAccessibilityService.setInstanceForTest(a11yService)

        val controller = Robolectric.buildService(FloatingService::class.java).create().startCommand(0, 1)
        val service = controller.get()
        try {
            ShadowLooper.idleMainLooper()
            val floatingViewField = FloatingService::class.java.getDeclaredField("floatingView").apply { isAccessible = true }
            val sidebarViewField = FloatingService::class.java.getDeclaredField("sidebarView").apply { isAccessible = true }
            val activePopupField = FloatingService::class.java.getDeclaredField("activePopupWindow").apply { isAccessible = true }

            val floatingView = floatingViewField.get(service) as View
            val sidebarView = sidebarViewField.get(service) as View
            val imgDot = floatingView.findViewById<View>(R.id.img_floating_dot)

            // 1) Floating Dot tap with slight 18px thumb wobble still opens Floating Shortcuts Menu
            val t1 = 10_000L
            imgDot.dispatchTouchEvent(MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, 50f, 50f, 0))
            imgDot.dispatchTouchEvent(MotionEvent.obtain(t1, t1 + 30L, MotionEvent.ACTION_MOVE, 64f, 60f, 0))
            imgDot.dispatchTouchEvent(MotionEvent.obtain(t1, t1 + 70L, MotionEvent.ACTION_UP, 64f, 60f, 0))
            ShadowLooper.idleMainLooper()
            val dotPopup = activePopupField.get(service) as? android.widget.PopupWindow
            assertNotNull("Floating dot tap must open shortcuts menu", dotPopup)
            assertTrue("Floating dot shortcuts menu must be showing", dotPopup!!.isShowing)
            assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, dotPopup.windowLayoutType)
            dotPopup.dismiss()
            assertFalse(dotPopup.isShowing)

            // 2) Edge Sidebar tap (even at 240ms with slight jitter under 80px) opens Floating Shortcuts Menu
            val t2 = 12_000L
            sidebarView.dispatchTouchEvent(MotionEvent.obtain(t2, t2, MotionEvent.ACTION_DOWN, 1060f, 600f, 0))
            sidebarView.dispatchTouchEvent(MotionEvent.obtain(t2, t2 + 120L, MotionEvent.ACTION_MOVE, 1040f, 615f, 0))
            sidebarView.dispatchTouchEvent(MotionEvent.obtain(t2, t2 + 240L, MotionEvent.ACTION_UP, 1040f, 615f, 0))
            ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
            val sidebarPopup = activePopupField.get(service) as? android.widget.PopupWindow
            assertNotNull("Edge sidebar tap must open shortcuts menu", sidebarPopup)
            assertTrue("Edge sidebar shortcuts menu must be showing", sidebarPopup!!.isShowing)
            sidebarPopup.dismiss()

            // 3) Locked Floating Dot tap also opens shortcuts menu
            appContext.getSharedPreferences("smart_dot_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("dot_position_locked", true)
                .commit()
            val t3 = 14_000L
            imgDot.dispatchTouchEvent(MotionEvent.obtain(t3, t3, MotionEvent.ACTION_DOWN, 50f, 50f, 0))
            imgDot.dispatchTouchEvent(MotionEvent.obtain(t3, t3 + 80L, MotionEvent.ACTION_UP, 66f, 58f, 0))
            ShadowLooper.idleMainLooper()
            val lockedDotPopup = activePopupField.get(service) as? android.widget.PopupWindow
            assertNotNull("Locked floating dot tap must open shortcuts menu", lockedDotPopup)
            assertTrue(lockedDotPopup!!.isShowing)
            lockedDotPopup.dismiss()

            // 4) Translation overlays have Color.TRANSPARENT scrim, dimAmount == 0f, and no FLAG_DIM_BEHIND
            val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val scope = CoroutineScope(Dispatchers.Main + Job())
            val helper = ScreenTranslateHelper(
                identifyLanguageFn = { "en" },
                onlineTranslateFn = { _, text -> "ऑनलाइन: $text" to "en" },
                translateBlockFn = { _, _, text, _ -> "ऑफ़लाइन: $text" }
            )
            val miniOverlay = MiniTextTranslatePopupOverlay(appContext, wm, clipboard) { helper }
            miniOverlay.show("Crystal clear background", Color.CYAN, scope)
            val miniRoot = miniOverlay.getOverlayRootView()!!
            val miniBg = miniRoot.background as android.graphics.drawable.ColorDrawable
            assertEquals(Color.TRANSPARENT, miniBg.color)
            val miniLp = miniRoot.layoutParams as WindowManager.LayoutParams
            assertEquals(0f, miniLp.dimAmount, 0.001f)
            assertEquals(0, miniLp.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            miniOverlay.dismiss()

            val ocrHelper = ScreenOcrHelper(
                customOcrRunner = {
                    listOf(ScreenOcrHelper.OcrRawItem("Bright screen", Rect(20, 20, 240, 60), isLine = true)) to emptyList()
                }
            )
            val bmp = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)
            val regionOverlay = ImageRegionTranslateOverlay(appContext, wm, clipboard, { ocrHelper }, { helper })
            regionOverlay.show(bmp, accentColor = Color.CYAN, serviceScope = scope)
            val regionRoot = regionOverlay.getOverlayRootView()!!
            val regionBg = regionRoot.background as android.graphics.drawable.ColorDrawable
            assertEquals(Color.TRANSPARENT, regionBg.color)
            val regionLp = regionRoot.layoutParams as WindowManager.LayoutParams
            assertEquals(0f, regionLp.dimAmount, 0.001f)
            assertEquals(0, regionLp.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            regionOverlay.dismiss()
            bmp.recycle()
            scope.cancel()
        } finally {
            controller.destroy()
            SmartDotAccessibilityService.setInstanceForTest(null)
            a11yController.destroy()
        }
    }

    @Test
    fun `Anchored Translation Popup - Positions dynamically above or below selectionBounds, clamps margins, and drags smoothly`() {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val density = appContext.resources.displayMetrics.density.coerceAtLeast(1f)
        val screenW = appContext.resources.displayMetrics.widthPixels
        val margin12 = (12f * density).toInt()
        val gap8 = (8f * density).toInt()

        val helper = ScreenTranslateHelper(
            identifyLanguageFn = { "en" },
            onlineTranslateFn = { _, _ -> "अनुवादित पाठ" to "en" },
            translateBlockFn = { _, _, text, _ -> "अनुवाद: $text" }
        )
        ScreenTranslateHelper.testInternetAvailableOverride = true

        val mini = MiniTextTranslatePopupOverlay(appContext, wm, clipboard) { helper }
        val regionOcr = ScreenOcrHelper(
            customOcrRunner = {
                listOf(ScreenOcrHelper.OcrRawItem("Selected box", Rect(10, 10, 160, 40), isLine = true)) to emptyList()
            }
        )
        val region = ImageRegionTranslateOverlay(appContext, wm, clipboard, { regionOcr }, { helper })
        val sampleBmp = Bitmap.createBitmap(200, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }

        try {
            // 1) Text selection in mid-screen -> places directly ABOVE selectionBounds with Gravity.TOP | Gravity.START
            val midWordBounds = Rect(64, 340, 220, 384)
            mini.show("Hello", Color.CYAN, scope, selectionBounds = midWordBounds)
            val deadline1 = System.currentTimeMillis() + 3000L
            while (mini.getTranslatedText().isEmpty() && System.currentTimeMillis() < deadline1) {
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
                Thread.sleep(10)
            }
            val miniRoot = mini.getOverlayRootView()!!
            val lpMid = miniRoot.layoutParams as WindowManager.LayoutParams
            assertEquals(android.view.Gravity.TOP or android.view.Gravity.START, lpMid.gravity)
            assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, lpMid.width)
            assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, lpMid.height)
            assertEquals(0f, lpMid.dimAmount, 0.001f)
            assertEquals(0, lpMid.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            assertEquals(midWordBounds.left, lpMid.x)
            val measuredMidH = miniRoot.measuredHeight.coerceAtLeast(1)
            assertEquals(midWordBounds.top - measuredMidH - gap8, lpMid.y)

            // Dragging updates WindowManager.LayoutParams x/y cleanly
            val wrapper = (miniRoot as ViewGroup).getChildAt(0)
            val startX = lpMid.x
            val startY = lpMid.y
            val tDown = 1000L
            wrapper.dispatchTouchEvent(MotionEvent.obtain(tDown, tDown, MotionEvent.ACTION_DOWN, 100f, 300f, 0))
            wrapper.dispatchTouchEvent(MotionEvent.obtain(tDown, tDown + 40L, MotionEvent.ACTION_MOVE, 130f, 345f, 0))
            wrapper.dispatchTouchEvent(MotionEvent.obtain(tDown, tDown + 80L, MotionEvent.ACTION_UP, 130f, 345f, 0))
            assertTrue("Popup must be draggable horizontally", lpMid.x > startX)
            assertTrue("Popup must be draggable vertically", lpMid.y > startY)
            mini.dismiss()

            // 2) Text selection near top status bar & right screen edge -> flips BELOW selectionBounds and clamps x within 12dp
            val topRightBounds = Rect(screenW - 20, 28, screenW - 2, 64)
            mini.show("Corner", Color.CYAN, scope, selectionBounds = topRightBounds)
            val deadline2 = System.currentTimeMillis() + 3000L
            while (mini.getTranslatedText().isEmpty() && System.currentTimeMillis() < deadline2) {
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
                Thread.sleep(10)
            }
            val topRightRoot = mini.getOverlayRootView()!!
            val lpTopRight = topRightRoot.layoutParams as WindowManager.LayoutParams
            val popupW = topRightRoot.measuredWidth.coerceAtLeast(1)
            assertEquals(topRightBounds.bottom + gap8, lpTopRight.y)
            assertEquals((screenW - popupW - margin12).coerceAtLeast(margin12), lpTopRight.x)
            mini.dismiss()

            // 3) ScreenTextCopyController cutout region translation positions ImageRegionTranslateOverlay at cutout bounds
            val copyCtrl = ScreenTextCopyController(
                context = appContext,
                serviceScope = scope,
                clipboardManager = clipboard,
                getAccentColor = { Color.CYAN },
                dismissActivePopup = {},
                setHostOverlaysVisible = {},
                onAccessibilityRequired = {},
                ocrHelperFactory = { regionOcr },
                translateHelperFactory = { helper },
                screenBitmapCapturer = { cb -> cb(sampleBmp) }
            )
            copyCtrl.setRetainedBitmapForTest(sampleBmp)
            val cutoutMethod = ScreenTextCopyController::class.java.getDeclaredMethod(
                "launchFloatingGoogleTranslateCutout",
                android.graphics.RectF::class.java,
                List::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            ).apply { isAccessible = true }
            cutoutMethod.invoke(
                copyCtrl,
                android.graphics.RectF(42f, 520f, 220f, 640f),
                emptyList<SmartDotAccessibilityService.ScreenTextNode>(),
                screenW,
                appContext.resources.displayMetrics.heightPixels
            )
            val regOverlay = copyCtrl.getImageRegionTranslateOverlay()!!
            val deadline3 = System.currentTimeMillis() + 3000L
            while (regOverlay.getCombinedTranslatedText().isBlank() && System.currentTimeMillis() < deadline3) {
                ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS)
                Thread.sleep(10)
            }
            val regRoot = regOverlay.getOverlayRootView()!!
            val regLp = regRoot.layoutParams as WindowManager.LayoutParams
            assertEquals(android.view.Gravity.TOP or android.view.Gravity.START, regLp.gravity)
            assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, regLp.width)
            assertEquals(42, regLp.x)
            assertEquals(520 - regRoot.measuredHeight - gap8, regLp.y)
            copyCtrl.release()
            regOverlay.dismiss()

            // Also verify direct ImageRegionTranslateOverlay near top edge flips below region bounds
            region.show(sampleBmp, accentColor = Color.CYAN, serviceScope = scope, selectionBounds = Rect(24, 30, 220, 140))
            val regTopLp = region.getOverlayRootView()!!.layoutParams as WindowManager.LayoutParams
            assertEquals(140 + gap8, regTopLp.y)
            assertEquals(24, regTopLp.x)
            region.dismiss()
        } finally {
            mini.dismiss()
            region.dismiss()
            sampleBmp.recycle()
            scope.cancel()
        }
    }

    @Test
    fun `Double-Tap Inside Selection Box - Selects intersecting OCR words in reading order and clears cutout`() {
        val view = InlineTextSelectionView(appContext).apply {
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        }
        val viewW = 800
        val viewH = 1400
        view.measure(
            View.MeasureSpec.makeMeasureSpec(viewW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(viewH, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, viewW, viewH)

        val nodes = listOf(
            SmartDotAccessibilityService.ScreenTextNode(1, "world", Rect(220, 200, 340, 240)),
            SmartDotAccessibilityService.ScreenTextNode(2, "Hello", Rect(100, 200, 200, 240)),
            SmartDotAccessibilityService.ScreenTextNode(3, "again", Rect(100, 260, 220, 300)),
            SmartDotAccessibilityService.ScreenTextNode(4, "outside", Rect(600, 900, 740, 940))
        )
        var capturedSelectionText = ""
        var cutoutCleared = false
        view.configureCopyMode(
            nodes = nodes,
            accentColor = Color.CYAN,
            onCopySelectionChanged = { text, _ -> capturedSelectionText = text },
            onScrollDismissRequested = {},
            onCutoutChanged = { rect -> if (rect == null) cutoutCleared = true }
        )

        val cutoutField = InlineTextSelectionView::class.java
            .getDeclaredField("cutoutRect")
            .apply { isAccessible = true }
        val activeBox = android.graphics.RectF(80f, 180f, 380f, 320f)
        cutoutField.set(view, activeBox)

        // Double-tap inside cutout via GestureDetector
        val down1 = MotionEvent.obtain(100L, 100L, MotionEvent.ACTION_DOWN, 200f, 250f, 0)
        val up1 = MotionEvent.obtain(100L, 120L, MotionEvent.ACTION_UP, 200f, 250f, 0)
        val down2 = MotionEvent.obtain(160L, 160L, MotionEvent.ACTION_DOWN, 200f, 250f, 0)
        val up2 = MotionEvent.obtain(160L, 180L, MotionEvent.ACTION_UP, 200f, 250f, 0)
        view.onTouchEvent(down1)
        view.onTouchEvent(up1)
        view.onTouchEvent(down2)
        view.onTouchEvent(up2)
        ShadowLooper.idleMainLooper(350, TimeUnit.MILLISECONDS)

        assertTrue("Cutout must clear after double-tap converts to text selection", cutoutCleared)
        assertEquals(null, cutoutField.get(view))
        assertTrue(
            "Expected intersecting words in reading order, got '$capturedSelectionText'",
            capturedSelectionText.contains("Hello") &&
                capturedSelectionText.contains("world") &&
                capturedSelectionText.contains("again") &&
                !capturedSelectionText.contains("outside")
        )
        assertTrue(
            "Reading order should place Hello before world and again",
            capturedSelectionText.indexOf("Hello") < capturedSelectionText.indexOf("world") &&
                capturedSelectionText.indexOf("world") < capturedSelectionText.indexOf("again")
        )
        down1.recycle(); up1.recycle(); down2.recycle(); up2.recycle()
    }

    @Test
    fun `Request B Fix 1 - Full-screen translate clamps right edge to 8dp and lower-half selection keeps popups and toolbar anchored at selectionBounds`() {
        val density = appContext.resources.displayMetrics.density.coerceAtLeast(1f)
        val margin8 = 8f * density
        val viewW = appContext.resources.displayMetrics.widthPixels
        val viewH = appContext.resources.displayMetrics.heightPixels

        // 1) InlineTextSelectionView clamps wide translate node strictly inside 8dp left/right margins and avoids overlap
        val translateView = InlineTextSelectionView(appContext)
        translateView.measure(
            View.MeasureSpec.makeMeasureSpec(viewW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(viewH, View.MeasureSpec.EXACTLY)
        )
        translateView.layout(0, 0, viewW, viewH)
        val wideNode = SmartDotAccessibilityService.ScreenTextNode(
            id = 10,
            text = "This is a very long translated sentence that must wrap cleanly inside the visible screen width without clipping on the right edge",
            boundsInScreen = Rect(viewW - 40, 200, viewW + 300, 250)
        )
        translateView.configureTranslateMode(
            accentColor = Color.CYAN,
            onCopySelectionChanged = { _, _ -> },
            onScrollDismissRequested = {}
        )
        translateView.setBulkTranslations(
            listOf(
                ScreenTranslateHelper.TranslatedNode(
                    node = wideNode,
                    result = ScreenTranslateHelper.TranslationResult(
                        originalText = wideNode.text,
                        translatedText = wideNode.text,
                        sourceLanguageTag = "en",
                        targetLanguageTag = "hi"
                    )
                )
            )
        )
        val mappedField = InlineTextSelectionView::class.java
            .getDeclaredField("renderedTranslatedLabels")
            .apply { isAccessible = true }
        val mappedList = mappedField.get(translateView) as List<*>
        assertEquals(1, mappedList.size)
        val labelObj = mappedList[0]!!
        val rectField = labelObj.javaClass.getDeclaredField("rect").apply { isAccessible = true }
        val labelRect = rectField.get(labelObj) as android.graphics.RectF
        assertTrue(
            "Translated label right edge (${labelRect.right}) must stay <= ${viewW - margin8 + 1f}",
            labelRect.right <= viewW - margin8 + 1f
        )
        assertTrue(
            "Translated label left edge (${labelRect.left}) must stay >= ${margin8 - 1f}",
            labelRect.left >= margin8 - 1f
        )

        // 2) Lower-half selection keeps MiniTextTranslatePopupOverlay, ImageRegionTranslateOverlay, and Toolbar right at selectionBounds
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val helper = ScreenTranslateHelper(
            identifyLanguageFn = { "en" },
            onlineTranslateFn = { _, _ -> "चयन के पास दिखाया गया अनुवाद" to "en" },
            translateBlockFn = { _, _, text, _ -> "अनुवाद: $text" }
        )
        val ocr = ScreenOcrHelper(
            customOcrRunner = {
                listOf(ScreenOcrHelper.OcrRawItem("Bottom region", Rect(10, 10, 150, 40), isLine = true)) to emptyList()
            }
        )
        val bmp = Bitmap.createBitmap(200, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val mini = MiniTextTranslatePopupOverlay(appContext, wm, clipboard) { helper }
        val region = ImageRegionTranslateOverlay(appContext, wm, clipboard, { ocr }, { helper })
        val inlineOverlay = InlineTextOverlayController(appContext, wm)
        try {
            ScreenTranslateHelper.testInternetAvailableOverride = true
            val lowerBounds = Rect(48, (viewH * 0.75f).toInt(), 300, (viewH * 0.82f).toInt())
            mini.show("Bottom text", Color.CYAN, scope, selectionBounds = lowerBounds)
            val miniLp = mini.getOverlayRootView()!!.layoutParams as WindowManager.LayoutParams
            assertTrue("Lower-half text popup must stay near selectionBounds (y=${miniLp.y})", miniLp.y > viewH / 2)
            assertEquals(48, miniLp.x)

            region.show(bmp, accentColor = Color.CYAN, serviceScope = scope, selectionBounds = lowerBounds)
            val regionRoot = region.getOverlayRootView()!!
            val regionLp = regionRoot.layoutParams as WindowManager.LayoutParams
            val gap8 = (8f * density).toInt()
            val expectedRegionH = regionRoot.measuredHeight.coerceAtLeast((96 * density).toInt())
            assertEquals(
                "Lower-half region popup must anchor directly above selectionBounds",
                lowerBounds.top - gap8,
                regionLp.y + expectedRegionH
            )
            assertEquals(48, regionLp.x)

            val posMethod = InlineTextOverlayController::class.java.getDeclaredMethod(
                "positionFloatingBar",
                View::class.java,
                View::class.java,
                View::class.java,
                android.graphics.RectF::class.java,
                Boolean::class.javaPrimitiveType,
                Float::class.javaPrimitiveType
            ).apply { isAccessible = true }
            val fakeRoot = FrameLayout(appContext).apply { layout(0, 0, viewW, viewH) }
            val fakeControls = View(appContext).apply { layout(100, 24, 500, 110) }
            val fakeBar = FrameLayout(appContext)
            val anchor = android.graphics.RectF(120f, viewH * 0.72f, 360f, viewH * 0.80f)
            posMethod.invoke(
                inlineOverlay,
                fakeRoot,
                fakeControls,
                fakeBar,
                anchor,
                true,
                density
            )
            val barLp = fakeBar.layoutParams as FrameLayout.LayoutParams
            assertTrue("Lower-half toolbar must stay near selectionBounds (topMargin=${barLp.topMargin})", barLp.topMargin > viewH / 2)
            assertEquals(anchor.left.toInt(), barLp.leftMargin)
        } finally {
            mini.dismiss()
            region.dismiss()
            inlineOverlay.dismiss()
            bmp.recycle()
            scope.cancel()
        }
    }

    @Test
    fun `Request B Fix 2 - Edge Sidebar strictly clamps to left or right edge and clears FLAG_LAYOUT_NO_LIMITS`() {
        val prefs = appContext.getSharedPreferences("smart_dot_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("sidebar_edge", "CenterCorruptedValue")
            .putInt("sidebar_y_position", 999)
            .commit()

        val controller = Robolectric.buildService(FloatingService::class.java).create()
        val service = controller.get()
        try {
            val setupSidebarMethod = FloatingService::class.java
                .getDeclaredMethod("setupSidebarWidget", Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
            val ensureMethod = FloatingService::class.java
                .getDeclaredMethod("ensureEdgeSidebarVisibleForSystemUi")
                .apply { isAccessible = true }
            val sidebarParamsField = FloatingService::class.java
                .getDeclaredField("sidebarParams")
                .apply { isAccessible = true }
            setupSidebarMethod.invoke(service, Configuration.ORIENTATION_PORTRAIT)
            val (screenW, screenH) = service.getCurrentScreenBoundsPx(Configuration.ORIENTATION_PORTRAIT)
            val sp = sidebarParamsField.get(service) as WindowManager.LayoutParams
            assertEquals(Gravity.TOP or Gravity.START, sp.gravity)
            assertEquals((screenW - sp.width).coerceAtLeast(0), sp.x)
            assertEquals(0, sp.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            assertTrue(sp.y in 0..screenH)

            // Corrupt x to middle of screen & re-run SystemUI refresh -> must snap strictly back to edge
            sp.x = screenW / 2
            sp.flags = sp.flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            ensureMethod.invoke(service)
            assertEquals((screenW - sp.width).coerceAtLeast(0), sp.x)
            assertEquals(0, sp.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)

            // Switching to Left snaps strictly to x = 0
            prefs.edit().putString("sidebar_edge", "Left").commit()
            setupSidebarMethod.invoke(service, Configuration.ORIENTATION_PORTRAIT)
            val leftSp = sidebarParamsField.get(service) as WindowManager.LayoutParams
            assertEquals(Gravity.TOP or Gravity.START, leftSp.gravity)
            assertEquals(0, leftSp.x)
            assertEquals(0, leftSp.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `Request B Fix 3 - Floating Browser and AI Mode WebViews enable long-press paste and keep nav bar visible when maximized`() {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val fwm = FloatingWindowManager(appContext, wm)
        try {
            val browserWin = FloatingMiniApps.openFloatingBrowser(
                context = appContext,
                manager = fwm,
                accentColor = Color.CYAN,
                initialUrl = "https://example.com"
            )!!
            val browserWv = findFirstWebView(browserWin.rootView)!!
            assertTrue(browserWv.isFocusable)
            assertTrue(browserWv.isFocusableInTouchMode)
            assertTrue(browserWv.isLongClickable)
            assertTrue(browserWv.isHapticFeedbackEnabled)

            val aiWin = FloatingMiniApps.openFloatingAiWebWindow(
                context = appContext,
                manager = fwm,
                accentColor = Color.CYAN,
                aiModeId = "google_ai"
            )!!
            val aiWv = findFirstWebView(aiWin.rootView)!!
            assertTrue(aiWv.isFocusable)
            assertTrue(aiWv.isFocusableInTouchMode)
            assertTrue(aiWv.isLongClickable)
            assertTrue(aiWv.isHapticFeedbackEnabled)

            // Maximize and verify system bars remain visible (no FLAG_FULLSCREEN, no FLAG_LAYOUT_IN_SCREEN, no FLAG_LAYOUT_NO_LIMITS, ADJUST_NOTHING, fitInsetsTypes)
            aiWin.layoutParams.flags = aiWin.layoutParams.flags or
                WindowManager.LayoutParams.FLAG_FULLSCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            @Suppress("DEPRECATION")
            aiWin.rootView.systemUiVisibility = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE
            fwm.toggleMaximize(aiWin)
            assertTrue(aiWin.isMaximized)
            assertEquals(0, aiWin.layoutParams.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN)
            assertEquals(0, aiWin.layoutParams.flags and WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
            assertEquals(0, aiWin.layoutParams.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            assertTrue((aiWin.layoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) != 0)
            assertTrue((aiWin.layoutParams.flags and WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH) != 0)
            @Suppress("DEPRECATION")
            assertEquals(0, aiWin.rootView.systemUiVisibility and (View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE))
            assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE, aiWin.layoutParams.softInputMode)
            assertEquals(
                android.view.WindowInsets.Type.statusBars() or
                    android.view.WindowInsets.Type.navigationBars() or
                    android.view.WindowInsets.Type.ime(),
                aiWin.layoutParams.fitInsetsTypes
            )
            val usableH = fwm.getUsableAppHeightPx(aiWin.rootView)
            assertEquals(0, aiWin.layoutParams.x)
            assertEquals("Maximized y must be 0 when FLAG_LAYOUT_IN_SCREEN is omitted (no top gap)", 0, aiWin.layoutParams.y)
            assertEquals("Maximized height must match exact usable height between status bar and nav bar", usableH, aiWin.layoutParams.height)
            assertTrue("Window bottom must sit strictly within usable app height", aiWin.layoutParams.y + aiWin.layoutParams.height <= usableH)

            // Verify ZERO WindowManager.updateViewLayout calls during keyboard open/close
            var imeUpdateCount = 0
            val countingWm = java.lang.reflect.Proxy.newProxyInstance(
                WindowManager::class.java.classLoader,
                arrayOf(WindowManager::class.java)
            ) { _, method, args ->
                if (method.name == "updateViewLayout") {
                    imeUpdateCount++
                }
                if (args == null) method.invoke(wm) else method.invoke(wm, *args)
            } as WindowManager
            val prevOwner = aiWin.ownerWindowManager
            aiWin.ownerWindowManager = countingWm
            val lockedY = aiWin.layoutParams.y
            val lockedH = aiWin.layoutParams.height
            try {
                // Case 1: Native resize already handled (window-relative imeBottom == 0) -> no double-padding
                fwm.handleKeyboardVisibilityChanged(aiWin, imeVisible = true)
                assertEquals("Opening keyboard must NEVER call updateViewLayout", 0, imeUpdateCount)
                assertEquals(lockedY, aiWin.layoutParams.y)
                assertEquals(lockedH, aiWin.layoutParams.height)
                assertEquals("No double-padding when WindowManager already resized window", 0, aiWin.contentHost.paddingBottom)

                // Case 2: Unresized window overlap (window-relative imeBottom == 480) -> exact overlap padded & IME consumed
                val imeInsets = androidx.core.view.WindowInsetsCompat.Builder()
                    .setInsets(
                        androidx.core.view.WindowInsetsCompat.Type.ime(),
                        androidx.core.graphics.Insets.of(0, 0, 0, 480)
                    )
                    .setVisible(androidx.core.view.WindowInsetsCompat.Type.ime(), true)
                    .build()
                val dispatched = androidx.core.view.ViewCompat.dispatchApplyWindowInsets(aiWin.rootView, imeInsets)
                assertEquals("Exact window-relative IME overlap must be padded without subtracting nav bar", 480, aiWin.contentHost.paddingBottom)
                assertEquals(
                    "IME inset must be consumed after padding contentHost so WebView does not double-pad",
                    0,
                    dispatched.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
                )
                assertEquals("Inset callback must NEVER call updateViewLayout", 0, imeUpdateCount)

                // Case 3: Keyboard closes -> padding resets cleanly to 0
                val closedInsets = androidx.core.view.WindowInsetsCompat.Builder()
                    .setInsets(
                        androidx.core.view.WindowInsetsCompat.Type.ime(),
                        androidx.core.graphics.Insets.NONE
                    )
                    .setVisible(androidx.core.view.WindowInsetsCompat.Type.ime(), false)
                    .build()
                androidx.core.view.ViewCompat.dispatchApplyWindowInsets(aiWin.rootView, closedInsets)
                assertEquals("Closing keyboard must NEVER call updateViewLayout", 0, imeUpdateCount)
                assertEquals(lockedY, aiWin.layoutParams.y)
                assertEquals(lockedH, aiWin.layoutParams.height)
                assertEquals("Internal contentHost bottom padding must reset when keyboard closes", 0, aiWin.contentHost.paddingBottom)
            } finally {
                aiWin.ownerWindowManager = prevOwner
            }
        } finally {
            fwm.closeAllWindows()
        }
    }

    @Test
    fun `Request B Fix 4 - Opening shortcuts popup and accessibility window or click events do not auto-read clipboard`() {
        ClipboardSyncHelper.resetForTest()
        val realClipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val a11yController = Robolectric.buildService(SmartDotAccessibilityService::class.java).create()
        val a11yService = a11yController.get()
        val fsController = Robolectric.buildService(FloatingService::class.java).create()
        val fs = fsController.get()
        try {
            // Put fresh clipboard data after resetting sync state
            realClipboard.setPrimaryClip(android.content.ClipData.newPlainText("secret", "fresh-secret-text"))
            ShadowLooper.idleMainLooper()
            ClipboardSyncHelper.resetForTest()

            val lastCapturedField = ClipboardSyncHelper::class.java
                .getDeclaredField("lastCapturedText")
                .apply { isAccessible = true }

            val fsClipField = FloatingService::class.java.getDeclaredField("clipboardManager").apply { isAccessible = true }
            fsClipField.set(fs, realClipboard)
            val showMethod = FloatingService::class.java
                .getDeclaredMethod("showAssistantSidebarCustom", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }
            showMethod.invoke(fs, false)
            ShadowLooper.idleMainLooper()
            assertEquals(
                "Opening Floating Shortcuts popup must not auto-read clipboard",
                null,
                lastCapturedField.get(ClipboardSyncHelper)
            )

            val a11yClipField = SmartDotAccessibilityService::class.java
                .getDeclaredField("clipboardManager")
                .apply { isAccessible = true }
            a11yClipField.set(a11yService, realClipboard)
            val winEvent = android.view.accessibility.AccessibilityEvent.obtain(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
            val clickEvent = android.view.accessibility.AccessibilityEvent.obtain(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED).apply {
                text.add("Open")
            }
            a11yService.onAccessibilityEvent(winEvent)
            a11yService.onAccessibilityEvent(clickEvent)
            ShadowLooper.idleMainLooper()
            assertEquals(
                "Window and non-copy click events must not auto-read clipboard",
                null,
                lastCapturedField.get(ClipboardSyncHelper)
            )

            // External app text-selection change with updated clipboard timestamp captures text into Clipboard history
            val extSelEvent = android.view.accessibility.AccessibilityEvent.obtain(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED).apply {
                packageName = "com.whatsapp"
            }
            val whatsappClip = ClipData.newPlainText("whatsapp", "Copied from WhatsApp")
            runCatching {
                val ts = System.currentTimeMillis() + 5000L
                val extras = whatsappClip.description.extras ?: PersistableBundle()
                val setter = ClipDescription::class.java.methods.firstOrNull {
                    it.name == "setTimestamp" && it.parameterTypes.size == 1
                }
                if (setter != null) {
                    setter.invoke(whatsappClip.description, ts)
                } else {
                    val f = ClipDescription::class.java.getDeclaredField("mTimeStamp").apply { isAccessible = true }
                    f.setLong(whatsappClip.description, ts)
                }
                whatsappClip.description.extras = extras
            }
            realClipboard.setPrimaryClip(whatsappClip)
            ShadowLooper.idleMainLooper()
            ClipboardSyncHelper.resetForTest()
            a11yService.onAccessibilityEvent(extSelEvent)
            ShadowLooper.idleMainLooper()
            assertEquals(
                "External app text selection copy must be captured into clipboard history",
                "Copied from WhatsApp",
                lastCapturedField.get(ClipboardSyncHelper)
            )
        } finally {
            ClipboardSyncHelper.resetForTest()
            fsController.destroy()
            a11yController.destroy()
        }
    }

    @Test
    fun `First-Tap Fix - Overlay is immediately touch-active and buffers early taps while OCR finishes`() {
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val overlayCtrl = InlineTextOverlayController(appContext, wm)
        try {
            // 1) Launch overlay with empty nodes (instant launch before OCR finishes)
            overlayCtrl.showCopyOverlay(
                nodes = emptyList(),
                accentColor = Color.CYAN,
                onCopyClicked = {},
                onRescanRequested = {},
                onDismiss = {},
                hideControlsUntilNodesReady = true
            )
            val root = InlineTextOverlayController::class.java
                .getDeclaredField("overlayView")
                .apply { isAccessible = true }
                .get(overlayCtrl) as View
            val lp = root.layoutParams as WindowManager.LayoutParams
            assertTrue((lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) != 0)
            assertTrue((lp.flags and WindowManager.LayoutParams.FLAG_SPLIT_TOUCH) != 0)
            assertEquals(0, lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            assertEquals(0, lp.flags and WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
            assertEquals(0, lp.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)

            val selView = root.findViewById<InlineTextSelectionView>(R.id.inline_ocr_selection_view)
            assertFalse("Selection canvas must not steal touch-mode focus on first tap", selView.isFocusableInTouchMode)
            val wordActionBar = root.findViewById<View>(R.id.inline_word_action_bar)
            assertEquals(View.GONE, wordActionBar.visibility)

            root.measure(
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1400, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, 800, 1400)

            // 2) Tap a word coordinate BEFORE OCR populates nodes -> buffered in pendingTapOffset
            val down = MotionEvent.obtain(100L, 100L, MotionEvent.ACTION_DOWN, 180f, 320f, 0)
            val up = MotionEvent.obtain(100L, 120L, MotionEvent.ACTION_UP, 180f, 320f, 0)
            selView.onTouchEvent(down)
            selView.onTouchEvent(up)
            down.recycle(); up.recycle()

            val buffered = selView.getPendingTapOffset()
            assertNotNull("Early tap before OCR finishes must be buffered", buffered)
            assertEquals(180f, buffered!!.x, 0.5f)
            assertEquals(320f, buffered.y, 0.5f)

            // 3) Impatient double-tap while OCR is still empty must NOT hijack into full-screen cutout
            val d1 = MotionEvent.obtain(200L, 200L, MotionEvent.ACTION_DOWN, 185f, 322f, 0)
            val u1 = MotionEvent.obtain(200L, 215L, MotionEvent.ACTION_UP, 185f, 322f, 0)
            val d2 = MotionEvent.obtain(250L, 250L, MotionEvent.ACTION_DOWN, 185f, 322f, 0)
            val u2 = MotionEvent.obtain(250L, 265L, MotionEvent.ACTION_UP, 185f, 322f, 0)
            selView.onTouchEvent(d1); selView.onTouchEvent(u1)
            selView.onTouchEvent(d2); selView.onTouchEvent(u2)
            d1.recycle(); u1.recycle(); d2.recycle(); u2.recycle()
            ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
            assertFalse("Early double-tap before OCR completes must not trigger full-screen cutout", selView.isFullScreenImageSelected)
            assertEquals(null, selView.getActiveCutoutRect())

            // 4) OCR finishes -> updateCopyNodes automatically selects buffered word & shows toolbar instantly
            val nodes = listOf(
                SmartDotAccessibilityService.ScreenTextNode(1, "SmartDot", Rect(140, 300, 260, 345)),
                SmartDotAccessibilityService.ScreenTextNode(2, "Other", Rect(400, 500, 520, 545))
            )
            overlayCtrl.updateCopyNodes(nodes)
            assertEquals(null, selView.getPendingTapOffset())
            assertEquals("SmartDot", selView.getCombinedSelectedText())
            assertEquals(View.VISIBLE, wordActionBar.visibility)

            // 5) Stale buffered tap older than PENDING_TAP_TTL_MS must NOT select on late update
            selView.configureCopyMode(
                nodes = emptyList(),
                accentColor = Color.CYAN,
                onCopySelectionChanged = { _, _ -> },
                onScrollDismissRequested = {},
                awaitingInitialNodes = true
            )
            val oldDown = MotionEvent.obtain(500L, 500L, MotionEvent.ACTION_DOWN, 180f, 320f, 0)
            val oldUp = MotionEvent.obtain(500L, 520L, MotionEvent.ACTION_UP, 180f, 320f, 0)
            selView.onTouchEvent(oldDown); selView.onTouchEvent(oldUp)
            oldDown.recycle(); oldUp.recycle()
            val timeField = InlineTextSelectionView::class.java
                .getDeclaredField("pendingTapTimeMs")
                .apply { isAccessible = true }
            timeField.setLong(selView, android.os.SystemClock.uptimeMillis() - InlineTextSelectionView.PENDING_TAP_TTL_MS - 100L)
            selView.updateCopyNodes(nodes)
            assertEquals("", selView.getCombinedSelectedText())
            assertEquals(null, selView.getPendingTapOffset())
        } finally {
            overlayCtrl.dismiss()
        }
    }

    private fun findFirstWebView(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findFirstWebView(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }
}
