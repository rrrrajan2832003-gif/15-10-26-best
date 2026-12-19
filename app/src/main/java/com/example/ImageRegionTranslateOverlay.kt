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
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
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
 * Single unified floating card for cropped image region translation:
 * 1. Top section: exact cropped image preview (Bitmap) with zero overlaid mini-boxes.
 * 2. Bottom section (directly below the image inside the same card): complete, unified
 *    Google Translate output (`clients5.google.com/translate_a/t?client=dict-chrome-ex`
 *    with automatic Hindi <-> English detection) alongside compact Copy & Close (X) buttons.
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
    private var langBadgeView: TextView? = null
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
        }
        ownedBitmap = bitmapCopy

        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val screenW = context.resources.displayMetrics.widthPixels.coerceAtLeast((320 * density).toInt())
        val screenH = context.resources.displayMetrics.heightPixels.coerceAtLeast((480 * density).toInt())
        val cardW = (screenW * 0.90f).toInt().coerceIn((240 * density).toInt(), (420 * density).toInt())
        val maxImageH = (screenH * 0.36f).toInt().coerceAtLeast((120 * density).toInt())
        val maxTextH = (screenH * 0.30f).toInt().coerceAtLeast((110 * density).toInt())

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

        // ONE single unified card: top cropped image + bottom Google Translate text (no inner mini-boxes)
        val cardRadiusPx = 18f * density
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            elevation = 16f * density
            clipToOutline = true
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

        // 1. TOP SECTION: Exact cropped image preview (clean, zero inner boxes/pills)
        val imageHeader = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setBackgroundColor(Color.parseColor("#090E1A"))
            visibility = if (bitmapCopy != null) View.VISIBLE else View.GONE
        }

        if (bitmapCopy != null) {
            val previewImage = ImageView(context).apply {
                tag = "region_translate_image_preview"
                setImageBitmap(bitmapCopy)
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
                maxHeight = maxImageH
                contentDescription = "Cropped screen region preview"
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            }
            imageHeader.addView(previewImage)
            card.addView(imageHeader)

            // Crisp hairline divider between cropped image and Google Translate output section
            val divider = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (1f * density).toInt().coerceAtLeast(1)
                )
                setBackgroundColor(Color.argb(65, 148, 163, 184))
            }
            card.addView(divider)
        }

        // 2. BOTTOM SECTION: Unified Google Translate output + compact Copy & Close (X) controls
        val bottomSection = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                (14 * density).toInt(),
                (6 * density).toInt(),
                (8 * density).toInt(),
                (14 * density).toInt()
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val actionBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val badge = TextView(context).apply {
            tag = "region_translate_lang_badge"
            text = context.getString(R.string.screen_translate_translating)
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accentColor)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        langBadgeView = badge

        val touchTargetPx = (48 * density).toInt()
        val btnCopyAll = ImageButton(context).apply {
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
            val pad = (13 * density).toInt()
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(touchTargetPx, touchTargetPx)
            setOnClickListener {
                copyAllTranslatedText(serviceScope)
            }
        }

        val btnClose = ImageButton(context).apply {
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
            val pad = (14 * density).toInt()
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(touchTargetPx, touchTargetPx)
            setOnClickListener {
                dismiss()
                onDismiss?.invoke()
            }
        }

        actionBar.addView(badge)
        actionBar.addView(btnCopyAll)
        actionBar.addView(btnClose)

        val resultScroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxSpec = MeasureSpec.makeMeasureSpec(maxTextH, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, maxSpec)
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (6 * density).toInt()
            }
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
            ).apply {
                topMargin = (2 * density).toInt()
                marginEnd = (6 * density).toInt()
            }
            visibility = View.VISIBLE
        }
        statusBannerView = statusBanner

        bottomSection.addView(actionBar)
        bottomSection.addView(statusBanner)
        bottomSection.addView(resultScroll)

        card.addView(bottomSection)
        popupWrapper.addView(card)
        scrim.addView(popupWrapper, wrapperLp)

        // Allow dragging the unified card smoothly by either the cropped image or header bar
        var dragDownX = 0f
        var dragDownY = 0f
        var startTransX = 0f
        var startTransY = 0f
        val dragListener = View.OnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragDownX = ev.rawX
                    dragDownY = ev.rawY
                    startTransX = popupWrapper.translationX
                    startTransY = popupWrapper.translationY
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - dragDownX
                    val dy = ev.rawY - dragDownY
                    if (abs(dx) > 4f * density || abs(dy) > 4f * density) {
                        popupWrapper.translationX = startTransX + dx
                        popupWrapper.translationY = startTransY + dy
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
        imageHeader.setOnTouchListener(dragListener)
        actionBar.setOnTouchListener(dragListener)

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
                langBadgeView?.text = "Region Translate"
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
            langBadgeView?.text = if (detectedTargetCode == "en") {
                "HI → EN • Google Translate"
            } else {
                "EN → HI • Google Translate"
            }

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
                langBadgeView?.text = if (detectedTargetCode == "en") {
                    "Hindi → English"
                } else {
                    "Auto → Hindi"
                }
                statusBannerView?.visibility = View.GONE
                translationTextView?.apply {
                    text = finalTranslated
                    visibility = View.VISIBLE
                }
            } else {
                // Fallback to batch helper if single online request failed or test mocked batch only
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
                    langBadgeView?.text = if (detectedTargetCode == "en") {
                        "Hindi → English"
                    } else {
                        "Auto → Hindi"
                    }
                    statusBannerView?.visibility = View.GONE
                    translationTextView?.apply {
                        text = currentTranslatedText
                        visibility = View.VISIBLE
                    }
                } else {
                    langBadgeView?.text = "Region Translate"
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
        langBadgeView = null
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
