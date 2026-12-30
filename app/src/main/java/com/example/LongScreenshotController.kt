package com.example

import android.accessibilityservice.GestureDescription
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.OutputStream
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Item 9: Floating Long Screenshot (Scrolling Capture).
 * Uses SmartDotAccessibilityService to capture consecutive frames while performing smooth
 * vertical scroll gestures, strips duplicate header/footer overlap, stitches frames into
 * one tall long screenshot Bitmap, and shows a preview overlay with Save to Gallery & Share.
 */
object LongScreenshotController {

    @Volatile
    private var isCapturing = false
    @Volatile
    private var stopRequested = false

    private var statusPillView: View? = null
    private var previewView: View? = null

    fun start(context: Context, scope: CoroutineScope, accentColor: Int) {
        val a11y = SmartDotAccessibilityService.instance
        if (a11y == null) {
            Toast.makeText(
                context,
                context.getString(R.string.screen_copy_accessibility_required),
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Toast.makeText(context, "Long Screenshot requires Android 11+", Toast.LENGTH_SHORT).show()
            return
        }
        if (isCapturing) {
            stopRequested = true
            return
        }

        val appCtx = context.applicationContext ?: context
        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        isCapturing = true
        stopRequested = false

        showStatusPill(appCtx, wm, accentColor)

        scope.launch {
            val frames = ArrayList<Bitmap>()
            try {
                delay(280L)
                val maxFrames = 8
                for (i in 0 until maxFrames) {
                    if (stopRequested) break
                    updatePillVisibility(View.INVISIBLE)
                    delay(110L)
                    val frame = captureFrameSuspend(a11y)
                    updatePillVisibility(View.VISIBLE)
                    if (frame == null) break

                    if (frames.isNotEmpty() && areFramesAlmostIdentical(frames.last(), frame)) {
                        frame.recycle()
                        break
                    }
                    frames.add(frame)
                    updatePillText("Captured ${frames.size}/$maxFrames • Tap to Stop")
                    if (i == maxFrames - 1 || stopRequested) break

                    performScrollUpGesture(a11y, frame.width, frame.height)
                    delay(520L)
                }
            } finally {
                removeStatusPill(wm)
                isCapturing = false
            }

            if (frames.isEmpty()) {
                Toast.makeText(appCtx, "Could not capture screen", Toast.LENGTH_SHORT).show()
                return@launch
            }

            val stitched = withContext(Dispatchers.Default) {
                stitchBitmaps(frames)
            }
            frames.forEach { if (it != stitched && !it.isRecycled) it.recycle() }

            if (stitched != null) {
                showPreviewOverlay(appCtx, wm, stitched, accentColor, scope)
            }
        }
    }

    private suspend fun captureFrameSuspend(a11y: SmartDotAccessibilityService): Bitmap? =
        suspendCancellableCoroutine { cont ->
            a11y.captureScreenBitmapInMemory { bmp ->
                if (cont.isActive) cont.resume(bmp)
            }
        }

    private fun performScrollUpGesture(a11y: SmartDotAccessibilityService, w: Int, h: Int) {
        val x = w * 0.5f
        val startY = h * 0.72f
        val endY = h * 0.28f
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 380L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        runCatching { a11y.dispatchGesture(gesture, null, null) }
    }

    private fun areFramesAlmostIdentical(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height) return false
        val stepY = (a.height / 14).coerceAtLeast(1)
        val stepX = (a.width / 10).coerceAtLeast(1)
        var diffSum = 0L
        var samples = 0
        var y = a.height / 5
        while (y < (a.height * 4) / 5) {
            var x = stepX
            while (x < a.width - stepX) {
                val pa = a.getPixel(x, y)
                val pb = b.getPixel(x, y)
                diffSum += abs(Color.red(pa) - Color.red(pb)) +
                    abs(Color.green(pa) - Color.green(pb)) +
                    abs(Color.blue(pa) - Color.blue(pb))
                samples++
                x += stepX
            }
            y += stepY
        }
        if (samples == 0) return true
        val avgDiff = diffSum.toFloat() / samples.toFloat()
        return avgDiff < 4.5f
    }

    /**
     * Stitches consecutive vertical screenshots cleanly by finding matching overlapping bands
     * and ignoring fixed status-bar/navigation-bar chrome.
     */
    private fun stitchBitmaps(frames: List<Bitmap>): Bitmap? {
        if (frames.isEmpty()) return null
        if (frames.size == 1) return frames.first().copy(Bitmap.Config.ARGB_8888, false)

        val width = frames.first().width
        val firstH = frames.first().height
        val topHeaderCrop = (firstH * 0.08f).toInt()
        val bottomFooterCrop = (firstH * 0.06f).toInt()

        val slices = ArrayList<Pair<Bitmap, Int>>() // Pair(bitmap, startYOffset)
        slices.add(frames.first() to 0)
        var totalHeight = firstH

        for (i in 1 until frames.size) {
            val prev = frames[i - 1]
            val curr = frames[i]
            if (curr.width != width) continue
            val usablePrevEnd = (prev.height - bottomFooterCrop).coerceAtLeast(topHeaderCrop + 10)
            val overlapStart = findOverlapStartY(prev, curr, topHeaderCrop, usablePrevEnd)
            val appendStart = if (overlapStart > topHeaderCrop && overlapStart < curr.height - bottomFooterCrop) {
                overlapStart
            } else {
                (curr.height * 0.56f).toInt().coerceIn(topHeaderCrop, curr.height - 20)
            }
            val addedH = (curr.height - appendStart).coerceAtLeast(0)
            if (addedH > 20) {
                slices.add(curr to appendStart)
                totalHeight += addedH
            }
            if (totalHeight > 12000) break
        }

        val safeHeight = totalHeight.coerceAtMost(12000)
        val out = Bitmap.createBitmap(width, safeHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        var cursorY = 0
        for ((bmp, startY) in slices) {
            val sliceH = (bmp.height - startY).coerceAtMost(safeHeight - cursorY)
            if (sliceH <= 0) break
            val srcRect = android.graphics.Rect(0, startY, width, startY + sliceH)
            val dstRect = android.graphics.Rect(0, cursorY, width, cursorY + sliceH)
            canvas.drawBitmap(bmp, srcRect, dstRect, null)
            cursorY += sliceH
        }
        return out
    }

    private fun findOverlapStartY(prev: Bitmap, curr: Bitmap, topCrop: Int, prevEnd: Int): Int {
        val sampleXStep = (prev.width / 12).coerceAtLeast(1)
        val templateH = 24
        val templateY = (prevEnd - 120).coerceAtLeast(topCrop + 20)
        if (templateY + templateH >= prev.height) return -1

        var bestY = -1
        var bestScore = Long.MAX_VALUE
        val searchMax = (curr.height * 0.65f).toInt()
        var y = topCrop
        while (y < searchMax) {
            var score = 0L
            for (dy in 0 until templateH step 4) {
                var x = sampleXStep
                while (x < prev.width - sampleXStep) {
                    val p1 = prev.getPixel(x, templateY + dy)
                    val p2 = curr.getPixel(x, y + dy)
                    score += abs(Color.red(p1) - Color.red(p2)) +
                        abs(Color.green(p1) - Color.green(p2)) +
                        abs(Color.blue(p1) - Color.blue(p2))
                    x += sampleXStep
                }
            }
            if (score < bestScore) {
                bestScore = score
                bestY = y + (prevEnd - templateY)
            }
            y += 6
        }
        return if (bestScore < 18000L) bestY else -1
    }

    private fun showStatusPill(context: Context, wm: WindowManager, accentColor: Int) {
        Handler(Looper.getMainLooper()).post {
            removeStatusPill(wm)
            val d = context.resources.displayMetrics.density
            val pill = TextView(context).apply {
                text = "Starting Long Screenshot... Tap to Stop"
                textSize = 12f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(Color.BLACK)
                setPadding((16 * d).toInt(), (9 * d).toInt(), (16 * d).toInt(), (9 * d).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 20f * d
                    setColor(accentColor)
                }
                setOnClickListener { stopRequested = true }
            }
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = (48 * d).toInt()
            }
            runCatching {
                wm.addView(pill, params)
                statusPillView = pill
            }
        }
    }

    private fun updatePillText(text: String) {
        Handler(Looper.getMainLooper()).post {
            (statusPillView as? TextView)?.text = text
        }
    }

    private fun updatePillVisibility(vis: Int) {
        Handler(Looper.getMainLooper()).post {
            statusPillView?.visibility = vis
        }
    }

    private fun removeStatusPill(wm: WindowManager) {
        val view = statusPillView ?: return
        statusPillView = null
        Handler(Looper.getMainLooper()).post {
            runCatching { wm.removeView(view) }
        }
    }

    private fun showPreviewOverlay(
        context: Context,
        wm: WindowManager,
        bitmap: Bitmap,
        accentColor: Int,
        scope: CoroutineScope
    ) {
        Handler(Looper.getMainLooper()).post {
            previewView?.let { old -> runCatching { wm.removeView(old) } }
            val d = context.resources.displayMetrics.density
            fun dp(v: Float) = (v * d).toInt()

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12f), dp(10f), dp(12f), dp(12f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14f).toFloat()
                    setColor(Color.parseColor("#0F172A"))
                    setStroke(dp(1f).coerceAtLeast(1), accentColor)
                }
            }

            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8f) }
            }
            header.addView(TextView(context).apply {
                text = "Long Screenshot (${bitmap.width}×${bitmap.height})"
                textSize = 12.5f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            val btnClose = TextView(context).apply {
                text = "✕"
                textSize = 15f
                setTextColor(Color.parseColor("#CBD5E1"))
                setPadding(dp(10f), dp(2f), dp(4f), dp(2f))
            }
            header.addView(btnClose)

            val imgScroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(340f)
                ).apply { bottomMargin = dp(10f) }
                addView(ImageView(context).apply {
                    setImageBitmap(bitmap)
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                })
            }

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val btnSave = Button(context).apply {
                text = "Save to Gallery"
                textSize = 12f
                isAllCaps = false
                setTextColor(Color.BLACK)
                backgroundTintList = null
                background = GradientDrawable().apply {
                    cornerRadius = dp(8f).toFloat()
                    setColor(accentColor)
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(40f), 1f).apply { marginEnd = dp(6f) }
            }
            val btnShare = Button(context).apply {
                text = "Share"
                textSize = 12f
                isAllCaps = false
                setTextColor(Color.WHITE)
                backgroundTintList = null
                background = GradientDrawable().apply {
                    cornerRadius = dp(8f).toFloat()
                    setColor(Color.parseColor("#334155"))
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(40f), 1f)
            }
            btnRow.addView(btnSave)
            btnRow.addView(btnShare)

            fun dismissPreview() {
                previewView?.let { runCatching { wm.removeView(it) } }
                previewView = null
            }

            btnClose.setOnClickListener { dismissPreview() }
            btnSave.setOnClickListener {
                scope.launch {
                    val uri = withContext(Dispatchers.IO) { saveBitmapToGallery(context, bitmap) }
                    if (uri != null) {
                        Toast.makeText(context, "Saved to Gallery (Pictures/SmartDot)", Toast.LENGTH_SHORT).show()
                        dismissPreview()
                    } else {
                        Toast.makeText(context, "Failed saving screenshot", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            btnShare.setOnClickListener {
                scope.launch {
                    val uri = withContext(Dispatchers.IO) { saveBitmapToGallery(context, bitmap) }
                    if (uri != null) {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "image/png"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching {
                            context.startActivity(Intent.createChooser(shareIntent, "Share Long Screenshot").apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            })
                        }
                        dismissPreview()
                    }
                }
            }

            card.addView(header)
            card.addView(imgScroll)
            card.addView(btnRow)

            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
            }
            val dm = context.resources.displayMetrics
            val params = WindowManager.LayoutParams(
                (dm.widthPixels * 0.88f).toInt(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.CENTER }

            runCatching {
                wm.addView(card, params)
                previewView = card
            }
        }
    }

    private fun saveBitmapToGallery(context: Context, bitmap: Bitmap): Uri? {
        return runCatching {
            val fileName = "SmartDot_Long_${System.currentTimeMillis()}.png"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/SmartDot")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            val out: OutputStream = resolver.openOutputStream(uri) ?: return null
            out.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            uri
        }.getOrNull()
    }
}
