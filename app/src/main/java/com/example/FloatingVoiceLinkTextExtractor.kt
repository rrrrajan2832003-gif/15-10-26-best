package com.example

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.TextUtils
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Floating Transcript Tool ("Voice / Link / Video to Text"):
 * - Real Spoken Link Transcript: extracts YouTube video ID and fetches genuine spoken captions
 *   via (1) InnerTube ANDROID / TVHTML5_SIMPLY_EMBEDDED / IOS player captionTracks,
 *   (2) watch-page ytInitialPlayerResponse captionTracks (with \u0026 / &amp; unescaping),
 *   (3) direct https://www.youtube.com/api/timedtext track list & language probes (JSON3 + XML).
 *   Never substitutes just a video title/channel as a fake transcript.
 * - Live 3–5+ Minute Continuous Silent Mic Dictation: streams EXTRA_PARTIAL_RESULTS live into
 *   the transcript box, commits every finalized or timed-out partial phrase into committedTranscript
 *   immediately before restarting SpeechRecognizer cleanly in a loop, and mutes beep streams
 *   strictly during recognizer start (only when not already muted by user).
 * - Local Video File Transcription: Play-compliant video picker + inline MediaPlayer playback
 *   paired with continuous silent speech capture and one-tap Copy.
 */
object FloatingVoiceLinkTextExtractor {

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(16, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private const val CHROME_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    fun open(
        context: Context,
        manager: FloatingWindowManager,
        scope: CoroutineScope,
        accentColor: Int
    ): FloatingWindowManager.ManagedWindow? {
        return manager.openOrFocusWindow(
            windowId = "voice_link_video_to_text",
            title = context.getString(R.string.floating_window_title_voice_link_text),
            accentColor = accentColor,
            iconRes = android.R.drawable.ic_btn_speak_now,
            requiresTextInput = true
        ) { managed ->
            val d = context.resources.displayMetrics.density
            fun dp(v: Float) = (v * d).toInt()

            val themedCtx = ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault)
            val mainHandler = Handler(Looper.getMainLooper())
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

            var speechRecognizer: SpeechRecognizer? = null
            var keepListening = false
            var isSessionActive = false
            var listeningStartMs = 0L
            var speechLang = "hi-IN"
            var mutedNotifByUs = false
            var mutedSysByUs = false
            var savedNotifVol = -1
            var savedSysVol = -1
            var restartRunnable: Runnable? = null
            var unmuteFallbackRunnable: Runnable? = null
            var timerRunnable: Runnable? = null

            // Cumulative transcript state so auto-restart never clears prior text
            var committedTranscript = ""
            var activePartialPhrase = ""

            var selectedVideoUri: Uri? = null
            var videoPlayer: MediaPlayer? = null
            var isPlayingVideoForTranscribe = false

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#0F172A"))
                setPadding(dp(10f), dp(8f), dp(10f), dp(18f))
            }

            // Status bar
            val tvStatus = TextView(context).apply {
                text = "Tap Mic (3–5m continuous), Paste Link, or Pick Video"
                textSize = 11f
                setTextColor(Color.parseColor("#94A3B8"))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6f) }
            }

            // URL input row + Extract button
            val urlRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6f) }
            }
            val etUrl = EditText(themedCtx).apply {
                hint = "YouTube / IG / FB video URL..."
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#64748B"))
                textSize = 11.5f
                isSingleLine = true
                maxLines = 1
                setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                    setStroke(dp(1f).coerceAtLeast(1), Color.parseColor("#334155"))
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(36f), 1f).apply { marginEnd = dp(6f) }
                setOnTouchListener { v, ev ->
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        manager.ensureInputFocusFlags(managed)
                        v.requestFocus()
                    }
                    false
                }
            }
            val btnPasteExtract = makeChipButton(context, "Get Transcript", accentColor, Color.BLACK)
            urlRow.addView(etUrl)
            urlRow.addView(btnPasteExtract)

            // Action row: Mic | Lang | Pick Video
            val actionsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6f) }
            }
            val btnMic = makeChipButton(context, "🎤 Start Mic", Color.parseColor("#1E293B"), Color.WHITE).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(36f), 1.15f).apply { marginEnd = dp(5f) }
            }
            val btnLang = makeChipButton(context, "HI ▾", Color.parseColor("#1E293B"), accentColor).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36f)).apply { marginEnd = dp(5f) }
            }
            val btnPickVideo = makeChipButton(context, "🎬 Pick Video", Color.parseColor("#1E293B"), Color.WHITE).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(36f), 1f)
            }
            actionsRow.addView(btnMic)
            actionsRow.addView(btnLang)
            actionsRow.addView(btnPickVideo)

            // Inline video-file transcribe bar (hidden until a video is picked)
            val videoTranscribeRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
                setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8f).toFloat()
                    setColor(Color.parseColor("#172554"))
                    setStroke(dp(1f).coerceAtLeast(1), accentColor)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6f) }
            }
            val tvVideoLabel = TextView(context).apply {
                text = "Video ready"
                textSize = 11f
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6f)
                }
            }
            val btnVideoPlayTranscribe = makeChipButton(context, "▶ Transcribe", accentColor, Color.BLACK)
            videoTranscribeRow.addView(tvVideoLabel)
            videoTranscribeRow.addView(btnVideoPlayTranscribe)

            // Editable transcript text box
            val etOutput = EditText(themedCtx).apply {
                hint = "Full spoken transcript appears here live (editable)..."
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#64748B"))
                textSize = 12.5f
                gravity = Gravity.TOP or Gravity.START
                isSingleLine = false
                setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(10f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                    setStroke(dp(1f).coerceAtLeast(1), Color.parseColor("#334155"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                setOnTouchListener { v, ev ->
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        manager.ensureInputFocusFlags(managed)
                        v.requestFocus()
                    }
                    false
                }
            }
            val outputScroll = ScrollView(context).apply {
                isFillViewport = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply { bottomMargin = dp(8f) }
                addView(etOutput)
            }

            // Bottom Copy / Clear row
            val bottomRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val btnCopy = makeChipButton(context, "📋 Copy All", accentColor, Color.BLACK).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(38f), 1.4f).apply { marginEnd = dp(6f) }
            }
            val btnClear = makeChipButton(context, "Clear", Color.parseColor("#334155"), Color.WHITE).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(38f), 1f)
            }
            bottomRow.addView(btnCopy)
            bottomRow.addView(btnClear)

            fun joinTranscript(base: String, extra: String, asParagraph: Boolean = false): String {
                val clean = extra.trim()
                if (clean.isEmpty()) return base
                if (base.isBlank()) return clean
                val sep = when {
                    asParagraph -> "\n\n"
                    base.endsWith("\n") || base.endsWith(" ") -> ""
                    else -> " "
                }
                return base + sep + clean
            }

            fun renderTranscriptBox() {
                val combined = joinTranscript(committedTranscript, activePartialPhrase, asParagraph = false)
                etOutput.setText(combined)
                etOutput.setSelection(combined.length)
                outputScroll.post { outputScroll.fullScroll(View.FOCUS_DOWN) }
            }

            fun commitPhrase(text: String, asParagraph: Boolean = false) {
                val clean = text.trim()
                if (clean.isEmpty()) return
                committedTranscript = joinTranscript(committedTranscript, clean, asParagraph)
                activePartialPhrase = ""
                renderTranscriptBox()
            }

            fun restoreBeepStreams() {
                unmuteFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                unmuteFallbackRunnable = null
                if (!mutedNotifByUs && !mutedSysByUs) return
                runCatching {
                    audioManager?.let { am ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            if (mutedNotifByUs) {
                                am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0)
                            }
                            if (mutedSysByUs) {
                                am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0)
                            }
                        } else {
                            if (mutedNotifByUs && savedNotifVol >= 0) {
                                am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, savedNotifVol, 0)
                            }
                            if (mutedSysByUs && savedSysVol >= 0) {
                                am.setStreamVolume(AudioManager.STREAM_SYSTEM, savedSysVol, 0)
                            }
                        }
                    }
                }
                mutedNotifByUs = false
                mutedSysByUs = false
            }

            fun muteBeepStreamsTemporarily() {
                runCatching {
                    audioManager?.let { am ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            if (!mutedNotifByUs && !am.isStreamMute(AudioManager.STREAM_NOTIFICATION)) {
                                am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0)
                                mutedNotifByUs = true
                            }
                            if (!mutedSysByUs && !am.isStreamMute(AudioManager.STREAM_SYSTEM)) {
                                am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0)
                                mutedSysByUs = true
                            }
                        } else {
                            if (!mutedNotifByUs) {
                                savedNotifVol = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
                                if (savedNotifVol > 0) {
                                    am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0)
                                    mutedNotifByUs = true
                                }
                            }
                            if (!mutedSysByUs) {
                                savedSysVol = am.getStreamVolume(AudioManager.STREAM_SYSTEM)
                                if (savedSysVol > 0) {
                                    am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0)
                                    mutedSysByUs = true
                                }
                            }
                        }
                    }
                }
                unmuteFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                val fallback = Runnable { restoreBeepStreams() }
                unmuteFallbackRunnable = fallback
                mainHandler.postDelayed(fallback, 750L)
            }

            fun formatElapsed(ms: Long): String {
                val secs = (ms / 1000L).coerceAtLeast(0L)
                return "%02d:%02d".format(secs / 60L, secs % 60L)
            }

            fun stopTimer() {
                timerRunnable?.let { mainHandler.removeCallbacks(it) }
                timerRunnable = null
            }

            fun startTimer() {
                stopTimer()
                val tick = object : Runnable {
                    override fun run() {
                        if (!keepListening) return
                        val elapsed = System.currentTimeMillis() - listeningStartMs
                        val prefix = if (isPlayingVideoForTranscribe) "Video transcribing" else "Listening ($speechLang)"
                        tvStatus.text = "$prefix • ${formatElapsed(elapsed)}"
                        mainHandler.postDelayed(this, 1000L)
                    }
                }
                timerRunnable = tick
                mainHandler.post(tick)
            }

            fun stopVideoPlayback() {
                isPlayingVideoForTranscribe = false
                runCatching {
                    videoPlayer?.let { mp ->
                        if (mp.isPlaying) mp.stop()
                        mp.release()
                    }
                }
                videoPlayer = null
                btnVideoPlayTranscribe.text = "▶ Transcribe"
            }

            fun resetRecognizerInstance() {
                runCatching {
                    speechRecognizer?.destroy()
                }
                speechRecognizer = null
            }

            fun stopListening() {
                keepListening = false
                isSessionActive = false
                restartRunnable?.let { mainHandler.removeCallbacks(it) }
                restartRunnable = null
                stopTimer()
                // Commit any live partial words before stopping so nothing is ever lost
                if (activePartialPhrase.isNotBlank()) {
                    commitPhrase(activePartialPhrase, asParagraph = false)
                }
                restoreBeepStreams()
                runCatching { speechRecognizer?.stopListening() }
                runCatching { speechRecognizer?.cancel() }
                btnMic.text = "🎤 Start Mic"
                btnMic.background = GradientDrawable().apply {
                    cornerRadius = dp(8f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
            }

            lateinit var launchRecognizerSession: () -> Unit

            fun scheduleSeamlessRestart(delayMs: Long = 100L, recreate: Boolean = false) {
                if (!keepListening) return
                restartRunnable?.let { mainHandler.removeCallbacks(it) }
                val r = Runnable {
                    if (keepListening) {
                        if (recreate) resetRecognizerInstance()
                        launchRecognizerSession()
                    }
                }
                restartRunnable = r
                mainHandler.postDelayed(r, delayMs)
            }

            launchRecognizerSession = {
                if (keepListening && !isSessionActive) {
                    isSessionActive = true
                    mainHandler.post {
                        if (!keepListening) {
                            isSessionActive = false
                            return@post
                        }
                        runCatching {
                            val sr = speechRecognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also {
                                speechRecognizer = it
                            }
                            sr.setRecognitionListener(object : RecognitionListener {
                                override fun onReadyForSpeech(params: Bundle?) {
                                    mainHandler.postDelayed({ restoreBeepStreams() }, 180L)
                                }

                                override fun onBeginningOfSpeech() {}
                                override fun onRmsChanged(rmsdB: Float) {}
                                override fun onBufferReceived(buffer: ByteArray?) {}
                                override fun onEndOfSpeech() {}

                                override fun onError(error: Int) {
                                    isSessionActive = false
                                    restoreBeepStreams()
                                    // Preserve any partial speech heard before the timeout/error!
                                    if (activePartialPhrase.isNotBlank()) {
                                        commitPhrase(activePartialPhrase, asParagraph = false)
                                    }
                                    if (!keepListening) return
                                    when (error) {
                                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                                            stopListening()
                                            tvStatus.text = "Microphone permission required"
                                        }
                                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                                            runCatching { speechRecognizer?.cancel() }
                                            scheduleSeamlessRestart(delayMs = 280L, recreate = true)
                                        }
                                        SpeechRecognizer.ERROR_CLIENT,
                                        SpeechRecognizer.ERROR_AUDIO -> {
                                            scheduleSeamlessRestart(delayMs = 300L, recreate = true)
                                        }
                                        else -> {
                                            // Keep looping seamlessly on NO_MATCH / SPEECH_TIMEOUT / NETWORK
                                            scheduleSeamlessRestart(delayMs = 120L, recreate = false)
                                        }
                                    }
                                }

                                override fun onResults(results: Bundle?) {
                                    isSessionActive = false
                                    restoreBeepStreams()
                                    val best = results
                                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                        ?.firstOrNull()
                                        ?.trim()
                                    val phraseToCommit = when {
                                        !best.isNullOrEmpty() -> best
                                        activePartialPhrase.isNotBlank() -> activePartialPhrase
                                        else -> ""
                                    }
                                    if (phraseToCommit.isNotEmpty()) {
                                        commitPhrase(phraseToCommit, asParagraph = false)
                                    }
                                    if (keepListening) {
                                        scheduleSeamlessRestart(delayMs = 90L, recreate = false)
                                    }
                                }

                                override fun onPartialResults(partialResults: Bundle?) {
                                    val partial = partialResults
                                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                        ?.firstOrNull()
                                        ?.trim()
                                        .orEmpty()
                                    if (partial.isNotEmpty() && keepListening) {
                                        activePartialPhrase = partial
                                        renderTranscriptBox()
                                        val elapsed = formatElapsed(System.currentTimeMillis() - listeningStartMs)
                                        tvStatus.text = "Listening ($elapsed) • live"
                                    }
                                }

                                override fun onEvent(eventType: Int, params: Bundle?) {}
                            })

                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE, speechLang)
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, speechLang)
                                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
                                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
                            }
                            muteBeepStreamsTemporarily()
                            sr.startListening(intent)
                        }.onFailure {
                            isSessionActive = false
                            restoreBeepStreams()
                            if (keepListening) {
                                scheduleSeamlessRestart(delayMs = 350L, recreate = true)
                            }
                        }
                    }
                }
            }

            fun beginContinuousMic(forVideo: Boolean = false) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    tvStatus.text = "Requesting Microphone permission..."
                    MediaPermissionActivity.launchPermissionPrompt(
                        context,
                        arrayOf(Manifest.permission.RECORD_AUDIO)
                    ) { ok ->
                        if (ok) beginContinuousMic(forVideo) else tvStatus.text = "Microphone permission denied"
                    }
                    return
                }
                if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                    tvStatus.text = "Speech recognizer unavailable on this device"
                    return
                }
                // Sync with any manual edits currently inside the box before appending new dictation
                committedTranscript = etOutput.text?.toString().orEmpty()
                activePartialPhrase = ""
                keepListening = true
                listeningStartMs = System.currentTimeMillis()
                btnMic.text = "⏹ Stop Mic"
                btnMic.background = GradientDrawable().apply {
                    cornerRadius = dp(8f).toFloat()
                    setColor(Color.parseColor("#DC2626"))
                }
                startTimer()
                launchRecognizerSession()
            }

            fun extractFromUrl(rawUrl: String) {
                val url = rawUrl.trim()
                if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                    tvStatus.text = "Enter a valid YouTube / Instagram / Facebook URL"
                    return
                }
                tvStatus.text = "Fetching spoken captions track..."
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        extractRealSpokenTranscript(url, preferredLang = speechLang.substringBefore("-"))
                    }
                    if (result.transcript.isNotBlank()) {
                        committedTranscript = etOutput.text?.toString().orEmpty()
                        commitPhrase(result.transcript, asParagraph = true)
                        tvStatus.text = result.statusMessage
                    } else {
                        tvStatus.text = result.statusMessage.ifBlank { "No spoken captions available for this link" }
                    }
                }
            }

            btnLang.setOnClickListener {
                speechLang = when (speechLang) {
                    "hi-IN" -> "en-IN"
                    "en-IN" -> "en-US"
                    else -> "hi-IN"
                }
                btnLang.text = when (speechLang) {
                    "hi-IN" -> "HI ▾"
                    "en-IN" -> "EN-IN ▾"
                    else -> "EN ▾"
                }
                if (keepListening) {
                    tvStatus.text = "Switched mic language to $speechLang"
                    if (activePartialPhrase.isNotBlank()) commitPhrase(activePartialPhrase)
                    isSessionActive = false
                    runCatching { speechRecognizer?.cancel() }
                    scheduleSeamlessRestart(delayMs = 150L, recreate = true)
                } else {
                    tvStatus.text = "Language set to $speechLang"
                }
            }

            btnMic.setOnClickListener {
                if (keepListening) {
                    stopListening()
                    if (isPlayingVideoForTranscribe) stopVideoPlayback()
                    tvStatus.text = "Stopped recording — text preserved"
                } else {
                    beginContinuousMic(forVideo = false)
                }
            }

            btnPasteExtract.setOnClickListener {
                val typed = etUrl.text?.toString()?.trim().orEmpty()
                if (typed.startsWith("http", ignoreCase = true)) {
                    extractFromUrl(typed)
                } else {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val pasted = runCatching {
                        cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()?.trim()
                    }.getOrNull().orEmpty()
                    if (pasted.isNotEmpty()) {
                        etUrl.setText(pasted)
                        extractFromUrl(pasted)
                    } else {
                        tvStatus.text = "Paste a video link first"
                    }
                }
            }

            btnVideoPlayTranscribe.setOnClickListener {
                val uri = selectedVideoUri ?: return@setOnClickListener
                if (isPlayingVideoForTranscribe) {
                    stopVideoPlayback()
                    stopListening()
                    tvStatus.text = "Video transcription stopped"
                    return@setOnClickListener
                }
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    MediaPermissionActivity.launchPermissionPrompt(
                        context,
                        arrayOf(Manifest.permission.RECORD_AUDIO)
                    ) { ok ->
                        if (ok) btnVideoPlayTranscribe.performClick()
                    }
                    return@setOnClickListener
                }
                stopVideoPlayback()
                runCatching {
                    val mp = MediaPlayer().apply {
                        setDataSource(context, uri)
                        @Suppress("DEPRECATION")
                        setAudioStreamType(AudioManager.STREAM_MUSIC)
                        setOnPreparedListener { player ->
                            isPlayingVideoForTranscribe = true
                            btnVideoPlayTranscribe.text = "⏹ Stop"
                            player.start()
                            beginContinuousMic(forVideo = true)
                        }
                        setOnCompletionListener {
                            stopVideoPlayback()
                            stopListening()
                            tvStatus.text = "Video finished — transcript complete!"
                        }
                        setOnErrorListener { _, _, _ ->
                            stopVideoPlayback()
                            stopListening()
                            tvStatus.text = "Could not play selected video audio"
                            true
                        }
                        prepareAsync()
                    }
                    videoPlayer = mp
                    tvStatus.text = "Starting video audio transcription..."
                }.onFailure {
                    tvStatus.text = "Failed opening video audio track"
                }
            }

            btnPickVideo.setOnClickListener {
                stopVideoPlayback()
                tvStatus.text = "Opening video picker..."
                ViewerPickerActivity.pendingCallback = { uri, _ ->
                    selectedVideoUri = uri
                    tvStatus.text = "Reading video audio info..."
                    scope.launch {
                        val info = withContext(Dispatchers.IO) { inspectLocalVideo(context, uri) }
                        tvVideoLabel.text = info.shortLabel
                        videoTranscribeRow.visibility = View.VISIBLE
                        if (info.hasAudio) {
                            tvStatus.text = "Ready: tap '▶ Transcribe' to play & capture spoken words"
                        } else {
                            tvStatus.text = "No audio track detected in selected video"
                        }
                    }
                }
                context.startActivity(Intent(context, ViewerPickerActivity::class.java).apply {
                    putExtra(ViewerPickerActivity.EXTRA_PICK_MODE, ViewerPickerActivity.MODE_VIDEO)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }

            btnCopy.setOnClickListener {
                val text = etOutput.text?.toString().orEmpty()
                if (text.isBlank()) {
                    Toast.makeText(context, "Nothing to copy", Toast.LENGTH_SHORT).show()
                } else {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Transcript", text))
                    Toast.makeText(context, "Transcript copied!", Toast.LENGTH_SHORT).show()
                }
            }

            btnClear.setOnClickListener {
                committedTranscript = ""
                activePartialPhrase = ""
                etOutput.setText("")
                etUrl.setText("")
                tvStatus.text = "Cleared"
            }

            root.addView(tvStatus)
            root.addView(urlRow)
            root.addView(actionsRow)
            root.addView(videoTranscribeRow)
            root.addView(outputScroll)
            root.addView(bottomRow)

            val cleanup: () -> Unit = {
                stopVideoPlayback()
                stopListening()
                resetRecognizerInstance()
                restoreBeepStreams()
            }
            root to cleanup
        }
    }

    private data class TranscriptResult(
        val transcript: String,
        val statusMessage: String
    )

    private data class VideoInfo(
        val shortLabel: String,
        val hasAudio: Boolean
    )

    private fun makeChipButton(context: Context, label: String, bgColor: Int, textColor: Int): Button {
        val d = context.resources.displayMetrics.density
        return Button(context).apply {
            text = label
            textSize = 11f
            isAllCaps = false
            setTextColor(textColor)
            backgroundTintList = null
            stateListAnimator = null
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 8f * d
                setColor(bgColor)
            }
        }
    }

    private fun extractRealSpokenTranscript(url: String, preferredLang: String): TranscriptResult {
        val ytId = extractYouTubeVideoId(url)
        if (ytId != null) {
            // 1. InnerTube player API across multiple YouTube client profiles (handles Shorts, videos, auto-captions)
            val innerTubeTranscript = fetchYouTubeTranscriptViaInnerTube(ytId, preferredLang)
            if (innerTubeTranscript.isNotBlank()) {
                val words = innerTubeTranscript.split(Regex("\\s+")).size
                return TranscriptResult(innerTubeTranscript, "Spoken transcript extracted ($words words)")
            }

            // 2. Direct YouTube timedtext track list + language probes
            val timedTextTranscript = fetchYouTubeTimedTextDirect(ytId, preferredLang)
            if (timedTextTranscript.isNotBlank()) {
                val words = timedTextTranscript.split(Regex("\\s+")).size
                return TranscriptResult(timedTextTranscript, "Spoken captions extracted ($words words)")
            }

            // 3. Watch page HTML -> ytInitialPlayerResponse -> captionTracks -> baseUrl (XML / JSON3)
            val watchUrl = "https://www.youtube.com/watch?v=$ytId&hl=en"
            val html = fetchPageHtml(watchUrl, useDesktopUa = true)
            if (html.isNotBlank()) {
                val htmlTranscript = extractYouTubeTranscriptFromPlayerResponse(html, preferredLang)
                if (htmlTranscript.isNotBlank()) {
                    val words = htmlTranscript.split(Regex("\\s+")).size
                    return TranscriptResult(htmlTranscript, "Spoken transcript extracted ($words words)")
                }
            }

            return TranscriptResult(
                transcript = "",
                statusMessage = "No spoken captions track available on this YouTube video (try Pick Video or Mic)"
            )
        }

        // Social video / reel pages (Instagram, Facebook): look specifically for subtitle/caption track URLs or spoken captions first
        val html = fetchPageHtml(url, useDesktopUa = false)
        if (html.isNotBlank()) {
            val vttUrl = extractEmbeddedSubtitleUrl(html)
            if (!vttUrl.isNullOrBlank()) {
                val subBody = fetchRawText(vttUrl, DESKTOP_UA)
                val parsed = parseVttOrXmlOrJsonTranscript(subBody)
                if (parsed.isNotBlank()) {
                    val words = parsed.split(Regex("\\s+")).size
                    return TranscriptResult(parsed, "Spoken reel subtitles extracted ($words words)")
                }
            }
            return TranscriptResult(
                transcript = "",
                statusMessage = "No public subtitle track on this reel — use 'Pick Video' or Mic to transcribe speech"
            )
        }

        return TranscriptResult("", "Could not fetch caption track from URL")
    }

    private fun fetchRawText(url: String, userAgent: String): String {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Accept-Language", "hi,en-US;q=0.9,en;q=0.8")
                .header("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+410")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
            }
        }.getOrDefault("")
    }

    private fun fetchPageHtml(url: String, useDesktopUa: Boolean): String {
        return fetchRawText(url, if (useDesktopUa) DESKTOP_UA else CHROME_UA)
    }

    private fun fetchYouTubeTranscriptViaInnerTube(videoId: String, preferredLang: String): String {
        data class ClientProfile(val name: String, val version: String, val ua: String, val sdk: Int?)
        val profiles = listOf(
            ClientProfile("ANDROID", "20.10.38", "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip", 34),
            ClientProfile("IOS", "19.45.4", "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1 like Mac OS X)", null),
            ClientProfile("TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0", DESKTOP_UA, null)
        )
        for (p in profiles) {
            val transcript = runCatching {
                val clientObj = JSONObject().apply {
                    put("clientName", p.name)
                    put("clientVersion", p.version)
                    put("hl", preferredLang.ifBlank { "en" })
                    put("gl", "IN")
                    if (p.sdk != null) put("androidSdkVersion", p.sdk)
                }
                val bodyJson = JSONObject().apply {
                    put("videoId", videoId)
                    put("context", JSONObject().apply {
                        put("client", clientObj)
                    })
                }
                val req = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .header("User-Agent", p.ua)
                    .post(bodyJson.toString().toRequestBody(JSON_MEDIA))
                    .build()
                val responseJson = httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
                }
                if (responseJson.isBlank()) return@runCatching ""
                val tracks = JSONObject(responseJson)
                    .optJSONObject("captions")
                    ?.optJSONObject("playerCaptionsTracklistRenderer")
                    ?.optJSONArray("captionTracks")
                    ?: return@runCatching ""
                fetchTranscriptFromCaptionTracks(tracks, preferredLang)
            }.getOrDefault("")
            if (transcript.isNotBlank()) return transcript
        }
        return ""
    }

    private fun fetchYouTubeTimedTextDirect(videoId: String, preferredLang: String): String {
        // 1. Discover tracks via type=list
        val listXml = fetchRawText("https://www.youtube.com/api/timedtext?type=list&v=$videoId", DESKTOP_UA)
        if (listXml.contains("<track")) {
            val trackMatcher = Pattern.compile("<track[^>]*>", Pattern.CASE_INSENSITIVE).matcher(listXml)
            var bestLang = ""
            var bestKind = ""
            var bestName = ""
            var bestScore = -1
            while (trackMatcher.find()) {
                val tag = trackMatcher.group(0).orEmpty()
                val lang = extractXmlAttr(tag, "lang_code") ?: continue
                val kind = extractXmlAttr(tag, "kind").orEmpty()
                val name = extractXmlAttr(tag, "name").orEmpty()
                var score = 0
                if (lang.lowercase().startsWith(preferredLang.lowercase())) score += 50
                else if (lang.lowercase().startsWith("hi")) score += 35
                else if (lang.lowercase().startsWith("en")) score += 30
                if (kind != "asr") score += 10
                if (score > bestScore) {
                    bestScore = score
                    bestLang = lang
                    bestKind = kind
                    bestName = name
                }
            }
            if (bestLang.isNotEmpty()) {
                val sbUrl = StringBuilder("https://www.youtube.com/api/timedtext?v=$videoId&lang=$bestLang")
                if (bestKind.isNotEmpty()) sbUrl.append("&kind=").append(bestKind)
                if (bestName.isNotEmpty()) sbUrl.append("&name=").append(java.net.URLEncoder.encode(bestName, "UTF-8"))
                val fetched = fetchCaptionUrlBody(sbUrl.toString())
                if (fetched.isNotBlank()) return fetched
            }
        }

        // 2. Direct language probes (human + auto-generated asr)
        val candidates = linkedSetOf(
            "https://www.youtube.com/api/timedtext?v=$videoId&lang=$preferredLang",
            "https://www.youtube.com/api/timedtext?v=$videoId&lang=$preferredLang&kind=asr",
            "https://www.youtube.com/api/timedtext?v=$videoId&lang=hi",
            "https://www.youtube.com/api/timedtext?v=$videoId&lang=hi&kind=asr",
            "https://www.youtube.com/api/timedtext?v=$videoId&lang=en",
            "https://www.youtube.com/api/timedtext?v=$videoId&lang=en&kind=asr"
        )
        for (url in candidates) {
            val fetched = fetchCaptionUrlBody(url)
            if (fetched.isNotBlank()) return fetched
        }
        return ""
    }

    private fun extractYouTubeTranscriptFromPlayerResponse(html: String, preferredLang: String): String {
        val jsonStr = extractBalancedJsonAfterMarker(html, "ytInitialPlayerResponse = ")
            ?: extractBalancedJsonAfterMarker(html, "var ytInitialPlayerResponse = ")
            ?: return ""
        return runCatching {
            val tracks = JSONObject(jsonStr)
                .optJSONObject("captions")
                ?.optJSONObject("playerCaptionsTracklistRenderer")
                ?.optJSONArray("captionTracks")
                ?: return ""
            fetchTranscriptFromCaptionTracks(tracks, preferredLang)
        }.getOrDefault("")
    }

    private fun fetchTranscriptFromCaptionTracks(tracks: JSONArray, preferredLang: String): String {
        if (tracks.length() == 0) return ""
        var chosenBaseUrl: String? = null
        var bestScore = -1
        for (i in 0 until tracks.length()) {
            val track = tracks.optJSONObject(i) ?: continue
            val rawUrl = track.optString("baseUrl").trim()
            if (rawUrl.isEmpty()) continue
            val baseUrl = unescapeJsonUrl(rawUrl)
            val langCode = track.optString("languageCode").lowercase()
            val kind = track.optString("kind").lowercase()
            var score = 0
            if (langCode.startsWith(preferredLang.lowercase())) score += 50
            else if (langCode.startsWith("hi")) score += 35
            else if (langCode.startsWith("en")) score += 30
            if (kind != "asr") score += 10
            if (score > bestScore) {
                bestScore = score
                chosenBaseUrl = baseUrl
            }
        }
        val baseUrl = chosenBaseUrl ?: return ""
        return fetchCaptionUrlBody(baseUrl)
    }

    private fun fetchCaptionUrlBody(baseUrl: String): String {
        val json3Url = if (baseUrl.contains("fmt=")) baseUrl.replace(Regex("fmt=[^&]+"), "fmt=json3")
        else "$baseUrl&fmt=json3"
        val json3Body = fetchRawText(json3Url, DESKTOP_UA)
        if (json3Body.trimStart().startsWith("{")) {
            val parsed = parseJson3Transcript(json3Body)
            if (parsed.isNotBlank()) return parsed
        }
        val xmlBody = fetchRawText(baseUrl, DESKTOP_UA)
        return parseVttOrXmlOrJsonTranscript(xmlBody)
    }

    private fun parseVttOrXmlOrJsonTranscript(body: String): String {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("{")) return parseJson3Transcript(trimmed)
        if (trimmed.startsWith("WEBVTT", ignoreCase = true)) {
            return trimmed.lines()
                .map { it.trim() }
                .filter { line ->
                    line.isNotEmpty() &&
                        !line.equals("WEBVTT", true) &&
                        !line.contains("-->") &&
                        !line.matches(Regex("^\\d+$")) &&
                        !line.startsWith("Kind:", true) &&
                        !line.startsWith("Language:", true)
                }
                .map { it.replace(Regex("<[^>]+>"), "").trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString(" ")
        }
        return parseXmlTranscript(trimmed)
    }

    private fun parseJson3Transcript(jsonStr: String): String {
        return runCatching {
            val events = JSONObject(jsonStr).optJSONArray("events") ?: return ""
            val sb = StringBuilder()
            for (i in 0 until events.length()) {
                val segs = events.optJSONObject(i)?.optJSONArray("segs") ?: continue
                val line = StringBuilder()
                for (j in 0 until segs.length()) {
                    val utf8 = segs.optJSONObject(j)?.optString("utf8").orEmpty()
                    if (utf8.isNotEmpty() && utf8 != "\n") {
                        line.append(utf8)
                    }
                }
                val clean = line.toString().replace(Regex("\\s+"), " ").trim()
                if (clean.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append(' ')
                    sb.append(clean)
                }
            }
            sb.toString().trim()
        }.getOrDefault("")
    }

    private fun parseXmlTranscript(xml: String): String {
        if (xml.isBlank()) return ""
        val sb = StringBuilder()
        val pMatcher = Pattern.compile("<p[^>]*>(.*?)</p>", Pattern.DOTALL).matcher(xml)
        var foundP = false
        while (pMatcher.find()) {
            foundP = true
            val clean = decodeHtmlEntities(pMatcher.group(1).orEmpty())
                .replace(Regex("<[^>]+>"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (clean.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(clean)
            }
        }
        if (!foundP) {
            val tMatcher = Pattern.compile("<text[^>]*>(.*?)</text>", Pattern.DOTALL).matcher(xml)
            while (tMatcher.find()) {
                val clean = decodeHtmlEntities(tMatcher.group(1).orEmpty())
                    .replace(Regex("<[^>]+>"), "")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (clean.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append(' ')
                    sb.append(clean)
                }
            }
        }
        return sb.toString().trim()
    }

    private fun extractEmbeddedSubtitleUrl(html: String): String? {
        val m = Pattern.compile("\"(https?:[^\"\\\\]*(?:\\.vtt|timedtext)[^\"\\\\]*)\"", Pattern.CASE_INSENSITIVE).matcher(html)
        return if (m.find()) unescapeJsonUrl(m.group(1).orEmpty()) else null
    }

    private fun unescapeJsonUrl(raw: String): String {
        return raw
            .replace("\\u0026", "&")
            .replace("\\/", "/")
            .replace("&amp;", "&")
    }

    private fun extractXmlAttr(tag: String, attr: String): String? {
        val m = Pattern.compile("$attr=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE).matcher(tag)
        return if (m.find()) m.group(1) else null
    }

    private fun extractBalancedJsonAfterMarker(html: String, marker: String): String? {
        val markerIdx = html.indexOf(marker)
        if (markerIdx < 0) return null
        val start = html.indexOf('{', markerIdx + marker.length)
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until html.length) {
            val ch = html[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return html.substring(start, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    private fun extractYouTubeVideoId(url: String): String? {
        val patterns = listOf(
            Pattern.compile("v=([a-zA-Z0-9_-]{11})"),
            Pattern.compile("youtu\\.be/([a-zA-Z0-9_-]{11})"),
            Pattern.compile("youtube\\.com/shorts/([a-zA-Z0-9_-]{11})"),
            Pattern.compile("youtube\\.com/live/([a-zA-Z0-9_-]{11})"),
            Pattern.compile("youtube\\.com/embed/([a-zA-Z0-9_-]{11})")
        )
        for (p in patterns) {
            val m = p.matcher(url)
            if (m.find()) return m.group(1)
        }
        return null
    }

    private fun decodeHtmlEntities(raw: String): String {
        var s = raw
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("\\n", "\n")
        val numMatcher = Pattern.compile("&#(\\d+);").matcher(s)
        val sb = StringBuffer()
        while (numMatcher.find()) {
            val code = numMatcher.group(1)?.toIntOrNull()
            numMatcher.appendReplacement(sb, if (code != null) code.toChar().toString() else "")
        }
        numMatcher.appendTail(sb)
        return sb.toString()
    }

    private fun inspectLocalVideo(context: Context, uri: Uri): VideoInfo {
        var title = uri.lastPathSegment ?: "Selected Video"
        var durationStr = ""
        var hasAudio = false
        val retriever = MediaMetadataRetriever()
        runCatching {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }?.let {
                title = it
            }
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (durationMs > 0L) {
                val secs = durationMs / 1000L
                durationStr = " (%d:%02d)".format(secs / 60L, secs % 60L)
            }
            hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        }.also {
            runCatching { retriever.release() }
        }
        if (!hasAudio) {
            val extractor = MediaExtractor()
            runCatching {
                extractor.setDataSource(context, uri, null)
                for (i in 0 until extractor.trackCount) {
                    val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("audio/")) {
                        hasAudio = true
                        break
                    }
                }
            }.also {
                runCatching { extractor.release() }
            }
        }
        return VideoInfo(shortLabel = "$title$durationStr", hasAudio = hasAudio)
    }
}
