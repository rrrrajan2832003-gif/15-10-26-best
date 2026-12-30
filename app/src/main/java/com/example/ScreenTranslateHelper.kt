package com.example

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentifier
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Performs 100% free screen & phrase translation:
 * - Primary Fast Mode (`preferOnline = true`): Instant HTTP translation via Google Translate's official
 *   Web / Chrome-extension endpoint (`clients5.google.com/translate_a/t?client=dict-chrome-ex`,
 *   falling back to `translate.googleapis.com/translate_a/single?client=webapp`).
 * - Offline Fallback Mode (for explicit Offline Translate only): On-device Google ML Kit Translation.
 */
class ScreenTranslateHelper(
    private val languageIdClientFactory: () -> LanguageIdentifier = {
        LanguageIdentification.getClient()
    },
    private val translatorFactory: (sourceCode: String, targetCode: String) -> Translator = { src, dst ->
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(src)
            .setTargetLanguage(dst)
            .build()
        Translation.getClient(options)
    },
    private val translateBlockFn: (suspend (sourceCode: String, targetCode: String, text: String, onDownloadStarted: () -> Unit) -> String)? = null,
    private val identifyLanguageFn: (suspend (text: String) -> String)? = null,
    private val onlineTranslateFn: (suspend (targetCode: String, text: String) -> Pair<String, String>?)? = null
) {

    data class TranslationResult(
        val originalText: String,
        val translatedText: String,
        val sourceLanguageTag: String,
        val targetLanguageTag: String
    )

    data class TranslatedNode(
        val node: SmartDotAccessibilityService.ScreenTextNode,
        val result: TranslationResult
    )

    private val languageIdentifier: LanguageIdentifier by lazy(languageIdClientFactory)
    private val translators = ConcurrentHashMap<String, Translator>()
    private val downloadedPairs = ConcurrentHashMap.newKeySet<String>()
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    suspend fun translateSingleText(
        text: String,
        targetLanguageName: String,
        preferOnline: Boolean = true,
        onModelDownloading: () -> Unit = {}
    ): String {
        return translateTextDetailed(
            text = text,
            targetLanguageName = targetLanguageName,
            autoFlipIfSameAsTarget = false,
            preferOnline = preferOnline,
            onModelDownloading = onModelDownloading
        ).translatedText
    }

    suspend fun translateNodesBulk(
        nodes: List<SmartDotAccessibilityService.ScreenTextNode>,
        targetLanguageName: String,
        preferOnline: Boolean = true,
        onModelDownloading: () -> Unit = {}
    ): List<TranslatedNode> = coroutineScope {
        if (nodes.isEmpty()) return@coroutineScope emptyList()

        val validNodes = nodes.mapNotNull { node ->
            val clean = node.text.trim()
            if (clean.isEmpty()) null else node to clean
        }
        if (validNodes.isEmpty()) return@coroutineScope emptyList()

        val uniqueTexts = validNodes.map { it.second }.distinct()
        val cache = ConcurrentHashMap<String, TranslationResult>(uniqueTexts.size)
        val notifiedDownloading = AtomicBoolean(false)
        val notifyOnce: () -> Unit = {
            if (notifiedDownloading.compareAndSet(false, true)) {
                onModelDownloading()
            }
        }

        if (preferOnline) {
            // Translate all unique screen items concurrently for <1s total turnaround
            val concurrencyGate = Semaphore(6)
            uniqueTexts.map { unique ->
                async(Dispatchers.Default) {
                    concurrencyGate.withPermit {
                        val res = translateTextDetailed(
                            text = unique,
                            targetLanguageName = targetLanguageName,
                            autoFlipIfSameAsTarget = true,
                            preferOnline = true,
                            onModelDownloading = notifyOnce
                        )
                        cache[unique] = res
                    }
                }
            }.awaitAll()
        } else {
            for (unique in uniqueTexts) {
                cache[unique] = translateTextDetailed(
                    text = unique,
                    targetLanguageName = targetLanguageName,
                    autoFlipIfSameAsTarget = true,
                    preferOnline = false,
                    onModelDownloading = notifyOnce
                )
            }
        }

        validNodes.mapNotNull { (node, clean) ->
            val res = cache[clean] ?: return@mapNotNull null
            TranslatedNode(node = node, result = res)
        }
    }

    suspend fun translateTextDetailed(
        text: String,
        targetLanguageName: String,
        autoFlipIfSameAsTarget: Boolean = true,
        preferOnline: Boolean = true,
        onModelDownloading: () -> Unit = {}
    ): TranslationResult = withContext(Dispatchers.Default) {
        val clean = text.trim()
        val requestedTargetCode = resolveTargetLanguageCode(targetLanguageName)
        if (clean.isEmpty()) {
            return@withContext TranslationResult("", "", requestedTargetCode, requestedTargetCode)
        }

        // Fast primary path: instant online translation with zero model download wait
        if (preferOnline) {
            val onlineAttempt = runCatching {
                translateOnlineWithAutoFlip(clean, requestedTargetCode, autoFlipIfSameAsTarget)
            }.getOrNull()

            if (onlineAttempt != null && onlineAttempt.translatedText.isNotBlank()) {
                return@withContext onlineAttempt
            }
        }

        // Fallback (or explicit Offline mode): on-device ML Kit Translation
        val sourceCode = detectSourceLanguageCode(clean, fallbackTargetCode = requestedTargetCode)
        val effectiveTargetCode = if (autoFlipIfSameAsTarget && sourceCode == requestedTargetCode) {
            if (requestedTargetCode == TranslateLanguage.ENGLISH) {
                TranslateLanguage.HINDI
            } else {
                TranslateLanguage.ENGLISH
            }
        } else {
            requestedTargetCode
        }

        if (sourceCode == effectiveTargetCode) {
            return@withContext TranslationResult(clean, clean, sourceCode, effectiveTargetCode)
        }

        val translated = translateWithClient(sourceCode, effectiveTargetCode, clean, onModelDownloading)
        TranslationResult(
            originalText = clean,
            translatedText = translated.ifBlank { clean },
            sourceLanguageTag = sourceCode,
            targetLanguageTag = effectiveTargetCode
        )
    }

    private suspend fun translateOnlineWithAutoFlip(
        clean: String,
        requestedTargetCode: String,
        autoFlipIfSameAsTarget: Boolean
    ): TranslationResult? {
        val firstPass = performOnlineRequest(requestedTargetCode, clean) ?: return null
        val (firstTranslated, detectedSrc) = firstPass

        if (autoFlipIfSameAsTarget && detectedSrc.equals(requestedTargetCode, ignoreCase = true)) {
            val flippedTarget = if (requestedTargetCode == TranslateLanguage.ENGLISH) {
                TranslateLanguage.HINDI
            } else {
                TranslateLanguage.ENGLISH
            }
            val secondPass = performOnlineRequest(flippedTarget, clean)
            if (secondPass != null) {
                return TranslationResult(
                    originalText = clean,
                    translatedText = secondPass.first.ifBlank { clean },
                    sourceLanguageTag = detectedSrc.ifBlank { requestedTargetCode },
                    targetLanguageTag = flippedTarget
                )
            }
        }

        return TranslationResult(
            originalText = clean,
            translatedText = firstTranslated.ifBlank { clean },
            sourceLanguageTag = detectedSrc.ifBlank { "auto" },
            targetLanguageTag = requestedTargetCode
        )
    }

    private suspend fun performOnlineRequest(targetCode: String, text: String): Pair<String, String>? {
        onlineTranslateFn?.let { fn ->
            return fn(targetCode, text)
        }

        return withContext(Dispatchers.IO) {
            val sanitized = sanitizeForTranslation(text)
            if (sanitized.isEmpty()) return@withContext null

            val chunks = splitIntoTranslationChunks(sanitized, maxChunkChars = 900)
            val combinedOut = StringBuilder()
            var detectedSrc = "auto"
            var anyTranslated = false

            chunks.forEachIndexed { idx, chunk ->
                val chunkResult = translateSingleChunkWithFallback(targetCode, chunk)
                if (chunkResult != null && chunkResult.first.isNotBlank()) {
                    anyTranslated = true
                    combinedOut.append(chunkResult.first)
                    if (detectedSrc == "auto" && chunkResult.second.isNotBlank()) {
                        detectedSrc = chunkResult.second
                    }
                } else {
                    combinedOut.append(chunk)
                }
                if (idx < chunks.lastIndex) {
                    combinedOut.append('\n')
                }
            }

            if (!anyTranslated) return@withContext null
            val finalText = combinedOut.toString().trim()
            if (finalText.isEmpty()) return@withContext null
            finalText to detectedSrc
        }
    }

    private fun translateSingleChunkWithFallback(targetCode: String, rawChunk: String): Pair<String, String>? {
        val cleanText = rawChunk.trim()
        if (cleanText.isEmpty()) return null

        val primary = executeTranslateGet(
            url = buildOfficialWebTranslateUrl(targetCode, cleanText),
            parser = ::parseClients5TranslateJson
        )
        if (primary != null && primary.first.isNotBlank()) return primary

        val fallback = executeTranslateGet(
            url = buildWebappFallbackTranslateUrl(targetCode, cleanText),
            parser = ::parseGoogleFreeTranslateJson
        )
        if (fallback != null && fallback.first.isNotBlank()) return fallback

        // Retry with emojis/control symbols stripped in case special characters broke endpoint parsing
        val simplified = stripUnusualSymbols(cleanText)
        if (simplified.isNotBlank() && simplified != cleanText) {
            val retryPrimary = executeTranslateGet(
                url = buildOfficialWebTranslateUrl(targetCode, simplified),
                parser = ::parseClients5TranslateJson
            )
            if (retryPrimary != null && retryPrimary.first.isNotBlank()) return retryPrimary

            val retryFallback = executeTranslateGet(
                url = buildWebappFallbackTranslateUrl(targetCode, simplified),
                parser = ::parseGoogleFreeTranslateJson
            )
            if (retryFallback != null && retryFallback.first.isNotBlank()) return retryFallback
        }

        return null
    }

    private fun executeTranslateGet(
        url: String,
        parser: (String) -> Pair<String, String>?
    ): Pair<String, String>? {
        return runCatching {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", CHROME_USER_AGENT)
                .header("Accept", "*/*")
                .header("Accept-Language", "en-US,en;q=0.9,hi;q=0.8")
                .get()
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body?.string() ?: return@use null
                parser(body)
            }
        }.getOrNull()
    }

    internal suspend fun detectSourceLanguageCode(text: String, fallbackTargetCode: String): String {
        identifyLanguageFn?.let { fn ->
            val custom = fn(text)
            TranslateLanguage.fromLanguageTag(custom)?.let { return it }
        }

        val detectedTag = runCatching {
            languageIdentifier.identifyLanguage(text).await()
        }.getOrNull()

        if (!detectedTag.isNullOrBlank() && detectedTag != "und") {
            val mlKitCode = TranslateLanguage.fromLanguageTag(detectedTag)
            if (mlKitCode != null) {
                return mlKitCode
            }
        }

        // Script fallbacks if short text returns "und" on device
        if (text.any { it in '\u0900'..'\u097F' }) return TranslateLanguage.HINDI
        if (text.any { it in '\u0980'..'\u09FF' }) return TranslateLanguage.BENGALI
        if (text.any { it in '\u0600'..'\u06FF' }) return TranslateLanguage.URDU
        if (text.any { it in '\u0B80'..'\u0BFF' }) return TranslateLanguage.TAMIL
        if (text.any { it in '\u0C00'..'\u0C7F' }) return TranslateLanguage.TELUGU
        if (text.any { it in '\u0A80'..'\u0AFF' }) return TranslateLanguage.GUJARATI
        if (text.any { it in '\uAC00'..'\uD7AF' }) return TranslateLanguage.KOREAN
        if (text.any { it in '\u3040'..'\u30FF' }) return TranslateLanguage.JAPANESE
        if (text.any { it in '\u4E00'..'\u9FFF' }) return TranslateLanguage.CHINESE
        if (text.any { it in '\u0400'..'\u04FF' }) return TranslateLanguage.RUSSIAN

        return if (fallbackTargetCode == TranslateLanguage.ENGLISH) {
            TranslateLanguage.HINDI
        } else {
            TranslateLanguage.ENGLISH
        }
    }

    /**
     * Online-only single-text translation via translate.googleapis.com/translate_a/single.
     * Never invokes ML Kit offline Translation.getClient(...).
     */
    suspend fun translateOnlineOnly(text: String): TranslationResult? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val targetCode = resolveTargetLanguage(clean)
        val onlinePair = runCatching {
            performOnlineRequest(targetCode, clean)
        }.getOrNull() ?: return null
        return TranslationResult(
            originalText = clean,
            translatedText = onlinePair.first.trim(),
            sourceLanguageTag = onlinePair.second.ifBlank { "auto" },
            targetLanguageTag = targetCode
        )
    }

    /**
     * Online-only batch translation for OCR lines inside a cropped image region.
     * Joins all lines with '\n' into ONE single HTTP GET request on Dispatchers.IO and maps
     * translated segments back 1:1 to each node's boundingBox. Never invokes ML Kit Translation.getClient(...).
     */
    suspend fun translateLinesBatchOnlineOnly(
        nodes: List<SmartDotAccessibilityService.ScreenTextNode>
    ): List<TranslatedNode> {
        val validNodes = nodes.mapNotNull { node ->
            val clean = node.text.replace('\n', ' ').trim()
            if (clean.isEmpty()) null else node to clean
        }
        if (validNodes.isEmpty()) return emptyList()

        val joinedSource = validNodes.joinToString("\n") { it.second }
        val targetCode = resolveTargetLanguage(joinedSource)
        val onlinePair = runCatching {
            performOnlineRequest(targetCode, joinedSource)
        }.getOrNull() ?: return emptyList()

        val rawTranslated = onlinePair.first
        val detectedSrc = onlinePair.second.ifBlank { "auto" }
        val splitTranslated = rawTranslated.split('\n')

        val mappedTexts: List<String> = when {
            validNodes.size == 1 -> listOf(rawTranslated.trim())
            splitTranslated.size >= validNodes.size -> {
                validNodes.indices.map { i ->
                    if (i < validNodes.lastIndex) {
                        splitTranslated[i].trim()
                    } else {
                        splitTranslated.subList(i, splitTranslated.size).joinToString(" ").trim()
                    }
                }
            }
            else -> {
                val words = rawTranslated.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (words.isEmpty()) {
                    validNodes.map { it.second }
                } else {
                    val totalChars = validNodes.sumOf { it.second.length }.coerceAtLeast(1)
                    var wordCursor = 0
                    validNodes.mapIndexed { i, (_, src) ->
                        if (i == validNodes.lastIndex) {
                            if (wordCursor < words.size) {
                                words.subList(wordCursor, words.size).joinToString(" ")
                            } else {
                                ""
                            }
                        } else {
                            val share = ((src.length.toFloat() / totalChars.toFloat()) * words.size)
                                .roundToInt()
                                .coerceAtLeast(1)
                            val end = (wordCursor + share).coerceAtMost(words.size)
                            val chunk = if (wordCursor < end) {
                                words.subList(wordCursor, end).joinToString(" ")
                            } else {
                                ""
                            }
                            wordCursor = end
                            chunk
                        }
                    }
                }
            }
        }

        return validNodes.mapIndexed { idx, (node, originalLine) ->
            val translatedLine = mappedTexts.getOrNull(idx)?.trim().orEmpty().ifEmpty { originalLine }
            TranslatedNode(
                node = node,
                result = TranslationResult(
                    originalText = originalLine,
                    translatedText = translatedLine,
                    sourceLanguageTag = detectedSrc,
                    targetLanguageTag = targetCode
                )
            )
        }
    }

    private suspend fun translateWithClient(
        sourceCode: String,
        targetCode: String,
        text: String,
        onModelDownloading: () -> Unit
    ): String {
        translateBlockFn?.let { fn ->
            return fn(sourceCode, targetCode, text, onModelDownloading)
        }

        val pairKey = "$sourceCode->$targetCode"
        val translator = translators.getOrPut(pairKey) {
            translatorFactory(sourceCode, targetCode)
        }

        if (!downloadedPairs.contains(pairKey)) {
            onModelDownloading()
            val conditions = DownloadConditions.Builder().build()
            translator.downloadModelIfNeeded(conditions).await()
            downloadedPairs.add(pairKey)
        }

        return translator.translate(text).await()
    }

    fun close() {
        runCatching { languageIdentifier.close() }
        for (translator in translators.values) {
            runCatching { translator.close() }
        }
        translators.clear()
        downloadedPairs.clear()
    }

    companion object {
        val SUPPORTED_LANGUAGES = listOf(
            "Hindi",
            "English",
            "Spanish",
            "Urdu",
            "Bengali",
            "Marathi",
            "Tamil",
            "Telugu",
            "Gujarati",
            "Arabic",
            "French",
            "German",
            "Portuguese",
            "Japanese",
            "Chinese",
            "Korean",
            "Italian",
            "Russian"
        )

        private const val CHROME_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        fun sanitizeForTranslation(raw: String): String {
            return raw
                .replace("\uFEFF", "")
                .replace("\u200B", "")
                .replace("\u200C", "")
                .replace("\u200D", "")
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), " ")
                .trim()
        }

        private fun stripUnusualSymbols(raw: String): String {
            val sb = StringBuilder(raw.length)
            var i = 0
            while (i < raw.length) {
                val cp = raw.codePointAt(i)
                val type = Character.getType(cp)
                if (type != Character.OTHER_SYMBOL.toInt() &&
                    type != Character.PRIVATE_USE.toInt() &&
                    type != Character.SURROGATE.toInt()
                ) {
                    sb.appendCodePoint(cp)
                }
                i += Character.charCount(cp)
            }
            return sb.toString().replace(Regex("\\s{2,}"), " ").trim()
        }

        fun splitIntoTranslationChunks(text: String, maxChunkChars: Int = 900): List<String> {
            if (text.length <= maxChunkChars) return listOf(text)
            val chunks = ArrayList<String>()
            val lines = text.split('\n')
            val current = StringBuilder()
            for (line in lines) {
                val trimmed = line.trimEnd()
                if (trimmed.length > maxChunkChars) {
                    if (current.isNotEmpty()) {
                        chunks.add(current.toString())
                        current.setLength(0)
                    }
                    var start = 0
                    while (start < trimmed.length) {
                        var end = (start + maxChunkChars).coerceAtMost(trimmed.length)
                        if (end < trimmed.length) {
                            val lastSpace = trimmed.lastIndexOf(' ', end)
                            if (lastSpace > start + 100) end = lastSpace
                        }
                        val piece = trimmed.substring(start, end).trim()
                        if (piece.isNotEmpty()) chunks.add(piece)
                        start = end
                    }
                } else {
                    val extra = if (current.isEmpty()) trimmed.length else trimmed.length + 1
                    if (current.length + extra > maxChunkChars && current.isNotEmpty()) {
                        chunks.add(current.toString())
                        current.setLength(0)
                    }
                    if (current.isNotEmpty()) current.append('\n')
                    current.append(trimmed)
                }
            }
            if (current.isNotEmpty()) chunks.add(current.toString())
            return chunks.ifEmpty { listOf(text) }
        }

        fun buildOfficialWebTranslateUrl(targetCode: String, text: String): String {
            val encoded = URLEncoder.encode(sanitizeForTranslation(text), "UTF-8").replace("+", "%20")
            return "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=$targetCode&q=$encoded"
        }

        fun buildWebappFallbackTranslateUrl(targetCode: String, text: String): String {
            val encoded = URLEncoder.encode(sanitizeForTranslation(text), "UTF-8").replace("+", "%20")
            return "https://translate.googleapis.com/translate_a/single?client=webapp&sl=auto&tl=$targetCode&dt=t&q=$encoded"
        }

        /**
         * Smart bi-directional auto-language detection:
         * - Checks if the input text contains Devanagari characters (\u0900..\u097F).
         * - If Devanagari (Hindi) characters are present, returns "en" (English).
         * - Otherwise (English or any other language), returns "hi" (Hindi).
         */
        fun resolveTargetLanguage(text: String): String {
            return if (text.any { it in '\u0900'..'\u097F' }) {
                "en"
            } else {
                "hi"
            }
        }

        fun parseClients5TranslateJson(jsonBody: String): Pair<String, String>? {
            val trimmed = jsonBody.trim()
            if (trimmed.isEmpty()) return null

            if (trimmed.startsWith("{")) {
                val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
                val sentences = obj.optJSONArray("sentences") ?: return null
                val sb = StringBuilder()
                for (i in 0 until sentences.length()) {
                    val item = sentences.optJSONObject(i) ?: continue
                    sb.append(item.optString("trans", ""))
                }
                val translated = sb.toString().trim()
                if (translated.isEmpty()) return null
                val detectedSrc = obj.optString("src", "auto").ifBlank { "auto" }
                return translated to detectedSrc
            }

            if (trimmed.startsWith("[")) {
                val arr = runCatching { JSONArray(trimmed) }.getOrNull() ?: return null
                if (arr.length() == 0) return null
                val first = arr.opt(0)

                if (first is String) {
                    val translated = first.trim()
                    if (translated.isEmpty()) return null
                    val detectedSrc = (arr.opt(1) as? String)?.takeIf { it.isNotBlank() } ?: "auto"
                    return translated to detectedSrc
                }

                if (first is JSONArray) {
                    if (first.length() > 0 && first.opt(0) is JSONArray) {
                        return parseGoogleFreeTranslateJson(trimmed)
                    }
                    val sb = StringBuilder()
                    var detectedSrc = "auto"
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONArray(i) ?: continue
                        sb.append(item.optString(0, ""))
                        if (detectedSrc == "auto") {
                            val lang = item.optString(1, "").trim()
                            if (lang.isNotEmpty() && lang.length <= 12) {
                                detectedSrc = lang
                            }
                        }
                    }
                    val translated = sb.toString().trim()
                    if (translated.isEmpty()) return null
                    return translated to detectedSrc
                }
            }

            if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
                val decoded = runCatching { JSONArray("[$trimmed]").optString(0, "").trim() }.getOrNull()
                if (!decoded.isNullOrEmpty()) return decoded to "auto"
            }

            return null
        }

        fun parseGoogleFreeTranslateJson(jsonBody: String): Pair<String, String>? {
            val root = JSONArray(jsonBody)
            val sentences = root.optJSONArray(0) ?: return null
            val sb = StringBuilder()
            for (i in 0 until sentences.length()) {
                val seg = sentences.optJSONArray(i) ?: continue
                val piece = seg.optString(0, "")
                sb.append(piece)
            }
            val translated = sb.toString().trim()
            if (translated.isEmpty()) return null
            val detectedLang = root.optString(2, "auto")
            return translated to detectedLang
        }

        fun resolveTargetLanguageCode(languageName: String): String {
            return when (languageName.trim().lowercase()) {
                "english", "en" -> TranslateLanguage.ENGLISH
                "hindi", "hi" -> TranslateLanguage.HINDI
                "spanish", "es" -> TranslateLanguage.SPANISH
                "urdu", "ur" -> TranslateLanguage.URDU
                "bengali", "bn" -> TranslateLanguage.BENGALI
                "marathi", "mr" -> TranslateLanguage.MARATHI
                "tamil", "ta" -> TranslateLanguage.TAMIL
                "telugu", "te" -> TranslateLanguage.TELUGU
                "gujarati", "gu" -> TranslateLanguage.GUJARATI
                "arabic", "ar" -> TranslateLanguage.ARABIC
                "french", "fr" -> TranslateLanguage.FRENCH
                "german", "de" -> TranslateLanguage.GERMAN
                "portuguese", "pt" -> TranslateLanguage.PORTUGUESE
                "japanese", "ja" -> TranslateLanguage.JAPANESE
                "chinese", "zh" -> TranslateLanguage.CHINESE
                "korean", "ko" -> TranslateLanguage.KOREAN
                "italian", "it" -> TranslateLanguage.ITALIAN
                "russian", "ru" -> TranslateLanguage.RUSSIAN
                else -> TranslateLanguage.fromLanguageTag(languageName.trim()) ?: TranslateLanguage.HINDI
            }
        }
    }
}
