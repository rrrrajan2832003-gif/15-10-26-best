package com.example

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Item 1: Floating "Voice / Link / Video to Text" Extractor.
 * - Mic: Live Hindi/English SpeechRecognizer dictation directly into the editable text box.
 * - Paste Link: Extracts title, description & captions/transcript metadata from YouTube, Instagram, Facebook URLs on Dispatchers.IO.
 * - Pick Video: Lets user pick a local video via Play-compliant Photo Picker, inspects metadata & audio track, and assists transcription via SpeechRecognizer.
 * - One-tap Copy & Clear buttons.
 */
object FloatingVoiceLinkTextExtractor {

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(18, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private const val CHROME_UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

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
            var speechRecognizer: SpeechRecognizer? = null
            var isListening = false
            var speechLang = "hi-IN"

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#0F172A"))
                setPadding(dp(10f), dp(8f), dp(10f), dp(18f))
            }

            // Status bar
            val tvStatus = TextView(context).apply {
                text = "Tap Mic (HI/EN), Paste Link, or Pick Video"
                textSize = 11f
                setTextColor(Color.parseColor("#94A3B8"))
                maxLines = 1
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
                hint = "YouTube / Instagram / Facebook URL..."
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
            val btnPasteExtract = makeChipButton(context, "Paste Link", accentColor, Color.BLACK)
            urlRow.addView(etUrl)
            urlRow.addView(btnPasteExtract)

            // Action row: Mic | Lang | Pick Video
            val actionsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8f) }
            }
            val btnMic = makeChipButton(context, "🎤 Mic", Color.parseColor("#1E293B"), Color.WHITE).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(36f), 1f).apply { marginEnd = dp(5f) }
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

            // Editable extracted text box
            val etOutput = EditText(themedCtx).apply {
                hint = "Extracted text appears here..."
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

            fun appendOutput(text: String) {
                val clean = text.trim()
                if (clean.isEmpty()) return
                val existing = etOutput.text?.toString().orEmpty()
                val next = if (existing.isBlank()) clean else "$existing\n\n$clean"
                etOutput.setText(next)
                etOutput.setSelection(next.length)
            }

            fun stopListening() {
                isListening = false
                runCatching { speechRecognizer?.stopListening() }
                runCatching { speechRecognizer?.cancel() }
                btnMic.text = "🎤 Mic"
                btnMic.background = GradientDrawable().apply {
                    cornerRadius = dp(8f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
            }

            fun startSpeechDictation() {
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
                        if (ok) startSpeechDictation() else tvStatus.text = "Microphone permission denied"
                    }
                    return
                }

                if (isListening) {
                    stopListening()
                    tvStatus.text = "Stopped listening"
                    return
                }

                if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                    tvStatus.text = "Speech recognizer unavailable — opening prompt"
                    ViewerPickerActivity.pendingVoiceCallback = { spoken ->
                        if (!spoken.isNullOrBlank()) {
                            appendOutput(spoken)
                            tvStatus.text = "Voice text added"
                        }
                    }
                    context.startActivity(Intent(context, ViewerPickerActivity::class.java).apply {
                        putExtra(ViewerPickerActivity.EXTRA_PICK_MODE, ViewerPickerActivity.MODE_VOICE_SEARCH)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                    return
                }

                mainHandler.post {
                    runCatching { speechRecognizer?.destroy() }
                    val sr = SpeechRecognizer.createSpeechRecognizer(context)
                    speechRecognizer = sr
                    sr.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            isListening = true
                            btnMic.text = "⏹ Stop"
                            btnMic.background = GradientDrawable().apply {
                                cornerRadius = dp(8f).toFloat()
                                setColor(Color.parseColor("#DC2626"))
                            }
                            tvStatus.text = "Listening ($speechLang)..."
                        }
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {
                            tvStatus.text = "Processing speech..."
                        }
                        override fun onError(error: Int) {
                            stopListening()
                            tvStatus.text = "Speech error ($error) — tap Mic to retry"
                        }
                        override fun onResults(results: Bundle?) {
                            val best = results
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                                ?.trim()
                            stopListening()
                            if (!best.isNullOrEmpty()) {
                                appendOutput(best)
                                tvStatus.text = "Added dictated text ($speechLang)"
                            } else {
                                tvStatus.text = "No speech detected"
                            }
                        }
                        override fun onPartialResults(partialResults: Bundle?) {
                            val partial = partialResults
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                            if (!partial.isNullOrBlank()) {
                                tvStatus.text = partial
                            }
                        }
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })

                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, speechLang)
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    }
                    sr.startListening(intent)
                }
            }

            fun extractFromUrl(rawUrl: String) {
                val url = rawUrl.trim()
                if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                    tvStatus.text = "Enter a valid YouTube/IG/FB link"
                    return
                }
                tvStatus.text = "Extracting link metadata & captions..."
                scope.launch {
                    val result = withContext(Dispatchers.IO) { extractLinkMetadataAndCaptions(url) }
                    if (result.isNotBlank()) {
                        appendOutput(result)
                        tvStatus.text = "Extracted successfully"
                    } else {
                        tvStatus.text = "Could not extract text from URL"
                    }
                }
            }

            btnLang.setOnClickListener {
                speechLang = if (speechLang == "hi-IN") "en-US" else "hi-IN"
                btnLang.text = if (speechLang == "hi-IN") "HI ▾" else "EN ▾"
                tvStatus.text = "Voice language: $speechLang"
            }
            btnMic.setOnClickListener { startSpeechDictation() }

            // Explicit user-triggered clipboard paste ONLY when user taps Paste Link!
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
                        tvStatus.text = "Clipboard is empty — paste a URL first"
                    }
                }
            }

            btnPickVideo.setOnClickListener {
                tvStatus.text = "Opening video picker..."
                ViewerPickerActivity.pendingCallback = { uri, _ ->
                    tvStatus.text = "Analyzing video audio track..."
                    scope.launch {
                        val summary = withContext(Dispatchers.IO) { inspectLocalVideo(context, uri) }
                        if (summary.isNotBlank()) {
                            appendOutput(summary)
                            tvStatus.text = "Video analyzed — tap Mic to transcribe spoken playback"
                        } else {
                            tvStatus.text = "Could not read selected video"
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
                    cm.setPrimaryClip(ClipData.newPlainText("Extracted Text", text))
                    Toast.makeText(context, "Copied extracted text", Toast.LENGTH_SHORT).show()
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
            root.addView(outputScroll)
            root.addView(bottomRow)

            val cleanup: () -> Unit = {
                stopListening()
                runCatching { speechRecognizer?.destroy() }
                speechRecognizer = null
            }
            root to cleanup
        }
    }

    private fun makeChipButton(context: Context, label: String, bgColor: Int, textColor: Int): Button {
        val d = context.resources.displayMetrics.density
        return Button(context).apply {
            text = label
            textSize = 11f
            isAllCaps = false
            setTextColor(textColor)
            backgroundTintList = null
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

    private fun extractLinkMetadataAndCaptions(url: String): String {
        val sb = StringBuilder()

        // 1. Try YouTube oEmbed + transcript captions when YouTube URL
        val ytId = extractYouTubeVideoId(url)
        if (ytId != null) {
            runCatching {
                val oembedUrl = "https://www.youtube.com/oembed?url=${URLEncoder.encode(url, "UTF-8")}&format=json"
                httpClient.newCall(Request.Builder().url(oembedUrl).header("User-Agent", CHROME_UA).build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val json = JSONObject(resp.body?.string().orEmpty())
                        val title = json.optString("title").trim()
                        val author = json.optString("author_name").trim()
                        if (title.isNotEmpty()) sb.append("Title: ").append(title).append('\n')
                        if (author.isNotEmpty()) sb.append("Channel: ").append(author).append('\n')
                    }
                }
            }
        }

        // 2. Fetch page HTML for OpenGraph title/description + YouTube captionTracks
        val html = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", CHROME_UA)
                .header("Accept-Language", "hi,en-US;q=0.9,en;q=0.8")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
            }
        }.getOrDefault("")

        if (html.isNotBlank()) {
            val ogTitle = extractMetaContent(html, "og:title") ?: extractHtmlTitle(html)
            val ogDesc = extractMetaContent(html, "og:description") ?: extractMetaContent(html, "description")
            if (!ogTitle.isNullOrBlank() && !sb.contains("Title:")) {
                sb.append("Title: ").append(decodeHtmlEntities(ogTitle)).append('\n')
            }
            if (!ogDesc.isNullOrBlank()) {
                sb.append("\nDescription:\n").append(decodeHtmlEntities(ogDesc)).append('\n')
            }

            if (ytId != null) {
                val captionText = extractYouTubeCaptionsFromHtml(html)
                if (captionText.isNotBlank()) {
                    sb.append("\nCaptions / Transcript:\n").append(captionText).append('\n')
                }
            }
        }

        return sb.toString().trim()
    }

    private fun extractYouTubeVideoId(url: String): String? {
        val patterns = listOf(
            Pattern.compile("v=([a-zA-Z0-9_-]{11})"),
            Pattern.compile("youtu\\.be/([a-zA-Z0-9_-]{11})"),
            Pattern.compile("youtube\\.com/shorts/([a-zA-Z0-9_-]{11})"),
            Pattern.compile("youtube\\.com/embed/([a-zA-Z0-9_-]{11})")
        )
        for (p in patterns) {
            val m = p.matcher(url)
            if (m.find()) return m.group(1)
        }
        return null
    }

    private fun extractYouTubeCaptionsFromHtml(html: String): String {
        return runCatching {
            val matcher = Pattern.compile("\"captionTracks\":(\\[.*?\\])").matcher(html)
            if (!matcher.find()) return ""
            val tracksJson = matcher.group(1) ?: return ""
            val baseMatcher = Pattern.compile("\"baseUrl\":\"([^\"]+)\"").matcher(tracksJson)
            if (!baseMatcher.find()) return ""
            val captionUrl = baseMatcher.group(1)
                ?.replace("\\u0026", "&")
                ?.replace("\\/", "/")
                ?: return ""
            val xml = httpClient.newCall(
                Request.Builder().url(captionUrl).header("User-Agent", CHROME_UA).build()
            ).execute().use { resp -> if (resp.isSuccessful) resp.body?.string().orEmpty() else "" }
            if (xml.isBlank()) return ""
            val textMatcher = Pattern.compile("<text[^>]*>(.*?)</text>", Pattern.DOTALL).matcher(xml)
            val out = StringBuilder()
            while (textMatcher.find()) {
                val line = decodeHtmlEntities(textMatcher.group(1).orEmpty())
                    .replace(Regex("<[^>]+>"), "")
                    .trim()
                if (line.isNotEmpty()) {
                    if (out.isNotEmpty()) out.append(' ')
                    out.append(line)
                }
            }
            out.toString().trim()
        }.getOrDefault("")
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
        return raw
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("\\n", "\n")
    }

    private fun inspectLocalVideo(context: Context, uri: Uri): String {
        val sb = StringBuilder()
        val retriever = MediaMetadataRetriever()
        runCatching {
            retriever.setDataSource(context, uri)
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            val secs = durationMs / 1000L
            sb.append("Video: ").append(title?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "Selected Video").append('\n')
            if (durationMs > 0) sb.append("Duration: %d:%02d\n".format(secs / 60, secs % 60))
            sb.append("Audio Track: ").append(if (hasAudio) "Detected" else "No audio track found").append('\n')
        }.also {
            runCatching { retriever.release() }
        }

        val extractor = MediaExtractor()
        runCatching {
            extractor.setDataSource(context, uri, null)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    val sampleRate = runCatching { fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrNull()
                    val channels = runCatching { fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrNull()
                    sb.append("Audio Stream: $mime")
                    if (sampleRate != null) sb.append(" • ${sampleRate}Hz")
                    if (channels != null) sb.append(" • ${channels}ch")
                    sb.append('\n')
                    break
                }
            }
        }.also {
            runCatching { extractor.release() }
        }

        if (sb.isNotEmpty()) {
            sb.append("\nTip: Play this video aloud and tap '🎤 Mic' above to capture spoken words live into text (Hindi/English).")
        }
        return sb.toString().trim()
    }
}
