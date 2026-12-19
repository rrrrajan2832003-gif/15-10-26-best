package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import com.example.database.ClipEntry
import com.example.database.SmartDotDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Shared pre-warmed TextToSpeech engine initialized in FloatingService.onCreate()
 * so tapping "Read Aloud" speaks immediately with zero cold-start initialization delay.
 */
object SmartDotTtsWarmup {
    @Volatile
    private var engine: TextToSpeech? = null
    @Volatile
    private var ready: Boolean = false
    @Volatile
    private var initializing: Boolean = false
    @Volatile
    private var queuedText: String? = null
    @Volatile
    private var queuedUnavailableCallback: (() -> Unit)? = null

    fun isReady(): Boolean = ready && engine != null

    fun prewarm(context: Context) {
        if (engine != null || initializing) return
        initializing = true
        val appCtx = context.applicationContext ?: context
        runCatching {
            lateinit var instance: TextToSpeech
            instance = TextToSpeech(appCtx) { status ->
                initializing = false
                if (status == TextToSpeech.SUCCESS) {
                    runCatching {
                        instance.language = Locale.getDefault()
                        instance.setSpeechRate(1.0f)
                        instance.setPitch(1.0f)
                    }
                    engine = instance
                    ready = true
                    val pending = queuedText
                    queuedText = null
                    queuedUnavailableCallback = null
                    if (!pending.isNullOrBlank()) {
                        runCatching {
                            instance.speak(pending, TextToSpeech.QUEUE_FLUSH, null, "smartdot_tts_${System.currentTimeMillis()}")
                        }
                    } else {
                        // Silent zero-volume engine pipeline warmup so first Read Aloud starts immediately
                        runCatching {
                            val params = Bundle().apply {
                                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 0f)
                            }
                            instance.speak(" ", TextToSpeech.QUEUE_FLUSH, params, "smartdot_tts_warmup")
                        }
                    }
                } else {
                    ready = false
                    queuedText = null
                    val cb = queuedUnavailableCallback
                    queuedUnavailableCallback = null
                    cb?.invoke()
                }
            }
            engine = instance
        }.onFailure {
            initializing = false
            ready = false
        }
    }

    fun speak(context: Context, text: String, onUnavailable: () -> Unit) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val existing = engine
        if (existing != null && ready) {
            runCatching {
                existing.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "smartdot_tts_${System.currentTimeMillis()}")
            }
            return
        }
        queuedText = clean
        queuedUnavailableCallback = onUnavailable
        prewarm(context)
    }

    fun stop() {
        queuedText = null
        queuedUnavailableCallback = null
        runCatching { engine?.stop() }
    }

    fun shutdown() {
        queuedText = null
        queuedUnavailableCallback = null
        ready = false
        initializing = false
        val e = engine
        engine = null
        runCatching {
            e?.stop()
            e?.shutdown()
        }
    }
}

/**
 * In-memory Screen Text Copy & Circle-to-Search controller powered by:
 * 1) API 30+ AccessibilityService.takeScreenshot() in memory (retained only while overlay is open)
 * 2) Free on-device ML Kit Text Recognition (Latin + Devanagari) for exact `Text.Element` word boxes
 * 3) Unified 10-icon customizable Selection & Cutout Toolbar (Copy, Speak, Translate, Google App Search,
 *    Save Image, Google AI Mode, Gemini, ChatGPT, Share, Full Screen Translate)
 * 4) Graceful fallback to AccessibilityNodeInfo text scanning if in-memory capture is unavailable.
 */
class ScreenTextCopyController(
    private val context: Context,
    private val serviceScope: CoroutineScope,
    private val clipboardManager: ClipboardManager,
    private val getAccentColor: () -> Int,
    private val dismissActivePopup: () -> Unit,
    private val setHostOverlaysVisible: (Boolean) -> Unit,
    private val onAccessibilityRequired: () -> Unit,
    private val nodeExtractor: () -> List<SmartDotAccessibilityService.ScreenTextNode>? = DEFAULT_EXTRACTOR,
    private val ocrHelperFactory: () -> ScreenOcrHelper = { ScreenOcrHelper() },
    private val screenBitmapCapturer: ((Bitmap?) -> Unit) -> Unit = DEFAULT_BITMAP_CAPTURER,
    private val translateHelperFactory: () -> ScreenTranslateHelper = { ScreenTranslateHelper() },
    private val customSpeakHandler: ((String) -> Unit)? = null,
    private val customGallerySaver: ((Bitmap, String) -> Uri?)? = null,
    private val customVisualSearchLauncher: ((Bitmap) -> Boolean)? = null,
    private val onFullScreenTranslateRequested: (() -> Unit)? = null,
    private val getToolbarOrder: () -> List<SelectionToolbarHelper.ToolbarAction> = {
        SelectionToolbarHelper.getVisibleToolbarOrder(context)
    },
    private val customShareTextHandler: ((String) -> Unit)? = null,
    private val customShareImageHandler: ((Bitmap) -> Unit)? = null,
    private val customFloatingAiBrowserLauncher: ((providerId: String, textOrQuery: String, question: String, cutoutBitmap: Bitmap?) -> Boolean)? = null,
    private val floatingWindowManagerProvider: (() -> FloatingWindowManager)? = null
) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlayController: InlineTextOverlayController? = null
    private var imageRegionTranslateOverlay: ImageRegionTranslateOverlay? = null
    private var miniTextTranslatePopupOverlay: MiniTextTranslatePopupOverlay? = null
    private var ocrHelper: ScreenOcrHelper? = null
    private var translateHelper: ScreenTranslateHelper? = null

    private var retainedScreenBitmap: Bitmap? = null
    private var isActive = false
    @Volatile
    private var scanCompleted = false
    private var ocrRequestToken: Long = 0L

    @Volatile
    private var lastSavedText: String? = null

    @Volatile
    private var lastSavedTimestampMs: Long = 0L

    fun isOverlayShowing(): Boolean = overlayController?.isShowing() == true

    fun refreshToolbarIconSizes() {
        overlayController?.refreshToolbarIconSizes()
    }

    @androidx.annotation.VisibleForTesting
    internal fun isImageRegionTranslateShowing(): Boolean = imageRegionTranslateOverlay?.isShowing() == true

    @androidx.annotation.VisibleForTesting
    internal fun getImageRegionTranslateOverlay(): ImageRegionTranslateOverlay? = imageRegionTranslateOverlay

    @androidx.annotation.VisibleForTesting
    internal fun isMiniTextTranslateShowing(): Boolean = miniTextTranslatePopupOverlay?.isShowing() == true

    @androidx.annotation.VisibleForTesting
    internal fun getMiniTextTranslateOverlay(): MiniTextTranslatePopupOverlay? = miniTextTranslatePopupOverlay

    fun isScanComplete(): Boolean = scanCompleted

    fun shouldSkipClipboardEcho(text: String): Boolean {
        val now = System.currentTimeMillis()
        return text == lastSavedText && now - lastSavedTimestampMs < 2000L
    }

    private fun getOrCreateOcrHelper(): ScreenOcrHelper {
        return ocrHelper ?: ocrHelperFactory().also { ocrHelper = it }
    }

    private fun getOrCreateTranslateHelper(): ScreenTranslateHelper {
        return translateHelper ?: translateHelperFactory().also { translateHelper = it }
    }

    fun start() {
        if (isActive || isOverlayShowing()) {
            Toast.makeText(context, "Screen Text Copy is already active.", Toast.LENGTH_SHORT).show()
            return
        }

        if (SmartDotAccessibilityService.instance == null &&
            nodeExtractor === DEFAULT_EXTRACTOR &&
            screenBitmapCapturer === DEFAULT_BITMAP_CAPTURER
        ) {
            dismissActivePopup()
            Toast.makeText(
                context,
                context.getString(R.string.screen_copy_accessibility_required),
                Toast.LENGTH_LONG
            ).show()
            onAccessibilityRequired()
            return
        }

        isActive = true
        scanCompleted = false
        dismissActivePopup()
        setHostOverlaysVisible(false)
        showInstantTransparentOverlay()

        mainHandler.postDelayed({
            if (!isActive) return@postDelayed
            scanAndShowOverlay()
        }, CAPTURE_HIDE_DELAY_MS)
    }

    private fun showInstantTransparentOverlay() {
        presentWordNodes(emptyList(), hideControlsUntilReady = true)
    }

    private fun triggerRescan() {
        releaseRetainedBitmap()
        overlayController?.dismiss()
        isActive = true
        scanCompleted = false
        setHostOverlaysVisible(false)
        showInstantTransparentOverlay()
        mainHandler.postDelayed({
            if (!isActive) return@postDelayed
            scanAndShowOverlay()
        }, CAPTURE_HIDE_DELAY_MS)
    }

    internal fun scanAndShowOverlay() {
        isActive = true
        scanCompleted = false
        val requestId = ++ocrRequestToken
        releaseRetainedBitmap()

        if (screenBitmapCapturer === DEFAULT_BITMAP_CAPTURER && nodeExtractor !== DEFAULT_EXTRACTOR) {
            // Test injection path using accessibility nodeExtractor directly
            fallbackToAccessibilityNodes()
            return
        }

        screenBitmapCapturer { capturedBitmap ->
            if (!isActive || requestId != ocrRequestToken) {
                runCatching { capturedBitmap?.recycle() }
                return@screenBitmapCapturer
            }

            if (capturedBitmap == null) {
                fallbackToAccessibilityNodes()
                return@screenBitmapCapturer
            }

            val metrics = context.resources.displayMetrics
            val targetW = metrics.widthPixels
            val targetH = metrics.heightPixels

            serviceScope.launch(Dispatchers.Default) {
                // Retain a clean software copy and reveal the overlay controls immediately
                // so Circle-to-Search & toolbar respond with near-zero delay while OCR runs async.
                val backupCopy = runCatching {
                    capturedBitmap.copy(Bitmap.Config.ARGB_8888, false)
                }.getOrNull()

                withContext(Dispatchers.Main.immediate) {
                    if (!isActive || requestId != ocrRequestToken) {
                        runCatching { backupCopy?.recycle() }
                        return@withContext
                    }
                    retainedScreenBitmap = backupCopy
                    overlayController?.revealControlsReady()
                }

                val ocrWordNodes = try {
                    getOrCreateOcrHelper()
                        .recognizeInMemoryBitmap(capturedBitmap, targetW, targetH)
                        .wordNodes
                } catch (e: Exception) {
                    Log.w(TAG, "ML Kit in-memory OCR failed; falling back to accessibility nodes", e)
                    emptyList()
                } finally {
                    runCatching {
                        if (!capturedBitmap.isRecycled) {
                            capturedBitmap.recycle()
                        }
                    }
                }

                withContext(Dispatchers.Main.immediate) {
                    if (!isActive || requestId != ocrRequestToken) {
                        return@withContext
                    }
                    if (ocrWordNodes.isNotEmpty()) {
                        presentWordNodes(ocrWordNodes)
                    } else {
                        fallbackToAccessibilityNodes()
                    }
                }
            }
        }
    }

    private fun fallbackToAccessibilityNodes() {
        val rawNodes = nodeExtractor()
        if (rawNodes == null && retainedScreenBitmap == null) {
            overlayController?.dismiss()
            releaseRetainedBitmap()
            isActive = false
            scanCompleted = true
            setHostOverlaysVisible(true)
            Toast.makeText(
                context,
                context.getString(R.string.screen_copy_accessibility_required),
                Toast.LENGTH_LONG
            ).show()
            onAccessibilityRequired()
            return
        }

        val wordNodes = if (rawNodes != null) {
            SmartDotAccessibilityService.splitNodesIntoWordNodes(
                nodes = rawNodes,
                density = context.resources.displayMetrics.density
            )
        } else {
            emptyList()
        }
        presentWordNodes(wordNodes)
    }

    private fun presentWordNodes(
        wordNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        hideControlsUntilReady: Boolean = false
    ) {
        if (!hideControlsUntilReady) {
            scanCompleted = true
        }
        // Allow overlay to open if we have either word nodes OR a retained screenshot for Circle-to-Search cutouts
        if (!hideControlsUntilReady && wordNodes.isEmpty() && retainedScreenBitmap == null) {
            overlayController?.dismiss()
            isActive = false
            setHostOverlaysVisible(true)
            Toast.makeText(
                context,
                context.getString(R.string.screen_copy_no_text),
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        val existingController = overlayController
        if (!hideControlsUntilReady && existingController != null && existingController.isShowing()) {
            existingController.updateCopyNodes(wordNodes)
            return
        }

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm == null) {
            releaseRetainedBitmap()
            isActive = false
            setHostOverlaysVisible(true)
            return
        }

        val controller = existingController
            ?: InlineTextOverlayController(context, wm).also { overlayController = it }

        val accentColor = try {
            getAccentColor()
        } catch (_: Exception) {
            Color.parseColor("#00E5FF")
        }

        controller.showCopyOverlay(
            nodes = wordNodes,
            accentColor = accentColor,
            onCopyClicked = { copiedText ->
                copyAndSaveText(copiedText)
                Toast.makeText(
                    context,
                    context.getString(R.string.screen_copy_copied),
                    Toast.LENGTH_SHORT
                ).show()
            },
            onRescanRequested = {
                triggerRescan()
            },
            onDismiss = {
                ocrRequestToken++
                isActive = false
                releaseRetainedBitmap()
                stopSpeaking()
                setHostOverlaysVisible(true)
            },
            onSpeakClicked = { textToSpeak ->
                speakText(textToSpeak)
            },
            onTranslateWordRequested = { textToTranslate, onTranslated ->
                translateHighlightedText(textToTranslate, onTranslated)
            },
            onSearchClicked = { query, question ->
                launchGoogleSearch(query, question)
            },
            onSaveFullImageClicked = {
                saveFullScreenToGallery()
            },
            onCutoutSaveClicked = { boxRect, viewW, viewH ->
                saveCutoutToGallery(boxRect, viewW, viewH)
            },
            onCutoutVisualSearchClicked = { boxRect, viewW, viewH ->
                launchVisualSearchCutout(boxRect, viewW, viewH)
            },
            onCutoutCopyTextClicked = { boxRect, overlappingNodes, viewW, viewH ->
                copyTextInCutoutBox(boxRect, overlappingNodes, viewW, viewH)
            },
            toolbarOrder = getToolbarOrder(),
            onGoogleAiModeTextClicked = { query, question ->
                openAiInFloatingBrowser("google_ai_mode", query, question, cutoutBitmap = null)
            },
            onFloatingBrowserTextClicked = { text, question ->
                openAiInFloatingBrowser("floating_browser", text, question, cutoutBitmap = null)
            },
            onChatGptTextClicked = { text, question ->
                openAiInFloatingBrowser("chatgpt", text, question, cutoutBitmap = null)
            },
            onShareTextClicked = { text ->
                shareSelectedText(text)
            },
            onFullScreenTranslateClicked = {
                switchToFullScreenTranslate()
            },
            onCutoutSpeakClicked = { boxRect, overlappingNodes, viewW, viewH ->
                speakTextInCutoutBox(boxRect, overlappingNodes, viewW, viewH)
            },
            onCutoutTranslateRequested = { boxRect, overlappingNodes, viewW, viewH, onTranslated ->
                translateTextInCutoutBox(boxRect, overlappingNodes, viewW, viewH, onTranslated)
            },
            onCutoutSearchWithFallback = { boxRect, overlappingNodes, viewW, viewH, question ->
                searchCutoutBox(boxRect, overlappingNodes, viewW, viewH, question)
            },
            onCutoutGoogleAiModeClicked = { boxRect, overlappingNodes, viewW, viewH, question ->
                launchGoogleAiModeCutout(boxRect, overlappingNodes, viewW, viewH, question)
            },
            onCutoutFloatingBrowserClicked = { boxRect, overlappingNodes, viewW, viewH, question ->
                launchFloatingBrowserCutout(boxRect, overlappingNodes, viewW, viewH, question)
            },
            onCutoutChatGptClicked = { boxRect, overlappingNodes, viewW, viewH, question ->
                launchChatGptCutout(boxRect, overlappingNodes, viewW, viewH, question)
            },
            onCutoutShareClicked = { boxRect, overlappingNodes, viewW, viewH ->
                shareCutout(boxRect, overlappingNodes, viewW, viewH)
            },
            onWordGoogleTranslateClicked = { selectedText ->
                launchFloatingGoogleTranslateText(selectedText)
            },
            onCutoutGoogleTranslateClicked = { boxRect, overlappingNodes, viewW, viewH ->
                launchFloatingGoogleTranslateCutout(boxRect, overlappingNodes, viewW, viewH)
            },
            onWordBrowserAiClicked = { query, question ->
                openAiInFloatingBrowser("google_ai_mode", query, question, cutoutBitmap = null)
            },
            onCutoutBrowserAiClicked = { boxRect, overlappingNodes, viewW, viewH, question ->
                launchGoogleAiModeCutout(boxRect, overlappingNodes, viewW, viewH, question)
            },
            onCopyFullImageToClipboardClicked = {
                copyFullScreenImageToClipboard()
            },
            onCutoutCopyImageToClipboardClicked = { boxRect, viewW, viewH ->
                copyCutoutImageToClipboard(boxRect, viewW, viewH)
            },
            onGeminiTextClicked = { text, question ->
                openAiInFloatingBrowser("gemini", text, question, cutoutBitmap = null)
            },
            onCutoutGeminiClicked = { boxRect, overlappingNodes, viewW, viewH, question ->
                launchGeminiCutout(boxRect, overlappingNodes, viewW, viewH, question)
            },
            hideControlsUntilNodesReady = hideControlsUntilReady
        )
    }

    private fun openAiInFloatingBrowser(
        providerId: String,
        textOrQuery: String,
        question: String,
        cutoutBitmap: Bitmap?
    ) {
        val customHandled = customFloatingAiBrowserLauncher?.invoke(providerId, textOrQuery, question, cutoutBitmap) == true
        if (customHandled) return
        val fwm = floatingWindowManagerProvider?.invoke() ?: run {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
            FloatingWindowManager(context, wm)
        }
        val accent = runCatching { getAccentColor() }.getOrDefault(Color.parseColor("#00E5FF"))
        when (providerId) {
            "gemini" -> {
                FloatingMiniApps.openGeminiInBrowser(
                    context = context,
                    manager = fwm,
                    accentColor = accent,
                    text = textOrQuery,
                    question = question,
                    cutoutBitmap = cutoutBitmap,
                    stackNewInstance = true
                )
            }
            "chatgpt" -> {
                FloatingMiniApps.openChatGptInBrowser(
                    context = context,
                    manager = fwm,
                    accentColor = accent,
                    text = textOrQuery,
                    question = question,
                    cutoutBitmap = cutoutBitmap,
                    stackNewInstance = true
                )
            }
            "floating_browser" -> {
                if (cutoutBitmap != null) {
                    FloatingMiniApps.openGoogleImageSearchInBrowser(
                        context = context,
                        manager = fwm,
                        accentColor = accent,
                        fallbackQuery = "",
                        question = question,
                        cutoutBitmap = cutoutBitmap,
                        stackNewInstance = true
                    )
                } else {
                    val cleanQuestion = question.trim()
                    val url = SelectionToolbarHelper.buildBrowserSearchOrOpenUrl(textOrQuery, cleanQuestion)
                    FloatingMiniApps.openFloatingBrowser(
                        context = context,
                        manager = fwm,
                        accentColor = accent,
                        initialUrl = url,
                        navigateIfOpen = false,
                        preloadPromptText = cleanQuestion.ifEmpty { null },
                        stackNewInstance = true
                    )
                }
            }
            else -> {
                FloatingMiniApps.openGoogleAiModeInBrowser(
                    context = context,
                    manager = fwm,
                    accentColor = accent,
                    query = textOrQuery,
                    question = question,
                    cutoutBitmap = cutoutBitmap,
                    stackNewInstance = true
                )
            }
        }
    }

    private fun switchToFullScreenTranslate() {
        ocrRequestToken++
        isActive = false
        releaseRetainedBitmap()
        stopSpeaking()
        overlayController?.dismiss()
        val handler = onFullScreenTranslateRequested
        if (handler != null) {
            handler()
        } else {
            setHostOverlaysVisible(true)
        }
    }

    private fun speakText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        customSpeakHandler?.let { handler ->
            handler(clean)
            return
        }
        SmartDotTtsWarmup.speak(context, clean) {
            mainHandler.post {
                Toast.makeText(context, "Text-to-Speech unavailable on this device.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun stopSpeaking() {
        SmartDotTtsWarmup.stop()
    }

    private fun translateHighlightedText(text: String, onTranslated: (String) -> Unit) {
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        val targetLang = prefs.getString("translate_target_language", "Hindi") ?: "Hindi"
        val preferOnline = prefs.getBoolean("translate_online_mode", true)

        serviceScope.launch {
            val resultText = try {
                getOrCreateTranslateHelper()
                    .translateTextDetailed(
                        text = text,
                        targetLanguageName = targetLang,
                        autoFlipIfSameAsTarget = true,
                        preferOnline = preferOnline
                    )
                    .translatedText
            } catch (e: Exception) {
                Log.w(TAG, "Inline word translation failed", e)
                "Translation unavailable"
            }
            withContext(Dispatchers.Main.immediate) {
                onTranslated(resultText)
            }
        }
    }

    private fun launchGoogleSearch(query: String, question: String = "") {
        val cleanQuestion = question.trim()
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty() && cleanQuestion.isEmpty()) return

        val url = SelectionToolbarHelper.buildBrowserSearchOrOpenUrl(cleanQuery, cleanQuestion)
        val fwm = floatingWindowManagerProvider?.invoke()
            ?: (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
                ?.takeIf { Settings.canDrawOverlays(context) }
                ?.let { FloatingWindowManager(context, it) }

        if (fwm != null) {
            val accent = runCatching { getAccentColor() }.getOrDefault(Color.parseColor("#00E5FF"))
            FloatingMiniApps.openFloatingBrowser(
                context = context,
                manager = fwm,
                accentColor = accent,
                initialUrl = url,
                navigateIfOpen = false,
                preloadPromptText = cleanQuestion.ifEmpty { null },
                stackNewInstance = true
            )
        } else {
            val finalQuery = SelectionToolbarHelper.combineQuestionForAiSearch(cleanQuestion, cleanQuery)
            SelectionToolbarHelper.launchGoogleSearch(context, finalQuery)
        }
    }

    private fun shareSelectedText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        customShareTextHandler?.let {
            it(clean)
            return
        }
        SelectionToolbarHelper.launchShareText(context, clean)
    }

    private fun saveFullScreenToGallery() {
        val bitmap = retainedScreenBitmap?.takeIf { !it.isRecycled }
        if (bitmap == null) {
            Toast.makeText(context, context.getString(R.string.cutout_save_failed), Toast.LENGTH_SHORT).show()
            return
        }
        serviceScope.launch {
            val uri = withContext(Dispatchers.IO) {
                customGallerySaver?.invoke(bitmap, "SmartDot_Screen")
                    ?: CircleCutoutAndMediaHelper.saveBitmapToGallery(context, bitmap, "SmartDot_Screen")
            }
            withContext(Dispatchers.Main.immediate) {
                val msgRes = if (uri != null) R.string.cutout_saved_gallery else R.string.cutout_save_failed
                Toast.makeText(context, context.getString(msgRes), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun cropCutoutBitmap(boxRect: RectF, viewW: Int, viewH: Int): Bitmap? {
        val source = retainedScreenBitmap?.takeIf { !it.isRecycled } ?: return null
        return CircleCutoutAndMediaHelper.cropBitmapToScreenRect(source, boxRect, viewW, viewH)
    }

    private fun saveCutoutToGallery(boxRect: RectF, viewW: Int, viewH: Int) {
        val cropped = cropCutoutBitmap(boxRect, viewW, viewH)
        if (cropped == null) {
            Toast.makeText(context, context.getString(R.string.cutout_save_failed), Toast.LENGTH_SHORT).show()
            return
        }
        serviceScope.launch {
            val uri = try {
                withContext(Dispatchers.IO) {
                    customGallerySaver?.invoke(cropped, "SmartDot_Cutout")
                        ?: CircleCutoutAndMediaHelper.saveBitmapToGallery(context, cropped, "SmartDot_Cutout")
                }
            } finally {
                runCatching {
                    if (!cropped.isRecycled) cropped.recycle()
                }
            }
            withContext(Dispatchers.Main.immediate) {
                val msgRes = if (uri != null) R.string.cutout_saved_gallery else R.string.cutout_save_failed
                Toast.makeText(context, context.getString(msgRes), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun copyFullScreenImageToClipboard() {
        val source = retainedScreenBitmap?.takeIf { !it.isRecycled }
        val copy = source?.let { runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() }
        if (copy == null) {
            Toast.makeText(context, context.getString(R.string.cutout_save_failed), Toast.LENGTH_SHORT).show()
            dismissOverlayIfShowing()
            return
        }
        copyBitmapAndCloseOverlay(copy)
    }

    private fun copyCutoutImageToClipboard(boxRect: RectF, viewW: Int, viewH: Int) {
        val source = retainedScreenBitmap?.takeIf { !it.isRecycled }
        if (source == null) {
            Toast.makeText(context, context.getString(R.string.cutout_save_failed), Toast.LENGTH_SHORT).show()
            dismissOverlayIfShowing()
            return
        }
        val isFullScreenBox = viewW > 0 && viewH > 0 &&
            boxRect.left <= 2f && boxRect.top <= 2f &&
            boxRect.right >= viewW - 2f && boxRect.bottom >= viewH - 2f
        val targetBitmap = if (isFullScreenBox) {
            runCatching { source.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        } else {
            CircleCutoutAndMediaHelper.cropBitmapToScreenRect(source, boxRect, viewW, viewH)
        }
        if (targetBitmap == null) {
            Toast.makeText(context, context.getString(R.string.cutout_save_failed), Toast.LENGTH_SHORT).show()
            dismissOverlayIfShowing()
            return
        }
        copyBitmapAndCloseOverlay(targetBitmap)
    }

    private fun copyBitmapAndCloseOverlay(targetBitmap: Bitmap) {
        serviceScope.launch {
            val fileUri = try {
                withContext(Dispatchers.IO) {
                    SelectionToolbarHelper.writeCutoutToCacheUri(
                        context = context,
                        bitmap = targetBitmap,
                        fileName = "copied_screen_${System.currentTimeMillis()}.png",
                        subDir = "shared_images",
                        quality = 100
                    )
                }
            } finally {
                runCatching { if (!targetBitmap.isRecycled) targetBitmap.recycle() }
            }
            withContext(Dispatchers.Main.immediate) {
                val copied = fileUri != null && runCatching {
                    val clip = ClipData.newUri(context.contentResolver, "Copied Image", fileUri)
                    clipboardManager.setPrimaryClip(clip)
                }.onFailure { e ->
                    Log.w(TAG, "Failed setting image URI on clipboard: $fileUri", e)
                }.isSuccess
                Toast.makeText(
                    context,
                    if (copied) "Image Copied to Clipboard" else context.getString(R.string.cutout_save_failed),
                    Toast.LENGTH_SHORT
                ).show()
                dismissOverlayIfShowing()
            }
        }
    }

    private fun copyQuestionToClipboardIfPresent(question: String) {
        val clean = question.trim()
        if (clean.isEmpty()) return
        lastSavedText = clean
        lastSavedTimestampMs = System.currentTimeMillis()
        runCatching {
            clipboardManager.setPrimaryClip(ClipData.newPlainText("SmartDot Question", clean))
        }
    }

    private fun launchFloatingGoogleTranslateText(selectedText: String) {
        val cleanText = selectedText.trim()
        val accent = runCatching { getAccentColor() }.getOrDefault(Color.parseColor("#00E5FF"))
        if (cleanText.isNotEmpty()) {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
            val popup = miniTextTranslatePopupOverlay ?: MiniTextTranslatePopupOverlay(
                context = context,
                windowManager = wm,
                clipboardManager = clipboardManager,
                translateHelperProvider = { getOrCreateTranslateHelper() }
            ).also { miniTextTranslatePopupOverlay = it }
            popup.show(
                selectedText = cleanText,
                accentColor = accent,
                serviceScope = serviceScope
            )
            return
        }

        val fullBmp = retainedScreenBitmap?.takeIf { !it.isRecycled }
        if (fullBmp != null) {
            val copy = runCatching { fullBmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
            if (copy != null) {
                try {
                    showInPlaceImageRegionTranslation(
                        croppedBitmap = copy,
                        fallbackNodes = emptyList(),
                        accentColor = accent
                    )
                } finally {
                    runCatching { if (!copy.isRecycled) copy.recycle() }
                }
                return
            }
        }

        Toast.makeText(context, context.getString(R.string.cutout_no_text), Toast.LENGTH_SHORT).show()
    }

    private fun launchFloatingGoogleTranslateCutout(
        boxRect: RectF,
        overlappingNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        viewW: Int,
        viewH: Int
    ) {
        val accent = runCatching { getAccentColor() }.getOrDefault(Color.parseColor("#00E5FF"))
        val cropped = cropCutoutBitmap(boxRect, viewW, viewH)
        val fallbackCropNodes = mapNodesToCropCoordinates(
            nodes = overlappingNodes,
            boxRect = boxRect,
            viewW = viewW,
            viewH = viewH,
            cropW = cropped?.width ?: boxRect.width().toInt().coerceAtLeast(1),
            cropH = cropped?.height ?: boxRect.height().toInt().coerceAtLeast(1)
        )
        try {
            if (cropped != null || fallbackCropNodes.isNotEmpty()) {
                showInPlaceImageRegionTranslation(
                    croppedBitmap = cropped,
                    fallbackNodes = fallbackCropNodes,
                    accentColor = accent
                )
            } else {
                Toast.makeText(context, context.getString(R.string.cutout_no_text), Toast.LENGTH_SHORT).show()
            }
        } finally {
            runCatching { if (cropped != null && !cropped.isRecycled) cropped.recycle() }
        }
    }

    private fun mapNodesToCropCoordinates(
        nodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        boxRect: RectF,
        viewW: Int,
        viewH: Int,
        cropW: Int,
        cropH: Int
    ): List<SmartDotAccessibilityService.ScreenTextNode> {
        if (nodes.isEmpty()) return emptyList()
        val boxW = boxRect.width().coerceAtLeast(1f)
        val boxH = boxRect.height().coerceAtLeast(1f)
        val scaleX = cropW.toFloat() / boxW
        val scaleY = cropH.toFloat() / boxH
        return nodes.mapIndexedNotNull { idx, node ->
            val clean = node.text.trim()
            if (clean.isEmpty()) return@mapIndexedNotNull null
            val b = node.boundsInScreen
            val l = ((b.left.toFloat() - boxRect.left) * scaleX).toInt().coerceIn(0, (cropW - 1).coerceAtLeast(0))
            val t = ((b.top.toFloat() - boxRect.top) * scaleY).toInt().coerceIn(0, (cropH - 1).coerceAtLeast(0))
            val r = ((b.right.toFloat() - boxRect.left) * scaleX).toInt().coerceIn(l + 1, cropW.coerceAtLeast(l + 1))
            val bot = ((b.bottom.toFloat() - boxRect.top) * scaleY).toInt().coerceIn(t + 1, cropH.coerceAtLeast(t + 1))
            node.copy(
                id = idx,
                boundsInScreen = android.graphics.Rect(l, t, r, bot)
            )
        }
    }

    private fun showInPlaceImageRegionTranslation(
        croppedBitmap: Bitmap?,
        fallbackNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        accentColor: Int
    ) {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val overlay = imageRegionTranslateOverlay ?: ImageRegionTranslateOverlay(
            context = context,
            windowManager = wm,
            clipboardManager = clipboardManager,
            ocrHelperProvider = { getOrCreateOcrHelper() },
            translateHelperProvider = { getOrCreateTranslateHelper() }
        ).also { imageRegionTranslateOverlay = it }

        overlay.show(
            croppedBitmap = croppedBitmap,
            fallbackNodes = fallbackNodes,
            accentColor = accentColor,
            serviceScope = serviceScope
        )
    }

    @androidx.annotation.VisibleForTesting
    internal fun setRetainedBitmapForTest(bitmap: Bitmap?) {
        retainedScreenBitmap = bitmap
    }

    internal fun searchCutoutBox(
        boxRect: RectF,
        overlappingNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        viewW: Int,
        viewH: Int,
        question: String = ""
    ) {
        val cleanQuestion = question.trim()
        if (cleanQuestion.isNotEmpty()) {
            copyQuestionToClipboardIfPresent(cleanQuestion)
        }

        val fallbackText = overlappingNodes.joinToString(" ") { it.text }.trim()
        val cropped = cropCutoutBitmap(boxRect, viewW, viewH)
        if (cropped != null) {
            try {
                if (cleanQuestion.isNotEmpty()) {
                    val fwm = floatingWindowManagerProvider?.invoke()
                    if (fwm != null) {
                        FloatingMiniApps.openGoogleImageSearchInBrowser(
                            context = context,
                            manager = fwm,
                            accentColor = runCatching { getAccentColor() }.getOrDefault(Color.parseColor("#00E5FF")),
                            fallbackQuery = "",
                            question = cleanQuestion,
                            cutoutBitmap = cropped,
                            stackNewInstance = true
                        )
                    } else {
                        SelectionToolbarHelper.launchGoogleSearchImageAndText(
                            context = context,
                            croppedBitmap = cropped,
                            question = cleanQuestion,
                            fallbackText = fallbackText
                        )
                    }
                } else {
                    val handledByCustom = customVisualSearchLauncher?.invoke(cropped) == true
                    if (!handledByCustom) {
                        val fwm = floatingWindowManagerProvider?.invoke()
                        if (fwm != null) {
                            FloatingMiniApps.openGoogleImageSearchInBrowser(
                                context = context,
                                manager = fwm,
                                accentColor = runCatching { getAccentColor() }.getOrDefault(Color.parseColor("#00E5FF")),
                                fallbackQuery = "",
                                question = "",
                                cutoutBitmap = cropped,
                                stackNewInstance = true
                            )
                        } else {
                            val intent = CircleCutoutAndMediaHelper.createVisualSearchIntent(context, cropped)
                            if (intent != null) {
                                context.startActivity(intent)
                            } else {
                                Toast.makeText(context, "Visual Search is unavailable on this device.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Cutout search launch failed", e)
                Toast.makeText(context, "Could not open Google Search / Lens.", Toast.LENGTH_SHORT).show()
            } finally {
                runCatching { if (!cropped.isRecycled) cropped.recycle() }
            }
            return
        }

        if (fallbackText.isNotEmpty() || cleanQuestion.isNotEmpty()) {
            launchGoogleSearch(fallbackText, cleanQuestion)
        } else {
            Toast.makeText(context, context.getString(R.string.cutout_save_failed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchVisualSearchCutout(boxRect: RectF, viewW: Int, viewH: Int) {
        searchCutoutBox(boxRect, emptyList(), viewW, viewH, "")
    }

    private fun launchGoogleAiModeCutout(
        boxRect: RectF,
        overlappingNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        viewW: Int,
        viewH: Int,
        question: String = ""
    ) {
        val cleanQuestion = question.trim()
        val cropped = cropCutoutBitmap(boxRect, viewW, viewH)
        try {
            // Never convert cutout image to OCR text for Google AI Mode — upload the actual cutout bitmap
            openAiInFloatingBrowser("google_ai_mode", "", cleanQuestion, cropped)
        } finally {
            runCatching { if (cropped != null && !cropped.isRecycled) cropped.recycle() }
        }
    }

    private fun launchFloatingBrowserCutout(
        boxRect: RectF,
        overlappingNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        viewW: Int,
        viewH: Int,
        question: String = ""
    ) {
        val cleanQuestion = question.trim()
        val fallbackText = overlappingNodes.joinToString(" ") { it.text }.trim()
        val cropped = cropCutoutBitmap(boxRect, viewW, viewH)
        try {
            val queryForBrowser = if (cropped != null) "" else fallbackText
            openAiInFloatingBrowser("floating_browser", queryForBrowser, cleanQuestion, cropped)
        } finally {
            runCatching { if (cropped != null && !cropped.isRecycled) cropped.recycle() }
        }
    }

    private fun launchGeminiCutout(
        boxRect: RectF,
        overlappingNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        viewW: Int,
        viewH: Int,
        question: String = ""
    ) {
        val cleanQuestion = question.trim()
        val fallbackText = overlappingNodes.joinToString(" ") { it.text }.trim()
        val cropped = cropCutoutBitmap(boxRect, viewW, viewH)
        try {
            openAiInFloatingBrowser("gemini", if (cropped != null) "" else fallbackText, cleanQuestion, cropped)
        } finally {
            runCatching { if (cropped != null && !cropped.isRecycled) cropped.recycle() }
        }
    }

    private fun launchChatGptCutout(
        boxRect: RectF,
        overlappingNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        viewW: Int,
        viewH: Int,
        question: String = ""
    ) {
        val cleanQuestion = question.trim()
        val cropped = cropCutoutBitmap(boxRect, viewW, viewH)
        try {
            // Never convert cutout image to OCR text for ChatGPT — upload the actual cutout bitmap
            openAiInFloatingBrowser("chatgpt", "", cleanQuestion, cropped)
        } finally {
            runCatching { if (cropped != null && !cropped.isRecycled) cropped.recycle() }
        }
    }

    private fun shareCutout(
        boxRect: RectF,
        overlappingNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        viewW: Int,
        viewH: Int
    ) {
        val cropped = cropCutoutBitmap(boxRect, viewW, viewH)
        if (cropped != null) {
            try {
                val handler = customShareImageHandler
                if (handler != null) {
                    handler(cropped)
                } else {
                    SelectionToolbarHelper.launchShareImage(context, cropped)
                }
            } finally {
                runCatching { if (!cropped.isRecycled) cropped.recycle() }
            }
            return
        }
        val fallbackText = overlappingNodes.joinToString(" ") { it.text }.trim()
        if (fallbackText.isNotEmpty()) {
            shareSelectedText(fallbackText)
        } else {
            Toast.makeText(context, context.getString(R.string.cutout_save_failed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun extractCutoutText(
        boxRect: RectF,
        overlappingNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        viewW: Int,
        viewH: Int,
        onResult: (String) -> Unit
    ) {
        val source = retainedScreenBitmap?.takeIf { !it.isRecycled }
        if (source == null) {
            onResult(overlappingNodes.joinToString(" ") { it.text }.trim())
            return
        }

        val cropped = CircleCutoutAndMediaHelper.cropBitmapToScreenRect(source, boxRect, viewW, viewH)
        serviceScope.launch {
            val extracted = try {
                if (cropped != null) {
                    val result = getOrCreateOcrHelper().recognizeInMemoryBitmap(cropped, cropped.width, cropped.height)
                    result.lineNodes.joinToString("\n") { it.text }.ifBlank {
                        result.wordNodes.joinToString(" ") { it.text }
                    }
                } else {
                    ""
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cutout box OCR failed", e)
                ""
            } finally {
                runCatching {
                    if (cropped != null && !cropped.isRecycled) cropped.recycle()
                }
            }

            val finalText = extracted.ifBlank {
                overlappingNodes.joinToString(" ") { it.text }.trim()
            }.trim()

            withContext(Dispatchers.Main.immediate) {
                onResult(finalText)
            }
        }
    }

    private fun speakTextInCutoutBox(
        boxRect: RectF,
        overlappingNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        viewW: Int,
        viewH: Int
    ) {
        extractCutoutText(boxRect, overlappingNodes, viewW, viewH) { finalText ->
            if (finalText.isNotEmpty()) {
                speakText(finalText)
            } else {
                Toast.makeText(context, context.getString(R.string.cutout_no_text), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun translateTextInCutoutBox(
        boxRect: RectF,
        overlappingNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        viewW: Int,
        viewH: Int,
        onTranslated: (String?) -> Unit
    ) {
        extractCutoutText(boxRect, overlappingNodes, viewW, viewH) { finalText ->
            if (finalText.isEmpty()) {
                Toast.makeText(context, context.getString(R.string.cutout_no_text), Toast.LENGTH_SHORT).show()
                onTranslated(null)
            } else {
                translateHighlightedText(finalText) { translated ->
                    onTranslated(translated)
                }
            }
        }
    }

    private fun copyTextInCutoutBox(
        boxRect: RectF,
        overlappingNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        viewW: Int,
        viewH: Int
    ) {
        extractCutoutText(boxRect, overlappingNodes, viewW, viewH) { finalText ->
            if (finalText.isNotEmpty()) {
                copyAndSaveText(finalText)
                overlayController?.dismiss()
                ocrRequestToken++
                isActive = false
                releaseRetainedBitmap()
                stopSpeaking()
                setHostOverlaysVisible(true)
                Toast.makeText(context, context.getString(R.string.screen_copy_copied), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, context.getString(R.string.cutout_no_text), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun copyAndSaveText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return

        lastSavedText = trimmed
        lastSavedTimestampMs = System.currentTimeMillis()

        val dbText = if (trimmed.length > 20000) trimmed.take(20000) else trimmed
        ClipboardSyncHelper.markCaptured(dbText)

        val clipData = ClipData.newPlainText("Screen Text Copy", trimmed)
        clipboardManager.setPrimaryClip(clipData)

        serviceScope.launch {
            withContext(Dispatchers.IO) {
                SmartDotDatabase.getDatabase(context)
                    .smartDotDao()
                    .insertClip(ClipEntry(text = dbText))
            }
        }
    }

    private fun releaseRetainedBitmap() {
        retainedScreenBitmap?.let { bmp ->
            runCatching {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
        retainedScreenBitmap = null
    }

    fun dismissOverlayIfShowing() {
        ocrRequestToken++
        isActive = false
        scanCompleted = false
        overlayController?.dismiss()
        imageRegionTranslateOverlay?.dismiss()
        miniTextTranslatePopupOverlay?.dismiss()
        releaseRetainedBitmap()
        stopSpeaking()
        setHostOverlaysVisible(true)
    }

    fun release() {
        ocrRequestToken++
        mainHandler.removeCallbacksAndMessages(null)
        releaseRetainedBitmap()
        stopSpeaking()
        overlayController?.dismiss()
        overlayController = null
        imageRegionTranslateOverlay?.dismiss()
        imageRegionTranslateOverlay = null
        miniTextTranslatePopupOverlay?.dismiss()
        miniTextTranslatePopupOverlay = null
        ocrHelper?.close()
        ocrHelper = null
        translateHelper?.close()
        translateHelper = null
        isActive = false
        scanCompleted = false
    }

    companion object {
        private const val TAG = "ScreenTextCopyCtrl"
        internal const val CAPTURE_HIDE_DELAY_MS = 16L
        private val DEFAULT_EXTRACTOR: () -> List<SmartDotAccessibilityService.ScreenTextNode>? = {
            SmartDotAccessibilityService.instance?.extractVisibleScreenTextNodes()
        }
        private val DEFAULT_BITMAP_CAPTURER: ((Bitmap?) -> Unit) -> Unit = { callback ->
            val service = SmartDotAccessibilityService.instance
            if (service != null) {
                service.captureScreenBitmapInMemory(callback)
            } else {
                callback(null)
            }
        }
    }
}
