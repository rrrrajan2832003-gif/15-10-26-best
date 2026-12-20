package com.example

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.database.ClipEntry
import com.example.database.SmartDotDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Single unified draggable floating card for cropped image region translation:
 * - Outer card with rounded border and top-right Copy & Close (X) controls.
 * - Top inner box: actual cropped image preview (Bitmap) with explicitly calculated height so it always renders visibly.
 * - Bottom inner box: clean Google Translate output text ONLY (no language-pair labels).
 * - Smoothly draggable anywhere on screen via top bar, image box, or card background.
 */
class ImageRegionTranslateOverlay(
    private val context: Context,
    private val windowManager: WindowManager,
    private val clipboardManager: ClipboardManager,
    private val ocrHelperProvider: () -> ScreenOcrHelper,
    private val translateHelperProvider: () -> ScreenTranslateHelper
) {

    private var rootScrim: FrameLayout? = null
    private var cardContainer: LinearLayout? = null
    private var translationTextView: TextView? = null
    private var statusBannerView: TextView? = null
    private var ownedBitmap: Bitmap? = null
    private var activeJob: Job? = null
    private var requestToken: Long = 0L
    private var detectedTargetCode: String = "hi"
    private var currentTranslatedText: String = ""
    private var currentTranslatedNodes: List<ScreenTranslateHelper.TranslatedNode> = emptyList()

    fun isShowing(): Boolean = rootScrim != null

    @VisibleForTesting
    internal fun getOverlayRootView(): View? = rootScrim

    @VisibleForTesting
    internal fun getCardContainerView(): View? = cardContainer

    @VisibleForTesting
    internal fun getRenderedTranslatedNodes(): List<ScreenTranslateHelper.TranslatedNode> =
        currentTranslatedNodes.toList()

    @VisibleForTesting
    internal fun getRenderedTranslatedBoxesCount(): Int =
        if (currentTranslatedText.isNotBlank()) 1 else currentTranslatedNodes.size

    @VisibleForTesting
    internal fun getDetectedTargetLanguageCode(): String = detectedTargetCode

    fun getCombinedTranslatedText(): String {
        if (currentTranslatedText.isNotBlank()) return currentTranslatedText
        return currentTranslatedNodes
            .map { it.result.translatedText.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(
        croppedBitmap: Bitmap?,
        fallbackNodes: List<SmartDotAccessibilityService.ScreenTextNode> = emptyList(),
        accentColor: Int,
        serviceScope: CoroutineScope,
        onDismiss: (() -> Unit)? = null
    ) {
        dismiss()
        val token = ++requestToken

        val bitmapCopy = croppedBitmap?.takeIf { !it.isRecycled }?.let { bmp ->
            runCatching { bmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                ?: runCatching { bmp.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull()
        }
        ownedBitmap = bitmapCopy

        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val screenW = context.resources.displayMetrics.widthPixels.coerceAtLeast((320 * density).toInt())
        val screenH = context.resources.displayMetrics.heightPixels.coerceAtLeast((480 * density).toInt())
        val cardW = (screenW * 0.90f).toInt().coerceIn((240 * density).toInt(), (420 * density).toInt())
        val cardPadPx = (10 * density).toInt()
        val innerContentW = (cardW - cardPadPx * 2).coerceAtLeast((180 * density).toInt())
        val maxImageH = (screenH * 0.36f).toInt().coerceAtLeast((120 * density).toInt())
        val minImageH = (48 * density).toInt()
        val maxTextH = (screenH * 0.32f).toInt().coerceAtLeast((100 * density).toInt())

        val scrim = object : FrameLayout(context) {
            override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
                if (event?.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    dismiss()
                    onDismiss?.invoke()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            setBackgroundColor(Color.argb(148, 8, 13, 26))
            isFocusableInTouchMode = true
            setOnClickListener {
                dismiss()
                onDismiss?.invoke()
            }
        }

        val popupWrapper = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }

        val wrapperLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )

        var dragDownX = 0f
        var dragDownY = 0f
        var startTransX = 0f
        var startTransY = 0f
        var isDraggingCard = false
        var touchDownOnButton = false
        val dragSlopPx = 6f * density

        val touchTargetPx = (44 * density).toInt()
        lateinit var btnCopyAll: ImageButton
        lateinit var btnClose: ImageButton
        lateinit var resultScroll: ScrollView

        fun isTouchInsideView(view: View, rawX: Float, rawY: Float): Boolean {
            if (view.visibility != View.VISIBLE) return false
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            return rawX >= loc[0] && rawX <= loc[0] + view.width &&
                rawY >= loc[1] && rawY <= loc[1] + view.height
        }

        // Single unified outer card — draggable smoothly from its top bar, image box, or background
        val cardRadiusPx = 18f * density
        val card = object : LinearLayout(context) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dragDownX = ev.rawX
                        dragDownY = ev.rawY
                        startTransX = popupWrapper.translationX
                        startTransY = popupWrapper.translationY
                        isDraggingCard = false
                        touchDownOnButton = isTouchInsideView(btnCopyAll, ev.rawX, ev.rawY) ||
                            isTouchInsideView(btnClose, ev.rawX, ev.rawY)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!touchDownOnButton) {
                            val dx = ev.rawX - dragDownX
                            val dy = ev.rawY - dragDownY
                            val startedInsideScroll = isTouchInsideView(resultScroll, dragDownX, dragDownY)
                            val scrollCanScrollV = resultScroll.canScrollVertically(1) || resultScroll.canScrollVertically(-1)
                            val allowDragFromScroll = !startedInsideScroll || !scrollCanScrollV || abs(dx) > abs(dy) * 1.2f
                            if (allowDragFromScroll && (isDraggingCard || abs(dx) > dragSlopPx || abs(dy) > dragSlopPx)) {
                                if (!isDraggingCard) {
                                    isDraggingCard = true
                                    val cancelEv = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                                    super.dispatchTouchEvent(cancelEv)
                                    cancelEv.recycle()
                                }
                                // Clamp strictly inside visible screen bounds with 8dp margins and system bar insets
                                val marginPx = 8f * density
                                val curW = (popupWrapper.width.takeIf { it > 0 } ?: this.width.takeIf { it > 0 } ?: cardW).toFloat()
                                val curH = (popupWrapper.height.takeIf { it > 0 } ?: this.height.takeIf { it > 0 } ?: this.measuredHeight.takeIf { it > 0 } ?: cardW).toFloat()
                                var statusBarH = 0
                                var navBarH = 0
                                ViewCompat.getRootWindowInsets(scrim)?.let { ri ->
                                    val sb = ri.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
                                    val nb = ri.getInsets(WindowInsetsCompat.Type.navigationBars())
                                    statusBarH = sb.top
                                    navBarH = nb.bottom
                                }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    runCatching {
                                        val wi = windowManager.currentWindowMetrics.windowInsets
                                        val sb = wi.getInsetsIgnoringVisibility(
                                            android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.displayCutout()
                                        )
                                        val nb = wi.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.navigationBars())
                                        statusBarH = maxOf(statusBarH, sb.top)
                                        navBarH = maxOf(navBarH, nb.bottom)
                                    }
                                }
                                if (statusBarH <= 0) {
                                    val sid = context.resources.getIdentifier("status_bar_height", "dimen", "android")
                                    if (sid > 0) statusBarH = runCatching { context.resources.getDimensionPixelSize(sid) }.getOrDefault(0)
                                }
                                if (navBarH <= 0) {
                                    val nid = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
                                    if (nid > 0) navBarH = runCatching { context.resources.getDimensionPixelSize(nid) }.getOrDefault(0)
                                }
                                val rootW = scrim.width.takeIf { it > 0 }?.toFloat() ?: screenW.toFloat()
                                val rootH = scrim.height.takeIf { it > 0 }?.toFloat() ?: screenH.toFloat()
                                val baseLeft = popupWrapper.left.toFloat()
                                val baseTop = popupWrapper.top.toFloat()
                                val minX = marginPx
                                val maxX = (rootW - curW - marginPx).coerceAtLeast(minX)
                                val minY = statusBarH.toFloat() + marginPx
                                val maxY = (rootH - navBarH.toFloat() - curH - marginPx).coerceAtLeast(minY)
                                val targetX = (baseLeft + startTransX + dx).coerceIn(minX, maxX)
                                val targetY = (baseTop + startTransY + dy).coerceIn(minY, maxY)
                                popupWrapper.translationX = targetX - baseLeft
                                popupWrapper.translationY = targetY - baseTop
                                return true
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (isDraggingCard) {
                            isDraggingCard = false
                            touchDownOnButton = false
                            return true
                        }
                        touchDownOnButton = false
                    }
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            elevation = 16f * density
            clipToOutline = true
            setPadding(cardPadPx, (4 * density).toInt(), cardPadPx, cardPadPx)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cardRadiusPx)
                }
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = cardRadiusPx
                setColor(Color.parseColor("#0F172A"))
                setStroke((1.5f * density).toInt().coerceAtLeast(1), accentColor)
            }
            layoutParams = LinearLayout.LayoutParams(cardW, LinearLayout.LayoutParams.WRAP_CONTENT)
        }

        // Top-right action bar (Copy & Close X only — ZERO language-pair text)
        val topActionBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (4 * density).toInt()
            }
        }

        val dragSpacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, (32 * density).toInt(), 1f)
        }

        btnCopyAll = ImageButton(context).apply {
            id = R.id.btn_region_translate_copy
            tag = "region_translate_copy_all"
            setImageResource(R.drawable.ic_ocr_copy)
            setColorFilter(accentColor, PorterDuff.Mode.SRC_IN)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Copy translated text"
            TooltipCompat.setTooltipText(this, "Copy")
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            isFocusable = true
            val pad = (11 * density).toInt()
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(touchTargetPx, touchTargetPx).apply {
                marginEnd = (2 * density).toInt()
            }
            setOnClickListener {
                copyAllTranslatedText(serviceScope)
            }
        }

        btnClose = ImageButton(context).apply {
            id = R.id.btn_region_translate_close
            tag = "region_translate_close"
            setImageResource(R.drawable.ic_app_close)
            setColorFilter(Color.parseColor("#CBD5E1"), PorterDuff.Mode.SRC_IN)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Close region translator"
            TooltipCompat.setTooltipText(this, "Close")
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            isFocusable = true
            val pad = (12 * density).toInt()
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(touchTargetPx, touchTargetPx)
            setOnClickListener {
                dismiss()
                onDismiss?.invoke()
            }
        }

        topActionBar.addView(dragSpacer)
        topActionBar.addView(btnCopyAll)
        topActionBar.addView(btnClose)
        card.addView(topActionBar)

        val innerCornerPx = 12f * density

        // 1. TOP INNER BOX: Actual cropped image Bitmap with explicit computed height (never collapses to 0)
        if (bitmapCopy != null) {
            val bmpW = bitmapCopy.width.coerceAtLeast(1)
            val bmpH = bitmapCopy.height.coerceAtLeast(1)
            val imageBoxPad = (4 * density).toInt()
            val availImgW = (innerContentW - imageBoxPad * 2).coerceAtLeast(64)
            val scaledH = (bmpH.toFloat() * (availImgW.toFloat() / bmpW.toFloat())).toInt()
            val displayImgH = scaledH.coerceIn(minImageH, maxImageH)

            val imageInnerBox = FrameLayout(context).apply {
                clipToOutline = true
                setPadding(imageBoxPad, imageBoxPad, imageBoxPad, imageBoxPad)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, innerCornerPx)
                    }
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = innerCornerPx
                    setColor(Color.parseColor("#090E1A"))
                    setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(60, 148, 163, 184))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                }
            }

            val previewImage = ImageView(context).apply {
                tag = "region_translate_image_preview"
                setImageBitmap(bitmapCopy)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "Cropped screen region preview"
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    displayImgH,
                    Gravity.CENTER
                )
            }
            imageInnerBox.addView(previewImage)
            card.addView(imageInnerBox)
        }

        // 2. BOTTOM INNER BOX: Clean Google Translate output ONLY (no "Hindi - English" text)
        val bottomInnerBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                (12 * density).toInt(),
                (10 * density).toInt(),
                (12 * density).toInt(),
                (10 * density).toInt()
            )
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = innerCornerPx
                setColor(Color.parseColor("#1E293B"))
                setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(65, 148, 163, 184))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        resultScroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxSpec = MeasureSpec.makeMeasureSpec(maxTextH, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, maxSpec)
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val translationText = TextView(context).apply {
            tag = "region_translate_output_text"
            text = ""
            textSize = 14.5f
            setLineSpacing(2f * density, 1.18f)
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextIsSelectable(true)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
            visibility = View.GONE
        }
        translationTextView = translationText
        resultScroll.addView(translationText)

        val statusBanner = TextView(context).apply {
            tag = "region_translate_status"
            text = context.getString(R.string.screen_translate_translating)
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            visibility = View.VISIBLE
        }
        statusBannerView = statusBanner

        bottomInnerBox.addView(statusBanner)
        bottomInnerBox.addView(resultScroll)
        card.addView(bottomInnerBox)

        popupWrapper.addView(card)
        scrim.addView(popupWrapper, wrapperLp)

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            0,
            0,
            layoutType,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        rootScrim = scrim
        cardContainer = card

        try {
            windowManager.addView(scrim, params)
            scrim.requestFocus()
        } catch (e: Exception) {
            Log.e(TAG, "Failed adding ImageRegionTranslateOverlay", e)
            dismiss()
            onDismiss?.invoke()
            return
        }

        startOcrAndTranslatePipeline(
            token = token,
            bitmap = bitmapCopy,
            fallbackNodes = fallbackNodes,
            serviceScope = serviceScope
        )
    }

    private fun startOcrAndTranslatePipeline(
        token: Long,
        bitmap: Bitmap?,
        fallbackNodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        serviceScope: CoroutineScope
    ) {
        activeJob?.cancel()
        val job = Job(serviceScope.coroutineContext[Job])
        activeJob = job
        val overlayScope = CoroutineScope(Dispatchers.Main.immediate + job)

        overlayScope.launch {
            val recognizedBlocks: List<SmartDotAccessibilityService.ScreenTextNode> = withContext(Dispatchers.Default) {
                val fromOcr = if (bitmap != null && !bitmap.isRecycled) {
                    runCatching {
                        val ocr = ocrHelperProvider().recognizeInMemoryBitmap(
                            bitmap = bitmap,
                            targetScreenWidth = bitmap.width,
                            targetScreenHeight = bitmap.height
                        )
                        ocr.blockNodes.ifEmpty {
                            ScreenOcrHelper.groupLinesIntoParagraphBlocks(ocr.lineNodes)
                        }.ifEmpty { ocr.lineNodes }
                    }.getOrElse { e ->
                        Log.w(TAG, "Cropped region OCR failed", e)
                        emptyList()
                    }
                } else {
                    emptyList()
                }
                fromOcr.ifEmpty { ScreenOcrHelper.groupLinesIntoParagraphBlocks(fallbackNodes) }
            }

            if (token != requestToken || rootScrim == null) return@launch

            if (recognizedBlocks.isEmpty()) {
                statusBannerView?.apply {
                    text = context.getString(R.string.cutout_no_text)
                    visibility = View.VISIBLE
                }
                translationTextView?.visibility = View.GONE
                return@launch
            }

            val combinedSource = recognizedBlocks
                .joinToString("\n") { it.text.trim() }
                .trim()
            detectedTargetCode = ScreenTranslateHelper.resolveTargetLanguage(combinedSource)

            val helper = translateHelperProvider()
            val unifiedResult = try {
                helper.translateOnlineOnly(combinedSource)
            } catch (e: Exception) {
                Log.w(TAG, "Unified online Google Translate failed", e)
                null
            }

            if (token != requestToken || rootScrim == null) return@launch

            val finalTranslated = unifiedResult?.translatedText?.trim().orEmpty()
            if (unifiedResult != null && finalTranslated.isNotEmpty()) {
                currentTranslatedText = finalTranslated
                val unionBounds = Rect(recognizedBlocks.first().boundsInScreen).apply {
                    for (i in 1 until recognizedBlocks.size) {
                        union(recognizedBlocks[i].boundsInScreen)
                    }
                }
                currentTranslatedNodes = listOf(
                    ScreenTranslateHelper.TranslatedNode(
                        node = SmartDotAccessibilityService.ScreenTextNode(
                            id = 0,
                            text = combinedSource,
                            boundsInScreen = unionBounds,
                            hasVisibleText = true
                        ),
                        result = unifiedResult
                    )
                )
                statusBannerView?.visibility = View.GONE
                translationTextView?.apply {
                    text = finalTranslated
                    visibility = View.VISIBLE
                }
            } else {
                val batchFallback = try {
                    helper.translateLinesBatchOnlineOnly(recognizedBlocks)
                } catch (e: Exception) {
                    emptyList()
                }
                if (token != requestToken || rootScrim == null) return@launch
                if (batchFallback.isNotEmpty()) {
                    currentTranslatedNodes = batchFallback
                    currentTranslatedText = batchFallback
                        .map { it.result.translatedText.trim() }
                        .filter { it.isNotEmpty() }
                        .joinToString("\n")
                    statusBannerView?.visibility = View.GONE
                    translationTextView?.apply {
                        text = currentTranslatedText
                        visibility = View.VISIBLE
                    }
                } else {
                    statusBannerView?.apply {
                        text = "Translation failed. Check internet connection."
                        visibility = View.VISIBLE
                    }
                    translationTextView?.visibility = View.GONE
                }
            }
        }
    }

    private fun copyAllTranslatedText(serviceScope: CoroutineScope) {
        val text = getCombinedTranslatedText()
        if (text.isEmpty()) {
            Toast.makeText(context, context.getString(R.string.screen_translate_translating), Toast.LENGTH_SHORT).show()
            return
        }
        copyTextAndRecord(text, serviceScope)
        Toast.makeText(context, context.getString(R.string.screen_copy_copied), Toast.LENGTH_SHORT).show()
    }

    private fun copyTextAndRecord(text: String, serviceScope: CoroutineScope? = null) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val dbText = if (trimmed.length > 20000) trimmed.take(20000) else trimmed
        ClipboardSyncHelper.markCaptured(dbText)
        runCatching {
            clipboardManager.setPrimaryClip(ClipData.newPlainText("Translated Region", trimmed))
        }
        val scope = serviceScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch(Dispatchers.IO) {
            runCatching {
                SmartDotDatabase.getDatabase(context)
                    .smartDotDao()
                    .insertClip(ClipEntry(text = dbText))
            }
        }
    }

    fun dismiss() {
        requestToken++
        activeJob?.cancel()
        activeJob = null

        rootScrim?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        rootScrim = null
        cardContainer = null
        translationTextView = null
        statusBannerView = null
        currentTranslatedText = ""
        currentTranslatedNodes = emptyList()

        ownedBitmap?.let { bmp ->
            runCatching {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
        ownedBitmap = null
    }

    companion object {
        private const val TAG = "ImageRegionTranslate"
    }
}
