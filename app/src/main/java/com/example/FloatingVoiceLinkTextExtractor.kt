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
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Floating Transcript Tool ("Voice / Link / Video to Text"):
 * - Real YouTube/Social Link Transcript: extracts full spoken captions via ytInitialPlayerResponse
 *   -> captionTracks -> baseUrl (json3/XML) and YouTube InnerTube player API fallback, falling back
 *   to full post/reel caption text if subtitles are unavailable.
 * - 3–5+ Minute Continuous Silent Mic Dictation: auto-restarts SpeechRecognizer seamlessly across
 *   onResults / onError, appends every recognized phrase without erasing previous text, and mutes
 *   notification/system beep strictly during recognizer start (restoring immediately).
 * - Video File Transcription: Play-compliant video picker with inline MediaPlayer playback + live
 *   continuous silent speech capture directly into the editable transcript box, plus 1-tap Copy.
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
            var isBeepMuted = false
            var savedNotifVol = -1
            var savedSysVol = -1
            var restartRunnable: Runnable? = null
            var unmuteFallbackRunnable: Runnable? = null
            var timerRunnable: Runnable? = null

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
            val btnLang = makeChipButton(context, "HI ↔ EN", Color.parseColor("#1E293B"), accentColor).apply {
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
                hint = "Full spoken transcript appears here (editable)..."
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

            fun restoreBeepStreams() {
                unmuteFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
                unmuteFallbackRunnable = null
                if (!isBeepMuted) return
                isBeepMuted = false
                runCatching {
                    audioManager?.let { am ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0)
                            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0)
                        } else {
                            if (savedNotifVol >= 0) am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, savedNotifVol, 0)
                            if (savedSysVol >= 0) am.setStreamVolume(AudioManager.STREAM_SYSTEM, savedSysVol, 0)
                        }
                    }
                }
            }

            fun muteBeepStreamsTemporarily() {
                if (isBeepMuted) return
                isBeepMuted = true
                runCatching {
                    audioManager?.let { am ->
                        savedNotifVol = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
                        savedSysVol = am.getStreamVolume(AudioManager.STREAM_SYSTEM)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0)
                            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0)
                        } else {
                            am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0)
                            am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0)
                        }
                    }
                }
                val fallback = Runnable { restoreBeepStreams() }
                unmuteFallbackRunnable = fallback
                mainHandler.postDelayed(fallback, 750L)
            }

            fun appendPhrase(text: String, asParagraph: Boolean = false) {
                val clean = text.trim()
                if (clean.isEmpty()) return
                val existing = etOutput.text?.toString().orEmpty()
                val separator = when {
                    existing.isBlank() -> ""
                    asParagraph -> "\n\n"
                    existing.endsWith("\n") || existing.endsWith(" ") -> ""
                    else -> " "
                }
                val next = existing + separator + clean
                etOutput.setText(next)
                etOutput.setSelection(next.length)
                outputScroll.post { outputScroll.fullScroll(View.FOCUS_DOWN) }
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

            fun stopListening() {
                keepListening = false
                isSessionActive = false
                restartRunnable?.let { mainHandler.removeCallbacks(it) }
                restartRunnable = null
                stopTimer()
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

            fun scheduleSeamlessRestart(delayMs: Long = 120L) {
                if (!keepListening) return
                restartRunnable?.let { mainHandler.removeCallbacks(it) }
                val r = Runnable {
                    if (keepListening) {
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
                                    // Restore notification/system beep volumes immediately after silent start
                                    mainHandler.postDelayed({ restoreBeepStreams() }, 180L)
                                }

                                override fun onBeginningOfSpeech() {}
                                override fun onRmsChanged(rmsdB: Float) {}
                                override fun onBufferReceived(buffer: ByteArray?) {}
                                override fun onEndOfSpeech() {}

                                override fun onError(error: Int) {
                                    isSessionActive = false
                                    restoreBeepStreams()
                                    if (!keepListening) return
                                    when (error) {
                                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                                            stopListening()
                                            tvStatus.text = "Microphone permission required"
                                        }
                                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                                            runCatching { speechRecognizer?.cancel() }
                                            scheduleSeamlessRestart(260L)
                                        }
                                        SpeechRecognizer.ERROR_CLIENT -> {
                                            runCatching {
                                                speechRecognizer?.destroy()
                                                speechRecognizer = null
                                            }
                                            scheduleSeamlessRestart(300L)
                                        }
                                        else -> {
                                            // Keep looping silently on NO_MATCH / SPEECH_TIMEOUT / AUDIO / NETWORK glitches
                                            scheduleSeamlessRestart(140L)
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
                                    if (!best.isNullOrEmpty()) {
                                        appendPhrase(best, asParagraph = false)
                                    }
                                    if (keepListening) {
                                        scheduleSeamlessRestart(110L)
                                    }
                                }

                                override fun onPartialResults(partialResults: Bundle?) {
                                    val partial = partialResults
                                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                        ?.firstOrNull()
                                        ?.trim()
                                    if (!partial.isNullOrBlank() && keepListening) {
                                        val elapsed = formatElapsed(System.currentTimeMillis() - listeningStartMs)
                                        tvStatus.text = "[$elapsed] $partial"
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
                                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
                                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
                                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 5000L)
                            }
                            muteBeepStreamsTemporarily()
                            sr.startListening(intent)
                        }.onFailure {
                            isSessionActive = false
                            restoreBeepStreams()
                            if (keepListening) {
                                runCatching {
                                    speechRecognizer?.destroy()
                                    speechRecognizer = null
                                }
                                scheduleSeamlessRestart(350L)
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
                tvStatus.text = "Fetching full video transcript..."
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        extractFullTranscriptOrCaption(url, preferredLang = speechLang.substringBefore("-"))
                    }
                    if (result.transcript.isNotBlank()) {
                        appendPhrase(result.transcript, asParagraph = true)
                        tvStatus.text = result.statusMessage
                    } else {
                        tvStatus.text = result.statusMessage.ifBlank { "Could not extract transcript" }
                    }
                }
            }

            btnLang.setOnClickListener {
                speechLang = if (speechLang == "hi-IN") "en-US" else "hi-IN"
                btnLang.text = if (speechLang == "hi-IN") "HI ▾" else "EN ▾"
                if (keepListening) {
                    tvStatus.text = "Switched mic language to $speechLang"
                    isSessionActive = false
                    runCatching { speechRecognizer?.cancel() }
                    scheduleSeamlessRestart(150L)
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

            // Explicit user-triggered paste ONLY when tapping button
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
                runCatching { speechRecognizer?.destroy() }
                speechRecognizer = null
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

    private fun extractFullTranscriptOrCaption(url: String, preferredLang: String): TranscriptResult {
        val ytId = extractYouTubeVideoId(url)
        if (ytId != null) {
            // 1. Try YouTube InnerTube player API first (cleanest structured captionTracks)
            val innerTubeTranscript = fetchYouTubeTranscriptViaInnerTube(ytId, preferredLang)
            if (innerTubeTranscript.isNotBlank()) {
                return TranscriptResult(
                    transcript = innerTubeTranscript,
                    statusMessage = "YouTube spoken transcript extracted (${innerTubeTranscript.split(Regex("\\s+")).size} words)"
                )
            }

            // 2. Fallback: Fetch watch page HTML and parse full ytInitialPlayerResponse JSON
            val watchUrl = "https://www.youtube.com/watch?v=$ytId&hl=en"
            val html = fetchPageHtml(watchUrl, useDesktopUa = true)
            if (html.isNotBlank()) {
                val htmlTranscript = extractYouTubeTranscriptFromPlayerResponse(html, preferredLang)
                if (htmlTranscript.isNotBlank()) {
                    return TranscriptResult(
                        transcript = htmlTranscript,
                        statusMessage = "YouTube spoken transcript extracted (${htmlTranscript.split(Regex("\\s+")).size} words)"
                    )
                }
                // Fallback to shortDescription from ytInitialPlayerResponse
                val shortDesc = extractShortDescriptionFromPlayerResponse(html)
                if (shortDesc.isNotBlank()) {
                    return TranscriptResult(
                        transcript = shortDesc,
                        statusMessage = "No subtitles available — extracted video description"
                    )
                }
            }

            // 3. Final YouTube fallback: oEmbed title + author
            val oembed = fetchYouTubeOEmbed(url)
            if (oembed.isNotBlank()) {
                return TranscriptResult(oembed, "No captions found on this video")
            }
        }

        // Social links (Instagram, Facebook, etc.): extract full caption/description text
        val html = fetchPageHtml(url, useDesktopUa = false)
        if (html.isNotBlank()) {
            val ogDesc = extractMetaContent(html, "og:description")
                ?: extractMetaContent(html, "twitter:description")
                ?: extractMetaContent(html, "description")
            val ogTitle = extractMetaContent(html, "og:title")
                ?: extractHtmlTitle(html)

            val parts = ArrayList<String>()
            if (!ogDesc.isNullOrBlank()) {
                parts.add(decodeHtmlEntities(ogDesc).trim())
            } else if (!ogTitle.isNullOrBlank()) {
                parts.add(decodeHtmlEntities(ogTitle).trim())
            }
            val joined = parts.joinToString("\n\n").trim()
            if (joined.isNotBlank()) {
                return TranscriptResult(joined, "Extracted post/reel caption text")
            }
        }

        return TranscriptResult("", "No subtitles or readable caption found at URL")
    }

    private fun fetchPageHtml(url: String, useDesktopUa: Boolean): String {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", if (useDesktopUa) DESKTOP_UA else CHROME_UA)
                .header("Accept-Language", "hi,en-US;q=0.9,en;q=0.8")
                .header("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+410")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
            }
        }.getOrDefault("")
    }

    private fun fetchYouTubeOEmbed(url: String): String {
        return runCatching {
            val oembedUrl = "https://www.youtube.com/oembed?url=${URLEncoder.encode(url, "UTF-8")}&format=json"
            httpClient.newCall(Request.Builder().url(oembedUrl).header("User-Agent", CHROME_UA).build()).execute().use { resp ->
                if (resp.isSuccessful) {
                    val json = JSONObject(resp.body?.string().orEmpty())
                    val title = json.optString("title").trim()
                    val author = json.optString("author_name").trim()
                    buildString {
                        if (title.isNotEmpty()) append(title)
                        if (author.isNotEmpty()) {
                            if (isNotEmpty()) append("\n")
                            append("Channel: ").append(author)
                        }
                    }
                } else ""
            }
        }.getOrDefault("")
    }

    private fun fetchYouTubeTranscriptViaInnerTube(videoId: String, preferredLang: String): String {
        return runCatching {
            val bodyJson = JSONObject().apply {
                put("videoId", videoId)
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "ANDROID")
                        put("clientVersion", "19.09.37")
                        put("androidSdkVersion", 34)
                        put("hl", preferredLang.ifBlank { "en" })
                        put("gl", "IN")
                    })
                })
            }
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", "com.google.android.youtube/19.09.37 (Linux; U; Android 14) gzip")
                .post(bodyJson.toString().toRequestBody(JSON_MEDIA))
                .build()
            val responseJson = httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
            }
            if (responseJson.isBlank()) return ""
            val rootObj = JSONObject(responseJson)
            val tracks = rootObj
                .optJSONObject("captions")
                ?.optJSONObject("playerCaptionsTracklistRenderer")
                ?.optJSONArray("captionTracks")
                ?: return ""
            fetchTranscriptFromCaptionTracks(tracks, preferredLang)
        }.getOrDefault("")
    }

    private fun extractYouTubeTranscriptFromPlayerResponse(html: String, preferredLang: String): String {
        val jsonStr = extractBalancedJsonAfterMarker(html, "ytInitialPlayerResponse = ")
            ?: extractBalancedJsonAfterMarker(html, "var ytInitialPlayerResponse = ")
            ?: return ""
        return runCatching {
            val rootObj = JSONObject(jsonStr)
            val tracks = rootObj
                .optJSONObject("captions")
                ?.optJSONObject("playerCaptionsTracklistRenderer")
                ?.optJSONArray("captionTracks")
                ?: return ""
            fetchTranscriptFromCaptionTracks(tracks, preferredLang)
        }.getOrDefault("")
    }

    private fun extractShortDescriptionFromPlayerResponse(html: String): String {
        val jsonStr = extractBalancedJsonAfterMarker(html, "ytInitialPlayerResponse = ")
            ?: extractBalancedJsonAfterMarker(html, "var ytInitialPlayerResponse = ")
            ?: return ""
        return runCatching {
            JSONObject(jsonStr)
                .optJSONObject("videoDetails")
                ?.optString("shortDescription")
                ?.trim()
                .orEmpty()
        }.getOrDefault("")
    }

    private fun fetchTranscriptFromCaptionTracks(tracks: JSONArray, preferredLang: String): String {
        if (tracks.length() == 0) return ""
        var chosenBaseUrl: String? = null
        var bestScore = -1
        for (i in 0 until tracks.length()) {
            val track = tracks.optJSONObject(i) ?: continue
            val baseUrl = track.optString("baseUrl").trim()
            if (baseUrl.isEmpty()) continue
            val langCode = track.optString("languageCode").lowercase()
            val kind = track.optString("kind").lowercase()
            var score = 0
            if (langCode.startsWith(preferredLang.lowercase())) score += 50
            else if (langCode.startsWith("hi")) score += 30
            else if (langCode.startsWith("en")) score += 25
            if (kind != "asr") score += 10 // Prefer human-authored captions over auto-generated when both exist
            if (score > bestScore) {
                bestScore = score
                chosenBaseUrl = baseUrl
            }
        }
        val baseUrl = chosenBaseUrl ?: return ""

        // 1. Try json3 format first for cleanest text extraction
        val json3Url = if (baseUrl.contains("fmt=")) baseUrl.replace(Regex("fmt=[^&]+"), "fmt=json3")
        else "$baseUrl&fmt=json3"
        val json3Body = runCatching {
            httpClient.newCall(Request.Builder().url(json3Url).header("User-Agent", DESKTOP_UA).build()).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
            }
        }.getOrDefault("")
        if (json3Body.trimStart().startsWith("{")) {
            val parsedJson3 = parseJson3Transcript(json3Body)
            if (parsedJson3.isNotBlank()) return parsedJson3
        }

        // 2. Fallback: raw XML (<text> and <p>/<s> srv3 formats)
        val xmlBody = runCatching {
            httpClient.newCall(Request.Builder().url(baseUrl).header("User-Agent", DESKTOP_UA).build()).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
            }
        }.getOrDefault("")
        return parseXmlTranscript(xmlBody)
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

    private fun extractMetaContent(html: String, propertyName: String): String? {
        val escaped = Pattern.quote(propertyName)
        val p1 = Pattern.compile(
            "<meta[^>]+(?:property|name)=[\"']$escaped[\"'][^>]+content=[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE
        )
        val m1 = p1.matcher(html)
        if (m1.find()) return m1.group(1)
        val p2 = Pattern.compile(
            "<meta[^>]+content=[\"']([^\"']+)[\"'][^>]+(?:property|name)=[\"']$escaped[\"']",
            Pattern.CASE_INSENSITIVE
        )
        val m2 = p2.matcher(html)
        return if (m2.find()) m2.group(1) else null
    }

    private fun extractHtmlTitle(html: String): String? {
        val m = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.CASE_INSENSITIVE or Pattern.DOTALL).matcher(html)
        return if (m.find()) m.group(1)?.trim() else null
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
