package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.text.TextUtils
import android.util.TypedValue
import android.view.ActionMode
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.database.NoteEntry
import com.example.database.SmartDotDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.WeakHashMap

/**
 * Provides the dedicated self-contained floating mini-apps inside FloatingWindowManager:
 * 1. Floating Browser (Clutter-free WebView + compact URL pill + Left ☰ Menu for Back/Forward/Reload/Tabs/Bookmarks/History/Downloads/Copy-Paste/Desktop+Opacity)
 * 2. Floating Social & Web Apps (WhatsApp Web w/ Desktop Chrome UA, Instagram, Facebook, Telegram, Gmail)
 * 3. Floating YouTube (Full-bleed WebView + background playback + Left ☰ Menu)
 * 4. Floating Media & Files (File Browser + Image Viewer + Video Player + Audio Player)
 * 5. Floating Notes, Floating Calculator, Floating Translator, Floating File/Image Viewer, & Floating AI Web
 */
object FloatingMiniApps {

    data class BookmarkEntry(
        val title: String,
        val url: String
    )

    data class HistoryEntry(
        val title: String,
        val url: String,
        val timestamp: Long
    )

    data class DownloadEntry(
        val fileName: String,
        val url: String,
        val timestamp: Long
    )

    const val PREF_BROWSER_BOOKMARKS = "floating_browser_bookmarks"
    const val PREF_BROWSER_HISTORY = "floating_browser_history"
    const val PREF_BROWSER_DOWNLOADS = "floating_browser_downloads"
    const val PREF_CALC_HISTORY = "floating_calc_history"
    const val PREF_SMART_DOT_CALC_HISTORY_LIST = "calc_history_list"
    const val PREF_BROWSER_ADBLOCK = "floating_browser_adblock_enabled"
    const val PREF_BROWSER_PROXY = "floating_browser_proxy_enabled"
    const val PREF_BROWSER_INCOGNITO = "floating_browser_incognito_enabled"
    const val PREF_YOUTUBE_ADBLOCK = "floating_youtube_adblock_enabled"
    const val PREF_YOUTUBE_VPN = "floating_youtube_vpn_enabled"
    private const val META_AI_URL = "https://www.meta.ai"

    internal const val META_AI_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.6478.122 Mobile Safari/537.36"
    private const val MOBILE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
    internal const val WHATSAPP_CHROME_DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val AD_HOST_PATTERNS = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "googleads.g.doubleclick.net",
        "adnxs.com",
        "taboola.com",
        "outbrain.com",
        "scorecardresearch.com",
        "pubmatic.com",
        "criteo.com",
        "rubiconproject.com",
        "amazon-adsystem.com",
        "ads.yahoo.com",
        "moatads.com"
    )

    internal val YOUTUBE_AD_SKIP_JS = """
        (function() {
            if (!window.__smartDotYtAdStyle) {
                var st = document.createElement('style');
                st.id = '__smartDotYtAdStyle';
                st.textContent = '.ytp-ad-module, .ytp-ad-overlay-container, ytd-ad-slot-renderer, ytd-promoted-sparkles-web-renderer, ytm-promoted-sparkles-web-renderer, #player-ads, .ad-showing .ytp-ad-player-overlay { display: none !important; visibility: hidden !important; }';
                (document.head || document.documentElement).appendChild(st);
                window.__smartDotYtAdStyle = true;
            }
            function skipYtAds() {
                var skipBtns = document.querySelectorAll('.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button, button[aria-label*="Skip ad" i]');
                skipBtns.forEach(function(b) { try { b.click(); } catch(e) {} });
                var video = document.querySelector('video');
                var adOverlay = document.querySelector('.ad-showing, .ad-interrupting');
                if (video && adOverlay && isFinite(video.duration) && video.duration > 0) {
                    video.muted = true;
                    video.currentTime = video.duration;
                }
            }
            skipYtAds();
            if (!window.__smartDotYtAdInterval) {
                window.__smartDotYtAdInterval = setInterval(skipYtAds, 600);
            }
        })();
    """.trimIndent()

    internal val YOUTUBE_AUTOPLAY_FIRST_RESULT_JS = """
        (function() {
            if (window.__smartDotYtAutoPlayDone) return;
            function tryClickFirst() {
                if (window.__smartDotYtAutoPlayDone) return;
                var selectors = [
                    'ytm-video-with-context-renderer a[href*="/watch"]',
                    'a.media-item-thumbnail-container[href*="/watch"]',
                    'ytd-video-renderer a#video-title[href*="/watch"]',
                    'a[href^="/watch?v="]'
                ];
                for (var i = 0; i < selectors.length; i++) {
                    var el = document.querySelector(selectors[i]);
                    if (el) {
                        window.__smartDotYtAutoPlayDone = true;
                        el.click();
                        return true;
                    }
                }
                return false;
            }
            if (!tryClickFirst()) {
                var tries = 0;
                var timer = setInterval(function() {
                    tries++;
                    if (tryClickFirst() || tries > 12) {
                        clearInterval(timer);
                    }
                }, 350);
            }
        })();
    """.trimIndent()

    internal val YOUTUBE_PLAYBACK_KEEPALIVE_JS = """
        (function() {
            if (!window.__smartDotYtKeepAliveInstalled) {
                window.__smartDotYtKeepAliveInstalled = true;
                window.__smartDotYtShouldKeepPlaying = false;
                window.__smartDotYtMiniTransitionUntil = 0;
                try {
                    Object.defineProperty(document, 'hidden', {
                        get: function() { return false; },
                        configurable: true
                    });
                    Object.defineProperty(document, 'visibilityState', {
                        get: function() { return 'visible'; },
                        configurable: true
                    });
                } catch (e) {}
                try {
                    var proto = window.HTMLMediaElement && window.HTMLMediaElement.prototype;
                    if (proto && !proto.__smartDotPauseGuarded) {
                        var origPause = proto.pause;
                        proto.__smartDotPauseGuarded = true;
                        proto.pause = function() {
                            if (this && this.tagName === 'VIDEO' && !this.ended &&
                                Date.now() <= (window.__smartDotYtMiniTransitionUntil || 0) &&
                                window.__smartDotYtShouldKeepPlaying) {
                                return;
                            }
                            return origPause.apply(this, arguments);
                        };
                    }
                } catch (e) {}
                document.addEventListener('play', function(ev) {
                    if (ev && ev.target && ev.target.tagName === 'VIDEO') {
                        window.__smartDotYtShouldKeepPlaying = true;
                    }
                }, true);
                document.addEventListener('playing', function(ev) {
                    if (ev && ev.target && ev.target.tagName === 'VIDEO') {
                        window.__smartDotYtShouldKeepPlaying = true;
                    }
                }, true);
                document.addEventListener('ended', function(ev) {
                    if (ev && ev.target && ev.target.tagName === 'VIDEO') {
                        window.__smartDotYtShouldKeepPlaying = false;
                    }
                }, true);
                document.addEventListener('pause', function(ev) {
                    var v = ev && ev.target;
                    if (!v || v.tagName !== 'VIDEO' || v.ended) return;
                    if (Date.now() <= (window.__smartDotYtMiniTransitionUntil || 0)) {
                        if (window.__smartDotYtShouldKeepPlaying) {
                            try {
                                var p = v.play();
                                if (p && typeof p.catch === 'function') p.catch(function(){});
                            } catch (e) {}
                        }
                    } else {
                        window.__smartDotYtShouldKeepPlaying = false;
                    }
                }, true);
            }
            var cur = document.querySelector('video');
            if (cur && !cur.paused && !cur.ended) {
                window.__smartDotYtShouldKeepPlaying = true;
            }
            if (!window.__smartDotYtBoundsInstalled) {
                window.__smartDotYtBoundsInstalled = true;
                var reportBounds = function() {
                    try {
                        if (!window.SmartDotYtBoundsBridge) return;
                        var url = (window.location && window.location.href) || '';
                        var isWatch = url.indexOf('/watch') !== -1 || url.indexOf('/shorts/') !== -1 || url.indexOf('youtu.be/') !== -1;
                        var el = isWatch ? document.querySelector('#player-container-id, #movie_player, ytd-player, ytm-player, .player-container, video.html5-main-video') : null;
                        if (!el) {
                            window.SmartDotYtBoundsBridge.onPlayerBounds(false, 0, -1);
                            return;
                        }
                        var r = el.getBoundingClientRect();
                        var vw = Math.max(window.innerWidth || 0, 1);
                        var visible = r && r.width > 40 && r.height > 40 && r.bottom > 24 && r.top < (window.innerHeight || 1000);
                        window.SmartDotYtBoundsBridge.onPlayerBounds(!!visible, r.top / vw, r.bottom / vw);
                    } catch (e) {}
                };
                window.__smartDotReportYtBounds = reportBounds;
                var boundsTimer = null;
                var scheduleBounds = function() {
                    if (boundsTimer) return;
                    boundsTimer = setTimeout(function() {
                        boundsTimer = null;
                        reportBounds();
                    }, 80);
                };
                window.addEventListener('scroll', scheduleBounds, true);
                window.addEventListener('resize', scheduleBounds, true);
                try {
                    new MutationObserver(scheduleBounds).observe(document.documentElement || document.body, {
                        childList: true,
                        subtree: true,
                        attributes: true,
                        attributeFilter: ['src', 'style', 'class']
                    });
                } catch (e) {}
                setTimeout(reportBounds, 60);
                setTimeout(reportBounds, 350);
            } else if (window.__smartDotReportYtBounds) {
                window.__smartDotReportYtBounds();
            }
        })();
    """.trimIndent()

    internal val YOUTUBE_PRESERVE_MINI_PLAYBACK_JS = """
        (function() {
            var until = Date.now() + 2500;
            window.__smartDotYtMiniTransitionUntil = Math.max(window.__smartDotYtMiniTransitionUntil || 0, until);
            var v = document.querySelector('video');
            if (!v || v.ended) return 'no_video';
            if (!v.paused) {
                window.__smartDotYtShouldKeepPlaying = true;
                try {
                    var p0 = v.play();
                    if (p0 && typeof p0.catch === 'function') p0.catch(function(){});
                } catch (e) {}
                return 'playing';
            }
            if (window.__smartDotYtShouldKeepPlaying || v.currentTime > 0) {
                window.__smartDotYtShouldKeepPlaying = true;
                try {
                    var p = v.play();
                    if (p && typeof p.catch === 'function') p.catch(function(){});
                    return 'resumed';
                } catch (e) {
                    return 'resume_err';
                }
            }
            return 'paused_by_user';
        })();
    """.trimIndent()

    internal const val SONG_RECOGNIZER_URL = "https://www.aha-music.com/identify-songs-music-finder-online"
    const val PREF_FIND_SONG_TARGET = "find_song_target"
    internal const val SMART_DOT_PASTE_IMAGE_MENU_ID = 0x53445049
    @Volatile
    private var lastClipboardPasteActionMs: Long = 0L

    private fun shouldThrottlePasteAction(nowMs: Long = android.os.SystemClock.uptimeMillis()): Boolean {
        if (nowMs > 0L && lastClipboardPasteActionMs > 0L && (nowMs - lastClipboardPasteActionMs) < 600L) {
            return true
        }
        lastClipboardPasteActionMs = nowMs
        return false
    }

    private var activeYouTubeQueryLoader: ((query: String, autoPlay: Boolean) -> Unit)? = null

    internal fun isAdDomainUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (lower.contains("youtube.com/api/stats/ads") ||
            lower.contains("youtube.com/pagead") ||
            lower.contains("youtube.com/ptracking") ||
            lower.contains("/pagead/")
        ) {
            return true
        }
        val host = runCatching { Uri.parse(lower).host.orEmpty() }.getOrDefault("")
        return AD_HOST_PATTERNS.any { pattern ->
            host == pattern || host.endsWith(".$pattern") || lower.contains(pattern)
        }
    }

    internal fun emptyAdWebResourceResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))

    internal fun wrapUrlWithWebProxy(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return trimmed
        if (trimmed.contains("translate.google.com/translate") || trimmed.contains(".translate.goog")) {
            return trimmed
        }
        val encoded = runCatching { URLEncoder.encode(trimmed, "UTF-8") }.getOrDefault(trimmed)
        return "https://translate.google.com/translate?sl=auto&tl=en&u=$encoded"
    }

    fun isYouTubeVpnEnabled(context: Context): Boolean =
        context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_YOUTUBE_VPN, false)

    fun isYouTubeAdBlockEnabled(context: Context): Boolean =
        context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_YOUTUBE_ADBLOCK, false)

    @Volatile
    internal var pendingBrowserUploadImageUri: Uri? = null

    @Volatile
    internal var pendingBrowserUploadImageBase64: String? = null

    @Volatile
    internal var pendingBrowserUploadPromptText: String? = null

    private data class BrowserNavigationRequest(
        val url: String,
        val imageUri: Uri?,
        val imageBase64: String?,
        val promptText: String?,
        val prewarmedWebView: WebView?,
        val retainCachedWebView: Boolean,
        val skipInitialReload: Boolean,
        val configureForMetaAi: Boolean,
        val initialHtml: String? = null,
        val initialHtmlBaseUrl: String? = null,
        val autoSelectLensTranslate: Boolean = false
    )

    private val browserNavigators = WeakHashMap<View, (BrowserNavigationRequest) -> Unit>()

    // --- Bookmarks Persistence ---
    fun getBrowserBookmarks(context: Context): List<BookmarkEntry> {
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(PREF_BROWSER_BOOKMARKS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val result = ArrayList<BookmarkEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val url = obj.optString("url").trim()
                if (url.isEmpty()) continue
                val title = obj.optString("title").trim().ifEmpty { url }
                result.add(BookmarkEntry(title = title, url = url))
            }
            result
        }.getOrElse { emptyList() }
    }

    private fun saveBrowserBookmarks(context: Context, entries: List<BookmarkEntry>) {
        val arr = JSONArray()
        entries.forEach { entry ->
            arr.put(JSONObject().apply {
                put("title", entry.title)
                put("url", entry.url)
            })
        }
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(PREF_BROWSER_BOOKMARKS, arr.toString()).apply()
    }

    fun isBookmarked(context: Context, url: String): Boolean {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return false
        return getBrowserBookmarks(context).any { it.url.equals(cleanUrl, ignoreCase = true) }
    }

    fun toggleBrowserBookmark(context: Context, title: String, url: String): Boolean {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return false
        val current = getBrowserBookmarks(context).toMutableList()
        val existingIdx = current.indexOfFirst { it.url.equals(cleanUrl, ignoreCase = true) }
        return if (existingIdx >= 0) {
            current.removeAt(existingIdx)
            saveBrowserBookmarks(context, current)
            false
        } else {
            val cleanTitle = title.trim().ifEmpty { cleanUrl }
            current.add(0, BookmarkEntry(title = cleanTitle, url = cleanUrl))
            saveBrowserBookmarks(context, current)
            true
        }
    }

    fun removeBrowserBookmark(context: Context, url: String) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return
        val updated = getBrowserBookmarks(context).filterNot { it.url.equals(cleanUrl, ignoreCase = true) }
        saveBrowserBookmarks(context, updated)
    }

    // --- History Persistence ---
    fun getBrowserHistory(context: Context): List<HistoryEntry> {
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(PREF_BROWSER_HISTORY, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val result = ArrayList<HistoryEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val url = obj.optString("url").trim()
                if (url.isEmpty()) continue
                val title = obj.optString("title").trim().ifEmpty { url }
                val ts = obj.optLong("ts", 0L)
                result.add(HistoryEntry(title = title, url = url, timestamp = ts))
            }
            result
        }.getOrElse { emptyList() }
    }

    fun isBrowserIncognitoEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(PREF_BROWSER_INCOGNITO, false)
    }

    fun setBrowserIncognitoEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(PREF_BROWSER_INCOGNITO, enabled).apply()
    }

    internal fun applyIncognitoWebSettings(context: Context, webView: WebView, incognito: Boolean) {
        webView.settings.apply {
            cacheMode = if (incognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            @Suppress("DEPRECATION")
            saveFormData = !incognito
        }
        runCatching {
            val cm = CookieManager.getInstance()
            cm.setAcceptThirdPartyCookies(webView, !incognito)
        }
    }

    internal fun clearIncognitoWebData(webView: WebView) {
        runCatching { webView.clearHistory() }
        runCatching { webView.clearFormData() }
        runCatching { webView.clearCache(true) }
    }

    fun addBrowserHistory(context: Context, title: String, url: String) {
        if (isBrowserIncognitoEnabled(context)) return
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty() || cleanUrl == "about:blank") return
        val current = getBrowserHistory(context).filterNot { it.url.equals(cleanUrl, ignoreCase = true) }.toMutableList()
        current.add(0, HistoryEntry(title = title.trim().ifEmpty { cleanUrl }, url = cleanUrl, timestamp = System.currentTimeMillis()))
        val trimmed = current.take(40)
        val arr = JSONArray()
        trimmed.forEach { entry ->
            arr.put(JSONObject().apply {
                put("title", entry.title)
                put("url", entry.url)
                put("ts", entry.timestamp)
            })
        }
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(PREF_BROWSER_HISTORY, arr.toString()).apply()
    }

    fun clearBrowserHistory(context: Context) {
        context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(PREF_BROWSER_HISTORY).apply()
    }

    // --- Downloads Persistence ---
    fun getBrowserDownloads(context: Context): List<DownloadEntry> {
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(PREF_BROWSER_DOWNLOADS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val result = ArrayList<DownloadEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val url = obj.optString("url").trim()
                if (url.isEmpty()) continue
                val fileName = obj.optString("name").trim().ifEmpty { "download" }
                val ts = obj.optLong("ts", 0L)
                result.add(DownloadEntry(fileName = fileName, url = url, timestamp = ts))
            }
            result
        }.getOrElse { emptyList() }
    }

    fun addBrowserDownload(context: Context, fileName: String, url: String) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return
        val current = getBrowserDownloads(context).toMutableList()
        current.add(0, DownloadEntry(fileName = fileName.trim().ifEmpty { "file" }, url = cleanUrl, timestamp = System.currentTimeMillis()))
        val trimmed = current.take(30)
        val arr = JSONArray()
        trimmed.forEach { entry ->
            arr.put(JSONObject().apply {
                put("name", entry.fileName)
                put("url", entry.url)
                put("ts", entry.timestamp)
            })
        }
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(PREF_BROWSER_DOWNLOADS, arr.toString()).apply()
    }

    fun clearBrowserDownloads(context: Context) {
        context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(PREF_BROWSER_DOWNLOADS).apply()
    }

    // --- Calculator History Persistence ---
    internal fun formatCalcHistoryFormula(rawFormula: String): String {
        return rawFormula
            .replace("*", " × ")
            .replace("/", " ÷ ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun parseCalcHistoryJson(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val entry = arr.optString(i).trim()
                if (entry.isNotEmpty()) list.add(entry)
            }
            list
        }.getOrElse { emptyList() }
    }

    fun getCalcHistory(context: Context): List<String> {
        val toolbarPrefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        val smartDotPrefs = context.getSharedPreferences("smart_dot_prefs", Context.MODE_PRIVATE)
        val fromToolbar = parseCalcHistoryJson(toolbarPrefs.getString(PREF_CALC_HISTORY, null))
        if (fromToolbar.isNotEmpty()) return fromToolbar
        return parseCalcHistoryJson(smartDotPrefs.getString(PREF_SMART_DOT_CALC_HISTORY_LIST, null))
    }

    fun addCalcHistoryEntry(context: Context, entry: String) {
        val clean = entry.trim()
        if (clean.isEmpty()) return
        val updated = (listOf(clean) + getCalcHistory(context).filterNot { it == clean }).take(50)
        val arr = JSONArray()
        updated.forEach { arr.put(it) }
        val encoded = arr.toString()
        context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(PREF_CALC_HISTORY, encoded).apply()
        context.getSharedPreferences("smart_dot_prefs", Context.MODE_PRIVATE)
            .edit().putString(PREF_SMART_DOT_CALC_HISTORY_LIST, encoded).apply()
    }

    fun clearCalcHistory(context: Context) {
        context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(PREF_CALC_HISTORY).apply()
        context.getSharedPreferences("smart_dot_prefs", Context.MODE_PRIVATE)
            .edit().remove(PREF_SMART_DOT_CALC_HISTORY_LIST).apply()
    }

    internal class KeepAliveWebView(
        context: Context,
        private val enableClipboardImageActionMode: Boolean = false
    ) : WebView(context) {
        override fun onWindowVisibilityChanged(visibility: Int) {
            // Keep WebView active even when minimized to bubble for background audio/playback
            super.onWindowVisibilityChanged(View.VISIBLE)
        }

        internal fun wrapActionModeCallback(callback: ActionMode.Callback?): ActionMode.Callback? {
            if (callback == null || !enableClipboardImageActionMode) return callback
            fun handleMenuPrepare(menu: Menu?) {
                if (menu == null) return
                evaluateJavascript("window.__smartDotHidePasteChip && window.__smartDotHidePasteChip();", null)
                val hasImg = hasClipboardImageQuick(context)
                if (!hasImg) {
                    menu.removeItem(SMART_DOT_PASTE_IMAGE_MENU_ID)
                    return
                }
                if (menu.findItem(SMART_DOT_PASTE_IMAGE_MENU_ID) == null) {
                    menu.add(Menu.NONE, SMART_DOT_PASTE_IMAGE_MENU_ID, Menu.FIRST + 3, "Paste Image").apply {
                        setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                    }
                }
            }

            fun triggerClipboardImagePaste(): Boolean {
                if (!shouldThrottlePasteAction()) {
                    val b64 = readClipboardImageBase64(context)
                    if (!b64.isNullOrEmpty()) {
                        evaluateJavascript(getBase64ClipboardPasteScript(b64), null)
                        return true
                    }
                }
                return false
            }

            fun handleItemClick(mode: ActionMode?, item: MenuItem?): Boolean {
                if (item == null) return false
                val isExplicitPasteImage = item.itemId == SMART_DOT_PASTE_IMAGE_MENU_ID
                val isNativePasteForImageOnly = item.itemId == android.R.id.paste &&
                    hasClipboardImageQuick(context) &&
                    !hasClipboardTextQuick(context)
                if (isExplicitPasteImage || isNativePasteForImageOnly) {
                    if (triggerClipboardImagePaste() || isExplicitPasteImage) {
                        mode?.finish()
                        return true
                    }
                }
                return false
            }

            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && callback is ActionMode.Callback2) {
                object : ActionMode.Callback2() {
                    override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
                        val created = callback.onCreateActionMode(mode, menu)
                        handleMenuPrepare(menu)
                        return created || hasClipboardImageQuick(context)
                    }

                    override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean {
                        val prepared = callback.onPrepareActionMode(mode, menu)
                        handleMenuPrepare(menu)
                        return prepared || hasClipboardImageQuick(context)
                    }

                    override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?): Boolean {
                        if (handleItemClick(mode, item)) return true
                        return callback.onActionItemClicked(mode, item)
                    }

                    override fun onDestroyActionMode(mode: ActionMode?) {
                        callback.onDestroyActionMode(mode)
                    }

                    override fun onGetContentRect(mode: ActionMode?, view: View?, outRect: android.graphics.Rect?) {
                        callback.onGetContentRect(mode, view, outRect)
                    }
                }
            } else {
                object : ActionMode.Callback {
                    override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
                        val created = callback.onCreateActionMode(mode, menu)
                        handleMenuPrepare(menu)
                        return created || hasClipboardImageQuick(context)
                    }

                    override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean {
                        val prepared = callback.onPrepareActionMode(mode, menu)
                        handleMenuPrepare(menu)
                        return prepared || hasClipboardImageQuick(context)
                    }

                    override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?): Boolean {
                        if (handleItemClick(mode, item)) return true
                        return callback.onActionItemClicked(mode, item)
                    }

                    override fun onDestroyActionMode(mode: ActionMode?) {
                        callback.onDestroyActionMode(mode)
                    }
                }
            }
        }

        private fun showFallbackEditPopupMenu(callback: ActionMode.Callback?) {
            if (callback == null) return
            post {
                runCatching {
                    val popup = PopupMenu(context, this)
                    val menu = popup.menu
                    menu.add(Menu.NONE, android.R.id.cut, 1, "Cut")
                    menu.add(Menu.NONE, android.R.id.copy, 2, "Copy")
                    menu.add(Menu.NONE, android.R.id.paste, 3, "Paste")
                    if (enableClipboardImageActionMode && hasClipboardImageQuick(context)) {
                        menu.add(Menu.NONE, SMART_DOT_PASTE_IMAGE_MENU_ID, 4, "Paste Image")
                    }
                    menu.add(Menu.NONE, android.R.id.selectAll, 5, "Select All")
                    popup.setOnMenuItemClickListener { item ->
                        when (item.itemId) {
                            SMART_DOT_PASTE_IMAGE_MENU_ID -> {
                                val b64 = readClipboardImageBase64(context)
                                if (!b64.isNullOrEmpty() && !shouldThrottlePasteAction()) {
                                    evaluateJavascript(getBase64ClipboardPasteScript(b64), null)
                                }
                                true
                            }
                            android.R.id.cut -> {
                                evaluateJavascript("document.execCommand('cut');", null)
                                true
                            }
                            android.R.id.copy -> {
                                evaluateJavascript("document.execCommand('copy');", null)
                                true
                            }
                            android.R.id.paste -> {
                                if (enableClipboardImageActionMode &&
                                    hasClipboardImageQuick(context) &&
                                    !hasClipboardTextQuick(context)
                                ) {
                                    val b64 = readClipboardImageBase64(context)
                                    if (!b64.isNullOrEmpty() && !shouldThrottlePasteAction()) {
                                        evaluateJavascript(getBase64ClipboardPasteScript(b64), null)
                                    }
                                } else {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val clipText = runCatching {
                                        cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                                    }.getOrNull().orEmpty()
                                    if (clipText.isNotEmpty()) {
                                        val safeTxt = JSONObject.quote(clipText)
                                        evaluateJavascript(
                                            "(function(){var t=$safeTxt;if(!document.execCommand('insertText',false,t)){var el=document.activeElement;if(el&&(el.tagName==='INPUT'||el.tagName==='TEXTAREA')){var s=el.selectionStart||0,e=el.selectionEnd||0;el.value=el.value.slice(0,s)+t+el.value.slice(e);el.dispatchEvent(new Event('input',{bubbles:true}));}}})();",
                                            null
                                        )
                                    } else {
                                        evaluateJavascript("document.execCommand('paste');", null)
                                    }
                                }
                                true
                            }
                            android.R.id.selectAll -> {
                                evaluateJavascript("document.execCommand('selectAll');", null)
                                true
                            }
                            else -> false
                        }
                    }
                    popup.show()
                }
            }
        }

        override fun startActionMode(callback: ActionMode.Callback?): ActionMode? {
            val wrapped = wrapActionModeCallback(callback)
            return super.startActionMode(wrapped) ?: run {
                showFallbackEditPopupMenu(callback)
                null
            }
        }

        override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? {
            val wrapped = wrapActionModeCallback(callback)
            return super.startActionMode(wrapped, type) ?: run {
                showFallbackEditPopupMenu(callback)
                null
            }
        }
    }

    @Volatile
    private var prewarmedMetaAiWebView: KeepAliveWebView? = null

    @Volatile
    private var isMetaAiPrewarmLoaded: Boolean = false

    @SuppressLint("SetJavaScriptEnabled")
    internal fun configureMetaAiWebViewSettings(webView: WebView) {
        webView.setBackgroundColor(Color.WHITE)
        webView.setLayerType(View.LAYER_TYPE_NONE, null)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadsImagesAutomatically = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            allowFileAccess = false
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = META_AI_USER_AGENT
        }
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.isLongClickable = true
        webView.isHapticFeedbackEnabled = true
        webView.setOnLongClickListener(null)
        webView.setOnTouchListener { v, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                v.isFocusable = true
                v.isFocusableInTouchMode = true
                if (!v.hasFocus()) v.requestFocus()
            }
            false
        }
        runCatching {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(webView, true)
            cm.flush()
        }
    }

    fun prewarmMetaAiWebView(context: Context) {
        if (prewarmedMetaAiWebView != null) return
        runCatching {
            val appCtx = context.applicationContext ?: context
            isMetaAiPrewarmLoaded = false
            val wv = KeepAliveWebView(appCtx).apply {
                configureMetaAiWebViewSettings(this)
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val reqUrl = request?.url?.toString().orEmpty()
                        return !(reqUrl.isEmpty() ||
                            reqUrl.startsWith("http://", ignoreCase = true) ||
                            reqUrl.startsWith("https://", ignoreCase = true) ||
                            reqUrl.startsWith("about:", ignoreCase = true))
                    }

                    @Deprecated("Deprecated in Java")
                    override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                        val reqUrl = url.orEmpty()
                        return !(reqUrl.isEmpty() ||
                            reqUrl.startsWith("http://", ignoreCase = true) ||
                            reqUrl.startsWith("https://", ignoreCase = true) ||
                            reqUrl.startsWith("about:", ignoreCase = true))
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (!url.isNullOrBlank() &&
                            (url.contains("meta.ai", ignoreCase = true) || url.contains("meta.com", ignoreCase = true))
                        ) {
                            isMetaAiPrewarmLoaded = true
                        }
                        runCatching { CookieManager.getInstance().flush() }
                    }
                }
                loadUrl(META_AI_URL)
            }
            prewarmedMetaAiWebView = wv
        }
    }

    internal fun isMetaAiPrewarmed(): Boolean = prewarmedMetaAiWebView != null

    @Volatile
    private var cachedWhatsAppWebView: KeepAliveWebView? = null

    @Volatile
    private var isWhatsAppPrewarmLoaded: Boolean = false

    internal const val WHATSAPP_MOBILE_RESPONSIVE_JS = """
        (function() {
            try {
                var vp = document.querySelector('meta[name="viewport"]');
                if (!vp) {
                    vp = document.createElement('meta');
                    vp.name = 'viewport';
                    (document.head || document.documentElement).appendChild(vp);
                }
                vp.content = 'width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no';
                var styleId = '__smartDotWaMobileCss';
                if (!document.getElementById(styleId)) {
                    var style = document.createElement('style');
                    style.id = styleId;
                    style.textContent = 'html, body, #app, #main, [role="application"], [data-testid="chat-list"], [data-testid="conversation-panel-wrapper"] { max-width: 100vw !important; min-width: 0 !important; overflow-x: hidden !important; box-sizing: border-box !important; } body > div, #app > div { max-width: 100vw !important; min-width: 0 !important; overflow-x: hidden !important; }';
                    (document.head || document.documentElement).appendChild(style);
                }
            } catch (_) {}
        })();
    """

    @SuppressLint("SetJavaScriptEnabled")
    internal fun configureWhatsAppWebViewSettings(webView: WebView, desktopMode: Boolean = false) {
        configureWebViewCommon(webView.context, webView, desktopMode = desktopMode)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            // Keep Chrome desktop UA so web.whatsapp.com serves WhatsApp Web instead of the Android download page,
            // while viewport + CSS adapt layout to mobile floating width with zero horizontal scrolling.
            userAgentString = WHATSAPP_CHROME_DESKTOP_UA
            useWideViewPort = desktopMode
            loadWithOverviewMode = desktopMode
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        webView.isHorizontalScrollBarEnabled = desktopMode
        webView.setInitialScale(if (desktopMode) 65 else 100)
    }

    fun prewarmWhatsAppWebView(context: Context) {
        if (cachedWhatsAppWebView != null) return
        runCatching {
            val appCtx = context.applicationContext ?: context
            isWhatsAppPrewarmLoaded = false
            val wv = KeepAliveWebView(appCtx).apply {
                tag = "fw_social_webview_whatsapp"
                configureWhatsAppWebViewSettings(this, desktopMode = false)
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (!url.isNullOrBlank() && url.contains("whatsapp.com", ignoreCase = true)) {
                            isWhatsAppPrewarmLoaded = true
                            view?.evaluateJavascript(WHATSAPP_MOBILE_RESPONSIVE_JS, null)
                        }
                        runCatching { CookieManager.getInstance().flush() }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onReceivedError(
                        view: WebView?,
                        errorCode: Int,
                        description: String?,
                        failingUrl: String?
                    ) {
                        super.onReceivedError(view, errorCode, description, failingUrl)
                        view?.settings?.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                    }
                }
                loadUrl("https://web.whatsapp.com")
            }
            cachedWhatsAppWebView = wv
        }
    }

    internal fun isWhatsAppPrewarmed(): Boolean = cachedWhatsAppWebView != null

    fun releaseCachedWhatsAppWebView() {
        val wv = cachedWhatsAppWebView
        cachedWhatsAppWebView = null
        isWhatsAppPrewarmLoaded = false
        wv?.let {
            runCatching {
                (it.parent as? android.view.ViewGroup)?.removeView(it)
                it.stopLoading()
                it.destroy()
            }
        }
    }

    private fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density.coerceAtLeast(1f)).toInt()

    private fun normalizeBrowserInput(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "https://www.google.com"
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        if (!trimmed.contains(' ') && trimmed.contains('.')) {
            return "https://$trimmed"
        }
        val encoded = runCatching { URLEncoder.encode(trimmed, "UTF-8") }.getOrDefault(trimmed)
        return "https://www.google.com/search?q=$encoded"
    }

    @SuppressLint("SetJavaScriptEnabled")
    internal fun configureWebViewCommon(
        context: Context,
        webView: WebView,
        desktopMode: Boolean
    ) {
        webView.setBackgroundColor(Color.WHITE)
        webView.setLayerType(View.LAYER_TYPE_NONE, null)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadsImagesAutomatically = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            allowFileAccess = false
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = if (desktopMode) DESKTOP_USER_AGENT else MOBILE_USER_AGENT
        }
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.isLongClickable = true
        webView.isHapticFeedbackEnabled = true
        webView.setOnLongClickListener(null)
        webView.setOnTouchListener { v, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                v.isFocusable = true
                v.isFocusableInTouchMode = true
                if (!v.hasFocus()) v.requestFocus()
            }
            false
        }
        runCatching {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(webView, true)
            cm.flush()
        }
        webView.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            addBrowserDownload(context, fileName, url)
            runCatching {
                val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                val req = DownloadManager.Request(Uri.parse(url)).apply {
                    setTitle(fileName)
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                }
                dm?.enqueue(req)
            }
            Toast.makeText(context, "Downloading $fileName", Toast.LENGTH_SHORT).show()
        }
    }

    private fun grantWebPermissionsIfPermitted(context: Context, request: PermissionRequest) {
        val granted = ArrayList<String>()
        val hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        request.resources.forEach { res ->
            when (res) {
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> if (hasCamera) granted.add(res)
                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> if (hasMic) granted.add(res)
                PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> granted.add(res)
            }
        }
        if (granted.isNotEmpty()) {
            request.grant(granted.toTypedArray())
        } else {
            request.deny()
        }
    }

    private val activeInAppFileCallbacks = WeakHashMap<FloatingWindowManager.ManagedWindow, ValueCallback<Array<Uri>>>()

    private fun cancelPendingInAppFileCallback(managedWindow: FloatingWindowManager.ManagedWindow?) {
        if (managedWindow == null) return
        val cb = activeInAppFileCallbacks.remove(managedWindow)
        cb?.onReceiveValue(null)
    }

    private fun findFirstWebViewInHierarchy(view: View?): WebView? {
        if (view == null) return null
        if (view is WebView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findFirstWebViewInHierarchy(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    internal fun scheduleAutoSendForManagedWindow(
        managedWindow: FloatingWindowManager.ManagedWindow?,
        targetWebView: WebView? = null
    ) {
        val wv = targetWebView ?: findFirstWebViewInHierarchy(managedWindow?.contentHost) ?: return
        val script = getPostUploadAutoSendScript()
        wv.post {
            runCatching { wv.evaluateJavascript(script, null) }
        }
    }

    private fun launchSystemWebFilePickerFallback(
        context: Context,
        managedWindow: FloatingWindowManager.ManagedWindow?,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: WebChromeClient.FileChooserParams?
    ): Boolean {
        ViewerPickerActivity.pendingWebFileCallback?.onReceiveValue(null)
        ViewerPickerActivity.pendingWebFileCallback = filePathCallback
        ViewerPickerActivity.pendingWebUploadCompletedCallback = {
            scheduleAutoSendForManagedWindow(managedWindow)
        }
        val acceptTypes = fileChooserParams?.acceptTypes
            ?.filter { it.isNotBlank() }
            ?.toTypedArray()
        val pickerIntent = Intent(context, ViewerPickerActivity::class.java).apply {
            putExtra(ViewerPickerActivity.EXTRA_PICK_MODE, ViewerPickerActivity.MODE_WEB_FILE_CHOOSER)
            if (acceptTypes != null && acceptTypes.isNotEmpty()) {
                putExtra(ViewerPickerActivity.EXTRA_ACCEPT_MIME_TYPES, acceptTypes)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(pickerIntent)
            true
        }.getOrElse {
            ViewerPickerActivity.pendingWebFileCallback?.onReceiveValue(null)
            ViewerPickerActivity.pendingWebFileCallback = null
            ViewerPickerActivity.pendingWebUploadCompletedCallback = null
            false
        }
    }

    private fun resolvePickedMediaUriForWeb(context: Context, item: FloatingGalleryMusicHelper.GalleryMediaItem): Uri {
        val srcUri = item.uri
        if (srcUri.scheme == "file") {
            val filePath = srcUri.path
            if (!filePath.isNullOrBlank()) {
                val f = java.io.File(filePath)
                if (f.exists()) {
                    runCatching {
                        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                    }
                }
            }
        }
        return runCatching {
            val ext = item.displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                .takeIf { it.length in 1..6 } ?: "bin"
            val dest = java.io.File(context.cacheDir, "inapp_upload_${System.currentTimeMillis()}.$ext")
            context.contentResolver.openInputStream(srcUri)?.use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            } ?: return srcUri
            if (!dest.exists() || dest.length() == 0L) return srcUri
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dest)
        }.getOrDefault(srcUri)
    }

    private fun handleWebFileChooser(
        context: Context,
        managedWindow: FloatingWindowManager.ManagedWindow?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: WebChromeClient.FileChooserParams?
    ): Boolean {
        if (filePathCallback == null) return false
        val stagedUri = pendingBrowserUploadImageUri
        if (stagedUri != null) {
            pendingBrowserUploadImageUri = null
            filePathCallback.onReceiveValue(arrayOf(stagedUri))
            scheduleAutoSendForManagedWindow(managedWindow)
            return true
        }
        if (managedWindow == null) {
            return launchSystemWebFilePickerFallback(context, null, filePathCallback, fileChooserParams)
        }

        // Cancel any earlier open in-app picker cleanly
        cancelPendingInAppFileCallback(managedWindow)
        val host = managedWindow.contentHost
        host.findViewWithTag<View>("floating_web_file_picker")?.let { host.removeView(it) }
        activeInAppFileCallbacks[managedWindow] = filePathCallback

        val accent = managedWindow.accentColor
        var settled = false
        fun finishWith(uris: Array<Uri>?) {
            if (settled) return
            settled = true
            activeInAppFileCallbacks.remove(managedWindow)
            host.findViewWithTag<View>("floating_web_file_picker")?.let { host.removeView(it) }
            filePathCallback.onReceiveValue(uris)
            if (!uris.isNullOrEmpty()) {
                scheduleAutoSendForManagedWindow(managedWindow)
            }
        }

        val overlay = LinearLayout(context).apply {
            tag = "floating_web_file_picker"
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(context, 8f), dp(context, 8f), dp(context, 8f), dp(context, 8f))
            setBackgroundColor(Color.parseColor("#F50B1220"))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, 6f)
            }
        }
        header.addView(TextView(context).apply {
            text = "Pick File Silently"
            textSize = 13f
            setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val btnSystemPicker = TextView(context).apply {
            tag = "fw_picker_browse_system"
            text = "📁 Browse System Files"
            textSize = 11f
            setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            setTextColor(Color.BLACK)
            setPadding(dp(context, 8f), dp(context, 5f), dp(context, 8f), dp(context, 5f))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 8f).toFloat()
                setColor(accent)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(context, 6f)
            }
            setOnClickListener {
                if (settled) return@setOnClickListener
                settled = true
                activeInAppFileCallbacks.remove(managedWindow)
                host.removeView(overlay)
                if (!launchSystemWebFilePickerFallback(context, managedWindow, filePathCallback, fileChooserParams)) {
                    filePathCallback.onReceiveValue(null)
                }
            }
        }
        val btnClosePicker = TextView(context).apply {
            tag = "fw_picker_close"
            text = "✕"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(dp(context, 8f), dp(context, 4f), dp(context, 8f), dp(context, 4f))
            setOnClickListener { finishWith(null) }
        }
        header.addView(btnSystemPicker)
        header.addView(btnClosePicker)

        val acceptJoined = fileChooserParams?.acceptTypes?.joinToString(",")?.lowercase(Locale.ROOT).orEmpty()
        var currentFilter = when {
            acceptJoined.contains("image") && !acceptJoined.contains("video") ->
                FloatingGalleryMusicHelper.GalleryFilter.PHOTOS
            acceptJoined.contains("video") && !acceptJoined.contains("image") ->
                FloatingGalleryMusicHelper.GalleryFilter.VIDEOS
            acceptJoined.contains("audio") -> FloatingGalleryMusicHelper.GalleryFilter.AUDIO
            else -> FloatingGalleryMusicHelper.GalleryFilter.ALL
        }

        val filterStrip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(context, 6f)
            }
        }

        val pickerScope = CoroutineScope(Dispatchers.Main + Job())
        val rvGrid = RecyclerView(context).apply {
            tag = "fw_picker_grid"
            layoutManager = GridLayoutManager(context, 3)
            setHasFixedSize(true)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val tvPickerEmpty = TextView(context).apply {
            tag = "fw_picker_empty"
            text = "No matching photos or videos found. Tap 'Browse System Files' above to pick any file."
            textSize = 11.5f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            setPadding(dp(context, 12f), dp(context, 20f), dp(context, 12f), dp(context, 20f))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        val gridHost = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            addView(rvGrid)
            addView(tvPickerEmpty)
        }

        var loadedFiles: List<FloatingGalleryMusicHelper.GalleryMediaItem> =
            (FloatingGalleryMusicHelper.cachedGalleryMedia ?: FloatingGalleryMusicHelper.cachedAllFiles).orEmpty()

        class PickerThumbViewHolder(
            val cell: FrameLayout,
            val thumb: ImageView,
            val badge: TextView,
            var boundUri: Uri? = null,
            var loadJob: Job? = null
        ) : RecyclerView.ViewHolder(cell)

        val gridAdapter = object : RecyclerView.Adapter<PickerThumbViewHolder>() {
            private var items: List<FloatingGalleryMusicHelper.GalleryMediaItem> = emptyList()

            fun submitList(newItems: List<FloatingGalleryMusicHelper.GalleryMediaItem>) {
                items = newItems
                notifyDataSetChanged()
            }

            override fun getItemCount(): Int = items.size

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PickerThumbViewHolder {
                val availW = parent.width.takeIf { it > 0 } ?: dp(context, 280f)
                val side = ((availW - dp(context, 12f)) / 3).coerceAtLeast(dp(context, 72f))
                val cell = FrameLayout(context).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(context, 6f).toFloat()
                        setColor(Color.parseColor("#1E293B"))
                    }
                    clipToOutline = true
                    layoutParams = RecyclerView.LayoutParams(side, side).apply {
                        setMargins(dp(context, 2f), dp(context, 2f), dp(context, 2f), dp(context, 2f))
                    }
                }
                val thumb = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                }
                val badge = TextView(context).apply {
                    textSize = 10f
                    setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    setPadding(dp(context, 5f), dp(context, 2f), dp(context, 5f), dp(context, 2f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(context, 6f).toFloat()
                        setColor(Color.argb(175, 2, 6, 23))
                    }
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM or Gravity.START
                    ).apply {
                        marginStart = dp(context, 4f)
                        bottomMargin = dp(context, 4f)
                    }
                }
                cell.addView(thumb)
                cell.addView(badge)
                return PickerThumbViewHolder(cell, thumb, badge)
            }

            override fun onBindViewHolder(holder: PickerThumbViewHolder, position: Int) {
                val item = items[position]
                holder.cell.tag = "fw_picker_item_$position"
                holder.cell.contentDescription = item.displayName
                holder.boundUri = item.uri
                holder.loadJob?.cancel()
                holder.thumb.setImageDrawable(null)

                if (item.isVideo) {
                    holder.badge.visibility = View.VISIBLE
                    val dur = if (item.durationMs > 0L) {
                        " ${FloatingMediaFilesHelper.formatDurationMs(item.durationMs)}"
                    } else {
                        ""
                    }
                    holder.badge.text = "▶$dur"
                } else if (item.fileType == FloatingGalleryMusicHelper.GalleryFileType.AUDIO) {
                    holder.badge.visibility = View.VISIBLE
                    holder.badge.text = "🎵 ${item.displayName.take(10)}"
                } else {
                    holder.badge.visibility = View.GONE
                }

                if (item.fileType == FloatingGalleryMusicHelper.GalleryFileType.IMAGE ||
                    item.fileType == FloatingGalleryMusicHelper.GalleryFileType.VIDEO
                ) {
                    holder.loadJob = pickerScope.launch {
                        val bmp = withContext(Dispatchers.IO) {
                            FloatingGalleryMusicHelper.loadThumbnailBitmap(context, item, 300)
                        }
                        if (!settled && holder.boundUri == item.uri && bmp != null && !bmp.isRecycled) {
                            holder.thumb.setImageBitmap(bmp)
                        }
                    }
                }

                holder.cell.setOnClickListener {
                    val resolved = resolvePickedMediaUriForWeb(context, item)
                    finishWith(arrayOf(resolved))
                }
            }
        }
        rvGrid.adapter = gridAdapter

        fun renderPickerRows() {
            val filtered = loadedFiles.filter { item ->
                when (currentFilter) {
                    FloatingGalleryMusicHelper.GalleryFilter.ALL ->
                        item.fileType == FloatingGalleryMusicHelper.GalleryFileType.IMAGE ||
                            item.fileType == FloatingGalleryMusicHelper.GalleryFileType.VIDEO
                    FloatingGalleryMusicHelper.GalleryFilter.PHOTOS ->
                        item.fileType == FloatingGalleryMusicHelper.GalleryFileType.IMAGE
                    FloatingGalleryMusicHelper.GalleryFilter.VIDEOS ->
                        item.fileType == FloatingGalleryMusicHelper.GalleryFileType.VIDEO
                    FloatingGalleryMusicHelper.GalleryFilter.AUDIO ->
                        item.fileType == FloatingGalleryMusicHelper.GalleryFileType.AUDIO
                    else -> true
                }
            }.sortedByDescending { it.dateAddedSec }

            gridAdapter.submitList(filtered)
            if (filtered.isEmpty()) {
                rvGrid.visibility = View.GONE
                tvPickerEmpty.visibility = View.VISIBLE
            } else {
                tvPickerEmpty.visibility = View.GONE
                rvGrid.visibility = View.VISIBLE
            }
        }

        val filterDefs = listOf(
            FloatingGalleryMusicHelper.GalleryFilter.ALL to "All",
            FloatingGalleryMusicHelper.GalleryFilter.PHOTOS to "Photos",
            FloatingGalleryMusicHelper.GalleryFilter.VIDEOS to "Videos",
            FloatingGalleryMusicHelper.GalleryFilter.AUDIO to "Audio"
        )
        fun renderFilterChips() {
            filterStrip.removeAllViews()
            filterDefs.forEach { (f, title) ->
                val selected = currentFilter == f
                filterStrip.addView(TextView(context).apply {
                    tag = "fw_picker_filter_${title.lowercase(Locale.ROOT)}"
                    text = title
                    textSize = 11f
                    setTextColor(if (selected) Color.BLACK else Color.WHITE)
                    setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    setPadding(dp(context, 10f), dp(context, 5f), dp(context, 10f), dp(context, 5f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(context, 10f).toFloat()
                        setColor(if (selected) accent else Color.parseColor("#1E293B"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginEnd = dp(context, 6f)
                    }
                    setOnClickListener {
                        currentFilter = f
                        renderFilterChips()
                        renderPickerRows()
                    }
                })
            }
        }

        renderFilterChips()
        renderPickerRows()

        overlay.addView(header)
        overlay.addView(filterStrip)
        overlay.addView(gridHost)
        host.addView(overlay)

        pickerScope.launch {
            val fresh = withContext(Dispatchers.IO) {
                if (currentFilter == FloatingGalleryMusicHelper.GalleryFilter.AUDIO) {
                    FloatingGalleryMusicHelper.queryAllFiles(context)
                } else {
                    FloatingGalleryMusicHelper.queryPhotosAndVideos(
                        context,
                        FloatingGalleryMusicHelper.GalleryFilter.ALL
                    )
                }
            }
            if (!settled && overlay.isAttachedToWindow) {
                loadedFiles = fresh
                renderPickerRows()
            }
        }
        return true
    }

    /**
     * Opens the clean, clutter-free Floating Browser with Hamburger (☰) Menu drawer:
     * Back, Forward, Reload, + New Tab, ★ Bookmark, 📑 Bookmarks, 🕒 History, ⬇ Downloads,
     * 📋 Copy / Paste, Desktop/Mobile View toggle, and Window Opacity slider.
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun openFloatingBrowser(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int,
        initialUrl: String = "https://www.google.com",
        navigateIfOpen: Boolean = false,
        preloadImageUri: Uri? = null,
        preloadImageBase64: String? = null,
        preloadPromptText: String? = null,
        prewarmedWebView: WebView? = null,
        retainCachedWebView: Boolean = false,
        skipInitialReload: Boolean = false,
        configureForMetaAi: Boolean = false,
        stackNewInstance: Boolean = false,
        initialHtml: String? = null,
        initialHtmlBaseUrl: String? = null,
        autoSelectLensTranslate: Boolean = false
    ): FloatingWindowManager.ManagedWindow? {
        if (preloadImageUri != null) {
            pendingBrowserUploadImageUri = preloadImageUri
        }
        if (preloadImageBase64 != null) {
            pendingBrowserUploadImageBase64 = preloadImageBase64
            pendingBrowserUploadPromptText = preloadPromptText
        }
        val targetWindowId = if (stackNewInstance) {
            manager.allocateStackedWindowId("floating_browser")
        } else {
            "floating_browser"
        }
        val alreadyOpen = !stackNewInstance && manager.hasWindow(targetWindowId)
        val managedWin = manager.openOrFocusWindow(
            windowId = targetWindowId,
            title = context.getString(R.string.floating_window_title_browser),
            accentColor = accentColor,
            iconRes = R.drawable.ic_radial_chrome,
            requiresTextInput = true
        ) { managed ->
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.WHITE)
                setLayerType(View.LAYER_TYPE_NONE, null)
                setPadding(0, 0, 0, 0)
            }

            val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            var isDesktopMode = false
            var isAdBlockEnabled = prefs.getBoolean(PREF_BROWSER_ADBLOCK, true)
            var isProxyModeEnabled = prefs.getBoolean(PREF_BROWSER_PROXY, false)
            var isIncognitoMode = isBrowserIncognitoEnabled(context)
            var allowProgressBar = !skipInitialReload
            var shouldAutoSelectLensTranslate = autoSelectLensTranslate

            val progressBar = android.widget.ProgressBar(
                context,
                null,
                android.R.attr.progressBarStyleHorizontal
            ).apply {
                tag = "fw_browser_progress"
                max = 100
                progress = 0
                visibility = View.GONE
                progressDrawable?.setColorFilter(accentColor, PorterDuff.Mode.SRC_IN)
                indeterminateDrawable?.setColorFilter(accentColor, PorterDuff.Mode.SRC_IN)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(context, 3f).coerceAtLeast(3)
                ).apply {
                    bottomMargin = dp(context, 2f)
                }
            }

            val updateLoadingProgress: (Int) -> Unit = { pct ->
                if (allowProgressBar && pct in 1..99) {
                    progressBar.visibility = View.VISIBLE
                    progressBar.progress = pct
                } else {
                    progressBar.visibility = View.GONE
                }
            }

            val webHost = FrameLayout(context).apply {
                setBackgroundColor(Color.WHITE)
                setLayerType(View.LAYER_TYPE_NONE, null)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }
            val tabsStrip = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tabsScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                visibility = View.GONE // Hidden when only 1 tab so main view remains 100% spacious
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(context, 4f)
                }
                addView(tabsStrip)
            }

            val etUrl = EditText(context).apply {
                tag = "fw_browser_url_input"
                hint = "Search Google or enter URL"
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#64748B"))
                textSize = 12f
                isSingleLine = true
                isFocusable = true
                isFocusableInTouchMode = true
                isLongClickable = true
                imeOptions = EditorInfo.IME_ACTION_GO
                setPadding(dp(context, 10f), dp(context, 6f), dp(context, 10f), dp(context, 6f))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(context, 10f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
                layoutParams = LinearLayout.LayoutParams(0, dp(context, 34f), 1f).apply {
                    marginEnd = dp(context, 4f)
                }
            }

            val btnPasteQuick = TextView(context).apply {
                tag = "fw_browser_paste_img_btn"
                text = "📋"
                contentDescription = "Paste Clipboard Image or Text"
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(accentColor)
                minWidth = dp(context, 34f)
                minHeight = dp(context, 34f)
                setPadding(dp(context, 7f), 0, dp(context, 7f), 0)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(context, 10f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(context, 34f)
                ).apply {
                    marginEnd = dp(context, 4f)
                }
            }

            val btnGo = TextView(context).apply {
                tag = "fw_browser_go"
                text = "Go"
                textSize = 12f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(Color.BLACK)
                minWidth = dp(context, 36f)
                minHeight = dp(context, 34f)
                setPadding(dp(context, 10f), 0, dp(context, 10f), 0)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(context, 10f).toFloat()
                    setColor(accentColor)
                }
            }

            val urlBar = LinearLayout(context).apply {
                tag = "fw_browser_url_bar"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(context, 4f)
                }
                addView(etUrl)
                addView(btnPasteQuick)
                addView(btnGo)
            }

            data class BrowserTab(var title: String, var webView: WebView, var lastUrl: String = "")
            val tabs = ArrayList<BrowserTab>()
            val retainedWebViews = HashSet<WebView>()
            var activeTabIdx = 0

            // Stack container so drawer overlays (like 70%-width History) float cleanly over the visible web page
            val contentStack = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }

            // Full-width container with transparent right 30% area for the History drawer
            val historyDrawerOverlay = FrameLayout(context).apply {
                tag = "fw_browser_history_overlay"
                visibility = View.GONE
                setBackgroundColor(Color.TRANSPARENT)
                isClickable = true
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                setOnClickListener {
                    visibility = View.GONE
                }
            }

            // Reusable full-height overlay panel for Bookmarks, History (70% left drawer), or Downloads
            fun buildOverlaySheet(
                sheetTag: String,
                titleText: String,
                isLeftDrawer: Boolean = false
            ): Pair<LinearLayout, LinearLayout> {
                val listCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }
                val scroll = ScrollView(context).apply {
                    isFillViewport = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        0,
                        1f
                    )
                    addView(listCol)
                }
                val sheetHeader = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 0, 0, dp(context, 6f))
                }
                sheetHeader.addView(TextView(context).apply {
                    text = titleText
                    textSize = 13f
                    setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    setTextColor(accentColor)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                val sheet = LinearLayout(context).apply {
                    tag = sheetTag
                    orientation = LinearLayout.VERTICAL
                    visibility = if (isLeftDrawer) View.VISIBLE else View.GONE
                    isClickable = true
                    isFocusable = true
                    setPadding(dp(context, 10f), dp(context, 8f), dp(context, 10f), dp(context, 8f))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        val r = dp(context, 10f).toFloat()
                        if (isLeftDrawer) {
                            cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
                        } else {
                            cornerRadius = r
                        }
                        setColor(Color.parseColor("#0F172A"))
                        setStroke(1, accentColor)
                    }
                    layoutParams = if (isLeftDrawer) {
                        val initialWidth = if (contentStack.width > 0) {
                            (contentStack.width * 0.70f).toInt()
                        } else {
                            (context.resources.displayMetrics.widthPixels * 0.60f).toInt()
                        }
                        FrameLayout.LayoutParams(
                            initialWidth,
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            Gravity.START or Gravity.TOP
                        )
                    } else {
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                    }
                }
                sheetHeader.addView(TextView(context).apply {
                    text = "✕"
                    textSize = 14f
                    setTextColor(Color.parseColor("#94A3B8"))
                    setPadding(dp(context, 10f), dp(context, 4f), dp(context, 6f), dp(context, 4f))
                    setOnClickListener {
                        if (isLeftDrawer) {
                            historyDrawerOverlay.visibility = View.GONE
                        } else {
                            sheet.visibility = View.GONE
                        }
                        webHost.visibility = View.VISIBLE
                    }
                })
                sheet.addView(sheetHeader)
                sheet.addView(scroll)
                return sheet to listCol
            }

            val (bookmarksSheet, bookmarksListContainer) = buildOverlaySheet("fw_browser_bookmarks_sheet", "★ Bookmarks")
            val (historySheet, historyListContainer) = buildOverlaySheet("fw_browser_history_sheet", "🕒 History", isLeftDrawer = true)
            val (downloadsSheet, downloadsListContainer) = buildOverlaySheet("fw_browser_downloads_sheet", "⬇ Downloads")
            historyDrawerOverlay.addView(historySheet)

            fun updateHistoryDrawerWidth() {
                val hostW = contentStack.width
                if (hostW > 0) {
                    val targetW = (hostW * 0.70f).toInt().coerceAtLeast(1)
                    val lp = historySheet.layoutParams as? FrameLayout.LayoutParams
                    if (lp != null && lp.width != targetW) {
                        lp.width = targetW
                        historySheet.layoutParams = lp
                    }
                }
            }
            contentStack.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                if ((right - left) != (oldRight - oldLeft)) {
                    updateHistoryDrawerWidth()
                }
            }

            fun hideAllSheets() {
                bookmarksSheet.visibility = View.GONE
                historyDrawerOverlay.visibility = View.GONE
                downloadsSheet.visibility = View.GONE
                webHost.visibility = View.VISIBLE
            }

            fun activeCurrentUrl(): String {
                val activeTab = tabs.getOrNull(activeTabIdx)
                val wvUrl = activeTab?.webView?.url?.takeIf { it.isNotBlank() }
                val rememberedUrl = activeTab?.lastUrl?.takeIf { it.isNotBlank() }
                val fieldUrl = etUrl.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
                return wvUrl ?: rememberedUrl ?: fieldUrl ?: ""
            }

            lateinit var refreshMenuItems: () -> Unit

            fun loadUrlInActiveTab(rawUrl: String, showProgress: Boolean = true) {
                shouldAutoSelectLensTranslate = false
                val normalized = normalizeBrowserInput(rawUrl)
                val isMetaDest = normalized.contains("meta.ai", ignoreCase = true) ||
                    normalized.contains("meta.com", ignoreCase = true)
                val dest = if (isProxyModeEnabled) wrapUrlWithWebProxy(normalized) else normalized
                val activeTab = tabs.getOrNull(activeTabIdx) ?: return
                if (isMetaDest) {
                    configureMetaAiWebViewSettings(activeTab.webView)
                }
                allowProgressBar = showProgress
                if (showProgress) {
                    updateLoadingProgress(15)
                } else {
                    progressBar.visibility = View.GONE
                }
                activeTab.lastUrl = normalized
                etUrl.setText(normalized)
                activeTab.webView.loadUrl(dest)
                addBrowserHistory(context, activeTab.title, normalized)
                refreshMenuItems()
            }

            fun loadHtmlInActiveTab(
                baseUrl: String,
                html: String,
                displayUrl: String = baseUrl,
                showProgress: Boolean = true,
                autoSelectTranslate: Boolean = false
            ) {
                shouldAutoSelectLensTranslate = autoSelectTranslate
                val activeTab = tabs.getOrNull(activeTabIdx) ?: return
                allowProgressBar = showProgress
                if (showProgress) {
                    updateLoadingProgress(15)
                } else {
                    progressBar.visibility = View.GONE
                }
                activeTab.lastUrl = displayUrl
                etUrl.setText(displayUrl)
                activeTab.webView.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null)
                addBrowserHistory(context, activeTab.title, displayUrl)
                refreshMenuItems()
            }

            fun handleLensTranslateAutoSelect(webView: WebView, finishedUrl: String?) {
                if (!shouldAutoSelectLensTranslate) return
                val cleanUrl = finishedUrl?.trim().orEmpty()
                if (cleanUrl.isEmpty() || cleanUrl == "about:blank" || cleanUrl == "https://lens.google.com/") {
                    return
                }
                if (cleanUrl.contains("lens.google.com", ignoreCase = true) ||
                    cleanUrl.contains("google.com/search", ignoreCase = true)
                ) {
                    shouldAutoSelectLensTranslate = false
                    webView.evaluateJavascript(LENS_AUTO_TRANSLATE_TAB_JS, null)
                }
            }

            fun renderBookmarksSheet() {
                bookmarksListContainer.removeAllViews()
                val items = getBrowserBookmarks(context)
                if (items.isEmpty()) {
                    bookmarksListContainer.addView(TextView(context).apply {
                        tag = "fw_browser_bookmarks_empty"
                        text = context.getString(R.string.bookmarks_empty)
                        textSize = 11.5f
                        setTextColor(Color.parseColor("#94A3B8"))
                        setPadding(dp(context, 6f), dp(context, 8f), dp(context, 6f), dp(context, 8f))
                    })
                    return
                }
                items.forEachIndexed { idx, entry ->
                    val row = LinearLayout(context).apply {
                        tag = "fw_browser_bookmark_row_$idx"
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(context, 6f), dp(context, 6f), dp(context, 4f), dp(context, 6f))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(context, 8f).toFloat()
                            setColor(Color.parseColor("#1E293B"))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = dp(context, 4f)
                        }
                        setOnClickListener {
                            loadUrlInActiveTab(entry.url)
                            bookmarksSheet.visibility = View.GONE
                            webHost.visibility = View.VISIBLE
                        }
                    }
                    val textCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    textCol.addView(TextView(context).apply {
                        text = entry.title
                        textSize = 11.5f
                        setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    textCol.addView(TextView(context).apply {
                        text = entry.url
                        textSize = 10f
                        setTextColor(Color.parseColor("#94A3B8"))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    val btnDel = TextView(context).apply {
                        tag = "fw_browser_bookmark_delete_$idx"
                        text = "✕"
                        textSize = 12f
                        gravity = Gravity.CENTER
                        setTextColor(Color.parseColor("#EF4444"))
                        minWidth = dp(context, 32f)
                        minHeight = dp(context, 32f)
                        contentDescription = "Delete bookmark ${entry.title}"
                        setOnClickListener {
                            removeBrowserBookmark(context, entry.url)
                            refreshMenuItems()
                            renderBookmarksSheet()
                        }
                    }
                    row.addView(textCol)
                    row.addView(btnDel)
                    bookmarksListContainer.addView(row)
                }
            }

            fun renderHistorySheet() {
                historyListContainer.removeAllViews()
                val items = getBrowserHistory(context)
                if (items.isEmpty()) {
                    historyListContainer.addView(TextView(context).apply {
                        tag = "fw_browser_history_empty"
                        text = "No browsing history yet."
                        textSize = 11.5f
                        setTextColor(Color.parseColor("#94A3B8"))
                        setPadding(dp(context, 6f), dp(context, 8f), dp(context, 6f), dp(context, 8f))
                    })
                    return
                }
                items.forEachIndexed { idx, entry ->
                    val row = LinearLayout(context).apply {
                        tag = "fw_browser_history_row_$idx"
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(context, 8f), dp(context, 6f), dp(context, 8f), dp(context, 6f))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(context, 8f).toFloat()
                            setColor(Color.parseColor("#1E293B"))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = dp(context, 4f)
                        }
                        setOnClickListener {
                            loadUrlInActiveTab(entry.url)
                            historyDrawerOverlay.visibility = View.GONE
                            webHost.visibility = View.VISIBLE
                        }
                    }
                    row.addView(TextView(context).apply {
                        text = entry.title
                        textSize = 11.5f
                        setTextColor(Color.WHITE)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    row.addView(TextView(context).apply {
                        text = entry.url
                        textSize = 10f
                        setTextColor(Color.parseColor("#94A3B8"))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    historyListContainer.addView(row)
                }
            }

            fun renderDownloadsSheet() {
                downloadsListContainer.removeAllViews()
                val items = getBrowserDownloads(context)
                if (items.isEmpty()) {
                    downloadsListContainer.addView(TextView(context).apply {
                        tag = "fw_browser_downloads_empty"
                        text = "No downloads recorded yet."
                        textSize = 11.5f
                        setTextColor(Color.parseColor("#94A3B8"))
                        setPadding(dp(context, 6f), dp(context, 8f), dp(context, 6f), dp(context, 8f))
                    })
                    return
                }
                items.forEachIndexed { idx, entry ->
                    val row = LinearLayout(context).apply {
                        tag = "fw_browser_download_row_$idx"
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(context, 8f), dp(context, 6f), dp(context, 8f), dp(context, 6f))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(context, 8f).toFloat()
                            setColor(Color.parseColor("#1E293B"))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = dp(context, 4f)
                        }
                    }
                    row.addView(TextView(context).apply {
                        text = "⬇ ${entry.fileName}"
                        textSize = 11.5f
                        setTextColor(Color.WHITE)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    row.addView(TextView(context).apply {
                        text = entry.url
                        textSize = 10f
                        setTextColor(Color.parseColor("#94A3B8"))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    downloadsListContainer.addView(row)
                }
            }

            lateinit var renderTabsStrip: () -> Unit

            fun openNewBrowserTab(url: String = "https://www.google.com") {
                val newIdx = tabs.size
                val wv = createBrowserWebView(
                    context = context,
                    managedWindow = managed,
                    etUrl = etUrl,
                    desktopMode = isDesktopMode,
                    isAdBlockEnabled = { isAdBlockEnabled },
                    onTitleChanged = { title ->
                        if (newIdx < tabs.size) {
                            tabs[newIdx].title = title.ifBlank { "Tab ${newIdx + 1}" }
                            renderTabsStrip()
                        }
                    },
                    onUrlFinished = { finishedUrl ->
                        if (newIdx < tabs.size) {
                            tabs[newIdx].lastUrl = finishedUrl
                            addBrowserHistory(context, tabs[newIdx].title, finishedUrl)
                        }
                        if (newIdx == activeTabIdx) refreshMenuItems()
                    },
                    onProgressChanged = { pct ->
                        if (newIdx == activeTabIdx) updateLoadingProgress(pct)
                    }
                )
                applyIncognitoWebSettings(context, wv, isBrowserIncognitoEnabled(context))
                tabs.add(BrowserTab("Tab ${newIdx + 1}", wv, url))
                webHost.addView(
                    wv,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
                activeTabIdx = newIdx
                tabs.forEachIndexed { j, t ->
                    t.webView.visibility = if (j == activeTabIdx) View.VISIBLE else View.GONE
                }
                val dest = if (isProxyModeEnabled) wrapUrlWithWebProxy(url) else url
                wv.loadUrl(dest)
                etUrl.setText(url)
                tabsScroll.visibility = if (tabs.size > 1) View.VISIBLE else View.GONE
                renderTabsStrip()
                refreshMenuItems()
            }

            renderTabsStrip = {
                tabsScroll.visibility = if (tabs.size > 1) View.VISIBLE else View.GONE
                tabsStrip.removeAllViews()
                tabs.forEachIndexed { idx, tab ->
                    val pill = TextView(context).apply {
                        tag = "fw_browser_tab_$idx"
                        text = tab.title.take(12)
                        textSize = 10.5f
                        maxLines = 1
                        setPadding(dp(context, 8f), dp(context, 4f), dp(context, 8f), dp(context, 4f))
                        setTextColor(if (idx == activeTabIdx) Color.BLACK else Color.WHITE)
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = dp(context, 10f).toFloat()
                            setColor(if (idx == activeTabIdx) accentColor else Color.parseColor("#1E293B"))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            marginEnd = dp(context, 4f)
                        }
                        setOnClickListener {
                            activeTabIdx = idx
                            tabs.forEachIndexed { j, t ->
                                t.webView.visibility = if (j == activeTabIdx) View.VISIBLE else View.GONE
                            }
                            etUrl.setText(tabs[activeTabIdx].webView.url ?: tabs[activeTabIdx].lastUrl)
                            refreshMenuItems()
                            renderTabsStrip()
                        }
                    }
                    tabsStrip.addView(pill)
                }
                val btnNewTabPill = TextView(context).apply {
                    tag = "fw_browser_new_tab_pill"
                    text = "+ Tab"
                    textSize = 10.5f
                    setTextColor(accentColor)
                    setPadding(dp(context, 8f), dp(context, 4f), dp(context, 8f), dp(context, 4f))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(context, 10f).toFloat()
                        setColor(Color.parseColor("#1E293B"))
                        setStroke(1, accentColor)
                    }
                    setOnClickListener { openNewBrowserTab() }
                }
                tabsStrip.addView(btnNewTabPill)
            }

            var browserMenuInitialized = false
            refreshMenuItems = {
                isIncognitoMode = isBrowserIncognitoEnabled(context)
                val isBookmarkedNow = isBookmarked(context, activeCurrentUrl())
                val starLabel = if (isBookmarkedNow) "★ Bookmarked" else "☆ Bookmark Page"
                val starColor = if (isBookmarkedNow) Color.parseColor("#FBBF24") else Color.parseColor("#F8FAFC")
                val modeLabel = if (isDesktopMode) "📱 Mobile View" else "🖥 Desktop View"
                val adLabel = if (isAdBlockEnabled) "🛡 Ad-Block: ON" else "🛡 Ad-Block: OFF"
                val adColor = if (isAdBlockEnabled) Color.parseColor("#34D399") else Color.parseColor("#94A3B8")
                val proxyLabel = if (isProxyModeEnabled) "🌐 Web Proxy: ON" else "🌐 Web Proxy: OFF"
                val proxyColor = if (isProxyModeEnabled) Color.parseColor("#38BDF8") else Color.parseColor("#94A3B8")
                val incognitoLabel = if (isIncognitoMode) "🕵 Incognito: ON" else "🕵 Incognito: OFF"
                val incognitoColor = if (isIncognitoMode) Color.parseColor("#C084FC") else Color.parseColor("#94A3B8")
                val urlBarLabel = if (urlBar.visibility == View.VISIBLE) "🌐 Hide URL Bar" else "🌐 Show URL Bar"
                if (browserMenuInitialized) {
                    managed.updateMenuItemLabel("fw_browser_url_bar_toggle", urlBarLabel, accentColor)
                    managed.updateMenuItemLabel("fw_browser_bookmark_star", starLabel, starColor)
                    managed.updateMenuItemLabel("fw_browser_mode_toggle", modeLabel, accentColor)
                    managed.updateMenuItemLabel("fw_browser_adblock_toggle", adLabel, adColor)
                    managed.updateMenuItemLabel("fw_browser_proxy_toggle", proxyLabel, proxyColor)
                    managed.updateMenuItemLabel("fw_browser_incognito_toggle", incognitoLabel, incognitoColor)
                } else {
                    browserMenuInitialized = true
                    managed.setMenuItems(
                        listOf(
                            FloatingWindowManager.WindowMenuItem(
                                id = "url_bar_toggle",
                                label = urlBarLabel,
                                tag = "fw_browser_url_bar_toggle",
                                textColor = accentColor
                            ) {
                                urlBar.visibility = if (urlBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                                if (urlBar.visibility == View.VISIBLE) {
                                    manager.ensureInputFocusFlags(managed)
                                    etUrl.requestFocus()
                                }
                                refreshMenuItems()
                            },
                            FloatingWindowManager.WindowMenuItem("back", "← Go back", "fw_browser_back") {
                                val wv = tabs.getOrNull(activeTabIdx)?.webView
                                if (wv?.canGoBack() == true) wv.goBack()
                            },
                            FloatingWindowManager.WindowMenuItem("forward", "→ Go forward", "fw_browser_forward") {
                                val wv = tabs.getOrNull(activeTabIdx)?.webView
                                if (wv?.canGoForward() == true) wv.goForward()
                            },
                            FloatingWindowManager.WindowMenuItem("reload", "↻ Reload", "fw_browser_reload") {
                                tabs.getOrNull(activeTabIdx)?.webView?.reload()
                            },
                            FloatingWindowManager.WindowMenuItem("new_tab", "+ New tab", "fw_browser_new_tab") {
                                openNewBrowserTab()
                            },
                            FloatingWindowManager.WindowMenuItem(
                                id = "bookmark_star",
                                label = starLabel,
                                tag = "fw_browser_bookmark_star",
                                closeOnTap = false,
                                textColor = starColor
                            ) {
                                val activeTab = tabs.getOrNull(activeTabIdx)
                                val url = activeCurrentUrl()
                                if (url.isNotBlank()) {
                                    val pageTitle = activeTab?.webView?.title?.takeIf { it.isNotBlank() }
                                        ?: activeTab?.title?.takeIf { it.isNotBlank() }
                                        ?: url
                                    val added = toggleBrowserBookmark(context, pageTitle, url)
                                    refreshMenuItems()
                                    if (bookmarksSheet.visibility == View.VISIBLE) renderBookmarksSheet()
                                    val msgRes = if (added) R.string.bookmark_added else R.string.bookmark_removed
                                    Toast.makeText(context, context.getString(msgRes), Toast.LENGTH_SHORT).show()
                                }
                            },
                            FloatingWindowManager.WindowMenuItem("bookmarks", "★ Bookmarks", "fw_browser_bookmarks_list") {
                                if (bookmarksSheet.visibility == View.VISIBLE) {
                                    bookmarksSheet.visibility = View.GONE
                                    webHost.visibility = View.VISIBLE
                                } else {
                                    hideAllSheets()
                                    renderBookmarksSheet()
                                    webHost.visibility = View.VISIBLE
                                    bookmarksSheet.visibility = View.VISIBLE
                                }
                            },
                            FloatingWindowManager.WindowMenuItem("history", "🕒 History", "fw_browser_history_btn") {
                                if (historyDrawerOverlay.visibility == View.VISIBLE) {
                                    historyDrawerOverlay.visibility = View.GONE
                                    webHost.visibility = View.VISIBLE
                                } else {
                                    hideAllSheets()
                                    renderHistorySheet()
                                    updateHistoryDrawerWidth()
                                    webHost.visibility = View.VISIBLE
                                    historyDrawerOverlay.visibility = View.VISIBLE
                                }
                            },
                            FloatingWindowManager.WindowMenuItem("downloads", "⬇ Downloads", "fw_browser_downloads_btn") {
                                if (downloadsSheet.visibility == View.VISIBLE) {
                                    downloadsSheet.visibility = View.GONE
                                    webHost.visibility = View.VISIBLE
                                } else {
                                    hideAllSheets()
                                    renderDownloadsSheet()
                                    webHost.visibility = View.VISIBLE
                                    downloadsSheet.visibility = View.VISIBLE
                                }
                            },
                            FloatingWindowManager.WindowMenuItem("copy_url", "📋 Copy URL", "fw_browser_copy_url") {
                                val url = activeCurrentUrl()
                                if (url.isNotBlank()) {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("URL", url))
                                    Toast.makeText(context, "URL copied", Toast.LENGTH_SHORT).show()
                                }
                            },
                            FloatingWindowManager.WindowMenuItem("paste_go", "📋 Paste & Go", "fw_browser_paste_go") {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val imgB64 = readClipboardImageBase64(context)
                                if (!imgB64.isNullOrEmpty()) {
                                    if (!shouldThrottlePasteAction()) {
                                        tabs.getOrNull(activeTabIdx)?.webView?.evaluateJavascript(
                                            getBase64ClipboardPasteScript(imgB64),
                                            null
                                        )
                                        Toast.makeText(context, "Pasted clipboard image", Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    val clipText = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
                                    if (clipText.isNotEmpty()) {
                                        loadUrlInActiveTab(clipText)
                                    } else {
                                        Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            FloatingWindowManager.WindowMenuItem("paste_image", "🖼 Paste Clipboard Image", "fw_browser_paste_image") {
                                val imgB64 = readClipboardImageBase64(context)
                                if (!imgB64.isNullOrEmpty()) {
                                    if (!shouldThrottlePasteAction()) {
                                        tabs.getOrNull(activeTabIdx)?.webView?.evaluateJavascript(
                                            getBase64ClipboardPasteScript(imgB64),
                                            null
                                        )
                                        Toast.makeText(context, "Image pasted into page", Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    Toast.makeText(context, "No image in clipboard", Toast.LENGTH_SHORT).show()
                                }
                            },
                            FloatingWindowManager.WindowMenuItem(
                                id = "desktop_mode",
                                label = modeLabel,
                                tag = "fw_browser_mode_toggle",
                                textColor = accentColor
                            ) {
                                isDesktopMode = !isDesktopMode
                                tabs.forEach { tab ->
                                    tab.webView.settings.userAgentString = if (isDesktopMode) DESKTOP_USER_AGENT else MOBILE_USER_AGENT
                                }
                                tabs.getOrNull(activeTabIdx)?.webView?.reload()
                                refreshMenuItems()
                            },
                            FloatingWindowManager.WindowMenuItem(
                                id = "adblock_toggle",
                                label = adLabel,
                                tag = "fw_browser_adblock_toggle",
                                closeOnTap = false,
                                textColor = adColor
                            ) {
                                isAdBlockEnabled = !isAdBlockEnabled
                                prefs.edit().putBoolean(PREF_BROWSER_ADBLOCK, isAdBlockEnabled).apply()
                                tabs.getOrNull(activeTabIdx)?.webView?.reload()
                                refreshMenuItems()
                            },
                            FloatingWindowManager.WindowMenuItem(
                                id = "proxy_toggle",
                                label = proxyLabel,
                                tag = "fw_browser_proxy_toggle",
                                closeOnTap = false,
                                textColor = proxyColor
                            ) {
                                isProxyModeEnabled = !isProxyModeEnabled
                                prefs.edit().putBoolean(PREF_BROWSER_PROXY, isProxyModeEnabled).apply()
                                val currentUrl = activeCurrentUrl().ifBlank { "https://www.google.com" }
                                loadUrlInActiveTab(currentUrl)
                                refreshMenuItems()
                            },
                            FloatingWindowManager.WindowMenuItem(
                                id = "incognito_toggle",
                                label = incognitoLabel,
                                tag = "fw_browser_incognito_toggle",
                                closeOnTap = false,
                                textColor = incognitoColor
                            ) {
                                isIncognitoMode = !isBrowserIncognitoEnabled(context)
                                setBrowserIncognitoEnabled(context, isIncognitoMode)
                                tabs.forEach { tab ->
                                    applyIncognitoWebSettings(context, tab.webView, isIncognitoMode)
                                    if (isIncognitoMode) {
                                        clearIncognitoWebData(tab.webView)
                                    }
                                }
                                refreshMenuItems()
                                Toast.makeText(
                                    context,
                                    if (isIncognitoMode) "Incognito Mode ON" else "Incognito Mode OFF",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        )
                    )
                }
            }

            btnPasteQuick.setOnClickListener {
                val activeWv = tabs.getOrNull(activeTabIdx)?.webView
                val imgB64 = readClipboardImageBase64(context)
                if (!imgB64.isNullOrEmpty() && activeWv != null) {
                    if (!shouldThrottlePasteAction()) {
                        activeWv.evaluateJavascript(getBase64ClipboardPasteScript(imgB64), null)
                        Toast.makeText(context, "Image pasted into page", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clipText = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
                    if (clipText.isNotEmpty()) {
                        etUrl.setText(clipText)
                        etUrl.setSelection(clipText.length)
                    } else {
                        Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            btnGo.setOnClickListener { loadUrlInActiveTab(etUrl.text?.toString().orEmpty()) }
            etUrl.setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_DONE ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                ) {
                    loadUrlInActiveTab(etUrl.text?.toString().orEmpty())
                    true
                } else {
                    false
                }
            }

            // Initial Tab (attach pre-warmed cached WebView instantly or Meta AI WebView)
            val startUrl = normalizeBrowserInput(initialUrl)
            val isMetaAiStart = configureForMetaAi || startUrl.contains("meta.ai", ignoreCase = true)
            val metaPrewarmed = if (isMetaAiStart && prewarmedWebView == null) {
                prewarmedMetaAiWebView?.also { prewarmedMetaAiWebView = null }
            } else {
                null
            }
            val metaWasPrewarmLoaded = metaPrewarmed != null && isMetaAiPrewarmLoaded
            if (metaPrewarmed != null) {
                isMetaAiPrewarmLoaded = false
            }

            val suppliedCached = prewarmedWebView
            val chosenPrewarmed = suppliedCached ?: metaPrewarmed
            if (suppliedCached != null && retainCachedWebView) {
                retainedWebViews.add(suppliedCached)
            }

            val firstWebView = if (chosenPrewarmed != null) {
                (chosenPrewarmed.parent as? ViewGroup)?.removeView(chosenPrewarmed)
                configureBrowserWebViewInstance(
                    context = context,
                    webView = chosenPrewarmed,
                    managedWindow = managed,
                    etUrl = etUrl,
                    desktopMode = isDesktopMode,
                    isMetaAiMode = isMetaAiStart,
                    isAdBlockEnabled = { isAdBlockEnabled },
                    onTitleChanged = { title ->
                        if (tabs.isNotEmpty()) {
                            tabs[0].title = title.ifBlank { if (isMetaAiStart) "Meta AI" else "Google" }
                            renderTabsStrip()
                        }
                    },
                    onUrlFinished = { finishedUrl ->
                        if (tabs.isNotEmpty()) {
                            tabs[0].lastUrl = finishedUrl
                            addBrowserHistory(context, tabs[0].title, finishedUrl)
                        }
                        if (activeTabIdx == 0) refreshMenuItems()
                    },
                    onProgressChanged = { pct ->
                        if (activeTabIdx == 0) updateLoadingProgress(pct)
                    },
                    onPageFinishedExtra = { wv, finishedUrl ->
                        handleLensTranslateAutoSelect(wv, finishedUrl)
                    }
                )
            } else {
                createBrowserWebView(
                    context = context,
                    managedWindow = managed,
                    etUrl = etUrl,
                    desktopMode = isDesktopMode,
                    isMetaAiMode = isMetaAiStart,
                    isAdBlockEnabled = { isAdBlockEnabled },
                    onTitleChanged = { title ->
                        if (tabs.isNotEmpty()) {
                            tabs[0].title = title.ifBlank { if (isMetaAiStart) "Meta AI" else "Google" }
                            renderTabsStrip()
                        }
                    },
                    onUrlFinished = { finishedUrl ->
                        if (tabs.isNotEmpty()) {
                            tabs[0].lastUrl = finishedUrl
                            addBrowserHistory(context, tabs[0].title, finishedUrl)
                        }
                        if (activeTabIdx == 0) refreshMenuItems()
                    },
                    onProgressChanged = { pct ->
                        if (activeTabIdx == 0) updateLoadingProgress(pct)
                    },
                    onPageFinishedExtra = { wv, finishedUrl ->
                        handleLensTranslateAutoSelect(wv, finishedUrl)
                    }
                )
            }
            firstWebView.visibility = View.VISIBLE
            tabs.add(BrowserTab(if (isMetaAiStart) "Meta AI" else "Tab 1", firstWebView, startUrl))
            webHost.addView(
                firstWebView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            val targetStartUrl = if (isProxyModeEnabled) wrapUrlWithWebProxy(startUrl) else startUrl
            val alreadyLoadedCached = suppliedCached != null &&
                !isProxyModeEnabled &&
                !firstWebView.url.isNullOrBlank() &&
                firstWebView.url != "about:blank"
            val alreadyLoadedMetaAi = metaPrewarmed != null &&
                metaWasPrewarmLoaded &&
                !isProxyModeEnabled &&
                (firstWebView.url?.contains("meta.ai", ignoreCase = true) == true ||
                    firstWebView.url?.contains("meta.com", ignoreCase = true) == true)

            if (isMetaAiStart) {
                configureMetaAiWebViewSettings(firstWebView)
            }
            applyIncognitoWebSettings(context, firstWebView, isIncognitoMode)

            if (!initialHtml.isNullOrBlank()) {
                allowProgressBar = true
                updateLoadingProgress(15)
                firstWebView.loadDataWithBaseURL(
                    initialHtmlBaseUrl ?: "https://lens.google.com/",
                    initialHtml,
                    "text/html",
                    "UTF-8",
                    null
                )
            } else if (skipInitialReload) {
                allowProgressBar = false
                progressBar.visibility = View.GONE
                if (!alreadyLoadedCached) {
                    firstWebView.loadUrl(targetStartUrl)
                }
            } else if (!alreadyLoadedCached && !alreadyLoadedMetaAi) {
                if (isMetaAiStart) {
                    allowProgressBar = true
                    updateLoadingProgress(15)
                } else {
                    allowProgressBar = false
                    progressBar.visibility = View.GONE
                }
                firstWebView.loadUrl(targetStartUrl)
            } else {
                progressBar.visibility = View.GONE
            }
            val displayUrl = if (alreadyLoadedCached) {
                firstWebView.url?.takeIf { it.isNotBlank() && it != "about:blank" } ?: startUrl
            } else {
                startUrl
            }
            etUrl.setText(displayUrl)
            addBrowserHistory(context, if (isMetaAiStart) "Meta AI" else "Tab 1", displayUrl)
            renderTabsStrip()
            refreshMenuItems()

            browserNavigators[managed.rootView] = { navReq ->
                isIncognitoMode = isBrowserIncognitoEnabled(context)
                tabs.forEach { applyIncognitoWebSettings(context, it.webView, isIncognitoMode) }
                if (navReq.imageUri != null) {
                    pendingBrowserUploadImageUri = navReq.imageUri
                }
                if (navReq.imageBase64 != null) {
                    pendingBrowserUploadImageBase64 = navReq.imageBase64
                    pendingBrowserUploadPromptText = navReq.promptText
                }
                hideAllSheets()
                val normalized = normalizeBrowserInput(navReq.url)
                val isMetaNav = navReq.configureForMetaAi || normalized.contains("meta.ai", ignoreCase = true)
                val activeTab = tabs.getOrNull(activeTabIdx)
                val reqWv = navReq.prewarmedWebView
                if (reqWv != null && navReq.skipInitialReload && activeTab != null) {
                    if (activeTab.webView !== reqWv) {
                        val oldWv = activeTab.webView
                        runCatching { (oldWv.parent as? ViewGroup)?.removeView(oldWv) }
                        if (!retainedWebViews.contains(oldWv)) {
                            runCatching {
                                oldWv.stopLoading()
                                oldWv.destroy()
                            }
                        }
                        (reqWv.parent as? ViewGroup)?.removeView(reqWv)
                        if (navReq.retainCachedWebView) {
                            retainedWebViews.add(reqWv)
                        }
                        val tabIdxSnapshot = activeTabIdx
                        configureBrowserWebViewInstance(
                            context = context,
                            webView = reqWv,
                            managedWindow = managed,
                            etUrl = etUrl,
                            desktopMode = isDesktopMode,
                            isMetaAiMode = isMetaNav,
                            isAdBlockEnabled = { isAdBlockEnabled },
                            onTitleChanged = { title ->
                                if (tabIdxSnapshot < tabs.size) {
                                    tabs[tabIdxSnapshot].title = title.ifBlank { "Tab ${tabIdxSnapshot + 1}" }
                                    renderTabsStrip()
                                }
                            },
                            onUrlFinished = { finishedUrl ->
                                if (tabIdxSnapshot < tabs.size) {
                                    tabs[tabIdxSnapshot].lastUrl = finishedUrl
                                    addBrowserHistory(context, tabs[tabIdxSnapshot].title, finishedUrl)
                                }
                                if (tabIdxSnapshot == activeTabIdx) refreshMenuItems()
                            },
                            onProgressChanged = { pct ->
                                if (tabIdxSnapshot == activeTabIdx) updateLoadingProgress(pct)
                            }
                        )
                        reqWv.visibility = View.VISIBLE
                        activeTab.webView = reqWv
                        webHost.addView(
                            reqWv,
                            FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.MATCH_PARENT,
                                FrameLayout.LayoutParams.MATCH_PARENT
                            )
                        )
                    }
                    allowProgressBar = false
                    progressBar.visibility = View.GONE
                    val loadedUrl = reqWv.url?.takeIf { it.isNotBlank() && it != "about:blank" }
                    if (loadedUrl == null) {
                        reqWv.loadUrl(if (isProxyModeEnabled) wrapUrlWithWebProxy(normalized) else normalized)
                    }
                    val shownUrl = loadedUrl ?: normalized
                    activeTab.lastUrl = shownUrl
                    etUrl.setText(shownUrl)
                    renderTabsStrip()
                    refreshMenuItems()
                } else if (activeTab != null && retainedWebViews.contains(activeTab.webView) && isMetaNav) {
                    // Swap out cached Browser/GoogleAI WebView safely without overwriting it with Meta AI
                    val oldWv = activeTab.webView
                    runCatching { (oldWv.parent as? ViewGroup)?.removeView(oldWv) }
                    val tabIdxSnapshot = activeTabIdx
                    val metaWv = createBrowserWebView(
                        context = context,
                        managedWindow = managed,
                        etUrl = etUrl,
                        desktopMode = isDesktopMode,
                        isMetaAiMode = true,
                        isAdBlockEnabled = { isAdBlockEnabled },
                        onTitleChanged = { title ->
                            if (tabIdxSnapshot < tabs.size) {
                                tabs[tabIdxSnapshot].title = title.ifBlank { "Meta AI" }
                                renderTabsStrip()
                            }
                        },
                        onUrlFinished = { finishedUrl ->
                            if (tabIdxSnapshot < tabs.size) {
                                tabs[tabIdxSnapshot].lastUrl = finishedUrl
                                addBrowserHistory(context, tabs[tabIdxSnapshot].title, finishedUrl)
                            }
                            if (tabIdxSnapshot == activeTabIdx) refreshMenuItems()
                        },
                        onProgressChanged = { pct ->
                            if (tabIdxSnapshot == activeTabIdx) updateLoadingProgress(pct)
                        }
                    )
                    configureMetaAiWebViewSettings(metaWv)
                    metaWv.visibility = View.VISIBLE
                    activeTab.webView = metaWv
                    activeTab.title = "Meta AI"
                    webHost.addView(
                        metaWv,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                    )
                    loadUrlInActiveTab(normalized, showProgress = true)
                    renderTabsStrip()
                } else if (!navReq.initialHtml.isNullOrBlank()) {
                    loadHtmlInActiveTab(
                        baseUrl = navReq.initialHtmlBaseUrl ?: "https://lens.google.com/",
                        html = navReq.initialHtml,
                        displayUrl = normalized,
                        showProgress = true,
                        autoSelectTranslate = navReq.autoSelectLensTranslate
                    )
                } else {
                    loadUrlInActiveTab(normalized, showProgress = !navReq.skipInitialReload)
                }
            }

            webHost.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            contentStack.addView(webHost)
            contentStack.addView(bookmarksSheet)
            contentStack.addView(historyDrawerOverlay)
            contentStack.addView(downloadsSheet)

            container.addView(urlBar)
            container.addView(progressBar)
            container.addView(tabsScroll)
            container.addView(contentStack)

            managed.onBackPressed = {
                if (historyDrawerOverlay.visibility == View.VISIBLE) {
                    historyDrawerOverlay.visibility = View.GONE
                    true
                } else {
                    val activeWebView = tabs.getOrNull(activeTabIdx)?.webView
                    if (activeWebView != null && activeWebView.canGoBack()) {
                        activeWebView.goBack()
                        true
                    } else {
                        false
                    }
                }
            }

            val cleanup: () -> Unit = {
                cancelPendingInAppFileCallback(managed)
                browserNavigators.remove(managed.rootView)
                pendingBrowserUploadImageUri = null
                pendingBrowserUploadImageBase64 = null
                pendingBrowserUploadPromptText = null
                val clearIncognitoOnClose = isIncognitoMode || isBrowserIncognitoEnabled(context)
                tabs.forEach { tab ->
                    if (clearIncognitoOnClose) {
                        clearIncognitoWebData(tab.webView)
                    }
                    if (retainedWebViews.contains(tab.webView)) {
                        runCatching { (tab.webView.parent as? ViewGroup)?.removeView(tab.webView) }
                    } else {
                        runCatching {
                            tab.webView.stopLoading()
                            tab.webView.destroy()
                        }
                    }
                }
                retainedWebViews.clear()
                tabs.clear()
            }
            container to cleanup
        }

        if (alreadyOpen && navigateIfOpen && managedWin != null) {
            browserNavigators[managedWin.rootView]?.invoke(
                BrowserNavigationRequest(
                    url = normalizeBrowserInput(initialUrl),
                    imageUri = preloadImageUri,
                    imageBase64 = preloadImageBase64,
                    promptText = preloadPromptText,
                    prewarmedWebView = prewarmedWebView,
                    retainCachedWebView = retainCachedWebView,
                    skipInitialReload = skipInitialReload,
                    configureForMetaAi = configureForMetaAi,
                    initialHtml = initialHtml,
                    initialHtmlBaseUrl = initialHtmlBaseUrl,
                    autoSelectLensTranslate = autoSelectLensTranslate
                )
            )
        }
        return managedWin
    }

    internal fun getWhatsAppMetaAiOpenScript(): String = """
        (function() {
            if (window.__smartDotMetaAiOpened) return 'already';
            var direct = document.querySelector(
                'button[aria-label*="Meta AI" i], [title*="Meta AI" i], div[role="button"][aria-label*="Meta AI" i], [data-testid*="meta-ai" i]'
            );
            if (direct) {
                window.__smartDotMetaAiOpened = true;
                direct.click();
                return 'clicked_direct';
            }
            var spans = Array.from(document.querySelectorAll('span[title], div[role="listitem"] span, span'));
            var match = spans.find(function(s) {
                var txt = (s.textContent || '').trim();
                return txt === 'Meta AI' || txt === 'Meta AI Chat';
            });
            if (match) {
                window.__smartDotMetaAiOpened = true;
                var row = match.closest('[role="listitem"], [role="row"], [tabindex], button') || match;
                row.click();
                return 'clicked_chat';
            }
            return 'not_found';
        })();
    """.trimIndent()

    fun openWhatsAppMetaAi(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int
    ): FloatingWindowManager.ManagedWindow? {
        val alreadyOpen = manager.hasWindow("floating_whatsapp")
        val win = openFloatingSocialApp(
            context = context,
            manager = manager,
            accentColor = accentColor,
            appId = "whatsapp",
            openMetaAi = true
        )
        if (alreadyOpen && win != null) {
            win.contentHost.findViewWithTag<WebView>("fw_social_webview_whatsapp")?.let { wv ->
                wv.evaluateJavascript("window.__smartDotMetaAiOpened = false; " + getWhatsAppMetaAiOpenScript(), null)
                Toast.makeText(context, "Opening WhatsApp Meta AI...", Toast.LENGTH_SHORT).show()
            }
        }
        return win
    }

    /**
     * Opens popular social & communication apps (WhatsApp, Instagram, Facebook, Telegram, Gmail)
     * directly inside SmartDot's own resizable Floating WebView window with persistent cookies/session,
     * file-upload & camera/mic support, clutter-free full-bleed center WebView, and Left ☰ Menu!
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun openFloatingSocialApp(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int,
        appId: String,
        overrideUrl: String? = null,
        overrideTitle: String? = null,
        openMetaAi: Boolean = false
    ): FloatingWindowManager.ManagedWindow? {
        data class SocialSpec(
            val windowId: String,
            val title: String,
            val url: String,
            val iconRes: Int,
            val defaultDesktop: Boolean
        )
        val baseSpec = when (appId) {
            "whatsapp" -> SocialSpec(
                windowId = "floating_whatsapp",
                title = context.getString(R.string.floating_window_title_whatsapp),
                url = "https://web.whatsapp.com",
                iconRes = R.drawable.ic_radial_whatsapp,
                defaultDesktop = false
            )
            "instagram" -> SocialSpec(
                windowId = "floating_instagram",
                title = context.getString(R.string.floating_window_title_instagram),
                url = "https://www.instagram.com",
                iconRes = R.drawable.ic_floating_window,
                defaultDesktop = false
            )
            "facebook", "facebook_1" -> SocialSpec(
                windowId = "floating_facebook_1",
                title = context.getString(R.string.floating_window_title_facebook_1),
                url = "https://m.facebook.com",
                iconRes = R.drawable.ic_floating_window,
                defaultDesktop = false
            )
            "facebook_2" -> SocialSpec(
                windowId = "floating_facebook_2",
                title = context.getString(R.string.floating_window_title_facebook_2),
                url = "https://m.facebook.com",
                iconRes = R.drawable.ic_floating_window,
                defaultDesktop = false
            )
            "facebook_3" -> SocialSpec(
                windowId = "floating_facebook_3",
                title = context.getString(R.string.floating_window_title_facebook_3),
                url = "https://m.facebook.com",
                iconRes = R.drawable.ic_floating_window,
                defaultDesktop = false
            )
            "telegram" -> SocialSpec(
                windowId = "floating_telegram",
                title = context.getString(R.string.floating_window_title_telegram),
                url = "https://web.telegram.org",
                iconRes = R.drawable.ic_floating_window,
                defaultDesktop = false
            )
            else -> SocialSpec(
                windowId = "floating_gmail",
                title = context.getString(R.string.floating_window_title_gmail),
                url = "https://mail.google.com",
                iconRes = android.R.drawable.ic_dialog_email,
                defaultDesktop = false
            )
        }
        val targetUrl = overrideUrl?.takeIf { it.isNotBlank() } ?: baseSpec.url
        val targetTitle = overrideTitle?.takeIf { it.isNotBlank() } ?: baseSpec.title
        val spec = baseSpec.copy(title = targetTitle, url = targetUrl)

        val alreadyOpen = manager.hasWindow(spec.windowId)
        val managedWin = manager.openOrFocusWindow(
            windowId = spec.windowId,
            title = spec.title,
            accentColor = accentColor,
            iconRes = spec.iconRes,
            requiresTextInput = true
        ) { managed ->
            var isDesktopMode = spec.defaultDesktop
            var lastKnownUrl = spec.url
            var pendingMetaAiTrigger = openMetaAi && appId == "whatsapp"

            fun applySocialViewportMode(wv: WebView, desktop: Boolean) {
                if (appId == "whatsapp") {
                    configureWhatsAppWebViewSettings(wv, desktopMode = desktop)
                    if (!desktop) {
                        wv.evaluateJavascript(WHATSAPP_MOBILE_RESPONSIVE_JS, null)
                    }
                    return
                }
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    @Suppress("DEPRECATION")
                    databaseEnabled = true
                    userAgentString = if (desktop) DESKTOP_USER_AGENT else MOBILE_USER_AGENT
                    useWideViewPort = desktop
                    loadWithOverviewMode = desktop
                    setSupportZoom(true)
                    builtInZoomControls = true
                    displayZoomControls = false
                }
                wv.setInitialScale(if (desktop) 65 else 100)
            }

            val isWhatsApp = appId == "whatsapp"
            val isolatedProfileName: String? = when (appId) {
                "facebook", "facebook_1" -> "smartdot_fb_account_1"
                "facebook_2" -> "smartdot_fb_account_2"
                "facebook_3" -> "smartdot_fb_account_3"
                else -> null
            }
            val reusedWhatsApp = if (isWhatsApp) cachedWhatsAppWebView else null
            val webView = (reusedWhatsApp?.also { cached ->
                (cached.parent as? android.view.ViewGroup)?.removeView(cached)
            } ?: KeepAliveWebView(context)).apply {
                tag = "fw_social_webview_$appId"
                // Isolate each Facebook account in its own WebView Profile (cookies, storage, cache)
                if (isolatedProfileName != null &&
                    WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
                ) {
                    runCatching {
                        val profile = ProfileStore.getInstance().getOrCreateProfile(isolatedProfileName)
                        WebViewCompat.setProfile(this, profile.name)
                    }
                }
                setBackgroundColor(Color.WHITE)
                setLayerType(View.LAYER_TYPE_NONE, null)
                if (isWhatsApp) {
                    configureWhatsAppWebViewSettings(this, desktopMode = isDesktopMode)
                    if (reusedWhatsApp == null) {
                        cachedWhatsAppWebView = this
                    } else if (isWhatsAppPrewarmLoaded) {
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                    }
                } else {
                    configureWebViewCommon(context, this, desktopMode = isDesktopMode)
                    applySocialViewportMode(this, isDesktopMode)
                }
                if (isolatedProfileName != null &&
                    WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
                ) {
                    runCatching {
                        val cm = ProfileStore.getInstance().getOrCreateProfile(isolatedProfileName).cookieManager
                        cm.setAcceptCookie(true)
                        cm.setAcceptThirdPartyCookies(this, true)
                    }
                }
                setOnTouchListener { v, ev ->
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        manager.ensureInputFocusFlags(managed)
                        v.isFocusable = true
                        v.isFocusableInTouchMode = true
                        v.requestFocus()
                    }
                    false
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (!url.isNullOrBlank()) {
                            lastKnownUrl = url
                            if (isWhatsApp && url.contains("whatsapp.com", ignoreCase = true)) {
                                isWhatsAppPrewarmLoaded = true
                                if (!isDesktopMode) {
                                    view?.evaluateJavascript(WHATSAPP_MOBILE_RESPONSIVE_JS, null)
                                }
                            }
                            addBrowserHistory(context, view?.title ?: spec.title, url)
                        }
                        if (isolatedProfileName != null &&
                            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
                        ) {
                            runCatching {
                                ProfileStore.getInstance().getOrCreateProfile(isolatedProfileName).cookieManager.flush()
                            }
                        } else {
                            runCatching { CookieManager.getInstance().flush() }
                        }
                        if (pendingMetaAiTrigger && view != null && url?.contains("whatsapp.com", ignoreCase = true) == true) {
                            val js = getWhatsAppMetaAiOpenScript()
                            view.evaluateJavascript(js) { res ->
                                if (res?.contains("clicked") == true) {
                                    pendingMetaAiTrigger = false
                                }
                            }
                            view.postDelayed({
                                if (pendingMetaAiTrigger) {
                                    view.evaluateJavascript(js) {
                                        pendingMetaAiTrigger = false
                                    }
                                }
                            }, 1200L)
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onReceivedError(
                        view: WebView?,
                        errorCode: Int,
                        description: String?,
                        failingUrl: String?
                    ) {
                        super.onReceivedError(view, errorCode, description, failingUrl)
                        if (isWhatsApp) {
                            view?.settings?.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                        }
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onShowFileChooser(
                        webView: WebView?,
                        filePathCallback: ValueCallback<Array<Uri>>?,
                        fileChooserParams: FileChooserParams?
                    ): Boolean = handleWebFileChooser(context, managed, filePathCallback, fileChooserParams)

                    override fun onPermissionRequest(request: PermissionRequest?) {
                        if (request != null) grantWebPermissionsIfPermitted(context, request)
                    }
                }
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }

            managed.onBackPressed = {
                if (webView.canGoBack()) {
                    webView.goBack()
                    true
                } else {
                    false
                }
            }

            lateinit var refreshSocialMenu: () -> Unit
            var socialMenuInitialized = false
            refreshSocialMenu = {
                val bookmarked = isBookmarked(context, lastKnownUrl)
                val starLabel = if (bookmarked) "★ Bookmarked" else "☆ Bookmark Page"
                val modeLabel = if (isDesktopMode) "📱 Mobile View" else "🖥 Desktop View"
                if (socialMenuInitialized) {
                    managed.updateMenuItemLabel("fw_social_bookmark_$appId", starLabel)
                    managed.updateMenuItemLabel("fw_social_mode_toggle_$appId", modeLabel, accentColor)
                } else {
                    socialMenuInitialized = true
                    val menuItems = mutableListOf(
                        FloatingWindowManager.WindowMenuItem("back", "← Go back", "fw_social_back_$appId") {
                            if (webView.canGoBack()) webView.goBack()
                        },
                        FloatingWindowManager.WindowMenuItem("forward", "→ Go forward", "fw_social_forward_$appId") {
                            if (webView.canGoForward()) webView.goForward()
                        },
                        FloatingWindowManager.WindowMenuItem("reload", "↻ Reload", "fw_social_reload_$appId") {
                            webView.reload()
                        },
                        FloatingWindowManager.WindowMenuItem(
                            id = "bookmark",
                            label = starLabel,
                            tag = "fw_social_bookmark_$appId",
                            closeOnTap = false
                        ) {
                            val title = webView.title?.takeIf { it.isNotBlank() } ?: spec.title
                            toggleBrowserBookmark(context, title, lastKnownUrl)
                            refreshSocialMenu()
                        },
                        FloatingWindowManager.WindowMenuItem("copy_url", "📋 Copy URL", "fw_social_copy_url_$appId") {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("URL", webView.url ?: lastKnownUrl))
                            Toast.makeText(context, "URL copied", Toast.LENGTH_SHORT).show()
                        },
                        FloatingWindowManager.WindowMenuItem(
                            id = "desktop_mode",
                            label = modeLabel,
                            tag = "fw_social_mode_toggle_$appId",
                            textColor = accentColor
                        ) {
                            isDesktopMode = !isDesktopMode
                            applySocialViewportMode(webView, isDesktopMode)
                            webView.reload()
                            refreshSocialMenu()
                        }
                    )
                    if (isWhatsApp) {
                        menuItems.add(
                            FloatingWindowManager.WindowMenuItem(
                                id = "meta_ai",
                                label = "🤖 Open Meta AI Chat",
                                tag = "fw_whatsapp_meta_ai",
                                textColor = Color.parseColor("#38BDF8")
                            ) {
                                webView.evaluateJavascript(
                                    "window.__smartDotMetaAiOpened = false; " + getWhatsAppMetaAiOpenScript(),
                                    null
                                )
                            }
                        )
                    }
                    managed.setMenuItems(menuItems)
                }
            }
            refreshSocialMenu()

            val currentLoadedUrl = webView.url.orEmpty()
            val shouldSkipWhatsAppReload = isWhatsApp &&
                overrideUrl.isNullOrBlank() &&
                currentLoadedUrl.contains("whatsapp.com", ignoreCase = true) &&
                currentLoadedUrl != "about:blank"
            if (!shouldSkipWhatsAppReload) {
                webView.loadUrl(spec.url)
            } else {
                lastKnownUrl = currentLoadedUrl
                if (!isDesktopMode) {
                    webView.evaluateJavascript(WHATSAPP_MOBILE_RESPONSIVE_JS, null)
                }
                if (pendingMetaAiTrigger) {
                    webView.evaluateJavascript(
                        "window.__smartDotMetaAiOpened = false; " + getWhatsAppMetaAiOpenScript()
                    ) {
                        pendingMetaAiTrigger = false
                    }
                }
            }

            val cleanup: () -> Unit = {
                cancelPendingInAppFileCallback(managed)
                ViewerPickerActivity.pendingWebFileCallback?.onReceiveValue(null)
                ViewerPickerActivity.pendingWebFileCallback = null
                ViewerPickerActivity.pendingWebUploadCompletedCallback = null
                runCatching { CookieManager.getInstance().flush() }
                if (isWhatsApp) {
                    // Keep WhatsApp WebView warm & logged-in in memory for instant zero-reload reopen
                    cachedWhatsAppWebView = webView
                    runCatching { (webView.parent as? android.view.ViewGroup)?.removeView(webView) }
                } else {
                    runCatching {
                        webView.stopLoading()
                        webView.destroy()
                    }
                }
            }
            webView to cleanup
        }
        if (alreadyOpen && !overrideUrl.isNullOrBlank() && managedWin != null) {
            managedWin.updateTitle(targetTitle)
            managedWin.contentHost.findViewWithTag<WebView>("fw_social_webview_$appId")?.loadUrl(targetUrl)
        }
        return managedWin
    }

    fun openFloatingMediaFiles(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int
    ): FloatingWindowManager.ManagedWindow? {
        return FloatingMediaFilesHelper.openFloatingMediaFiles(context, manager, accentColor)
    }

    fun openFloatingPhotosVideosGallery(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int
    ): FloatingWindowManager.ManagedWindow? {
        return FloatingMediaFilesHelper.openFloatingPhotosVideosGallery(context, manager, accentColor)
    }

    fun openFloatingMusicPlayer(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int
    ): FloatingWindowManager.ManagedWindow? {
        return FloatingMediaFilesHelper.openFloatingMusicPlayer(context, manager, accentColor)
    }

    internal fun encodeBitmapToPngBase64(bitmap: Bitmap): String {
        val baos = java.io.ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
        return android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
    }

    internal fun encodeBitmapToJpegBase64(bitmap: Bitmap, quality: Int = 90): String {
        val baos = java.io.ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(60, 100), baos)
        return android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
    }

    fun openGoogleAiModeInBrowser(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int,
        query: String,
        question: String = "",
        cutoutBitmap: Bitmap? = null,
        stackNewInstance: Boolean = false
    ): FloatingWindowManager.ManagedWindow? {
        val cleanQuestion = question.trim()
        val imageUri = cutoutBitmap?.let { bmp ->
            SelectionToolbarHelper.writeCutoutToCacheUri(context, bmp, fileName = "cutout.png")
        }
        val imageBase64 = cutoutBitmap?.let { bmp ->
            encodeBitmapToPngBase64(bmp)
        }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (imageUri != null) {
            runCatching {
                cm?.setPrimaryClip(ClipData.newUri(context.contentResolver, "Cutout Image", imageUri))
            }
        } else {
            val combinedClipboard = SelectionToolbarHelper.combineQuestionWithText(cleanQuestion, query)
            if (combinedClipboard.isNotEmpty()) {
                runCatching {
                    cm?.setPrimaryClip(ClipData.newPlainText("SmartDot AI Query", combinedClipboard))
                }
            }
        }
        val hasCutoutImage = imageUri != null || !imageBase64.isNullOrBlank()
        val url = if (hasCutoutImage) {
            "https://www.google.com/search?udm=50"
        } else {
            SelectionToolbarHelper.buildGoogleAiModeUrl(query, cleanQuestion)
        }
        return openFloatingBrowser(
            context = context,
            manager = manager,
            accentColor = accentColor,
            initialUrl = url,
            navigateIfOpen = !stackNewInstance,
            preloadImageUri = imageUri,
            preloadImageBase64 = imageBase64,
            preloadPromptText = cleanQuestion,
            stackNewInstance = stackNewInstance
        )
    }

    fun openGeminiInBrowser(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int,
        text: String,
        question: String = "",
        cutoutBitmap: Bitmap? = null,
        stackNewInstance: Boolean = false
    ): FloatingWindowManager.ManagedWindow? {
        val cleanQuestion = question.trim()
        val combinedPrompt = SelectionToolbarHelper.combineQuestionWithText(cleanQuestion, text)
        val imageUri = cutoutBitmap?.let { bmp ->
            SelectionToolbarHelper.writeCutoutToCacheUri(context, bmp, fileName = "cutout.png")
        }
        val imageBase64 = cutoutBitmap?.let { bmp ->
            encodeBitmapToPngBase64(bmp)
        }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (imageUri != null) {
            runCatching {
                cm?.setPrimaryClip(ClipData.newUri(context.contentResolver, "Cutout Image", imageUri))
            }
        } else if (combinedPrompt.isNotEmpty()) {
            runCatching {
                cm?.setPrimaryClip(ClipData.newPlainText("SmartDot AI Query", combinedPrompt))
            }
        }
        val hasCutoutImage = imageUri != null || !imageBase64.isNullOrBlank()
        val promptForWeb = if (hasCutoutImage) cleanQuestion else combinedPrompt
        return openFloatingAiWebWindow(
            context = context,
            manager = manager,
            accentColor = accentColor,
            aiModeId = "gemini",
            stackNewInstance = stackNewInstance,
            preloadImageBase64 = imageBase64,
            preloadPromptText = promptForWeb.ifBlank { null }
        )
    }

    fun openChatGptInBrowser(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int,
        text: String,
        question: String = "",
        cutoutBitmap: Bitmap? = null,
        stackNewInstance: Boolean = false
    ): FloatingWindowManager.ManagedWindow? {
        val cleanQuestion = question.trim()
        val imageUri = cutoutBitmap?.let { bmp ->
            SelectionToolbarHelper.writeCutoutToCacheUri(context, bmp, fileName = "cutout.png")
        }
        val imageBase64 = cutoutBitmap?.let { bmp ->
            encodeBitmapToPngBase64(bmp)
        }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (imageUri != null) {
            runCatching {
                cm?.setPrimaryClip(ClipData.newUri(context.contentResolver, "Cutout Image", imageUri))
            }
        } else {
            val combinedClipboard = SelectionToolbarHelper.combineQuestionWithText(cleanQuestion, text)
            if (combinedClipboard.isNotEmpty()) {
                runCatching {
                    cm?.setPrimaryClip(ClipData.newPlainText("SmartDot AI Query", combinedClipboard))
                }
            }
        }
        val hasCutoutImage = imageUri != null || !imageBase64.isNullOrBlank()
        val url = if (hasCutoutImage) {
            "https://chatgpt.com/"
        } else {
            SelectionToolbarHelper.buildChatGptUrl(text, cleanQuestion)
        }
        return openFloatingBrowser(
            context = context,
            manager = manager,
            accentColor = accentColor,
            initialUrl = url,
            navigateIfOpen = !stackNewInstance,
            preloadImageUri = imageUri,
            preloadImageBase64 = imageBase64,
            preloadPromptText = cleanQuestion,
            stackNewInstance = stackNewInstance
        )
    }

    internal val LENS_AUTO_TRANSLATE_TAB_JS = """
        (function() {
            if (window.__smartDotLensTranslateDone) return;
            function findAndClickTranslateTab() {
                if (window.__smartDotLensTranslateDone) return true;
                var candidates = document.querySelectorAll('[role="tab"], button, a, div[role="button"], span[role="button"]');
                for (var i = 0; i < candidates.length; i++) {
                    var el = candidates[i];
                    var label = ((el.textContent || '') + ' ' + (el.getAttribute && (el.getAttribute('aria-label') || el.getAttribute('title')) || '')).trim();
                    var textOnly = (el.textContent || '').trim();
                    if (/^translate$/i.test(textOnly) || /^translate(\s+text)?$/i.test(label)) {
                        var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                        if (!rect || (rect.width > 0 && rect.height > 0)) {
                            window.__smartDotLensTranslateDone = true;
                            try { el.click(); } catch (e) {}
                            return true;
                        }
                    }
                }
                return false;
            }
            if (findAndClickTranslateTab()) return;
            if (!window.__smartDotLensTranslateObserver && document.documentElement) {
                var obs = new MutationObserver(function() {
                    if (findAndClickTranslateTab()) {
                        try { obs.disconnect(); } catch (e) {}
                    }
                });
                window.__smartDotLensTranslateObserver = obs;
                obs.observe(document.documentElement, { childList: true, subtree: true });
                setTimeout(function() {
                    try { obs.disconnect(); } catch (e) {}
                }, 15000);
            }
            setTimeout(findAndClickTranslateTab, 350);
            setTimeout(findAndClickTranslateTab, 1000);
            setTimeout(findAndClickTranslateTab, 2200);
        })();
    """.trimIndent()

    internal fun buildLensMultipartUploadHtml(
        jpegBase64: String,
        statusText: String = "Searching visually with Google Lens..."
    ): String {
        val safeB64 = JSONObject.quote(jpegBase64)
        val safeStatus = android.text.TextUtils.htmlEncode(statusText)
        return """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="utf-8" />
                <meta name="viewport" content="width=device-width, initial-scale=1.0" />
                <style>
                    body { background: #0f172a; color: #f8fafc; font-family: sans-serif; display: flex; align-items: center; justify-content: center; height: 100vh; margin: 0; }
                    .card { text-align: center; padding: 20px; border-radius: 14px; background: #1e293b; border: 1px solid #334155; }
                    .spinner { width: 28px; height: 28px; border: 3px solid #334155; border-top-color: #38bdf8; border-radius: 50%; margin: 0 auto 12px; animation: spin 0.8s linear infinite; }
                    @keyframes spin { to { transform: rotate(360deg); } }
                </style>
            </head>
            <body>
                <div class="card">
                    <div class="spinner"></div>
                    <div>$safeStatus</div>
                </div>
                <form id="smartdot_lens_form" action="https://lens.google.com/v3/upload" method="POST" enctype="multipart/form-data" style="display:none;">
                    <input id="smartdot_lens_file" type="file" name="encoded_image" accept="image/jpeg" />
                </form>
                <script>
                    document.addEventListener('DOMContentLoaded', function() {
                        try {
                            var b64 = $safeB64;
                            var bin = atob(b64);
                            var len = bin.length;
                            var bytes = new Uint8Array(len);
                            for (var i = 0; i < len; i++) {
                                bytes[i] = bin.charCodeAt(i);
                            }
                            var file = new File([bytes], 'cutout.jpg', { type: 'image/jpeg' });
                            var dt = new DataTransfer();
                            dt.items.add(file);
                            var inp = document.getElementById('smartdot_lens_file');
                            inp.files = dt.files;
                            var form = document.getElementById('smartdot_lens_form');
                            form.submit();
                        } catch (e) {
                            document.body.innerText = 'Unable to upload image: ' + e;
                        }
                    });
                </script>
            </body>
            </html>
        """.trimIndent()
    }

    fun openGoogleTranslateTextInBrowser(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int,
        selectedText: String,
        targetLangCode: String = "hi",
        stackNewInstance: Boolean = true
    ): FloatingWindowManager.ManagedWindow? {
        val url = SelectionToolbarHelper.buildGoogleTranslateTextUrl(selectedText, targetLangCode)
        return openFloatingBrowser(
            context = context,
            manager = manager,
            accentColor = accentColor,
            initialUrl = url,
            navigateIfOpen = !stackNewInstance,
            preloadImageUri = null,
            preloadImageBase64 = null,
            preloadPromptText = null,
            stackNewInstance = stackNewInstance
        )
    }

    fun openGoogleTranslateImageInBrowser(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int,
        cutoutBitmap: Bitmap,
        stackNewInstance: Boolean = true
    ): FloatingWindowManager.ManagedWindow? {
        val uniqueCutoutName = "translate_cutout_${System.currentTimeMillis()}.png"
        SelectionToolbarHelper.writeCutoutToCacheUri(context, cutoutBitmap, fileName = uniqueCutoutName)
        val jpegBase64 = encodeBitmapToJpegBase64(cutoutBitmap, quality = 85)
        val lensHtml = buildLensMultipartUploadHtml(
            jpegBase64 = jpegBase64,
            statusText = "Translating image with Google Translate..."
        )
        pendingBrowserUploadImageUri = null
        pendingBrowserUploadImageBase64 = null
        pendingBrowserUploadPromptText = null
        return openFloatingBrowser(
            context = context,
            manager = manager,
            accentColor = accentColor,
            initialUrl = SelectionToolbarHelper.buildBrowserImageSearchUrl(),
            navigateIfOpen = !stackNewInstance,
            preloadImageUri = null,
            preloadImageBase64 = null,
            preloadPromptText = null,
            stackNewInstance = stackNewInstance,
            initialHtml = lensHtml,
            initialHtmlBaseUrl = "https://lens.google.com/",
            autoSelectLensTranslate = true
        )
    }

    fun openGoogleImageSearchInBrowser(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int,
        fallbackQuery: String = "",
        question: String = "",
        cutoutBitmap: Bitmap? = null,
        stackNewInstance: Boolean = false
    ): FloatingWindowManager.ManagedWindow? {
        val cleanQuestion = question.trim()
        if (cutoutBitmap != null) {
            val uniqueCutoutName = "cutout_${System.currentTimeMillis()}.png"
            SelectionToolbarHelper.writeCutoutToCacheUri(context, cutoutBitmap, fileName = uniqueCutoutName)
            val jpegBase64 = encodeBitmapToJpegBase64(cutoutBitmap, quality = 85)
            val lensHtml = buildLensMultipartUploadHtml(jpegBase64)
            pendingBrowserUploadImageUri = null
            pendingBrowserUploadImageBase64 = null
            pendingBrowserUploadPromptText = null
            return openFloatingBrowser(
                context = context,
                manager = manager,
                accentColor = accentColor,
                initialUrl = SelectionToolbarHelper.buildBrowserImageSearchUrl(),
                navigateIfOpen = !stackNewInstance,
                preloadImageUri = null,
                preloadImageBase64 = null,
                preloadPromptText = null,
                stackNewInstance = stackNewInstance,
                initialHtml = lensHtml,
                initialHtmlBaseUrl = "https://lens.google.com/"
            )
        }
        val textSearchUrl = SelectionToolbarHelper.buildBrowserSearchOrOpenUrl(fallbackQuery, cleanQuestion)
        return openFloatingBrowser(
            context = context,
            manager = manager,
            accentColor = accentColor,
            initialUrl = textSearchUrl,
            navigateIfOpen = !stackNewInstance,
            preloadImageUri = null,
            preloadImageBase64 = null,
            preloadPromptText = cleanQuestion.ifEmpty { null },
            stackNewInstance = stackNewInstance
        )
    }

    private const val AUTO_SEND_WATCHER_FN_JS = """
        window.__smartDotStartAutoSendWatcher = function() {
            if (window.__smartDotAutoSendScheduled) return;
            window.__smartDotAutoSendScheduled = true;
            var startTs = Date.now();
            var sent = false;
            var obs = null;
            var poll = null;
            function isVisibleAndEnabled(btn) {
                if (!btn) return false;
                if (btn.disabled || btn.getAttribute('aria-disabled') === 'true') return false;
                try {
                    var cs = window.getComputedStyle ? window.getComputedStyle(btn) : null;
                    if (cs && (cs.display === 'none' || cs.visibility === 'hidden' || parseFloat(cs.opacity) === 0)) return false;
                } catch (_) {}
                if (btn.offsetParent === null) {
                    try {
                        var rect = btn.getBoundingClientRect ? btn.getBoundingClientRect() : null;
                        if (!rect || (rect.width <= 0 && rect.height <= 0)) return false;
                    } catch (_) {
                        return false;
                    }
                }
                return true;
            }
            function isComposerThumbnailReady() {
                var busy = document.querySelector('[role="progressbar"], [aria-label*="uploading" i], [class*="uploading" i], [class*="spinner" i]');
                if (busy && (Date.now() - startTs) < 4000) return false;
                var imgs = document.querySelectorAll('img[src^="blob:"], img[src^="data:"], [data-testid*="thumbnail"], .attachment-preview, img[src*="googleusercontent"], [data-testid*="attachment"] img, [class*="attachment" i] img, [class*="preview" i] img, [class*="thumbnail" i] img, canvas');
                for (var i = 0; i < imgs.length; i++) {
                    var el = imgs[i];
                    if (el.tagName !== 'IMG') return true;
                    if (el.complete || el.naturalWidth > 0 || (el.src && (el.src.indexOf('data:') === 0 || el.src.indexOf('blob:') === 0))) {
                        return true;
                    }
                }
                return false;
            }
            function findSendButton() {
                var sendSelectors = [
                    'button[data-testid="send-button"]',
                    '[data-testid*="send" i]',
                    'button[aria-label*="Send" i]',
                    'button[aria-label*="Submit" i]',
                    '[role="button"][aria-label*="Send" i]',
                    '[role="button"][aria-label*="Submit" i]',
                    'button[aria-label*="Search" i]',
                    '[role="button"][aria-label*="Search" i]',
                    'button[type="submit"]',
                    'button.send-button'
                ];
                for (var s = 0; s < sendSelectors.length; s++) {
                    var candidates = document.querySelectorAll(sendSelectors[s]);
                    for (var c = 0; c < candidates.length; c++) {
                        if (isVisibleAndEnabled(candidates[c])) {
                            return candidates[c];
                        }
                    }
                }
                var promptEl = document.querySelector('textarea#prompt-textarea, textarea[name="q"], textarea[aria-label*="Ask" i], div[contenteditable="true"], textarea');
                var scope = (promptEl && promptEl.closest && (promptEl.closest('form') || (promptEl.parentElement && promptEl.parentElement.parentElement))) || document;
                try {
                    var svgBtns = scope.querySelectorAll('button:has(svg)');
                    for (var b = svgBtns.length - 1; b >= 0; b--) {
                        var candidate = svgBtns[b];
                        var label = ((candidate.getAttribute('aria-label') || '') + ' ' + (candidate.getAttribute('title') || '')).toLowerCase();
                        if (/remove|delete|close|cancel|attach|upload|mic|voice|photo|camera|stop|menu|plus/.test(label)) continue;
                        if (isVisibleAndEnabled(candidate)) {
                            return candidate;
                        }
                    }
                } catch (_) {}
                return null;
            }
            function dispatchRealClick(btn) {
                try {
                    var r = btn.getBoundingClientRect ? btn.getBoundingClientRect() : { left: 0, top: 0, width: 12, height: 12 };
                    var cx = r.left + (r.width || 12) / 2;
                    var cy = r.top + (r.height || 12) / 2;
                    var base = { bubbles: true, cancelable: true, view: window, clientX: cx, clientY: cy };
                    if (typeof PointerEvent === 'function') {
                        btn.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, base)));
                    }
                    btn.dispatchEvent(new MouseEvent('mousedown', base));
                    if (typeof PointerEvent === 'function') {
                        btn.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, base)));
                    }
                    btn.dispatchEvent(new MouseEvent('mouseup', base));
                    btn.dispatchEvent(new MouseEvent('click', base));
                } catch (_) {}
                try { btn.click(); } catch (_) {}
            }
            function cleanupWatcher() {
                if (poll) { clearInterval(poll); poll = null; }
                if (obs) { try { obs.disconnect(); } catch (_) {} obs = null; }
                window.__smartDotAutoSendScheduled = false;
            }
            function tryAutoSend() {
                if (sent || window.__smartDotAutoSent) return true;
                if (!isComposerThumbnailReady()) return false;
                var submitBtn = findSendButton();
                if (submitBtn) {
                    sent = true;
                    window.__smartDotAutoSent = true;
                    dispatchRealClick(submitBtn);
                    cleanupWatcher();
                    return true;
                }
                return false;
            }
            poll = setInterval(function() {
                if (tryAutoSend() || (Date.now() - startTs) > 10000) {
                    cleanupWatcher();
                }
            }, 50);
            try {
                obs = new MutationObserver(function() {
                    tryAutoSend();
                });
                obs.observe(document.body || document.documentElement, { childList: true, subtree: true, attributes: true });
            } catch (_) {}
            tryAutoSend();
            setTimeout(tryAutoSend, 30);
        };
    """

    internal fun getPostUploadAutoSendScript(): String = """
        (function() {
            window.__smartDotAutoSent = false;
            window.__smartDotAutoSendScheduled = false;
            $AUTO_SEND_WATCHER_FN_JS
            window.__smartDotStartAutoSendWatcher();
            return 'watching';
        })();
    """.trimIndent()

    internal fun getBase64UploadAndPromptScript(base64Data: String, promptText: String): String {
        val safeBase64 = JSONObject.quote(base64Data)
        val safePrompt = JSONObject.quote(promptText)
        return """
            (function() {
                if (window.__smartDotCutoutInjected) return 'already_injected';
                var b64 = $safeBase64;
                var promptStr = $safePrompt;
                if (!b64) return 'empty';
                var isJpeg = b64.indexOf('/9j/') === 0;
                var mime = isJpeg ? 'image/jpeg' : 'image/png';
                var fileName = isJpeg ? 'cutout.jpg' : 'cutout.png';
                var binary = atob(b64);
                var len = binary.length;
                var bytes = new Uint8Array(len);
                for (var idx = 0; idx < len; idx++) {
                    bytes[idx] = binary.charCodeAt(idx);
                }
                var file = new File([bytes], fileName, { type: mime });
                var dataTransfer = new DataTransfer();
                dataTransfer.items.add(file);

                $AUTO_SEND_WATCHER_FN_JS

                function findFileInput() {
                    var inputs = Array.from(document.querySelectorAll('input[type="file"]'));
                    return inputs.find(function(i) {
                        var acc = (i.getAttribute('accept') || '').toLowerCase();
                        return acc.indexOf('image') !== -1 || acc === '' || acc.indexOf('*') !== -1;
                    }) || inputs[0];
                }

                function attachToInput(imgInput) {
                    if (!imgInput || window.__smartDotCutoutInjected) return false;
                    window.__smartDotCutoutInjected = true;
                    try {
                        imgInput.files = dataTransfer.files;
                        imgInput.dispatchEvent(new Event('input', { bubbles: true }));
                        imgInput.dispatchEvent(new Event('change', { bubbles: true }));
                    } catch (_) {}
                    if (promptStr && promptStr.trim().length > 0) {
                        var box = document.querySelector('textarea#prompt-textarea, textarea[name="q"], textarea[aria-label*="Ask" i], div[contenteditable="true"], textarea');
                        if (box) {
                            box.focus();
                            if (box.tagName === 'TEXTAREA' || box.tagName === 'INPUT') {
                                var proto = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value');
                                if (proto && proto.set) {
                                    proto.set.call(box, promptStr);
                                } else {
                                    box.value = promptStr;
                                }
                            } else {
                                box.textContent = promptStr;
                            }
                            box.dispatchEvent(new Event('input', { bubbles: true }));
                            box.dispatchEvent(new Event('change', { bubbles: true }));
                        }
                    }
                    window.__smartDotAutoSent = false;
                    window.__smartDotAutoSendScheduled = false;
                    window.__smartDotStartAutoSendWatcher();
                    return true;
                }

                var immediateInput = findFileInput();
                if (attachToInput(immediateInput)) {
                    return 'injected';
                }

                // Dispatch synthetic ClipboardEvent paste fallback for Lens / AI dropzones
                try {
                    window.__smartDotInternalPasteDispatch = true;
                    var dropTarget = document.querySelector('[role="dialog"], [class*="lens" i], [aria-label*="paste" i], [data-testid*="drop" i], body') || document;
                    var pasteEvt = new ClipboardEvent('paste', { bubbles: true, cancelable: true });
                    try { Object.defineProperty(pasteEvt, 'clipboardData', { value: dataTransfer, configurable: true }); } catch (_) {}
                    dropTarget.dispatchEvent(pasteEvt);
                } catch (_) {
                } finally {
                    window.__smartDotInternalPasteDispatch = false;
                }

                // Trigger Search by image / Google Lens upload UI if not yet expanded
                var triggers = document.querySelectorAll(
                    'button[aria-label*="Search by image" i], [role="button"][aria-label*="Search by image" i], [aria-label*="Google Lens" i], [aria-label*="upload an image" i], button[aria-label*="image" i], button[aria-label*="upload" i], button[aria-label*="photo" i], button[aria-label*="attach" i], [role="button"][aria-label*="upload" i], [data-testid*="attach" i], [data-testid*="upload" i]'
                );
                if (triggers.length > 0 && !window.__smartDotTriggerOpened) {
                    window.__smartDotTriggerOpened = true;
                    try { triggers[0].click(); } catch (_) {}
                }

                // Observe dynamic DOM insertion of <input type="file"> on Lens/Search SPA
                if (!window.__smartDotCutoutObs) {
                    var obsStart = Date.now();
                    var checkDyn = function() {
                        if (window.__smartDotCutoutInjected) return true;
                        var dynInput = findFileInput();
                        if (attachToInput(dynInput)) {
                            if (window.__smartDotCutoutPoll) { clearInterval(window.__smartDotCutoutPoll); window.__smartDotCutoutPoll = null; }
                            if (window.__smartDotCutoutObs) { try { window.__smartDotCutoutObs.disconnect(); } catch (_) {} window.__smartDotCutoutObs = null; }
                            return true;
                        }
                        return false;
                    };
                    try {
                        window.__smartDotCutoutObs = new MutationObserver(function() { checkDyn(); });
                        window.__smartDotCutoutObs.observe(document.body || document.documentElement, { childList: true, subtree: true });
                    } catch (_) {}
                    window.__smartDotCutoutPoll = setInterval(function() {
                        if (checkDyn() || (Date.now() - obsStart) > 6000) {
                            if (window.__smartDotCutoutPoll) { clearInterval(window.__smartDotCutoutPoll); window.__smartDotCutoutPoll = null; }
                            if (window.__smartDotCutoutObs) { try { window.__smartDotCutoutObs.disconnect(); } catch (_) {} window.__smartDotCutoutObs = null; }
                        }
                    }, 50);
                }
                window.__smartDotAutoSent = false;
                window.__smartDotAutoSendScheduled = false;
                window.__smartDotStartAutoSendWatcher();
                return 'observing';
            })();
        """.trimIndent()
    }

    internal fun getAutoUploadTriggerScript(): String = """
        (function() {
            if (window.__smartDotUploadTriggered) return 'already_triggered';
            var inputs = Array.from(document.querySelectorAll('input[type="file"]'));
            var imgInput = inputs.find(function(i) {
                var acc = (i.getAttribute('accept') || '').toLowerCase();
                return acc.indexOf('image') !== -1 || acc === '' || acc.indexOf('*') !== -1;
            }) || inputs[0];
            if (imgInput) {
                window.__smartDotUploadTriggered = true;
                imgInput.click();
                return 'clicked_input';
            }
            var triggers = document.querySelectorAll(
                'button[aria-label*="Search by image" i], [role="button"][aria-label*="Search by image" i], [aria-label*="Google Lens" i], button[aria-label*="image" i], button[aria-label*="upload" i], button[aria-label*="photo" i], button[aria-label*="attach" i], [data-testid*="attach" i], [data-testid*="upload" i]'
            );
            if (triggers.length > 0) {
                window.__smartDotUploadTriggered = true;
                triggers[0].click();
                setTimeout(function() {
                    var laterInputs = document.querySelectorAll('input[type="file"]');
                    if (laterInputs.length > 0) {
                        laterInputs[0].click();
                    }
                }, 50);
                return 'clicked_trigger';
            }
            return 'none';
        })();
    """.trimIndent()

    /**
     * Metadata-only check using [ClipboardManager.getPrimaryClipDescription] so Android 12+
     * NEVER triggers the "pasted from your clipboard" system toast on focus/menu open.
     */
    internal fun hasClipboardImageQuick(context: Context): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val desc = runCatching { cm.primaryClipDescription }.getOrNull() ?: return false
        return desc.hasMimeType("image/*") ||
            (desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_URILIST) &&
                desc.label?.toString()?.contains("image", ignoreCase = true) == true)
    }

    internal fun hasClipboardTextQuick(context: Context): Boolean {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val desc = runCatching { cm.primaryClipDescription }.getOrNull() ?: return false
        return desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
            desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)
    }

    internal fun readClipboardImageBase64(context: Context): String? {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return null
        for (i in 0 until clip.itemCount) {
            val uri = clip.getItemAt(i)?.uri ?: continue
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
            val isImageClip = mime.startsWith("image/", ignoreCase = true) ||
                clip.description.hasMimeType("image/*") ||
                uri.toString().lowercase(Locale.ROOT).let {
                    it.endsWith(".png") || it.endsWith(".jpg") || it.endsWith(".jpeg") || it.endsWith(".webp") || it.contains("cutout")
                }
            if (!isImageClip) continue
            val bmp = runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }.getOrNull() ?: continue
            return try {
                encodeBitmapToPngBase64(bmp)
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
        return null
    }

    internal fun getBase64ClipboardPasteScript(base64Png: String): String {
        val safeBase64 = JSONObject.quote(base64Png)
        return """
            (function() {
                var b64 = $safeBase64;
                if (!b64) return 'empty';
                var now = Date.now();
                if (window.__smartDotLastPasteTs && (now - window.__smartDotLastPasteTs) < 600) {
                    return 'debounced';
                }
                window.__smartDotLastPasteTs = now;
                window.__smartDotAutoSent = false;
                window.__smartDotAutoSendScheduled = false;
                $AUTO_SEND_WATCHER_FN_JS
                var binary = atob(b64);
                var len = binary.length;
                var bytes = new Uint8Array(len);
                for (var idx = 0; idx < len; idx++) {
                    bytes[idx] = binary.charCodeAt(idx);
                }
                var file = new File([bytes], 'pasted_image.png', { type: 'image/png' });
                var dt = new DataTransfer();
                dt.items.add(file);

                var inputs = Array.from(document.querySelectorAll('input[type="file"]'));
                var imgInput = inputs.find(function(i) {
                    var acc = (i.getAttribute('accept') || '').toLowerCase();
                    return acc.indexOf('image') !== -1 || acc === '' || acc.indexOf('*') !== -1;
                }) || inputs[0];
                if (imgInput) {
                    imgInput.files = dt.files;
                    imgInput.dispatchEvent(new Event('input', { bubbles: true }));
                    imgInput.dispatchEvent(new Event('change', { bubbles: true }));
                    window.__smartDotStartAutoSendWatcher();
                    return 'uploaded_via_input';
                }

                var target = document.activeElement;
                if (!target || target === document.body) {
                    target = document.querySelector('textarea#prompt-textarea, textarea[name="q"], textarea[aria-label*="Ask" i], div[contenteditable="true"], textarea, input');
                }
                var dispatchedPaste = false;
                window.__smartDotInternalPasteDispatch = true;
                try {
                    var pasteEvt = new ClipboardEvent('paste', { bubbles: true, cancelable: true });
                    try {
                        Object.defineProperty(pasteEvt, 'clipboardData', { value: dt, configurable: true });
                    } catch (e1) {}
                    dispatchedPaste = (target || document).dispatchEvent(pasteEvt);
                } catch (e2) {
                } finally {
                    window.__smartDotInternalPasteDispatch = false;
                }
                window.__smartDotStartAutoSendWatcher();
                return dispatchedPaste ? 'pasted_event' : 'dispatched';
            })();
        """.trimIndent()
    }

    internal val CLIPBOARD_PASTE_LISTENER_JS = """
        (function() {
            if (window.__smartDotPasteBridgeInstalled) return;
            window.__smartDotPasteBridgeInstalled = true;
            $AUTO_SEND_WATCHER_FN_JS
            window.__smartDotHidePasteChip = function() {
                var chip = document.getElementById('__smartDotPasteChip');
                if (chip && chip.parentNode) chip.parentNode.removeChild(chip);
            };
            function findImageInput() {
                var inputs = Array.from(document.querySelectorAll('input[type="file"]'));
                return inputs.find(function(inp) {
                    var acc = (inp.getAttribute('accept') || '').toLowerCase();
                    return acc.indexOf('image') !== -1 || acc === '' || acc.indexOf('*') !== -1;
                }) || inputs[0];
            }
            function triggerPostImageAutoSend() {
                window.__smartDotAutoSent = false;
                window.__smartDotAutoSendScheduled = false;
                if (typeof window.__smartDotStartAutoSendWatcher === 'function') {
                    window.__smartDotStartAutoSendWatcher();
                }
            }
            function injectImageFileSingle(file, fallbackTarget) {
                var dt = new DataTransfer();
                dt.items.add(file);
                var imgInput = findImageInput();
                if (imgInput) {
                    imgInput.files = dt.files;
                    imgInput.dispatchEvent(new Event('input', { bubbles: true }));
                    imgInput.dispatchEvent(new Event('change', { bubbles: true }));
                    triggerPostImageAutoSend();
                    return 'uploaded_via_input';
                }
                window.__smartDotInternalPasteDispatch = true;
                try {
                    var synth = new ClipboardEvent('paste', { bubbles: true, cancelable: true });
                    try { Object.defineProperty(synth, 'clipboardData', { value: dt, configurable: true }); } catch (_) {}
                    (fallbackTarget || document).dispatchEvent(synth);
                } finally {
                    window.__smartDotInternalPasteDispatch = false;
                }
                triggerPostImageAutoSend();
                return 'pasted_event';
            }
            function base64ToPngFile(b64) {
                var binary = atob(b64);
                var bytes = new Uint8Array(binary.length);
                for (var i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
                return new File([bytes], 'pasted_image.png', { type: 'image/png' });
            }
            function extractClipboardImageFile(cd) {
                if (!cd) return null;
                if (cd.files && cd.files.length > 0) {
                    for (var f = 0; f < cd.files.length; f++) {
                        var file = cd.files[f];
                        if (!file.type || file.type.indexOf('image/') === 0) return file;
                    }
                }
                if (cd.items && cd.items.length > 0) {
                    for (var k = 0; k < cd.items.length; k++) {
                        var item = cd.items[k];
                        if (item.kind === 'file' && (!item.type || item.type.indexOf('image/') === 0)) {
                            var blob = item.getAsFile ? item.getAsFile() : null;
                            if (blob) return blob;
                        }
                    }
                }
                return null;
            }
            document.addEventListener('paste', function(e) {
                try {
                    if (window.__smartDotInternalPasteDispatch) return;
                    var now = Date.now();
                    if (window.__smartDotLastPasteTs && (now - window.__smartDotLastPasteTs) < 600) {
                        e.preventDefault();
                        e.stopImmediatePropagation();
                        return;
                    }
                    var clipFile = extractClipboardImageFile(e.clipboardData);
                    if (clipFile) {
                        var imgInput = findImageInput();
                        if (imgInput) {
                            e.preventDefault();
                            e.stopImmediatePropagation();
                            window.__smartDotLastPasteTs = now;
                            var dt = new DataTransfer();
                            dt.items.add(clipFile);
                            imgInput.files = dt.files;
                            imgInput.dispatchEvent(new Event('input', { bubbles: true }));
                            imgInput.dispatchEvent(new Event('change', { bubbles: true }));
                            triggerPostImageAutoSend();
                        } else {
                            window.__smartDotLastPasteTs = now;
                            triggerPostImageAutoSend();
                        }
                        return;
                    }
                    if (window.SmartDotClipboardBridge && window.SmartDotClipboardBridge.hasClipboardImage()) {
                        var b64 = window.SmartDotClipboardBridge.getClipboardImageBase64();
                        if (b64 && b64.length > 0) {
                            e.preventDefault();
                            e.stopImmediatePropagation();
                            window.__smartDotLastPasteTs = now;
                            injectImageFileSingle(base64ToPngFile(b64), e.target);
                        }
                    }
                } catch (_) {}
            }, true);
            document.addEventListener('contextmenu', function(e) {
                try {
                    var el = e.target;
                    var isEditable = el && (
                        el.tagName === 'TEXTAREA' ||
                        el.tagName === 'INPUT' ||
                        el.isContentEditable ||
                        (el.closest && el.closest('textarea, input, [contenteditable="true"]'))
                    );
                    if (!isEditable) return;
                    if (!window.SmartDotClipboardBridge || !window.SmartDotClipboardBridge.hasClipboardImage()) return;
                    window.__smartDotHidePasteChip();
                    var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { top: 48, left: 24 };
                    setTimeout(function() {
                        if (document.getElementById('__smartDotPasteChip')) return;
                        var chip = document.createElement('button');
                        chip.id = '__smartDotPasteChip';
                        chip.type = 'button';
                        chip.textContent = 'Paste Image';
                        chip.style.cssText = 'position:fixed;z-index:2147483647;padding:6px 14px;border-radius:16px;border:1px solid #38BDF8;background:#0F172A;color:#FFFFFF;font-size:13px;font-weight:600;box-shadow:0 4px 12px rgba(0,0,0,0.45);top:' + Math.max(8, (rect.top || 48) - 42) + 'px;left:' + Math.max(12, Math.min(window.innerWidth - 118, (rect.left || 24))) + 'px;';
                        chip.addEventListener('click', function(ev) {
                            ev.preventDefault();
                            ev.stopPropagation();
                            window.__smartDotHidePasteChip();
                            var now2 = Date.now();
                            if (window.__smartDotLastPasteTs && (now2 - window.__smartDotLastPasteTs) < 600) return;
                            var b64 = window.SmartDotClipboardBridge.getClipboardImageBase64();
                            if (b64 && b64.length > 0) {
                                window.__smartDotLastPasteTs = now2;
                                injectImageFileSingle(base64ToPngFile(b64), el);
                            }
                        }, true);
                        (document.body || document.documentElement).appendChild(chip);
                    }, 50);
                } catch (_) {}
            }, true);
            document.addEventListener('pointerdown', function(e) {
                var chip = document.getElementById('__smartDotPasteChip');
                if (chip && e.target !== chip) window.__smartDotHidePasteChip();
            }, true);
        })();
    """.trimIndent()

    private class ClipboardImageBridge(private val context: Context) {
        @JavascriptInterface
        fun hasClipboardImage(): Boolean = hasClipboardImageQuick(context)

        @JavascriptInterface
        fun getClipboardImageBase64(): String = readClipboardImageBase64(context).orEmpty()
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private fun createBrowserWebView(
        context: Context,
        managedWindow: FloatingWindowManager.ManagedWindow? = null,
        etUrl: EditText,
        desktopMode: Boolean = false,
        isMetaAiMode: Boolean = false,
        isAdBlockEnabled: () -> Boolean = { true },
        onTitleChanged: (String) -> Unit,
        onUrlFinished: (String) -> Unit = {},
        onProgressChanged: (Int) -> Unit = {},
        onPageFinishedExtra: ((WebView, String?) -> Unit)? = null
    ): WebView {
        return configureBrowserWebViewInstance(
            context = context,
            webView = KeepAliveWebView(
                ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault_Light),
                enableClipboardImageActionMode = true
            ),
            managedWindow = managedWindow,
            etUrl = etUrl,
            desktopMode = desktopMode,
            isMetaAiMode = isMetaAiMode,
            isAdBlockEnabled = isAdBlockEnabled,
            onTitleChanged = onTitleChanged,
            onUrlFinished = onUrlFinished,
            onProgressChanged = onProgressChanged,
            onPageFinishedExtra = onPageFinishedExtra
        )
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private fun configureBrowserWebViewInstance(
        context: Context,
        webView: WebView,
        managedWindow: FloatingWindowManager.ManagedWindow? = null,
        etUrl: EditText,
        desktopMode: Boolean = false,
        isMetaAiMode: Boolean = false,
        isAdBlockEnabled: () -> Boolean = { true },
        onTitleChanged: (String) -> Unit,
        onUrlFinished: (String) -> Unit = {},
        onProgressChanged: (Int) -> Unit = {},
        onPageFinishedExtra: ((WebView, String?) -> Unit)? = null
    ): WebView {
        return webView.apply {
            setBackgroundColor(Color.WHITE)
            setLayerType(View.LAYER_TYPE_NONE, null)
            if (isMetaAiMode && !desktopMode) {
                configureMetaAiWebViewSettings(this)
            } else {
                configureWebViewCommon(context, this, desktopMode = desktopMode)
            }
            setOnTouchListener { v, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    v.isFocusable = true
                    v.isFocusableInTouchMode = true
                    if (!v.hasFocus()) v.requestFocus()
                }
                false
            }
            addJavascriptInterface(ClipboardImageBridge(context), "SmartDotClipboardBridge")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val reqUrl = request?.url?.toString().orEmpty()
                    if (reqUrl.isEmpty() ||
                        reqUrl.startsWith("http://", ignoreCase = true) ||
                        reqUrl.startsWith("https://", ignoreCase = true) ||
                        reqUrl.startsWith("about:", ignoreCase = true)
                    ) {
                        return false
                    }
                    return true
                }

                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    val reqUrl = url.orEmpty()
                    if (reqUrl.isEmpty() ||
                        reqUrl.startsWith("http://", ignoreCase = true) ||
                        reqUrl.startsWith("https://", ignoreCase = true) ||
                        reqUrl.startsWith("about:", ignoreCase = true)
                    ) {
                        return false
                    }
                    return true
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    onProgressChanged(15)
                }

                @Deprecated("Deprecated in Java")
                override fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse? {
                    if (isAdBlockEnabled() && !url.isNullOrBlank() && isAdDomainUrl(url)) {
                        return emptyAdWebResourceResponse()
                    }
                    @Suppress("DEPRECATION")
                    return super.shouldInterceptRequest(view, url)
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val reqUrl = request?.url?.toString()
                    if (isAdBlockEnabled() && !reqUrl.isNullOrBlank() && isAdDomainUrl(reqUrl)) {
                        return emptyAdWebResourceResponse()
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    onProgressChanged(100)
                    if (!url.isNullOrBlank()) {
                        etUrl.setText(url)
                        onUrlFinished(url)
                    }
                    onTitleChanged(view?.title.orEmpty())
                    if (!isBrowserIncognitoEnabled(context)) {
                        runCatching { CookieManager.getInstance().flush() }
                    }
                    view?.evaluateJavascript(CLIPBOARD_PASTE_LISTENER_JS, null)
                    if (isAdBlockEnabled() && view != null && url?.contains("youtube.com", ignoreCase = true) == true) {
                        view.evaluateJavascript(YOUTUBE_AD_SKIP_JS, null)
                    }
                    if (view != null) {
                        onPageFinishedExtra?.invoke(view, url)
                    }
                    val b64 = pendingBrowserUploadImageBase64
                    val prompt = pendingBrowserUploadPromptText.orEmpty()
                    if (!b64.isNullOrEmpty() && view != null) {
                        val js = getBase64UploadAndPromptScript(b64, prompt)
                        view.evaluateJavascript(js) { res ->
                            if (res?.contains("injected") == true) {
                                pendingBrowserUploadImageBase64 = null
                                pendingBrowserUploadPromptText = null
                                pendingBrowserUploadImageUri = null
                            }
                        }
                        view.postDelayed({
                            val retryB64 = pendingBrowserUploadImageBase64
                            if (!retryB64.isNullOrEmpty()) {
                                val retryJs = getBase64UploadAndPromptScript(retryB64, pendingBrowserUploadPromptText.orEmpty())
                                view.evaluateJavascript(retryJs) { r ->
                                    if (r?.contains("injected") == true) {
                                        pendingBrowserUploadImageBase64 = null
                                        pendingBrowserUploadPromptText = null
                                        pendingBrowserUploadImageUri = null
                                    }
                                }
                            }
                        }, 800L)
                        view.postDelayed({
                            val retryB64 = pendingBrowserUploadImageBase64
                            if (!retryB64.isNullOrEmpty()) {
                                val retryJs = getBase64UploadAndPromptScript(retryB64, pendingBrowserUploadPromptText.orEmpty())
                                view.evaluateJavascript(retryJs) {
                                    pendingBrowserUploadImageBase64 = null
                                    pendingBrowserUploadPromptText = null
                                    pendingBrowserUploadImageUri = null
                                }
                            }
                        }, 1800L)
                    } else if (pendingBrowserUploadImageUri != null && view != null) {
                        val js = getAutoUploadTriggerScript()
                        view.evaluateJavascript(js, null)
                        view.postDelayed({
                            if (pendingBrowserUploadImageUri != null) {
                                view.evaluateJavascript(js, null)
                            }
                        }, 600L)
                        view.postDelayed({
                            if (pendingBrowserUploadImageUri != null) {
                                view.evaluateJavascript(js, null)
                            }
                        }, 1500L)
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    onProgressChanged(newProgress)
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    if (!title.isNullOrBlank()) onTitleChanged(title)
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    if (request != null) grantWebPermissionsIfPermitted(context, request)
                }

                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean = handleWebFileChooser(context, managedWindow, filePathCallback, fileChooserParams)
            }
        }
    }

    /**
     * Clean clutter-free Floating YouTube with full-bleed WebView, background playback when minimized,
     * built-in Ad-Blocker, 100% in-app Floating Song Search, and Left Hamburger (☰) Menu.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private class SwipeDownPlayerContainer(context: Context) : FrameLayout(context) {
        var isMiniMode: Boolean = false
        var canStartSwipeDown: () -> Boolean = { true }
        var onSwipeDownMinimize: (() -> Unit)? = null
        var onMiniTapExpand: (() -> Unit)? = null
        @Volatile var hasActivePlayerBounds: Boolean = false
        @Volatile var playerTopPx: Float = 0f
        @Volatile var playerBottomPx: Float = -1f

        private var downX = 0f
        private var downY = 0f
        private var trackingDown = false
        private val triggerThreshold = dp(context, 40f).toFloat()

        fun isTouchInsideVideoPlayerBounds(touchY: Float): Boolean {
            if (isMiniMode) return false
            if (hasActivePlayerBounds) {
                return playerBottomPx > playerTopPx + dp(context, 24f) &&
                    touchY >= playerTopPx &&
                    touchY <= playerBottomPx
            }
            if (!canStartSwipeDown()) return false
            val maxFallbackH = if (width > 0) {
                (width * 9f / 16f).coerceAtMost(height * 0.42f)
            } else {
                dp(context, 200f).toFloat()
            }
            return touchY in 0f..maxFallbackH
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    trackingDown = isTouchInsideVideoPlayerBounds(downY)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (trackingDown && !isMiniMode) {
                        val dy = ev.y - downY
                        val dx = ev.x - downX
                        if (dy > triggerThreshold && dy > kotlin.math.abs(dx) * 1.35f) {
                            trackingDown = false
                            onSwipeDownMinimize?.invoke()
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    trackingDown = false
                }
            }
            return super.onInterceptTouchEvent(ev)
        }
    }

    private class YouTubePlayerBoundsBridge(
        private val onBounds: (visible: Boolean, topNorm: Float, bottomNorm: Float) -> Unit
    ) {
        @JavascriptInterface
        fun onPlayerBounds(visible: Boolean, topNorm: Float, bottomNorm: Float) {
            onBounds(visible, topNorm, bottomNorm)
        }
    }

    fun openFloatingYouTube(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int,
        initialQuery: String? = null,
        autoPlayFirstResult: Boolean = false
    ): FloatingWindowManager.ManagedWindow? {
        val cleanInitialQuery = initialQuery?.trim().orEmpty()
        if (cleanInitialQuery.isNotEmpty() && manager.hasWindow("floating_youtube")) {
            val focused = manager.openOrFocusWindow(
                windowId = "floating_youtube",
                title = context.getString(R.string.floating_window_title_youtube),
                accentColor = accentColor,
                iconRes = android.R.drawable.ic_menu_slideshow,
                requiresTextInput = true
            ) { View(context) to null }
            activeYouTubeQueryLoader?.invoke(cleanInitialQuery, autoPlayFirstResult)
            return focused
        }

        return manager.openOrFocusWindow(
            windowId = "floating_youtube",
            title = context.getString(R.string.floating_window_title_youtube),
            accentColor = accentColor,
            iconRes = android.R.drawable.ic_menu_slideshow,
            requiresTextInput = true
        ) { managed ->
            val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            var isDesktopMode = false
            var isYtAdBlockEnabled = prefs.getBoolean(PREF_YOUTUBE_ADBLOCK, false)
            var isYtVpnEnabled = prefs.getBoolean(PREF_YOUTUBE_VPN, false)
            var pendingAutoPlay = cleanInitialQuery.isNotEmpty() && autoPlayFirstResult
            var isMiniMode = false
            var feedLoaded = false
            fun resolveYouTubeUrl(url: String): String =
                if (isYtVpnEnabled) wrapUrlWithWebProxy(url) else url
            val baseInitialUrl = if (cleanInitialQuery.isNotEmpty()) {
                "https://m.youtube.com/results?search_query=${Uri.encode(cleanInitialQuery)}"
            } else {
                "https://m.youtube.com"
            }
            val initialUrl = resolveYouTubeUrl(baseInitialUrl)

            val rootBox = FrameLayout(context).apply {
                tag = "fw_youtube_root_container"
                setBackgroundColor(Color.parseColor("#0F172A"))
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }

            lateinit var webView: KeepAliveWebView
            lateinit var feedWebView: KeepAliveWebView
            lateinit var playerContainer: SwipeDownPlayerContainer
            lateinit var btnMiniDockPill: TextView
            lateinit var miniControlsBar: LinearLayout
            lateinit var refreshYtMenu: () -> Unit

            fun isYouTubeVideoUrl(url: String?): Boolean {
                if (url.isNullOrBlank()) return false
                return url.contains("youtube.com/watch") ||
                    url.contains("youtu.be/") ||
                    url.contains("youtube.com/shorts/")
            }

            fun preserveYouTubePlaybackForMiniTransition() {
                runCatching {
                    webView.onResume()
                    webView.evaluateJavascript(YOUTUBE_PLAYBACK_KEEPALIVE_JS, null)
                    webView.evaluateJavascript(YOUTUBE_PRESERVE_MINI_PLAYBACK_JS, null)
                    webView.evaluateJavascript(
                        "(function(){var v=document.querySelector('video');if(v&&v.paused&&!v.ended&&(window.__smartDotYtShouldKeepPlaying||v.currentTime>0)){try{v.play();}catch(e){}}})();",
                        null
                    )
                }
            }

            fun expandFromMiniPlayer() {
                isMiniMode = false
                playerContainer.isMiniMode = false
                playerContainer.visibility = View.VISIBLE
                playerContainer.layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.TOP or Gravity.START
                )
                playerContainer.background = null
                playerContainer.elevation = 0f
                feedWebView.visibility = View.GONE
                miniControlsBar.visibility = View.GONE
                btnMiniDockPill.visibility = View.GONE
                playerContainer.bringToFront()
                refreshYtMenu()
            }

            fun enterMiniPlayer() {
                preserveYouTubePlaybackForMiniTransition()
                // Keep feedWebView from stealing input/audio focus during player resize
                feedWebView.isFocusable = false
                feedWebView.isFocusableInTouchMode = false
                isMiniMode = true
                playerContainer.isMiniMode = true
                playerContainer.visibility = View.VISIBLE
                val miniW = dp(context, 164f)
                val miniH = dp(context, 96f)
                val margin = dp(context, 8f)
                playerContainer.layoutParams = FrameLayout.LayoutParams(
                    miniW,
                    miniH,
                    Gravity.BOTTOM or Gravity.END
                ).apply {
                    marginEnd = margin
                    bottomMargin = margin
                }
                playerContainer.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(context, 10f).toFloat()
                    setColor(Color.BLACK)
                    setStroke(dp(context, 1.5f).coerceAtLeast(1), accentColor)
                }
                playerContainer.elevation = dp(context, 10f).toFloat()
                feedWebView.visibility = View.VISIBLE
                btnMiniDockPill.visibility = View.GONE
                miniControlsBar.visibility = View.VISIBLE
                if (rootBox.getChildAt(rootBox.childCount - 1) !== playerContainer) {
                    playerContainer.bringToFront()
                }
                refreshYtMenu()
                preserveYouTubePlaybackForMiniTransition()
                webView.post { preserveYouTubePlaybackForMiniTransition() }
                webView.postDelayed({
                    preserveYouTubePlaybackForMiniTransition()
                    if (isMiniMode && !feedLoaded) {
                        feedLoaded = true
                        feedWebView.loadUrl(resolveYouTubeUrl("https://m.youtube.com"))
                    }
                    feedWebView.isFocusable = true
                    feedWebView.isFocusableInTouchMode = true
                }, 220L)
                webView.postDelayed({ preserveYouTubePlaybackForMiniTransition() }, 450L)
                webView.postDelayed({ preserveYouTubePlaybackForMiniTransition() }, 900L)
                webView.postDelayed({ preserveYouTubePlaybackForMiniTransition() }, 1400L)
            }

            fun closeMiniPlayerToFeed() {
                isMiniMode = false
                playerContainer.isMiniMode = false
                runCatching {
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                }
                if (!feedLoaded) {
                    feedLoaded = true
                    feedWebView.loadUrl(resolveYouTubeUrl("https://m.youtube.com"))
                }
                feedWebView.visibility = View.VISIBLE
                playerContainer.visibility = View.GONE
                miniControlsBar.visibility = View.GONE
                refreshYtMenu()
            }

            fun loadVideoInMainPlayer(videoUrl: String) {
                expandFromMiniPlayer()
                webView.loadUrl(resolveYouTubeUrl(videoUrl))
            }

            webView = KeepAliveWebView(context).apply {
                tag = "fw_youtube_webview"
                setBackgroundColor(Color.WHITE)
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
                configureWebViewCommon(context, this, desktopMode = false)
                settings.apply {
                    userAgentString = MOBILE_USER_AGENT
                    domStorageEnabled = true
                    useWideViewPort = true
                    loadWithOverviewMode = true
                }
                setOnTouchListener(null)
                isNestedScrollingEnabled = true
                overScrollMode = View.OVER_SCROLL_NEVER
                addJavascriptInterface(
                    YouTubePlayerBoundsBridge { visible, topNorm, bottomNorm ->
                        post {
                            playerContainer.hasActivePlayerBounds = true
                            if (visible) {
                                val vw = width.toFloat().coerceAtLeast(1f)
                                playerContainer.playerTopPx = (topNorm * vw).coerceAtLeast(0f)
                                playerContainer.playerBottomPx = (bottomNorm * vw).coerceAtLeast(0f)
                            } else {
                                playerContainer.playerTopPx = 0f
                                playerContainer.playerBottomPx = -1f
                            }
                        }
                    },
                    "SmartDotYtBoundsBridge"
                )
                setOnScrollChangeListener { _, _, _, _, _ ->
                    evaluateJavascript("if(window.__smartDotReportYtBounds)window.__smartDotReportYtBounds();", null)
                }
                webViewClient = object : WebViewClient() {
                    @Deprecated("Deprecated in Java")
                    override fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse? {
                        if (isYtAdBlockEnabled && !url.isNullOrBlank() && isAdDomainUrl(url)) {
                            return emptyAdWebResourceResponse()
                        }
                        @Suppress("DEPRECATION")
                        return super.shouldInterceptRequest(view, url)
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val reqUrl = request?.url?.toString()
                        if (isYtAdBlockEnabled && !reqUrl.isNullOrBlank() && isAdDomainUrl(reqUrl)) {
                            return emptyAdWebResourceResponse()
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        view?.evaluateJavascript(YOUTUBE_PLAYBACK_KEEPALIVE_JS, null)
                        if (isYtAdBlockEnabled && view != null) {
                            view.evaluateJavascript(YOUTUBE_AD_SKIP_JS, null)
                        }
                        if (pendingAutoPlay && view != null && url?.contains("results?search_query=") == true) {
                            pendingAutoPlay = false
                            view.evaluateJavascript(YOUTUBE_AUTOPLAY_FIRST_RESULT_JS, null)
                        }
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onPermissionRequest(request: PermissionRequest?) {
                        if (request == null) return
                        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                        val granted = ArrayList<String>()
                        request.resources.forEach { res ->
                            when (res) {
                                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> {
                                    if (hasMic || res == PermissionRequest.RESOURCE_AUDIO_CAPTURE) {
                                        granted.add(res)
                                    }
                                }
                                PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> granted.add(res)
                                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> {
                                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                                        PackageManager.PERMISSION_GRANTED
                                    ) {
                                        granted.add(res)
                                    }
                                }
                            }
                        }
                        if (granted.isNotEmpty()) {
                            request.grant(granted.toTypedArray())
                        } else {
                            request.deny()
                        }
                    }
                }
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }

            feedWebView = KeepAliveWebView(context).apply {
                tag = "fw_youtube_feed_webview"
                visibility = View.GONE
                setBackgroundColor(Color.WHITE)
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
                configureWebViewCommon(context, this, desktopMode = false)
                settings.apply {
                    userAgentString = MOBILE_USER_AGENT
                    domStorageEnabled = true
                    useWideViewPort = true
                    loadWithOverviewMode = true
                }
                isNestedScrollingEnabled = true
                overScrollMode = View.OVER_SCROLL_NEVER
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val reqUrl = request?.url?.toString()
                        if (isYouTubeVideoUrl(reqUrl)) {
                            loadVideoInMainPlayer(reqUrl!!)
                            return true
                        }
                        return false
                    }

                    @Deprecated("Deprecated in Java")
                    override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                        if (isYouTubeVideoUrl(url)) {
                            loadVideoInMainPlayer(url!!)
                            return true
                        }
                        return false
                    }

                    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                        super.doUpdateVisitedHistory(view, url, isReload)
                        if (isYouTubeVideoUrl(url)) {
                            val target = url!!
                            view?.post {
                                if (view.canGoBack()) view.goBack()
                                loadVideoInMainPlayer(target)
                            }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse? {
                        if (isYtAdBlockEnabled && !url.isNullOrBlank() && isAdDomainUrl(url)) {
                            return emptyAdWebResourceResponse()
                        }
                        @Suppress("DEPRECATION")
                        return super.shouldInterceptRequest(view, url)
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val reqUrl = request?.url?.toString()
                        if (isYtAdBlockEnabled && !reqUrl.isNullOrBlank() && isAdDomainUrl(reqUrl)) {
                            return emptyAdWebResourceResponse()
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (isYtAdBlockEnabled && view != null) {
                            view.evaluateJavascript(YOUTUBE_AD_SKIP_JS, null)
                        }
                    }
                }
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }

            btnMiniDockPill = TextView(context).apply {
                tag = "fw_youtube_mini_toggle"
                text = "▽ Mini"
                contentDescription = "Minimize to Mini-Player"
                visibility = View.GONE
                textSize = 10.5f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(dp(context, 8f), dp(context, 3f), dp(context, 8f), dp(context, 3f))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(context, 12f).toFloat()
                    setColor(Color.parseColor("#B30F172A"))
                    setStroke(1, accentColor)
                }
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    dp(context, 24f),
                    Gravity.TOP or Gravity.END
                ).apply {
                    topMargin = dp(context, 6f)
                    marginEnd = dp(context, 6f)
                }
                setOnClickListener {
                    enterMiniPlayer()
                }
            }

            val btnMiniExpand = TextView(context).apply {
                tag = "fw_youtube_mini_expand"
                text = "⤢"
                contentDescription = "Expand Video"
                textSize = 12.5f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(context, 26f), dp(context, 24f)).apply {
                    marginEnd = dp(context, 2f)
                }
                setOnClickListener {
                    expandFromMiniPlayer()
                }
            }

            val btnMiniClose = TextView(context).apply {
                tag = "fw_youtube_mini_close"
                text = "✕"
                contentDescription = "Close Mini-Player"
                textSize = 11.5f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(Color.parseColor("#FCA5A5"))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(context, 24f), dp(context, 24f))
                setOnClickListener {
                    closeMiniPlayerToFeed()
                }
            }

            miniControlsBar = LinearLayout(context).apply {
                tag = "fw_youtube_mini_controls"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
                setPadding(dp(context, 3f), dp(context, 1f), dp(context, 3f), dp(context, 1f))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(context, 10f).toFloat()
                    setColor(Color.parseColor("#CC0F172A"))
                }
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                ).apply {
                    topMargin = dp(context, 3f)
                    marginEnd = dp(context, 3f)
                }
                addView(btnMiniExpand)
                addView(btnMiniClose)
            }

            playerContainer = SwipeDownPlayerContainer(context).apply {
                tag = "fw_youtube_player_container"
                clipToOutline = true
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                canStartSwipeDown = {
                    isYouTubeVideoUrl(webView.url) &&
                        webView.url?.contains("results?search_query=") != true &&
                        webView.scrollY <= 4
                }
                onSwipeDownMinimize = { enterMiniPlayer() }
                onMiniTapExpand = { expandFromMiniPlayer() }
                addView(webView)
                addView(btnMiniDockPill)
                addView(miniControlsBar)
            }

            rootBox.addView(feedWebView)
            rootBox.addView(playerContainer)

            activeYouTubeQueryLoader = { query, autoPlay ->
                val clean = query.trim()
                if (clean.isNotEmpty()) {
                    val encoded = Uri.encode(clean)
                    webView.post {
                        expandFromMiniPlayer()
                        pendingAutoPlay = autoPlay
                        webView.evaluateJavascript("window.__smartDotYtAutoPlayDone = false;", null)
                        webView.loadUrl(resolveYouTubeUrl("https://m.youtube.com/results?search_query=$encoded"))
                    }
                }
            }

            var ytMenuInitialized = false
            refreshYtMenu = {
                val modeLabel = if (isDesktopMode) "Mode: Desktop" else "Mode: Mobile"
                val miniLabel = if (isMiniMode) "⤢ Expand Player" else "▽ Mini-Player"
                val adLabel = if (isYtAdBlockEnabled) "🛡 Ad-Block: ON" else "🛡 Ad-Block: OFF"
                val adColor = if (isYtAdBlockEnabled) Color.parseColor("#34D399") else Color.parseColor("#94A3B8")
                val vpnLabel = if (isYtVpnEnabled) "🔒 VPN: ON" else "🔓 VPN: OFF"
                val vpnColor = if (isYtVpnEnabled) Color.parseColor("#38BDF8") else Color.parseColor("#94A3B8")
                if (ytMenuInitialized) {
                    managed.updateMenuItemLabel("fw_youtube_mode_toggle", modeLabel, accentColor)
                    managed.updateMenuItemLabel("fw_youtube_adblock_toggle", adLabel, adColor)
                    managed.updateMenuItemLabel("fw_youtube_vpn_toggle", vpnLabel, vpnColor)
                    managed.updateMenuItemLabel("fw_youtube_menu_mini_toggle", miniLabel, accentColor)
                } else {
                    ytMenuInitialized = true
                    managed.setMenuItems(
                        listOf(
                            FloatingWindowManager.WindowMenuItem("back", "← Go back", "fw_youtube_back") {
                                if (isMiniMode) {
                                    if (feedWebView.canGoBack()) feedWebView.goBack()
                                } else if (webView.canGoBack()) {
                                    webView.goBack()
                                }
                            },
                            FloatingWindowManager.WindowMenuItem("forward", "→ Go forward", "fw_youtube_forward") {
                                if (isMiniMode) {
                                    if (feedWebView.canGoForward()) feedWebView.goForward()
                                } else if (webView.canGoForward()) {
                                    webView.goForward()
                                }
                            },
                            FloatingWindowManager.WindowMenuItem("reload", "↻ Reload", "fw_youtube_reload") {
                                if (isMiniMode) feedWebView.reload() else webView.reload()
                            },
                            FloatingWindowManager.WindowMenuItem(
                                id = "mini_toggle",
                                label = miniLabel,
                                tag = "fw_youtube_menu_mini_toggle",
                                textColor = accentColor
                            ) {
                                if (isMiniMode) expandFromMiniPlayer() else enterMiniPlayer()
                            },
                            FloatingWindowManager.WindowMenuItem(
                                id = "voice_song_search",
                                label = "🎤 Find Song (In-App)",
                                tag = "fw_youtube_voice_song_search",
                                textColor = accentColor
                            ) {
                                openFloatingSongListener(
                                    context = context,
                                    manager = manager,
                                    accentColor = accentColor
                                ) { recognizedSong ->
                                    activeYouTubeQueryLoader?.invoke(recognizedSong, false)
                                        ?: openFloatingYouTube(
                                            context = context,
                                            manager = manager,
                                            accentColor = accentColor,
                                            initialQuery = recognizedSong,
                                            autoPlayFirstResult = false
                                        )
                                }
                            },
                            FloatingWindowManager.WindowMenuItem(
                                id = "yt_adblock_toggle",
                                label = adLabel,
                                tag = "fw_youtube_adblock_toggle",
                                closeOnTap = false,
                                textColor = adColor
                            ) {
                                isYtAdBlockEnabled = !isYtAdBlockEnabled
                                prefs.edit().putBoolean(PREF_YOUTUBE_ADBLOCK, isYtAdBlockEnabled).apply()
                                webView.reload()
                                if (feedLoaded) feedWebView.reload()
                                refreshYtMenu()
                            },
                            FloatingWindowManager.WindowMenuItem(
                                id = "yt_vpn_toggle",
                                label = vpnLabel,
                                tag = "fw_youtube_vpn_toggle",
                                closeOnTap = false,
                                textColor = vpnColor
                            ) {
                                isYtVpnEnabled = !isYtVpnEnabled
                                prefs.edit().putBoolean(PREF_YOUTUBE_VPN, isYtVpnEnabled).apply()
                                val targetBase = if (isDesktopMode) "https://www.youtube.com" else "https://m.youtube.com"
                                val curMain = webView.url?.takeIf {
                                    it.isNotBlank() && it != "about:blank" &&
                                        !it.contains("translate.google.com/translate") && !it.contains(".translate.goog")
                                } ?: targetBase
                                webView.loadUrl(resolveYouTubeUrl(curMain))
                                if (feedLoaded) {
                                    feedWebView.loadUrl(resolveYouTubeUrl("https://m.youtube.com"))
                                }
                                refreshYtMenu()
                                Toast.makeText(
                                    context,
                                    if (isYtVpnEnabled) "YouTube VPN Proxy ON" else "YouTube VPN Proxy OFF",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            FloatingWindowManager.WindowMenuItem("copy_url", "📋 Copy URL", "fw_youtube_copy_url") {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("YouTube URL", webView.url ?: "https://m.youtube.com"))
                                Toast.makeText(context, "URL copied", Toast.LENGTH_SHORT).show()
                            },
                            FloatingWindowManager.WindowMenuItem(
                                id = "mode_toggle",
                                label = modeLabel,
                                tag = "fw_youtube_mode_toggle",
                                textColor = accentColor
                            ) {
                                isDesktopMode = !isDesktopMode
                                if (isDesktopMode) {
                                    webView.settings.userAgentString = DESKTOP_USER_AGENT
                                    webView.settings.useWideViewPort = true
                                    webView.loadUrl(resolveYouTubeUrl("https://www.youtube.com"))
                                } else {
                                    webView.settings.userAgentString = MOBILE_USER_AGENT
                                    webView.settings.domStorageEnabled = true
                                    webView.settings.useWideViewPort = true
                                    webView.loadUrl(resolveYouTubeUrl("https://m.youtube.com"))
                                }
                                expandFromMiniPlayer()
                                refreshYtMenu()
                            }
                        )
                    )
                }
            }
            refreshYtMenu()

            managed.onBackPressed = {
                if (isMiniMode) {
                    if (feedWebView.canGoBack()) {
                        feedWebView.goBack()
                        true
                    } else {
                        expandFromMiniPlayer()
                        true
                    }
                } else if (playerContainer.visibility != View.VISIBLE && feedWebView.canGoBack()) {
                    feedWebView.goBack()
                    true
                } else if (webView.canGoBack()) {
                    webView.goBack()
                    true
                } else {
                    false
                }
            }

            webView.loadUrl(initialUrl)

            val cleanup: () -> Unit = {
                activeYouTubeQueryLoader = null
                runCatching {
                    webView.stopLoading()
                    webView.destroy()
                }
                runCatching {
                    feedWebView.stopLoading()
                    feedWebView.destroy()
                }
            }
            rootBox to cleanup
        }
    }

    internal val SONG_RECOGNIZER_JS = """
        (function() {
            var ignoredTerms = [
                'aha music', 'aha-music', 'identify songs', 'song identifier', 'browser', 'extension',
                'microphone', 'listening', 'start', 'stop', 'privacy', 'cookie', 'download', 'chrome',
                'firefox', 'edge', 'pricing', 'upgrade', 'subscribe', 'sign in', 'log in',
                'what song is this', 'search a song', 'play, sing, or hum', 'sing, or hum',
                'try again', 'hum to search', 'google', 'skip to main', 'filters',
                'music recognition', 'click to identify', 'recognize music', 'no result',
                'not found', 'couldn\'t recognize', 'sample song', 'demo', 'example',
                'how it works', 'faq', 'powered by', 'acrcloud', 'advertisement',
                'view details', 'song details', 'track details', 'listen on', 'release date',
                'confidence', 'record', 'tap to record', 'click to record'
            ];
            var adBlockedTokens = [
                'extension', 'chrome', 'firefox', 'edge', 'download', 'install', 'pricing',
                'upgrade', 'login', 'sign', 'cookie', 'privacy', 'terms', 'demo', 'sample',
                'example', 'youtube', 'spotify', 'apple', 'shazam', 'ad-', 'ads', 'banner',
                'promo', 'sponsor', 'menu', 'nav', 'header', 'footer'
            ];
            function isIgnoredText(t) {
                var low = (t || '').trim().toLowerCase();
                if (low.length < 2 || low.length > 110) return true;
                if (/^\d{1,2}:\d{2}$/.test(low) || /^\d+%$/.test(low)) return true;
                for (var i = 0; i < ignoredTerms.length; i++) {
                    if (low === ignoredTerms[i] || low.indexOf(ignoredTerms[i]) !== -1) return true;
                }
                return false;
            }
            function cleanSongQuery(raw) {
                return (raw || '')
                    .replace(/\s*[-–—|•]+\s*/g, ' ')
                    .replace(/\s*\/\s*/g, ' ')
                    .replace(/\s+/g, ' ')
                    .trim();
            }
            function isAdOrPromoElement(el) {
                if (!el) return true;
                if (el.tagName === 'A' && el.getAttribute('href')) {
                    var href = (el.getAttribute('href') || '').toLowerCase();
                    if (href.indexOf('http') === 0 || href.indexOf('/') === 0) return true;
                }
                var cur = el;
                var depth = 0;
                while (cur && depth < 5) {
                    var meta = ((cur.tagName || '') + ' ' + (cur.id || '') + ' ' + (cur.className || '') + ' ' + (cur.getAttribute && cur.getAttribute('href') || '')).toLowerCase();
                    for (var k = 0; k < adBlockedTokens.length; k++) {
                        if (meta.indexOf(adBlockedTokens[k]) !== -1) return true;
                    }
                    if (cur.tagName === 'NAV' || cur.tagName === 'HEADER' || cur.tagName === 'FOOTER') return true;
                    cur = cur.parentElement;
                    depth++;
                }
                return false;
            }
            function isVisibleControl(el) {
                if (!el) return false;
                var r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                return !!(r && r.width >= 20 && r.height >= 20);
            }
            function isStopOrActiveControl(el) {
                if (!el) return false;
                var label = ((el.textContent || '') + ' ' + (el.getAttribute && el.getAttribute('aria-label') || '') + ' ' + (el.className || '')).toLowerCase();
                return label.indexOf('stop') !== -1 || label.indexOf('listening') !== -1 || label.indexOf('recording') !== -1 || label.indexOf('analyzing') !== -1;
            }
            function isListeningActive() {
                var nodes = document.querySelectorAll('button, [role="button"], .btn, #record, #recordBtn, .record-btn, [id*="status" i], [class*="status" i]');
                for (var i = 0; i < nodes.length; i++) {
                    var n = nodes[i];
                    if (isAdOrPromoElement(n) || !isVisibleControl(n)) continue;
                    var txt = ((n.textContent || '') + ' ' + (n.getAttribute && n.getAttribute('aria-label') || '')).toLowerCase();
                    if (txt.indexOf('stop') !== -1 || txt.indexOf('recording') !== -1 || txt.indexOf('listening') !== -1 || txt.indexOf('analyzing') !== -1) {
                        return true;
                    }
                }
                return false;
            }
            function collectPreExistingTitles() {
                var map = {};
                var nodes = document.querySelectorAll('h1, h2, h3, h4, h5, .song-title, .track-title, .result-title, .song-name, .track-name, [class*="title"], [class*="song"], [class*="track"]');
                for (var i = 0; i < nodes.length; i++) {
                    var txt = (nodes[i].textContent || '').trim();
                    if (txt) map[txt] = true;
                }
                return map;
            }
            function triggerClick(el) {
                try { el.click(); } catch (_) {}
                try {
                    el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));
                } catch (_) {}
            }
            window.__smartDotForceTapListen = function() {
                if (!window.__smartDotPreListenTexts) {
                    window.__smartDotPreListenTexts = collectPreExistingTitles();
                }
                window.__smartDotResultEmitted = false;
                if (isListeningActive()) {
                    window.__smartDotListenTriggeredAt = window.__smartDotListenTriggeredAt || Date.now();
                    return true;
                }
                var selectors = [
                    '#record',
                    '#recordBtn',
                    '.record-btn',
                    '[data-action="record"]',
                    'button[id*="record" i]',
                    'button[class*="record" i]',
                    '[role="button"][class*="record" i]',
                    'button[class*="mic" i]',
                    '[role="button"][class*="mic" i]',
                    'button[aria-label*="record" i]',
                    'button[aria-label*="identify" i]',
                    'button[aria-label*="microphone" i]',
                    'button[aria-label*="Search a song" i]',
                    'button[aria-label*="Listen" i]',
                    'button[class*="listen" i]'
                ];
                for (var s = 0; s < selectors.length; s++) {
                    var el = document.querySelector(selectors[s]);
                    if (el && !isAdOrPromoElement(el) && isVisibleControl(el) && !isStopOrActiveControl(el)) {
                        var elLabel = ((el.textContent || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('title') || '') + ' ' + (el.id || '') + ' ' + (el.className || '')).toLowerCase();
                        if (elLabel.indexOf('hum') !== -1 || elLabel.indexOf('sing') !== -1) continue;
                        window.__smartDotListenTriggeredAt = window.__smartDotListenTriggeredAt || Date.now();
                        triggerClick(el);
                        if (window.SmartDotSongBridge) {
                            window.SmartDotSongBridge.onListeningState('Listening to music audio...');
                        }
                        return true;
                    }
                }
                var allButtons = document.querySelectorAll('button, [role="button"], .btn, a.btn, [onclick]');
                for (var b = 0; b < allButtons.length; b++) {
                    var btn = allButtons[b];
                    if (isAdOrPromoElement(btn) || !isVisibleControl(btn) || isStopOrActiveControl(btn)) continue;
                    var label = ((btn.textContent || '') + ' ' + (btn.getAttribute('aria-label') || '') + ' ' + (btn.getAttribute('title') || '') + ' ' + (btn.id || '') + ' ' + (btn.className || '')).toLowerCase();
                    if (label.indexOf('hum') !== -1 || label.indexOf('sing') !== -1) continue;
                    if (label.indexOf('record') !== -1 ||
                        label.indexOf('search a song') !== -1 ||
                        label.indexOf('identify') !== -1 ||
                        label.indexOf('listen') !== -1 ||
                        label.indexOf('start') !== -1 ||
                        label.indexOf('mic') !== -1) {
                        window.__smartDotListenTriggeredAt = window.__smartDotListenTriggeredAt || Date.now();
                        triggerClick(btn);
                        if (window.SmartDotSongBridge) {
                            window.SmartDotSongBridge.onListeningState('Listening to music audio...');
                        }
                        return true;
                    }
                }
                return false;
            };
            if (window.__smartDotSongObserverInstalled) {
                window.__smartDotForceTapListen();
                return;
            }
            window.__smartDotSongObserverInstalled = true;
            window.__smartDotPreListenTexts = collectPreExistingTitles();
            window.__smartDotListenTriggeredAt = 0;
            window.__smartDotResultEmitted = false;
            var tapAttempts = 0;
            function tryTapListen() {
                if (window.__smartDotResultEmitted || isListeningActive() || tapAttempts >= 8) return;
                tapAttempts++;
                window.__smartDotForceTapListen();
            }
            function emitIdentifiedSong(rawSong) {
                if (window.__smartDotResultEmitted) return false;
                var clean = cleanSongQuery(rawSong);
                if (!clean || clean.length < 2 || isIgnoredText(clean)) return false;
                window.__smartDotResultEmitted = true;
                if (window.SmartDotSongBridge) {
                    window.SmartDotSongBridge.onSongIdentified(clean);
                }
                return true;
            }
            function extractFromViewDetailsAnchor() {
                var preMap = window.__smartDotPreListenTexts || {};
                var actionEls = document.querySelectorAll('a, button, span, div, p');
                for (var i = 0; i < actionEls.length; i++) {
                    var el = actionEls[i];
                    var txt = (el.textContent || '').trim().toLowerCase();
                    if (txt !== 'view details' && txt !== 'song details' && txt !== 'track details') continue;
                    var card = el.parentElement;
                    var depth = 0;
                    while (card && depth < 4) {
                        var headings = card.querySelectorAll('h1, h2, h3, h4, h5, h6, strong, b, .song-title, .track-title, .title, p, div');
                        for (var h = 0; h < headings.length; h++) {
                            var candEl = headings[h];
                            if (candEl === el || candEl.contains(el)) continue;
                            if (isAdOrPromoElement(candEl)) continue;
                            var raw = (candEl.textContent || '').replace(/\s+/g, ' ').trim();
                            if (!raw || preMap[raw] || isIgnoredText(raw)) continue;
                            if (raw.length >= 2 && raw.length <= 100) {
                                var artistEl = card.querySelector('.song-artist, .artist-name, [class*="artist"]');
                                var artistRaw = (artistEl && candEl !== artistEl && !isAdOrPromoElement(artistEl))
                                    ? (artistEl.textContent || '').trim() : '';
                                var combined = (artistRaw && !isIgnoredText(artistRaw) && raw.toLowerCase().indexOf(artistRaw.toLowerCase()) === -1)
                                    ? (raw + ' ' + artistRaw) : raw;
                                if (emitIdentifiedSong(combined)) return true;
                            }
                        }
                        card = card.parentElement;
                        depth++;
                    }
                }
                return false;
            }
            function scanSongResult() {
                if (window.__smartDotResultEmitted) return true;
                if (!window.__smartDotListenTriggeredAt && !isListeningActive()) return false;
                if (window.__smartDotListenTriggeredAt && Date.now() - window.__smartDotListenTriggeredAt < 1800) return false;
                if (extractFromViewDetailsAnchor()) return true;
                var nodes = document.querySelectorAll(
                    '.song-title, .track-title, .result-title, .song-name, .track-name, ' +
                    '[class*="song-name"], [class*="track-name"], [class*="songTitle"], [class*="trackTitle"], ' +
                    '[class*="result"] h1, [class*="result"] h2, [class*="result"] h3, [class*="result"] h4, ' +
                    '[data-attrid="title"] span, [data-attrid*="song"] .PZPZlf, .SPZz6b h2'
                );
                var preMap = window.__smartDotPreListenTexts || {};
                for (var i = 0; i < nodes.length; i++) {
                    var node = nodes[i];
                    if (isAdOrPromoElement(node) || !isVisibleControl(node)) continue;
                    var txt = (node.textContent || '').replace(/\s+/g, ' ').trim();
                    if (txt && !preMap[txt] && !isIgnoredText(txt)) {
                        var card = node.closest ? (node.closest('[class*="result"], [class*="song"], [class*="track"], .card, section, div') || node.parentElement) : node.parentElement;
                        var artistEl = card ? card.querySelector('.song-artist, .artist-name, [class*="artist"], [data-attrid*="artist"] .LrzXr') : null;
                        var artist = (artistEl && !isAdOrPromoElement(artistEl)) ? (artistEl.textContent || '').trim() : '';
                        var full = (artist && !isIgnoredText(artist) && txt.toLowerCase().indexOf(artist.toLowerCase()) === -1)
                            ? (txt + ' ' + artist) : txt;
                        if (emitIdentifiedSong(full)) return true;
                    }
                }
                return false;
            }
            tryTapListen();
            setTimeout(tryTapListen, 120);
            try {
                var mo = new MutationObserver(function() {
                    tryTapListen();
                    scanSongResult();
                });
                mo.observe(document.body || document.documentElement, { childList: true, subtree: true, characterData: true });
            } catch (_) {}
            setInterval(function() {
                tryTapListen();
                scanSongResult();
            }, 500);
        })();
    """.trimIndent()

    internal class SongRecognitionBridge(
        private val mainHandler: Handler,
        private val onState: (String) -> Unit,
        private val onIdentified: (String) -> Unit
    ) {
        @JavascriptInterface
        fun onListeningState(state: String?) {
            val clean = state?.trim().orEmpty()
            if (clean.isNotEmpty()) {
                mainHandler.post { onState(clean) }
            }
        }

        @JavascriptInterface
        fun onSongIdentified(songTitleAndArtist: String?) {
            val clean = songTitleAndArtist?.trim().orEmpty()
            if (clean.isNotEmpty()) {
                mainHandler.post { onIdentified(clean) }
            }
        }
    }

    fun getFindSongTarget(context: Context): String {
        val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(PREF_FIND_SONG_TARGET, "youtube") ?: "youtube"
        return if (raw == "google") "google" else "youtube"
    }

    fun setFindSongTarget(context: Context, target: String) {
        val clean = if (target == "google") "google" else "youtube"
        context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(PREF_FIND_SONG_TARGET, clean)
            .apply()
    }

    fun openRecognizedSongInFloatingTarget(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int,
        query: String
    ): FloatingWindowManager.ManagedWindow? {
        val clean = query.trim()
        if (clean.isEmpty()) return null
        return if (getFindSongTarget(context) == "google") {
            openFloatingBrowser(
                context = context,
                manager = manager,
                accentColor = accentColor,
                initialUrl = SelectionToolbarHelper.buildBrowserSearchOrOpenUrl(clean),
                navigateIfOpen = false,
                stackNewInstance = true
            )
        } else {
            openFloatingYouTube(
                context = context,
                manager = manager,
                accentColor = accentColor,
                initialQuery = clean,
                autoPlayFirstResult = false
            )
        }
    }

    fun createGoogleSongSearchIntent(context: Context): Intent? {
        val pm = context.packageManager
        val candidates = listOf(
            Intent("com.google.android.googlequicksearchbox.MUSIC_SEARCH").apply {
                setPackage(SelectionToolbarHelper.GOOGLE_APP_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent("com.google.android.googlequicksearchbox.action.MUSIC_SEARCH").apply {
                setPackage(SelectionToolbarHelper.GOOGLE_APP_PACKAGE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent("com.google.android.googlequicksearchbox.MUSIC_SEARCH").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (intent in candidates) {
            val resolvedList = runCatching { pm.queryIntentActivities(intent, 0) }.getOrNull().orEmpty()
            val hasExported = resolvedList.any { it.activityInfo == null || it.activityInfo.exported }
            if (hasExported || (resolvedList.isEmpty() && intent.resolveActivity(pm) != null)) {
                return intent
            }
        }
        return null
    }

    private fun releaseConflictingMicAndFocus(context: Context) {
        runCatching {
            if (AudioRecorderHelper.isRecording) {
                AudioRecorderHelper.stopRecording(context, showToasts = false)
            }
            if (FloatingAudioRecorder.state == FloatingAudioRecorder.RecorderState.RECORDING &&
                FloatingAudioRecorder.isMicEnabled
            ) {
                FloatingAudioRecorder.togglePauseResume()
            }
        }
        runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            @Suppress("DEPRECATION")
            am?.abandonAudioFocus(null)
        }
    }

    private var googleSongPollRunnable: Runnable? = null

    private fun startGoogleSongResultWatcher(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int
    ) {
        val handler = Handler(Looper.getMainLooper())
        googleSongPollRunnable?.let { handler.removeCallbacks(it) }
        val startMs = android.os.SystemClock.uptimeMillis()
        val ignoredGoogleUiText = setOf(
            "what song is this", "search a song", "play, sing, or hum", "hum to search",
            "listening", "listening...", "try again", "google", "discover", "search",
            "home", "back", "recents", "share", "copy", "close", "filters", "videos",
            "lyrics", "overview", "listen"
        )
        val runnable = object : Runnable {
            override fun run() {
                val elapsed = android.os.SystemClock.uptimeMillis() - startMs
                if (elapsed > 25_000L) {
                    googleSongPollRunnable = null
                    return
                }
                val a11y = SmartDotAccessibilityService.instance
                if (elapsed > 2500L && a11y != null) {
                    val pkg = a11y.rootInActiveWindow?.packageName?.toString().orEmpty()
                    if (pkg == SelectionToolbarHelper.GOOGLE_APP_PACKAGE ||
                        pkg == SelectionToolbarHelper.SEARCH_LITE_PACKAGE
                    ) {
                        val nodes = runCatching { a11y.extractVisibleScreenTextNodes() }.getOrNull().orEmpty()
                        val stillListening = nodes.any {
                            val t = it.text.lowercase(Locale.ROOT)
                            t == "listening" || t == "listening..." || t.contains("play, sing, or hum")
                        }
                        val hasResultIndicator = !stillListening && nodes.any {
                            val t = it.text.lowercase(Locale.ROOT)
                            t.contains("lyrics") || t.contains("youtube") || t.contains("listen on") || t.contains("artist")
                        }
                        if (hasResultIndicator) {
                            val titleNode = nodes.firstOrNull { n ->
                                val clean = n.text.trim()
                                val low = clean.lowercase(Locale.ROOT)
                                clean.length in 3..80 &&
                                    !ignoredGoogleUiText.contains(low) &&
                                    !low.startsWith("search") &&
                                    !low.startsWith("play,") &&
                                    !low.contains("google") &&
                                    !low.contains("match") &&
                                    !low.endsWith("%")
                            }
                            if (titleNode != null) {
                                googleSongPollRunnable = null
                                openRecognizedSongInFloatingTarget(context, manager, accentColor, titleNode.text)
                                return
                            }
                        }
                    }
                }
                handler.postDelayed(this, 850L)
            }
        }
        googleSongPollRunnable = runnable
        handler.postDelayed(runnable, 1800L)
    }

    private fun buildCenteredSongBounds(context: Context): Rect {
        val dm = context.resources.displayMetrics
        val density = dm.density.coerceAtLeast(1f)
        val screenW = dm.widthPixels.coerceAtLeast((360 * density).toInt())
        val screenH = dm.heightPixels.coerceAtLeast((640 * density).toInt())
        val compactW = (300 * density).toInt().coerceAtMost((screenW * 0.90f).toInt())
        val compactH = (420 * density).toInt().coerceAtMost((screenH * 0.78f).toInt())
        val left = ((screenW - compactW) / 2).coerceAtLeast(0)
        val top = ((screenH - compactH) / 2).coerceAtLeast(0)
        return Rect(left, top, left + compactW, top + compactH)
    }

    /**
     * Launches Find Song strictly inside a compact centered floating mini-window so any underlying
     * background app stays uninterrupted: uses freeform ActivityOptions.setLaunchBounds on Android N+
     * devices supporting FEATURE_FREEFORM_WINDOW_MANAGEMENT, and otherwise runs SmartDot's own
     * compact centered TYPE_APPLICATION_OVERLAY Floating Song Listener directly on top.
     */
    fun launchFindSong(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int
    ) {
        val hasMic = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            MediaPermissionActivity.launchPermissionPrompt(
                context = context,
                permissions = arrayOf(Manifest.permission.RECORD_AUDIO)
            ) { granted ->
                if (granted) {
                    Handler(Looper.getMainLooper()).post {
                        launchFindSong(context, manager, accentColor)
                    }
                } else {
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(
                            context,
                            "Microphone permission is required for Find Song",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            return
        }

        releaseConflictingMicAndFocus(context)

        val supportsFreeform = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)
        if (supportsFreeform) {
            val googleSongIntent = createGoogleSongSearchIntent(context)
            if (googleSongIntent != null) {
                val optionsBundle = ActivityOptions.makeBasic()
                    .setLaunchBounds(buildCenteredSongBounds(context))
                    .toBundle()
                val started = runCatching {
                    context.startActivity(googleSongIntent, optionsBundle)
                    true
                }.getOrDefault(false)
                if (started) {
                    startGoogleSongResultWatcher(context, manager, accentColor)
                    Toast.makeText(context, "Listening in floating window...", Toast.LENGTH_SHORT).show()
                    return
                }
            }
        }

        openFloatingSongListener(context, manager, accentColor)
    }

    /**
     * 100% In-App Floating Song Listener using true audio-listening WebView (AHA Music) with
     * RESOURCE_AUDIO_CAPTURE mic permission auto-grant + compact centered overlay card. Never launches
     * any full-screen Google App Activity that pushes background apps away; recognized song titles
     * immediately open & auto-play in Floating YouTube or Floating Google as configured.
     */
    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    @JvmOverloads
    fun openFloatingSongListener(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int,
        onRecognizedSong: ((String) -> Unit)? = null
    ): FloatingWindowManager.ManagedWindow? {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val centeredRect = buildCenteredSongBounds(context)
        return manager.openOrFocusWindow(
            windowId = "floating_song_listener",
            title = "Find Song",
            accentColor = accentColor,
            iconRes = android.R.drawable.ic_btn_speak_now,
            requiresTextInput = false
        ) { managed ->
            val compactW = centeredRect.width()
            val compactH = centeredRect.height()
            managed.layoutParams.width = compactW
            managed.layoutParams.height = compactH
            managed.layoutParams.x = centeredRect.left
            managed.layoutParams.y = centeredRect.top
            managed.savedBounds.width = compactW
            managed.savedBounds.height = compactH
            managed.savedBounds.x = centeredRect.left
            managed.savedBounds.y = centeredRect.top
            managed.rootView.post {
                runCatching {
                    val wm = context.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
                    wm?.updateViewLayout(managed.rootView, managed.layoutParams)
                }
            }

            val rootCol = LinearLayout(context).apply {
                tag = "fw_song_listener_root"
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
            }

            val topStatusRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (6 * density).toInt() }
            }

            val waveRow = LinearLayout(context).apply {
                tag = "fw_song_wave_row"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    (24 * density).toInt()
                ).apply { marginEnd = (8 * density).toInt() }
            }
            val baseHeights = intArrayOf(8, 14, 22, 14, 8)
            val waveBars = List(5) { idx ->
                View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 3f * density
                        setColor(accentColor)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        (4 * density).toInt(),
                        (baseHeights[idx] * density).toInt()
                    ).apply {
                        marginStart = (2 * density).toInt()
                        marginEnd = (2 * density).toInt()
                    }
                    waveRow.addView(this)
                }
            }

            val statusCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvStatus = TextView(context).apply {
                tag = "fw_song_status"
                text = "Listening for nearby music..."
                textSize = 12.5f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val tvPartial = TextView(context).apply {
                tag = "fw_song_partial"
                text = "Tap Listen below & hold near playing song"
                textSize = 10.5f
                setTextColor(Color.parseColor("#94A3B8"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            statusCol.addView(tvStatus)
            statusCol.addView(tvPartial)
            topStatusRow.addView(waveRow)
            topStatusRow.addView(statusCol)

            val animHandler = Handler(Looper.getMainLooper())
            var isClosed = false
            var animPhase = 0
            val rmsLevel = 0.65f

            val waveRunnable = object : Runnable {
                override fun run() {
                    if (isClosed) return
                    animPhase = (animPhase + 1) % 360
                    waveBars.forEachIndexed { idx, bar ->
                        val pulse = kotlin.math.abs(kotlin.math.sin((animPhase + idx * 32) * 0.14)).toFloat()
                        val hDp = (6f + (14f * pulse * (0.5f + rmsLevel))).coerceIn(6f, 22f)
                        val lp = bar.layoutParams
                        lp.height = (hDp * density).toInt()
                        bar.layoutParams = lp
                    }
                    animHandler.postDelayed(this, 90L)
                }
            }
            animHandler.post(waveRunnable)

            fun handleSongRecognized(query: String) {
                if (isClosed) return
                val clean = query.trim()
                if (clean.isEmpty()) return
                isClosed = true
                tvStatus.text = "Searching \"$clean\"..."
                manager.closeWindow("floating_song_listener")
                if (onRecognizedSong != null) {
                    onRecognizedSong.invoke(clean)
                } else {
                    openRecognizedSongInFloatingTarget(
                        context = context,
                        manager = manager,
                        accentColor = accentColor,
                        query = clean
                    )
                }
            }

            val songWebView = KeepAliveWebView(context).apply {
                tag = "fw_song_recognizer_webview"
                configureWebViewCommon(context, this, desktopMode = false)
                settings.userAgentString = MOBILE_USER_AGENT
                settings.mediaPlaybackRequiresUserGesture = false
                setOnTouchListener { v, ev ->
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        manager.ensureInputFocusFlags(managed)
                        v.isFocusable = true
                        v.isFocusableInTouchMode = true
                        v.requestFocus()
                    }
                    false
                }
                addJavascriptInterface(
                    SongRecognitionBridge(
                        mainHandler = animHandler,
                        onState = { st -> tvStatus.text = st },
                        onIdentified = { song -> handleSongRecognized(song) }
                    ),
                    "SmartDotSongBridge"
                )
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val reqUrl = request?.url?.toString().orEmpty()
                        if (reqUrl.isNotBlank() && isAdDomainUrl(reqUrl)) return true
                        return !(reqUrl.isEmpty() ||
                            reqUrl.startsWith("http://", ignoreCase = true) ||
                            reqUrl.startsWith("https://", ignoreCase = true) ||
                            reqUrl.startsWith("about:", ignoreCase = true))
                    }

                    @Deprecated("Deprecated in Java")
                    override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                        val reqUrl = url.orEmpty()
                        if (reqUrl.isNotBlank() && isAdDomainUrl(reqUrl)) return true
                        return !(reqUrl.isEmpty() ||
                            reqUrl.startsWith("http://", ignoreCase = true) ||
                            reqUrl.startsWith("https://", ignoreCase = true) ||
                            reqUrl.startsWith("about:", ignoreCase = true))
                    }

                    @Deprecated("Deprecated in Java")
                    override fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse? {
                        if (!url.isNullOrBlank() && isAdDomainUrl(url)) {
                            return emptyAdWebResourceResponse()
                        }
                        @Suppress("DEPRECATION")
                        return super.shouldInterceptRequest(view, url)
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val reqUrl = request?.url?.toString()
                        if (!reqUrl.isNullOrBlank() && isAdDomainUrl(reqUrl)) {
                            return emptyAdWebResourceResponse()
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        view?.evaluateJavascript(SONG_RECOGNIZER_JS, null)
                        view?.postDelayed({
                            if (!isClosed) view.evaluateJavascript(SONG_RECOGNIZER_JS, null)
                        }, 250L)
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onPermissionRequest(request: PermissionRequest?) {
                        if (request == null) return
                        val audioResources = request.resources.filter {
                            it == PermissionRequest.RESOURCE_AUDIO_CAPTURE ||
                                it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                        }
                        if (audioResources.isEmpty()) {
                            request.deny()
                            return
                        }
                        val hasMic = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasMic) {
                            request.grant(audioResources.toTypedArray())
                        } else {
                            MediaPermissionActivity.launchPermissionPrompt(
                                context = context,
                                permissions = arrayOf(Manifest.permission.RECORD_AUDIO)
                            ) { granted ->
                                if (granted) {
                                    request.grant(audioResources.toTypedArray())
                                } else {
                                    request.deny()
                                }
                            }
                        }
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply { bottomMargin = (6 * density).toInt() }
            }

            val targetChip = TextView(context).apply {
                tag = "fw_song_target_toggle"
                fun syncChip() {
                    val t = getFindSongTarget(context)
                    text = if (t == "google") "🌐 Google" else "▶ YouTube"
                    setTextColor(accentColor)
                }
                syncChip()
                textSize = 10.5f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setPadding((8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 10f * density
                    setColor(Color.parseColor("#1E293B"))
                    setStroke(1, accentColor)
                }
                setOnClickListener {
                    val next = if (getFindSongTarget(context) == "google") "youtube" else "google"
                    setFindSongTarget(context, next)
                    syncChip()
                }
            }
            topStatusRow.addView(targetChip)

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val btnRetry = Button(context).apply {
                tag = "fw_song_retry"
                text = "Listen Now"
                textSize = 11f
                setTextColor(Color.parseColor("#0F172A"))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 10f * density
                    setColor(accentColor)
                }
                layoutParams = LinearLayout.LayoutParams(0, (34 * density).toInt(), 1f).apply {
                    marginEnd = (4 * density).toInt()
                }
            }
            val btnGoogleMic = Button(context).apply {
                tag = "fw_song_google_sound_search"
                text = "Google Mic"
                textSize = 11f
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 10f * density
                    setColor(Color.parseColor("#1D4ED8"))
                }
                layoutParams = LinearLayout.LayoutParams(0, (34 * density).toInt(), 1f).apply {
                    marginEnd = (4 * density).toInt()
                }
                setOnClickListener {
                    releaseConflictingMicAndFocus(context)
                    val supportsFreeform = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                        context.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)
                    val gIntent = if (supportsFreeform) createGoogleSongSearchIntent(context) else null
                    val launchedFreeform = if (supportsFreeform && gIntent != null) {
                        val opts = ActivityOptions.makeBasic()
                            .setLaunchBounds(buildCenteredSongBounds(context))
                            .toBundle()
                        runCatching {
                            context.startActivity(gIntent, opts)
                            true
                        }.getOrDefault(false)
                    } else {
                        false
                    }
                    if (launchedFreeform) {
                        startGoogleSongResultWatcher(context, manager, accentColor)
                    } else {
                        Toast.makeText(context, "Listening in floating window...", Toast.LENGTH_SHORT).show()
                        songWebView.evaluateJavascript(SONG_RECOGNIZER_JS, null)
                    }
                }
            }
            val btnCancel = Button(context).apply {
                tag = "fw_song_cancel"
                text = "Close"
                textSize = 11f
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 10f * density
                    setColor(Color.parseColor("#334155"))
                }
                layoutParams = LinearLayout.LayoutParams(0, (34 * density).toInt(), 0.8f)
            }
            btnRow.addView(btnRetry)
            btnRow.addView(btnGoogleMic)
            btnRow.addView(btnCancel)

            rootCol.addView(topStatusRow)
            rootCol.addView(songWebView)
            rootCol.addView(btnRow)

            fun startAudioRecognitionWebView(forceReload: Boolean = false) {
                if (isClosed) return
                val hasMic = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasMic) {
                    tvStatus.text = "Mic permission needed"
                    tvPartial.text = "Grant Microphone access to listen"
                    MediaPermissionActivity.launchPermissionPrompt(
                        context = context,
                        permissions = arrayOf(Manifest.permission.RECORD_AUDIO)
                    ) { granted ->
                        if (!isClosed && granted) {
                            animHandler.post { startAudioRecognitionWebView(forceReload = true) }
                        }
                    }
                    return
                }
                tvStatus.text = "Listening for nearby music..."
                tvPartial.text = "Hold device near the playing song"
                val curUrl = songWebView.url
                if (!forceReload && !curUrl.isNullOrBlank() && curUrl != "about:blank") {
                    songWebView.evaluateJavascript(SONG_RECOGNIZER_JS, null)
                } else {
                    songWebView.loadUrl(SONG_RECOGNIZER_URL)
                }
            }

            btnRetry.setOnClickListener { startAudioRecognitionWebView(forceReload = false) }
            btnCancel.setOnClickListener { manager.closeWindow("floating_song_listener") }

            startAudioRecognitionWebView(forceReload = true)

            val cleanup: () -> Unit = {
                isClosed = true
                animHandler.removeCallbacksAndMessages(null)
                runCatching {
                    songWebView.stopLoading()
                    songWebView.destroy()
                }
            }
            rootCol to cleanup
        }
    }

    fun openFloatingNotes(
        context: Context,
        manager: FloatingWindowManager,
        serviceScope: CoroutineScope,
        accentColor: Int
    ): FloatingWindowManager.ManagedWindow? {
        return manager.openOrFocusWindow(
            windowId = "floating_notes",
            title = context.getString(R.string.floating_window_title_notes),
            accentColor = accentColor,
            iconRes = R.drawable.ic_tab_notes,
            requiresTextInput = true
        ) { managed ->
            val container = FrameLayout(context).apply {
                setBackgroundColor(Color.parseColor("#161822"))
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
                setPadding(dp(context, 8f), dp(context, 8f), dp(context, 8f), dp(context, 8f))
            }

            val mainView = LinearLayout(context).apply {
                tag = "fw_notes_main_view"
                orientation = LinearLayout.VERTICAL
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }

            var editingNote: NoteEntry? = null
            var readerNote: NoteEntry? = null

            val editBanner = LinearLayout(context).apply {
                tag = "fw_notes_edit_banner"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
                setPadding(dp(context, 8f), dp(context, 4f), dp(context, 8f), dp(context, 4f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 8f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(context, 4f)
                }
            }
            val tvEditStatus = TextView(context).apply {
                text = context.getString(R.string.note_editing_label)
                textSize = 11f
                setTextColor(accentColor)
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnCancelEdit = TextView(context).apply {
                tag = "fw_notes_cancel_edit"
                text = context.getString(R.string.note_cancel_edit)
                textSize = 11f
                setTextColor(Color.parseColor("#EF4444"))
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setPadding(dp(context, 6f), dp(context, 2f), dp(context, 6f), dp(context, 2f))
            }
            editBanner.addView(tvEditStatus)
            editBanner.addView(btnCancelEdit)

            val composeBox = LinearLayout(context).apply {
                tag = "fw_notes_compose_box"
                orientation = LinearLayout.VERTICAL
                setPadding(dp(context, 8f), dp(context, 6f), dp(context, 8f), dp(context, 6f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                    setStroke(1, Color.argb(90, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(context, 6f)
                }
            }

            val selectionPillBar = LinearLayout(context).apply {
                tag = "fw_notes_selection_pill"
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
                elevation = dp(context, 8f).toFloat()
                setPadding(dp(context, 6f), dp(context, 4f), dp(context, 6f), dp(context, 4f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 16f).toFloat()
                    setColor(Color.parseColor("#0B1220"))
                    setStroke(1, accentColor)
                }
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                ).apply {
                    topMargin = dp(context, 4f)
                    marginStart = dp(context, 4f)
                }
            }
            fun buildNotePillActionBtn(btnTag: String, label: String): TextView = TextView(context).apply {
                tag = btnTag
                text = label
                textSize = 11f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                setPadding(dp(context, 8f), dp(context, 4f), dp(context, 8f), dp(context, 4f))
                isClickable = true
                isFocusable = false
                isFocusableInTouchMode = false
            }
            val btnPillCopy = buildNotePillActionBtn("fw_notes_pill_copy", "Copy")
            val btnPillCut = buildNotePillActionBtn("fw_notes_pill_cut", "Cut")
            val btnPillPaste = buildNotePillActionBtn("fw_notes_pill_paste", "Paste")
            val btnPillSelectAll = buildNotePillActionBtn("fw_notes_pill_select_all", "Select All")
            selectionPillBar.addView(btnPillCopy)
            selectionPillBar.addView(btnPillCut)
            selectionPillBar.addView(btnPillPaste)
            selectionPillBar.addView(btnPillSelectAll)

            val themedNotesContext = android.view.ContextThemeWrapper(context, R.style.Theme_MyApplication)
            val etNote = EditText(themedNotesContext).apply {
                tag = "fw_notes_input"
                hint = "Write a note (line 1 becomes title)..."
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#64748B"))
                textSize = 12.5f
                isFocusable = true
                isFocusableInTouchMode = true
                isLongClickable = true
                background = null
                setPadding(dp(context, 4f), dp(context, 4f), dp(context, 4f), dp(context, 4f))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(context, 4f)
                }
            }

            fun wireSelectionFocus(et: EditText) {
                et.isLongClickable = true
                et.isFocusable = true
                et.isFocusableInTouchMode = true
                et.setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus) manager.ensureInputFocusFlags(managed)
                }
                et.setOnTouchListener { _, ev ->
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        manager.ensureInputFocusFlags(managed)
                        if (!et.hasFocus()) {
                            et.requestFocus()
                        }
                    }
                    false
                }
            }
            wireSelectionFocus(etNote)

            val saveRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            val btnSave = Button(context).apply {
                tag = "fw_notes_save"
                text = "Save"
                textSize = 11f
                isAllCaps = false
                setTextColor(Color.BLACK)
                backgroundTintList = null
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(context, 14f), dp(context, 4f), dp(context, 14f), dp(context, 4f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 8f).toFloat()
                    setColor(accentColor)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(context, 30f)
                )
            }
            saveRow.addView(btnSave)
            composeBox.addView(etNote)
            composeBox.addView(saveRow)
            composeBox.visibility = View.GONE

            val fabAddNote = TextView(context).apply {
                tag = "fw_notes_fab_add"
                text = "+"
                contentDescription = "Add New Note"
                textSize = 22f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(Color.BLACK)
                gravity = Gravity.CENTER
                elevation = dp(context, 6f).toFloat()
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(accentColor)
                }
                layoutParams = FrameLayout.LayoutParams(
                    dp(context, 48f),
                    dp(context, 48f),
                    Gravity.BOTTOM or Gravity.END
                ).apply {
                    marginEnd = dp(context, 8f)
                    bottomMargin = dp(context, 8f)
                }
            }

            fun clearEditMode() {
                editingNote = null
                editBanner.visibility = View.GONE
                btnSave.text = "Save"
                etNote.setText("")
                composeBox.visibility = View.GONE
                fabAddNote.visibility = View.VISIBLE
            }

            btnCancelEdit.setOnClickListener { clearEditMode() }

            val listContainer = LinearLayout(context).apply {
                tag = "fw_notes_list"
                orientation = LinearLayout.VERTICAL
                setPadding(0, 0, 0, dp(context, 60f))
            }
            val scroller = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
                addView(listContainer)
            }

            mainView.addView(editBanner)
            mainView.addView(composeBox)
            mainView.addView(scroller)

            fabAddNote.setOnClickListener {
                readerNote = null
                editingNote = null
                editBanner.visibility = View.GONE
                btnSave.text = "Save"
                etNote.setText("")
                composeBox.visibility = View.VISIBLE
                fabAddNote.visibility = View.GONE
                manager.ensureInputFocusFlags(managed)
                etNote.requestFocus()
            }

            // --- Dedicated Reader / Editor View (expands when tapping any 1-line note row) ---
            val readerView = LinearLayout(context).apply {
                tag = "fw_notes_reader_view"
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            val readerTopBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(context, 6f)
                }
            }
            val btnReaderBack = TextView(context).apply {
                tag = "fw_notes_reader_back"
                text = "← All Notes"
                textSize = 12f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(accentColor)
                setPadding(dp(context, 8f), dp(context, 5f), dp(context, 8f), dp(context, 5f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 8f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
            }
            val readerSpacer = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            }
            val btnReaderCopy = TextView(context).apply {
                tag = "fw_notes_reader_copy"
                text = "Copy"
                textSize = 11.5f
                setTextColor(accentColor)
                setPadding(dp(context, 8f), dp(context, 5f), dp(context, 8f), dp(context, 5f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 8f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dp(context, 6f)
                }
            }
            val btnReaderDelete = TextView(context).apply {
                tag = "fw_notes_reader_delete"
                text = "Delete"
                textSize = 11.5f
                setTextColor(Color.parseColor("#EF4444"))
                setPadding(dp(context, 8f), dp(context, 5f), dp(context, 8f), dp(context, 5f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 8f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
            }
            readerTopBar.addView(btnReaderBack)
            readerTopBar.addView(readerSpacer)
            readerTopBar.addView(btnReaderCopy)
            readerTopBar.addView(btnReaderDelete)

            val etReaderContent = EditText(themedNotesContext).apply {
                tag = "fw_notes_reader_content"
                hint = "Note text (first line acts as title)..."
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#64748B"))
                textSize = 13f
                gravity = Gravity.TOP or Gravity.START
                isSingleLine = false
                setPadding(dp(context, 10f), dp(context, 10f), dp(context, 10f), dp(context, 10f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            wireSelectionFocus(etReaderContent)

            attachNotesSelectionSupport(
                context = context,
                editTexts = listOf(etNote, etReaderContent),
                pillBar = selectionPillBar,
                btnCopy = btnPillCopy,
                btnCut = btnPillCut,
                btnPaste = btnPillPaste,
                btnSelectAll = btnPillSelectAll,
                onBeforeEditFocus = { manager.ensureInputFocusFlags(managed) },
                hostContainer = container
            )

            val readerScroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply {
                    bottomMargin = dp(context, 8f)
                }
                addView(etReaderContent)
            }
            val readerSaveRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val btnReaderSave = Button(context).apply {
                tag = "fw_notes_reader_save"
                text = "Update Note"
                textSize = 11.5f
                isAllCaps = false
                setTextColor(Color.BLACK)
                backgroundTintList = null
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(context, 14f), dp(context, 5f), dp(context, 14f), dp(context, 5f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 8f).toFloat()
                    setColor(accentColor)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(context, 34f)
                )
            }
            readerSaveRow.addView(btnReaderSave)
            readerView.addView(readerTopBar)
            readerView.addView(readerScroll)
            readerView.addView(readerSaveRow)

            fun closeReaderView() {
                readerNote = null
                selectionPillBar.visibility = View.GONE
                readerView.visibility = View.GONE
                mainView.visibility = View.VISIBLE
                fabAddNote.visibility = if (composeBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }

            fun openReaderForNote(note: NoteEntry) {
                readerNote = note
                selectionPillBar.visibility = View.GONE
                val fullText = if (note.title.isNotBlank() && !note.content.startsWith(note.title)) {
                    "${note.title}\n${note.content}"
                } else {
                    note.content
                }
                etReaderContent.setText(fullText)
                mainView.visibility = View.GONE
                fabAddNote.visibility = View.GONE
                readerView.visibility = View.VISIBLE
                manager.ensureInputFocusFlags(managed)
                etReaderContent.requestFocus()
            }

            btnReaderBack.setOnClickListener { closeReaderView() }

            managed.onBackPressed = {
                if (readerView.visibility == View.VISIBLE) {
                    closeReaderView()
                    true
                } else {
                    false
                }
            }

            val notesJob = Job(serviceScope.coroutineContext[Job])
            val windowScope = CoroutineScope(Dispatchers.Main + notesJob)

            val driveStatus = NotesBackupManager.getStatus(context)
            managed.setMenuItems(
                listOf(
                    FloatingWindowManager.WindowMenuItem("new_note", "+ New Note", "fw_notes_menu_new") {
                        closeReaderView()
                        fabAddNote.performClick()
                    },
                    FloatingWindowManager.WindowMenuItem("paste_note", "📋 Paste to Note", "fw_notes_menu_paste") {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                        if (clip.isNotBlank()) {
                            if (readerView.visibility == View.VISIBLE) {
                                val current = etReaderContent.text?.toString().orEmpty()
                                etReaderContent.setText(if (current.isBlank()) clip else "$current\n$clip")
                            } else {
                                if (composeBox.visibility != View.VISIBLE) fabAddNote.performClick()
                                val current = etNote.text?.toString().orEmpty()
                                etNote.setText(if (current.isBlank()) clip else "$current\n$clip")
                            }
                        }
                    },
                    FloatingWindowManager.WindowMenuItem(
                        id = "drive_sync",
                        label = if (driveStatus.isFileLinked) {
                            "☁️ Sync Now (${driveStatus.linkedFileName ?: NotesBackupManager.BACKUP_FILE_NAME})"
                        } else {
                            "☁️ Select / Save File in Google Drive"
                        },
                        tag = "fw_notes_menu_drive_sync",
                        textColor = if (driveStatus.isFileLinked) Color.parseColor("#34D399") else Color.parseColor("#38BDF8")
                    ) {
                        val currentStatus = NotesBackupManager.getStatus(context)
                        if (!currentStatus.isFileLinked && !currentStatus.signedIn) {
                            Toast.makeText(
                                context,
                                "Select ${NotesBackupManager.BACKUP_FILE_NAME} in Google Drive from SmartDot Home to enable automatic live sync.",
                                Toast.LENGTH_LONG
                            ).show()
                            runCatching {
                                context.startActivity(
                                    Intent(context, MainActivity::class.java).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }
                        } else {
                            windowScope.launch {
                                val syncRes = withContext(Dispatchers.IO) {
                                    val dao = SmartDotDatabase.getDatabase(context).smartDotDao()
                                    NotesBackupManager.syncToDrive(context, dao)
                                }
                                syncRes.onSuccess { count ->
                                    val fname = NotesBackupManager.getLinkedFileName(context)
                                    Toast.makeText(
                                        context,
                                        "Linked & Synced: $fname ($count notes)",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }.onFailure { err ->
                                    Toast.makeText(
                                        context,
                                        "Drive sync failed: ${err.localizedMessage}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    },
                    FloatingWindowManager.WindowMenuItem(
                        id = "drive_restore_saf",
                        label = "📥 Restore from Google Drive",
                        tag = "fw_notes_menu_drive_restore",
                        textColor = accentColor
                    ) {
                        Toast.makeText(
                            context,
                            "Choose your backup file in Google Drive from SmartDot Home.",
                            Toast.LENGTH_SHORT
                        ).show()
                        runCatching {
                            context.startActivity(
                                Intent(context, MainActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        }
                    }
                )
            )

            btnReaderCopy.setOnClickListener {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val c = etReaderContent.text?.toString().orEmpty()
                cm.setPrimaryClip(ClipData.newPlainText("Note", c))
                Toast.makeText(context, "Copied note", Toast.LENGTH_SHORT).show()
            }

            btnReaderDelete.setOnClickListener {
                val target = readerNote ?: return@setOnClickListener
                closeReaderView()
                windowScope.launch {
                    withContext(Dispatchers.IO) {
                        SmartDotDatabase.getDatabase(context).smartDotDao().deleteNoteById(target.id)
                    }
                    NotesBackupManager.scheduleAutoSync(context)
                }
            }

            btnReaderSave.setOnClickListener {
                val target = readerNote ?: return@setOnClickListener
                val bodyTxt = etReaderContent.text?.toString()?.trim().orEmpty()
                if (bodyTxt.isEmpty()) {
                    Toast.makeText(context, "Note cannot be empty.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                closeReaderView()
                val updated = target.copy(
                    title = "",
                    content = bodyTxt,
                    timestamp = System.currentTimeMillis()
                )
                windowScope.launch {
                    withContext(Dispatchers.IO) {
                        val dao = SmartDotDatabase.getDatabase(context).smartDotDao()
                        dao.updateNote(updated)
                    }
                    NotesBackupManager.scheduleAutoSync(context)
                }
            }

            btnSave.setOnClickListener {
                val txt = etNote.text?.toString()?.trim().orEmpty()
                if (txt.isEmpty()) {
                    Toast.makeText(context, "Write a note first.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val activeEdit = editingNote
                clearEditMode()
                windowScope.launch {
                    withContext(Dispatchers.IO) {
                        val dao = SmartDotDatabase.getDatabase(context).smartDotDao()
                        if (activeEdit != null) {
                            val updated = activeEdit.copy(
                                title = "",
                                content = txt,
                                timestamp = System.currentTimeMillis()
                            )
                            dao.updateNote(updated)
                        } else {
                            val now = System.currentTimeMillis()
                            val newEntry = NoteEntry(title = "", content = txt, timestamp = now)
                            dao.insertNoteReturningId(newEntry)
                        }
                    }
                    NotesBackupManager.scheduleAutoSync(context)
                }
            }

            windowScope.launch {
                SmartDotDatabase.getDatabase(context).smartDotDao().getAllNotesFlow().collectLatest { notes ->
                    listContainer.removeAllViews()
                    if (notes.isEmpty()) {
                        listContainer.addView(TextView(context).apply {
                            text = "No notes saved yet."
                            setTextColor(Color.parseColor("#64748B"))
                            textSize = 12f
                            gravity = Gravity.CENTER
                            setPadding(dp(context, 12f), dp(context, 16f), dp(context, 12f), dp(context, 16f))
                        })
                    } else {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        notes.forEach { note ->
                            val singleLineTitle = note.title.trim().ifEmpty {
                                note.content.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: "Untitled Note"
                            }
                            val row = LinearLayout(context).apply {
                                tag = "fw_note_row_${note.id}"
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(dp(context, 10f), dp(context, 9f), dp(context, 8f), dp(context, 9f))
                                background = GradientDrawable().apply {
                                    cornerRadius = dp(context, 8f).toFloat()
                                    setColor(if (note.pinned) Color.parseColor("#172554") else Color.parseColor("#1E293B"))
                                }
                                layoutParams = LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.MATCH_PARENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT
                                ).apply {
                                    bottomMargin = dp(context, 6f)
                                }
                                setOnClickListener {
                                    openReaderForNote(note)
                                }
                            }
                            val tvSingleTitle = TextView(context).apply {
                                tag = "fw_note_row_title_${note.id}"
                                text = singleLineTitle
                                setTextColor(Color.WHITE)
                                textSize = 12.5f
                                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                                maxLines = 1
                                isSingleLine = true
                                ellipsize = TextUtils.TruncateAt.END
                                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                            }
                            val btnPin = TextView(context).apply {
                                tag = "fw_note_pin_${note.id}"
                                text = "📌"
                                textSize = 11.5f
                                alpha = if (note.pinned) 1.0f else 0.4f
                                contentDescription = if (note.pinned) "Unpin note" else "Pin note"
                                setPadding(dp(context, 6f), dp(context, 4f), dp(context, 4f), dp(context, 4f))
                                setOnClickListener {
                                    val newPinned = !note.pinned
                                    val now = System.currentTimeMillis()
                                    windowScope.launch {
                                        withContext(Dispatchers.IO) {
                                            val dao = SmartDotDatabase.getDatabase(context).smartDotDao()
                                            dao.setNotePinned(note.id, newPinned, now)
                                        }
                                        NotesBackupManager.scheduleAutoSync(context)
                                    }
                                }
                            }

                            val btnCopy = TextView(context).apply {
                                text = "Copy"
                                textSize = 10.5f
                                setTextColor(accentColor)
                                setPadding(dp(context, 6f), dp(context, 4f), dp(context, 6f), dp(context, 4f))
                                setOnClickListener {
                                    val combined = if (note.title.isNotBlank()) "${note.title}\n${note.content}" else note.content
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Note", combined))
                                    Toast.makeText(context, "Copied note", Toast.LENGTH_SHORT).show()
                                }
                            }
                            val btnDel = TextView(context).apply {
                                text = "Del"
                                textSize = 10.5f
                                setTextColor(Color.parseColor("#EF4444"))
                                setPadding(dp(context, 6f), dp(context, 4f), dp(context, 6f), dp(context, 4f))
                                setOnClickListener {
                                    if (editingNote?.id == note.id) clearEditMode()
                                    if (readerNote?.id == note.id) closeReaderView()
                                    windowScope.launch {
                                        withContext(Dispatchers.IO) {
                                            SmartDotDatabase.getDatabase(context).smartDotDao().deleteNoteById(note.id)
                                        }
                                        NotesBackupManager.scheduleAutoSync(context)
                                    }
                                }
                            }
                            row.addView(tvSingleTitle)
                            row.addView(btnPin)
                            row.addView(btnCopy)
                            row.addView(btnDel)
                            listContainer.addView(row)
                        }
                    }
                }
            }

            container.addView(mainView)
            container.addView(readerView)
            container.addView(selectionPillBar)
            container.addView(fabAddNote)

            val cleanup: () -> Unit = { notesJob.cancel() }
            container to cleanup
        }
    }

    internal fun attachNotesSelectionSupport(
        context: Context,
        editTexts: List<EditText>,
        pillBar: LinearLayout,
        btnCopy: View,
        btnCut: View,
        btnPaste: View,
        btnSelectAll: View,
        onBeforeEditFocus: (() -> Unit)? = null,
        hostContainer: FrameLayout? = null
    ) {
        var activeEt: EditText = editTexts.first()
        var activeActionMode: ActionMode? = null
        var keepPillOpenFromLongPress = false

        listOf(btnCopy, btnCut, btnPaste, btnSelectAll).forEach { b ->
            b.isFocusable = false
            b.isFocusableInTouchMode = false
        }

        fun positionPillNearSelection(et: EditText) {
            val host = hostContainer ?: return
            val hostW = host.width
            val hostH = host.height
            if (hostW <= 0 || hostH <= 0) return

            pillBar.measure(
                View.MeasureSpec.makeMeasureSpec(hostW, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(hostH, View.MeasureSpec.AT_MOST)
            )
            val pillW = pillBar.measuredWidth.coerceAtLeast(1)
            val pillH = pillBar.measuredHeight.coerceAtLeast(1)
            val pad = dp(context, 6f).toFloat()

            val hostLoc = IntArray(2)
            val etLoc = IntArray(2)
            host.getLocationInWindow(hostLoc)
            et.getLocationInWindow(etLoc)

            val relEtX = (etLoc[0] - hostLoc[0]).toFloat()
            val relEtY = (etLoc[1] - hostLoc[1]).toFloat()
            val layout = et.layout

            val targetX: Float
            val targetY: Float
            if (layout != null) {
                val len = et.text?.length ?: 0
                val selStart = et.selectionStart.coerceIn(0, len)
                val selEnd = et.selectionEnd.coerceIn(0, len)
                val anchorOffset = minOf(selStart, selEnd)
                val line = layout.getLineForOffset(anchorOffset)
                val lineTopInEt = layout.getLineTop(line) + et.totalPaddingTop - et.scrollY
                val lineBottomInEt = layout.getLineBottom(line) + et.totalPaddingTop - et.scrollY
                val horizInEt = layout.getPrimaryHorizontal(anchorOffset) + et.totalPaddingLeft - et.scrollX

                val desiredX = relEtX + horizInEt - pillW / 2f
                val maxX = (hostW - pillW - pad).coerceAtLeast(pad)
                targetX = desiredX.coerceIn(pad, maxX)

                val aboveY = relEtY + lineTopInEt - pillH - dp(context, 8f)
                val belowY = relEtY + lineBottomInEt + dp(context, 8f)
                val maxY = (hostH - pillH - pad).coerceAtLeast(pad)
                targetY = (if (aboveY >= pad) aboveY else belowY).coerceIn(pad, maxY)
            } else {
                val maxX = (hostW - pillW - pad).coerceAtLeast(pad)
                targetX = ((hostW - pillW) / 2f).coerceIn(pad, maxX)
                targetY = (relEtY - pillH - dp(context, 6f)).coerceIn(pad, (hostH - pillH - pad).coerceAtLeast(pad))
            }

            pillBar.translationX = targetX
            pillBar.translationY = targetY
        }

        fun showPillForEditText(et: EditText) {
            activeEt = et
            pillBar.visibility = View.VISIBLE
            pillBar.bringToFront()
            positionPillNearSelection(et)
            et.post {
                if (pillBar.visibility == View.VISIBLE) {
                    positionPillNearSelection(et)
                }
            }
        }

        fun dismissToolbarAndClearSelection(et: EditText, clearSelection: Boolean) {
            keepPillOpenFromLongPress = false
            pillBar.visibility = View.GONE
            val mode = activeActionMode
            activeActionMode = null
            runCatching { mode?.finish() }
            if (clearSelection) {
                val len = et.text?.length ?: 0
                val end = et.selectionEnd.coerceIn(0, len)
                if (et.selectionStart != end) {
                    et.setSelection(end)
                }
            }
        }

        fun performClipboardCopy(et: EditText, cut: Boolean) {
            val editable = et.text
            if (editable == null) {
                dismissToolbarAndClearSelection(et, clearSelection = true)
                return
            }
            val s = et.selectionStart.coerceIn(0, editable.length)
            val e = et.selectionEnd.coerceIn(0, editable.length)
            val min = minOf(s, e)
            val max = maxOf(s, e)
            val hasRange = max > min
            val textToCopy = if (hasRange) {
                editable.subSequence(min, max).toString()
            } else {
                editable.toString()
            }
            if (textToCopy.isEmpty()) {
                dismissToolbarAndClearSelection(et, clearSelection = true)
                return
            }
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("SmartDot Note", textToCopy))
            if (cut) {
                if (hasRange) {
                    editable.delete(min, max)
                } else {
                    editable.clear()
                }
                Toast.makeText(context, "Cut to clipboard", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            }
            dismissToolbarAndClearSelection(et, clearSelection = true)
        }

        fun performClipboardPaste(et: EditText) {
            onBeforeEditFocus?.invoke()
            et.requestFocus()
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = cm.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.coerceToText(context)
                ?.toString()
                .orEmpty()
            if (clipText.isEmpty()) {
                Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                dismissToolbarAndClearSelection(et, clearSelection = false)
                return
            }
            val editable = et.text
            if (editable != null) {
                val s = et.selectionStart.coerceIn(0, editable.length)
                val e = et.selectionEnd.coerceIn(0, editable.length)
                val min = minOf(s, e)
                val max = maxOf(s, e)
                editable.replace(min, max, clipText)
                et.setSelection((min + clipText.length).coerceIn(0, editable.length))
            } else {
                et.setText(clipText)
            }
            dismissToolbarAndClearSelection(et, clearSelection = true)
        }

        btnCopy.setOnClickListener { performClipboardCopy(activeEt, cut = false) }
        btnCut.setOnClickListener { performClipboardCopy(activeEt, cut = true) }
        btnPaste.setOnClickListener { performClipboardPaste(activeEt) }
        btnSelectAll.setOnClickListener {
            onBeforeEditFocus?.invoke()
            activeEt.requestFocus()
            activeEt.selectAll()
            showPillForEditText(activeEt)
        }

        fun buildActionCallback(et: EditText): ActionMode.Callback {
            val ensureMenu = { menu: Menu ->
                if (menu.findItem(android.R.id.copy) == null && et.text?.isNotEmpty() == true) {
                    menu.add(0, android.R.id.copy, 0, "Copy")
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                } else {
                    menu.findItem(android.R.id.copy)?.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                }
                if (menu.findItem(android.R.id.cut) == null && et.text?.isNotEmpty() == true) {
                    menu.add(0, android.R.id.cut, 1, "Cut")
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                } else {
                    menu.findItem(android.R.id.cut)?.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                }
                if (menu.findItem(android.R.id.paste) == null) {
                    menu.add(0, android.R.id.paste, 2, "Paste")
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                } else {
                    menu.findItem(android.R.id.paste)?.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                }
                if (menu.findItem(android.R.id.selectAll) == null && et.text?.isNotEmpty() == true) {
                    menu.add(0, android.R.id.selectAll, 3, "Select all")
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                } else {
                    menu.findItem(android.R.id.selectAll)?.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                }
            }
            val handleAction: (ActionMode, MenuItem) -> Boolean = { mode, item ->
                when (item.itemId) {
                    android.R.id.copy -> {
                        performClipboardCopy(et, cut = false)
                        mode.finish()
                        true
                    }
                    android.R.id.cut -> {
                        performClipboardCopy(et, cut = true)
                        mode.finish()
                        true
                    }
                    android.R.id.paste -> {
                        performClipboardPaste(et)
                        mode.finish()
                        true
                    }
                    android.R.id.selectAll -> {
                        et.selectAll()
                        et.post { showPillForEditText(et) }
                        true
                    }
                    else -> false
                }
            }
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                object : ActionMode.Callback2() {
                    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                        activeActionMode = mode
                        ensureMenu(menu)
                        et.post { showPillForEditText(et) }
                        return true
                    }

                    override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                        ensureMenu(menu)
                        return true
                    }

                    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean =
                        handleAction(mode, item)

                    override fun onDestroyActionMode(mode: ActionMode) {
                        if (activeActionMode === mode) {
                            activeActionMode = null
                        }
                        if (et.selectionStart == et.selectionEnd && !keepPillOpenFromLongPress) {
                            pillBar.visibility = View.GONE
                        }
                    }
                }
            } else {
                object : ActionMode.Callback {
                    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                        activeActionMode = mode
                        ensureMenu(menu)
                        et.post { showPillForEditText(et) }
                        return true
                    }

                    override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                        ensureMenu(menu)
                        return true
                    }

                    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean =
                        handleAction(mode, item)

                    override fun onDestroyActionMode(mode: ActionMode) {
                        if (activeActionMode === mode) {
                            activeActionMode = null
                        }
                        if (et.selectionStart == et.selectionEnd && !keepPillOpenFromLongPress) {
                            pillBar.visibility = View.GONE
                        }
                    }
                }
            }
        }

        editTexts.forEach { et ->
            et.isLongClickable = true
            et.isFocusable = true
            et.isFocusableInTouchMode = true
            val cb = buildActionCallback(et)
            et.customSelectionActionModeCallback = cb
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                et.customInsertionActionModeCallback = cb
            }
            et.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    onBeforeEditFocus?.invoke()
                } else if (editTexts.none { it.hasFocus() }) {
                    keepPillOpenFromLongPress = false
                    pillBar.visibility = View.GONE
                }
            }
            et.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        keepPillOpenFromLongPress = false
                        onBeforeEditFocus?.invoke()
                        if (!et.hasFocus()) {
                            et.requestFocus()
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        et.post {
                            if (et.hasFocus()) {
                                if (et.selectionStart != et.selectionEnd || keepPillOpenFromLongPress) {
                                    showPillForEditText(et)
                                } else if (activeActionMode == null) {
                                    pillBar.visibility = View.GONE
                                }
                            }
                        }
                    }
                }
                false
            }
            et.setOnLongClickListener {
                keepPillOpenFromLongPress = true
                onBeforeEditFocus?.invoke()
                if (!et.hasFocus()) {
                    et.requestFocus()
                }
                et.postDelayed({
                    if (et.hasFocus() && (et.selectionStart != et.selectionEnd || keepPillOpenFromLongPress)) {
                        showPillForEditText(et)
                    }
                }, 80L)
                false
            }
        }
    }

    fun openFloatingCalculator(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int
    ): FloatingWindowManager.ManagedWindow? {
        return manager.openOrFocusWindow(
            windowId = "floating_calculator",
            title = context.getString(R.string.floating_window_title_calculator),
            accentColor = accentColor,
            iconRes = R.drawable.ic_tab_calc,
            requiresTextInput = false
        ) { managed ->
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#161822"))
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
                setPadding(dp(context, 8f), dp(context, 8f), dp(context, 8f), dp(context, 8f))
            }

            var expr = ""
            val btnHistoryToggle = TextView(context).apply {
                tag = "fw_calc_history_btn"
                text = "🕒"
                textSize = 15f
                gravity = Gravity.CENTER
                contentDescription = "Toggle calculation history"
                setTextColor(accentColor)
                setPadding(dp(context, 6f), dp(context, 4f), dp(context, 8f), dp(context, 4f))
            }
            val tvExpr = TextView(context).apply {
                tag = "fw_calc_expr"
                text = "0"
                textSize = 22f
                setTextColor(Color.WHITE)
                gravity = Gravity.END
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.START
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val displayTopRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(btnHistoryToggle)
                addView(tvExpr)
            }
            val tvPreview = TextView(context).apply {
                tag = "fw_calc_preview"
                text = ""
                textSize = 14f
                setTextColor(accentColor)
                gravity = Gravity.END
                maxLines = 1
            }

            val displayCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(context, 10f), dp(context, 8f), dp(context, 10f), dp(context, 8f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(context, 8f)
                }
                addView(displayTopRow)
                addView(tvPreview)
            }

            // Collapsible Calculation History Panel
            val historyListContainer = LinearLayout(context).apply {
                tag = "fw_calc_history_list"
                orientation = LinearLayout.VERTICAL
            }
            val historyScroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(context, 130f)
                )
                addView(historyListContainer)
            }
            val historyHeader = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(context, 4f))
            }
            historyHeader.addView(TextView(context).apply {
                text = "Calculation History"
                textSize = 11.5f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(accentColor)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            val btnClearHistory = TextView(context).apply {
                tag = "fw_calc_history_clear"
                text = "Clear"
                textSize = 11f
                setTextColor(Color.parseColor("#EF4444"))
                setPadding(dp(context, 6f), dp(context, 2f), dp(context, 6f), dp(context, 2f))
            }
            historyHeader.addView(btnClearHistory)

            val historyPanel = LinearLayout(context).apply {
                tag = "fw_calc_history_panel"
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setPadding(dp(context, 8f), dp(context, 6f), dp(context, 8f), dp(context, 6f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10f).toFloat()
                    setColor(Color.parseColor("#0F172A"))
                    setStroke(1, accentColor)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(context, 6f)
                }
                addView(historyHeader)
                addView(historyScroll)
            }

            fun refreshDisplay() {
                tvExpr.text = if (expr.isEmpty()) "0" else expr
                val normalized = expr.replace('×', '*').replace('÷', '/')
                val eval = CalculatorEvaluator.evaluateLivePreview(normalized)
                tvPreview.text = eval?.let { "= $it" }.orEmpty()
            }

            fun renderCalcHistoryPanel() {
                historyListContainer.removeAllViews()
                val items = getCalcHistory(context)
                if (items.isEmpty()) {
                    historyListContainer.addView(TextView(context).apply {
                        tag = "fw_calc_history_empty"
                        text = "No calculations saved yet."
                        textSize = 11.5f
                        setTextColor(Color.parseColor("#94A3B8"))
                        setPadding(dp(context, 6f), dp(context, 8f), dp(context, 6f), dp(context, 8f))
                    })
                    return
                }
                items.forEachIndexed { idx, entry ->
                    val row = TextView(context).apply {
                        tag = "fw_calc_history_row_$idx"
                        text = entry
                        textSize = 12.5f
                        setTextColor(Color.WHITE)
                        setPadding(dp(context, 8f), dp(context, 6f), dp(context, 8f), dp(context, 6f))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(context, 6f).toFloat()
                            setColor(Color.parseColor("#1E293B"))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = dp(context, 4f)
                        }
                        setOnClickListener {
                            val reusedResult = entry.substringAfterLast('=').trim()
                            if (reusedResult.isNotEmpty() && !reusedResult.equals("Error", ignoreCase = true)) {
                                expr = reusedResult
                                refreshDisplay()
                            }
                            historyPanel.visibility = View.GONE
                        }
                    }
                    historyListContainer.addView(row)
                }
            }

            fun toggleHistoryPanel() {
                if (historyPanel.visibility == View.VISIBLE) {
                    historyPanel.visibility = View.GONE
                } else {
                    renderCalcHistoryPanel()
                    historyPanel.visibility = View.VISIBLE
                }
            }

            btnHistoryToggle.setOnClickListener { toggleHistoryPanel() }
            btnClearHistory.setOnClickListener {
                clearCalcHistory(context)
                renderCalcHistoryPanel()
            }

            managed.setMenuItems(
                listOf(
                    FloatingWindowManager.WindowMenuItem("history_calc", "🕒 History", "fw_calc_menu_history") {
                        toggleHistoryPanel()
                    },
                    FloatingWindowManager.WindowMenuItem("copy_calc", "📋 Copy Result") {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Calculator", tvExpr.text.toString()))
                        Toast.makeText(context, "Copied result", Toast.LENGTH_SHORT).show()
                    },
                    FloatingWindowManager.WindowMenuItem("clear_calc", "⌫ Clear All") {
                        expr = ""
                        refreshDisplay()
                    }
                )
            )

            val rows = listOf(
                listOf("C", "⌫", "%", "÷"),
                listOf("7", "8", "9", "×"),
                listOf("4", "5", "6", "-"),
                listOf("1", "2", "3", "+"),
                listOf("00", "0", ".", "=")
            )

            container.addView(displayCard)
            container.addView(historyPanel)

            rows.forEachIndexed { rowIdx, rowTokens ->
                val rowLayout = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    weightSum = 4f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        0,
                        1f
                    ).apply {
                        bottomMargin = if (rowIdx < rows.lastIndex) dp(context, 2f) else 0
                    }
                }
                rowTokens.forEachIndexed { colIdx, token ->
                    val isEquals = token == "="
                    val isOp = token in listOf("C", "⌫", "%", "÷", "×", "-", "+")
                    val btn = TextView(context).apply {
                        tag = "fw_calc_btn_$token"
                        text = token
                        textSize = 16f
                        setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                        gravity = Gravity.CENTER
                        setPadding(0, 0, 0, 0)
                        minWidth = 0
                        minHeight = 0
                        setTextColor(
                            when {
                                isEquals -> Color.BLACK
                                isOp -> accentColor
                                else -> Color.WHITE
                            }
                        )
                        background = GradientDrawable().apply {
                            cornerRadius = dp(context, 10f).toFloat()
                            setColor(if (isEquals) accentColor else Color.parseColor("#1E293B"))
                        }
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                            marginEnd = if (colIdx < rowTokens.lastIndex) dp(context, 2f) else 0
                        }
                        setOnClickListener {
                            when (token) {
                                "C" -> expr = ""
                                "⌫" -> if (expr.isNotEmpty()) expr = expr.dropLast(1)
                                "=" -> {
                                    if (expr.isNotEmpty()) {
                                        val rawFormula = expr
                                        val normalized = expr.replace('×', '*').replace('÷', '/')
                                        val finalResult = CalculatorEvaluator.evaluateFinal(normalized)
                                        if (!finalResult.equals("Error", ignoreCase = true) &&
                                            !finalResult.equals("Div By Zero", ignoreCase = true) &&
                                            rawFormula != finalResult
                                        ) {
                                            addCalcHistoryEntry(context, "${formatCalcHistoryFormula(rawFormula)} = $finalResult")
                                            if (historyPanel.visibility == View.VISIBLE) {
                                                renderCalcHistoryPanel()
                                            }
                                        }
                                        expr = finalResult
                                        tvPreview.text = ""
                                    }
                                }
                                else -> expr += token
                            }
                            refreshDisplay()
                        }
                    }
                    rowLayout.addView(btn)
                }
                container.addView(rowLayout)
            }

            container to null
        }
    }

    fun openFloatingTranslator(
        context: Context,
        manager: FloatingWindowManager,
        serviceScope: CoroutineScope,
        accentColor: Int
    ): FloatingWindowManager.ManagedWindow? {
        return manager.openOrFocusWindow(
            windowId = "floating_translator",
            title = context.getString(R.string.floating_window_title_translator),
            accentColor = accentColor,
            iconRes = R.drawable.ic_tab_translate,
            requiresTextInput = true
        ) { managed ->
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#161822"))
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
                setPadding(dp(context, 8f), dp(context, 8f), dp(context, 8f), dp(context, 8f))
            }

            val prefs = context.getSharedPreferences(SelectionToolbarHelper.PREFS_NAME, Context.MODE_PRIVATE)
            val savedLang = prefs.getString("translate_target_language", "Hindi") ?: "Hindi"
            val langs = ScreenTranslateHelper.SUPPORTED_LANGUAGES

            val spinner = Spinner(context).apply {
                tag = "fw_translate_lang_spinner"
                adapter = object : ArrayAdapter<String>(context, android.R.layout.simple_spinner_dropdown_item, langs) {
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                        val tv = super.getView(position, convertView, parent) as TextView
                        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        tv.setTextColor(Color.parseColor("#0F172A"))
                        tv.setPadding(dp(context, 10f), dp(context, 4f), dp(context, 10f), dp(context, 4f))
                        return tv
                    }

                    override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                        val tv = super.getDropDownView(position, convertView, parent) as TextView
                        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        return tv
                    }
                }
                val idx = langs.indexOf(savedLang).coerceAtLeast(0)
                setSelection(idx)
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 8f).toFloat()
                    setColor(Color.parseColor("#E2E8F0"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(context, 34f)
                ).apply {
                    bottomMargin = dp(context, 6f)
                }
            }

            val etSource = EditText(context).apply {
                tag = "fw_translate_input"
                hint = "Enter text to auto-detect & translate..."
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#64748B"))
                textSize = 12f
                minLines = 3
                gravity = Gravity.TOP or Gravity.START
                setPadding(dp(context, 10f), dp(context, 8f), dp(context, 10f), dp(context, 8f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(context, 84f)
                ).apply {
                    bottomMargin = dp(context, 6f)
                }
            }

            val btnTranslate = Button(context).apply {
                tag = "fw_translate_btn"
                text = "Translate"
                textSize = 12f
                setTextColor(Color.BLACK)
                backgroundTintList = null
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 8f).toFloat()
                    setColor(accentColor)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(context, 36f)
                ).apply {
                    bottomMargin = dp(context, 8f)
                }
            }

            val tvResult = TextView(context).apply {
                tag = "fw_translate_result"
                text = "Translation output appears here..."
                setTextColor(Color.parseColor("#E2E8F0"))
                textSize = 12f
                setPadding(dp(context, 10f), dp(context, 10f), dp(context, 10f), dp(context, 10f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 10f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
            }

            val resultScroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
                addView(tvResult)
            }

            val helper = ScreenTranslateHelper()
            val trJob = Job(serviceScope.coroutineContext[Job])
            val windowScope = CoroutineScope(Dispatchers.Main + trJob)
            var tts: TextToSpeech? = null

            val actionBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(context, 6f)
                }
            }
            val btnCopy = TextView(context).apply {
                tag = "fw_translate_copy"
                text = "Copy"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(accentColor)
                setPadding(dp(context, 10f), dp(context, 6f), dp(context, 10f), dp(context, 6f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 8f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(context, 6f)
                }
                setOnClickListener {
                    val out = tvResult.text?.toString().orEmpty()
                    if (out.isNotBlank() && !out.startsWith("Translation output")) {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Translation", out))
                        Toast.makeText(context, "Copied translation", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            val btnSpeak = TextView(context).apply {
                tag = "fw_translate_speak"
                text = "Speak"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setPadding(dp(context, 10f), dp(context, 6f), dp(context, 10f), dp(context, 6f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 8f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    val out = tvResult.text?.toString().orEmpty()
                    if (out.isNotBlank() && !out.startsWith("Translation output")) {
                        if (tts == null) {
                            tts = TextToSpeech(context.applicationContext) { status ->
                                if (status == TextToSpeech.SUCCESS) {
                                    tts?.language = Locale.getDefault()
                                    tts?.speak(out, TextToSpeech.QUEUE_FLUSH, null, "fw_tr_tts")
                                }
                            }
                        } else {
                            tts?.speak(out, TextToSpeech.QUEUE_FLUSH, null, "fw_tr_tts")
                        }
                    }
                }
            }
            actionBar.addView(btnCopy)
            actionBar.addView(btnSpeak)

            managed.setMenuItems(
                listOf(
                    FloatingWindowManager.WindowMenuItem("paste_src", "📋 Paste Source Text") {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                        if (clip.isNotBlank()) etSource.setText(clip)
                    },
                    FloatingWindowManager.WindowMenuItem("copy_out", "📋 Copy Translation") {
                        btnCopy.performClick()
                    }
                )
            )

            btnTranslate.setOnClickListener {
                val input = etSource.text?.toString()?.trim().orEmpty()
                if (input.isEmpty()) {
                    Toast.makeText(context, "Type or paste text to translate.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val dst = spinner.selectedItem?.toString() ?: "Hindi"
                prefs.edit().putString("translate_target_language", dst).apply()
                tvResult.text = context.getString(R.string.screen_translate_translating)
                windowScope.launch {
                    val res = helper.translateTextDetailed(
                        text = input,
                        targetLanguageName = dst,
                        autoFlipIfSameAsTarget = true
                    )
                    tvResult.text = res.translatedText
                }
            }

            container.addView(spinner)
            container.addView(etSource)
            container.addView(btnTranslate)
            container.addView(resultScroll)
            container.addView(actionBar)

            val cleanup: () -> Unit = {
                trJob.cancel()
                runCatching { helper.close() }
                runCatching { tts?.stop(); tts?.shutdown() }
            }
            container to cleanup
        }
    }

    fun openFloatingViewer(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int
    ): FloatingWindowManager.ManagedWindow? {
        return FloatingMediaFilesHelper.openFloatingPhotosVideosGallery(
            context = context,
            manager = manager,
            accentColor = accentColor,
            windowId = "floating_viewer",
            windowTitle = context.getString(R.string.floating_window_title_viewer)
        )
    }

    internal fun getTextPromptFillAndSendScript(promptText: String): String {
        val safePrompt = JSONObject.quote(promptText)
        return """
            (function() {
                if (window.__smartDotPromptInjected) return 'already_injected';
                var promptStr = $safePrompt;
                if (!promptStr || !promptStr.trim()) return 'empty';
                var box = document.querySelector('rich-textarea [contenteditable="true"], div[contenteditable="true"][role="textbox"], div[contenteditable="true"], textarea#prompt-textarea, textarea[aria-label*="prompt" i], textarea[aria-label*="Ask" i], textarea');
                if (!box) return 'no_input';
                window.__smartDotPromptInjected = true;
                try {
                    box.focus();
                    if (box.tagName === 'TEXTAREA' || box.tagName === 'INPUT') {
                        var proto = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value');
                        if (proto && proto.set) {
                            proto.set.call(box, promptStr);
                        } else {
                            box.value = promptStr;
                        }
                    } else {
                        var sel = window.getSelection();
                        var range = document.createRange();
                        range.selectNodeContents(box);
                        sel.removeAllRanges();
                        sel.addRange(range);
                        var inserted = false;
                        try { inserted = document.execCommand('insertText', false, promptStr); } catch (_) {}
                        if (!inserted) {
                            box.textContent = promptStr;
                        }
                    }
                    box.dispatchEvent(new Event('input', { bubbles: true }));
                    box.dispatchEvent(new Event('change', { bubbles: true }));
                } catch (_) {}

                $AUTO_SEND_WATCHER_FN_JS
                window.__smartDotAutoSent = false;
                window.__smartDotAutoSendScheduled = false;
                window.__smartDotStartAutoSendWatcher();
                return 'injected';
            })();
        """.trimIndent()
    }

    /**
     * Opens official Gemini, ChatGPT, or Google AI Mode web interfaces inside a movable &
     * resizable FloatingWindowManager overlay with full-bleed center WebView and Left ☰ Menu.
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun openFloatingAiWebWindow(
        context: Context,
        manager: FloatingWindowManager,
        accentColor: Int,
        aiModeId: String,
        stackNewInstance: Boolean = false,
        preloadImageBase64: String? = null,
        preloadPromptText: String? = null
    ): FloatingWindowManager.ManagedWindow? {
        val (title, targetUrl, iconRes) = when (aiModeId) {
            "chatgpt" -> Triple(
                context.getString(R.string.floating_window_title_chatgpt),
                "https://chatgpt.com/",
                R.drawable.ic_toolbar_chatgpt
            )
            "google_ai_mode" -> Triple(
                context.getString(R.string.floating_window_title_ai_mode),
                "https://www.google.com/search?udm=50",
                R.drawable.ic_toolbar_ai_mode
            )
            else -> Triple(
                context.getString(R.string.floating_window_title_gemini),
                "https://gemini.google.com/app",
                R.drawable.ic_toolbar_gemini
            )
        }

        val baseWindowId = "floating_ai_$aiModeId"
        val targetWindowId = if (stackNewInstance) {
            manager.allocateStackedWindowId(baseWindowId)
        } else {
            baseWindowId
        }
        return manager.openOrFocusWindow(
            windowId = targetWindowId,
            title = title,
            accentColor = accentColor,
            iconRes = iconRes,
            requiresTextInput = true
        ) { managed ->
            var pendingImageB64 = preloadImageBase64
            var pendingPrompt = preloadPromptText
            var isDesktopMode = false
            var isIncognitoMode = isBrowserIncognitoEnabled(context)
            val webView = KeepAliveWebView(
                ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault_Light),
                enableClipboardImageActionMode = true
            ).apply {
                tag = "fw_ai_webview_$aiModeId"
                setBackgroundColor(Color.WHITE)
                setLayerType(View.LAYER_TYPE_NONE, null)
                configureWebViewCommon(context, this, desktopMode = false)
                applyIncognitoWebSettings(context, this, isIncognitoMode)
                addJavascriptInterface(ClipboardImageBridge(context), "SmartDotClipboardBridge")
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (!isBrowserIncognitoEnabled(context)) {
                            runCatching { CookieManager.getInstance().flush() }
                        }
                        view?.evaluateJavascript(CLIPBOARD_PASTE_LISTENER_JS, null)
                        if (view == null) return

                        val imgB64 = pendingImageB64
                        val promptTxt = pendingPrompt.orEmpty()
                        if (!imgB64.isNullOrEmpty()) {
                            val js = getBase64UploadAndPromptScript(imgB64, promptTxt)
                            view.evaluateJavascript(js) { res ->
                                if (res?.contains("injected") == true) {
                                    pendingImageB64 = null
                                    pendingPrompt = null
                                }
                            }
                            view.postDelayed({
                                val retryImg = pendingImageB64
                                if (!retryImg.isNullOrEmpty()) {
                                    view.evaluateJavascript(
                                        getBase64UploadAndPromptScript(retryImg, pendingPrompt.orEmpty())
                                    ) { r ->
                                        if (r?.contains("injected") == true) {
                                            pendingImageB64 = null
                                            pendingPrompt = null
                                        }
                                    }
                                }
                            }, 800L)
                            view.postDelayed({
                                val retryImg = pendingImageB64
                                if (!retryImg.isNullOrEmpty()) {
                                    view.evaluateJavascript(
                                        getBase64UploadAndPromptScript(retryImg, pendingPrompt.orEmpty())
                                    ) {
                                        pendingImageB64 = null
                                        pendingPrompt = null
                                    }
                                }
                            }, 1800L)
                        } else if (promptTxt.isNotBlank()) {
                            val js = getTextPromptFillAndSendScript(promptTxt)
                            view.evaluateJavascript(js) { res ->
                                if (res?.contains("injected") == true) {
                                    pendingPrompt = null
                                }
                            }
                            view.postDelayed({
                                val retryPrompt = pendingPrompt
                                if (!retryPrompt.isNullOrBlank()) {
                                    view.evaluateJavascript(getTextPromptFillAndSendScript(retryPrompt)) { r ->
                                        if (r?.contains("injected") == true) {
                                            pendingPrompt = null
                                        }
                                    }
                                }
                            }, 800L)
                            view.postDelayed({
                                val retryPrompt = pendingPrompt
                                if (!retryPrompt.isNullOrBlank()) {
                                    view.evaluateJavascript(getTextPromptFillAndSendScript(retryPrompt)) {
                                        pendingPrompt = null
                                    }
                                }
                            }, 1800L)
                        }
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onShowFileChooser(
                        webView: WebView?,
                        filePathCallback: ValueCallback<Array<Uri>>?,
                        fileChooserParams: FileChooserParams?
                    ): Boolean = handleWebFileChooser(context, managed, filePathCallback, fileChooserParams)

                    override fun onPermissionRequest(request: PermissionRequest?) {
                        if (request != null) grantWebPermissionsIfPermitted(context, request)
                    }
                }
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }

            lateinit var refreshAiMenu: () -> Unit
            var aiMenuInitialized = false
            refreshAiMenu = {
                isIncognitoMode = isBrowserIncognitoEnabled(context)
                val modeLabel = if (isDesktopMode) "Mode: Desktop" else "Mode: Mobile"
                val incognitoLabel = if (isIncognitoMode) "🕵 Incognito: ON" else "🕵 Incognito: OFF"
                val incognitoColor = if (isIncognitoMode) Color.parseColor("#C084FC") else Color.parseColor("#94A3B8")
                if (aiMenuInitialized) {
                    managed.updateMenuItemLabel("fw_ai_mode_toggle_$aiModeId", modeLabel, accentColor)
                    managed.updateMenuItemLabel("fw_ai_incognito_toggle_$aiModeId", incognitoLabel, incognitoColor)
                } else {
                    aiMenuInitialized = true
                    managed.setMenuItems(
                        listOf(
                            FloatingWindowManager.WindowMenuItem("back", "← Go back", "fw_ai_back_$aiModeId") {
                                if (webView.canGoBack()) webView.goBack()
                            },
                            FloatingWindowManager.WindowMenuItem("forward", "→ Go forward", "fw_ai_forward_$aiModeId") {
                                if (webView.canGoForward()) webView.goForward()
                            },
                            FloatingWindowManager.WindowMenuItem("reload", "↻ Reload", "fw_ai_reload_$aiModeId") {
                                webView.reload()
                            },
                            FloatingWindowManager.WindowMenuItem("copy_url", "📋 Copy URL", "fw_ai_copy_$aiModeId") {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("URL", webView.url ?: targetUrl))
                                Toast.makeText(context, "URL copied", Toast.LENGTH_SHORT).show()
                            },
                            FloatingWindowManager.WindowMenuItem("paste_image", "🖼 Paste Clipboard Image", "fw_ai_paste_image_$aiModeId") {
                                val imgB64 = readClipboardImageBase64(context)
                                if (!imgB64.isNullOrEmpty()) {
                                    if (!shouldThrottlePasteAction()) {
                                        webView.evaluateJavascript(getBase64ClipboardPasteScript(imgB64), null)
                                        Toast.makeText(context, "Image pasted into AI", Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    Toast.makeText(context, "No image in clipboard", Toast.LENGTH_SHORT).show()
                                }
                            },
                            FloatingWindowManager.WindowMenuItem(
                                id = "mode_toggle",
                                label = modeLabel,
                                tag = "fw_ai_mode_toggle_$aiModeId",
                                textColor = accentColor
                            ) {
                                isDesktopMode = !isDesktopMode
                                webView.settings.userAgentString = if (isDesktopMode) DESKTOP_USER_AGENT else MOBILE_USER_AGENT
                                webView.reload()
                                refreshAiMenu()
                            },
                            FloatingWindowManager.WindowMenuItem(
                                id = "incognito_toggle",
                                label = incognitoLabel,
                                tag = "fw_ai_incognito_toggle_$aiModeId",
                                closeOnTap = false,
                                textColor = incognitoColor
                            ) {
                                isIncognitoMode = !isBrowserIncognitoEnabled(context)
                                setBrowserIncognitoEnabled(context, isIncognitoMode)
                                applyIncognitoWebSettings(context, webView, isIncognitoMode)
                                if (isIncognitoMode) {
                                    clearIncognitoWebData(webView)
                                }
                                refreshAiMenu()
                                Toast.makeText(
                                    context,
                                    if (isIncognitoMode) "Incognito Mode ON" else "Incognito Mode OFF",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        )
                    )
                }
            }
            refreshAiMenu()

            managed.onBackPressed = {
                if (webView.canGoBack()) {
                    webView.goBack()
                    true
                } else {
                    false
                }
            }

            webView.loadUrl(targetUrl)

            val cleanup: () -> Unit = {
                cancelPendingInAppFileCallback(managed)
                ViewerPickerActivity.pendingWebFileCallback?.onReceiveValue(null)
                ViewerPickerActivity.pendingWebFileCallback = null
                if (isIncognitoMode || isBrowserIncognitoEnabled(context)) {
                    clearIncognitoWebData(webView)
                } else {
                    runCatching { CookieManager.getInstance().flush() }
                }
                runCatching {
                    webView.stopLoading()
                    webView.destroy()
                }
            }
            webView to cleanup
        }
    }
}
