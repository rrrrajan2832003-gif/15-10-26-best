package com.example

import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import com.example.database.ClipEntry
import com.example.database.SmartDotDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared deduplicating global clipboard capture helper used by both [FloatingService] and
 * [SmartDotAccessibilityService] so copied items from any app are saved cleanly into Room
 * without duplicate rows or excessive Android 13+ clipboard-read notifications.
 */
object ClipboardSyncHelper {

    @Volatile
    private var lastObservedTimestampMs: Long = -1L

    @Volatile
    private var lastCapturedText: String? = null

    @Volatile
    private var minCaptureTimestampMs: Long = 0L

    @Synchronized
    fun markStartupWindow(nowMs: Long = System.currentTimeMillis()) {
        if (minCaptureTimestampMs <= 0L) {
            minCaptureTimestampMs = nowMs
        }
    }

    @Synchronized
    fun captureIfNew(
        context: Context,
        clipboardManager: ClipboardManager?,
        scope: CoroutineScope,
        requireTimestampChange: Boolean = false,
        bypassTimestampDedupe: Boolean = false,
        userTriggered: Boolean = false,
        shouldSkipEcho: ((String) -> Boolean)? = null
    ): Boolean {
        // Never auto-read primaryClip in background/on-launch/on-menu-open to prevent
        // Android 12+ "pasted from your clipboard" system toast. Only read when user taps Paste.
        if (!userTriggered || clipboardManager == null) return false

        val clipTimestamp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { clipboardManager.primaryClipDescription?.timestamp ?: -1L }.getOrDefault(-1L)
        } else {
            -1L
        }

        if (requireTimestampChange) {
            if (clipTimestamp <= 0L ||
                clipTimestamp == lastObservedTimestampMs ||
                (minCaptureTimestampMs > 0L && clipTimestamp <= minCaptureTimestampMs)
            ) {
                return false
            }
        } else if (!bypassTimestampDedupe && clipTimestamp > 0L && clipTimestamp == lastObservedTimestampMs) {
            return false
        }

        val clip = runCatching { clipboardManager.primaryClip }.getOrNull() ?: return false
        if (clip.itemCount <= 0) return false

        val rawText = clip.getItemAt(0)?.text?.toString() ?: ""
        if (clipTimestamp > 0L) {
            lastObservedTimestampMs = clipTimestamp
        }

        if (rawText.isBlank()) return false
        val text = if (rawText.length > 20000) rawText.take(20000) else rawText
        if (shouldSkipEcho?.invoke(text) == true) return false
        if (text == lastCapturedText) return false

        lastCapturedText = text
        val appContext = context.applicationContext ?: context
        scope.launch {
            withContext(Dispatchers.IO) {
                val dao = SmartDotDatabase.getDatabase(appContext).smartDotDao()
                val latest = dao.getLatestClip()
                if (latest?.text != text) {
                    dao.insertClip(ClipEntry(text = text))
                }
            }
        }
        return true
    }

    @Synchronized
    internal fun markCaptured(text: String) {
        if (text.isNotBlank()) {
            lastCapturedText = if (text.length > 20000) text.take(20000) else text
        }
    }

    @Synchronized
    internal fun resetForTest() {
        lastObservedTimestampMs = -1L
        lastCapturedText = null
        minCaptureTimestampMs = 0L
    }
}
