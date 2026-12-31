package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorManager
import android.content.SharedPreferences
import android.graphics.drawable.Drawable
import android.view.ViewGroup
import androidx.viewpager.widget.ViewPager
import androidx.viewpager.widget.PagerAdapter
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import com.example.database.ClipEntry
import com.example.database.NoteEntry
import com.example.database.SmartDotDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.content.ActivityNotFoundException
import android.media.AudioManager
import android.provider.AlarmClock
import android.speech.RecognizerIntent
import android.util.TypedValue
import android.view.KeyEvent
import android.view.VelocityTracker
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

class FloatingService : Service() {

    private lateinit var prefs: SharedPreferences
    private lateinit var windowManager: WindowManager
    private lateinit var floatingView: View
    private lateinit var imgFloatingDot: ImageView
    private lateinit var params: WindowManager.LayoutParams

    private var lastX = 0
    private var lastY = 0
    private var density = 1f
    private var initialX = 0
    private var initialY = 0
    private var startRawX = 0f
    private var startRawY = 0f
    private var isDragging = false
    private val dragDistanceThreshold = 10L
    private val clickTimeThreshold = 300L
    private var startTime = 0L

    // Popup management
    private var activePopupWindow: PopupWindow? = null
    private var lastDismissTime = 0L
    private var isDialogShowing = false
    private var isPopupAlignedToEdge = false

    // Sidebar variables
    private var sidebarView: View? = null
    private var sidebarPillView: View? = null
    private var sidebarParams: WindowManager.LayoutParams? = null
    private var activeSidebarEdge: String? = null
    private var activeSidebarHeightPx: Int = 0
    private var activeSidebarOpacityPercent: Int = 70
    private var activeSidebarAutoHide: Boolean = false
    private var edgeGestureDetector: EdgeGestureDetector? = null

    // Curated standard languages for Translate
    private val translateLanguages = ScreenTranslateHelper.SUPPORTED_LANGUAGES

    // Coroutine Scope for Room IO operations
    private val serviceScope = CoroutineScope(Dispatchers.Main + Job())

    // Clipboard handle reserved for explicit user-initiated Copy / Paste actions only
    private lateinit var clipboardManager: ClipboardManager

    private var isFlashlightOn = false
    private var isUpdateReceiverRegistered = false
    private var isFloatingViewAdded = false
    private var isSidebarViewAdded = false
    private var popupSessionJob: Job? = null

    // Isolated controllers for Screen Text Copy and Screen Translate (lazily created when triggered)
    private var screenTextCopyController: ScreenTextCopyController? = null
    private var screenTranslateController: ScreenTranslateController? = null

    // Screen Recorder & Stop Recording Edge Pill
    private var screenRecorderManager: ScreenRecorderManager? = null
    private var stopRecordingPillView: View? = null
    private var stopRecordingPillParams: WindowManager.LayoutParams? = null
    private var lastRecordWithAudio: Boolean = false

    // Multi-window floating mini-apps manager
    private var floatingWindowManager: FloatingWindowManager? = null
    private var proToolsOverlayManager: ProToolsOverlayManager? = null
    private var isShieldHidden = false

    // Pre-warmed cached WebViews for instant zero-loading open of Floating Browser & Google AI Mode
    private var cachedBrowserWebView: WebView? = null
    private var cachedGoogleAiWebView: WebView? = null

    // Accelerometer Triple-Shake-to-Torch detector (zero vibration, lock/unlock-suppressed)
    private var sensorManager: SensorManager? = null
    private var shakeDetector: ShakeDetector? = null
    private var shakeWakeLock: PowerManager.WakeLock? = null
    private var isShakeListenerRegistered = false
    private var isScreenStateReceiverRegistered = false

    // Background Music Mini-Pill overlay when music continues playing after closing Floating Music
    private var musicMiniPillView: View? = null
    private var musicMiniPillParams: WindowManager.LayoutParams? = null
    private var musicMiniTitleView: TextView? = null
    private var musicMiniPlayBtn: TextView? = null
    private var lastMusicMiniPillX: Int = Int.MIN_VALUE
    private var lastMusicMiniPillY: Int = Int.MIN_VALUE
    private var lastNotificationTrackTitle: String? = null
    private var lastNotificationPlaying: Boolean = false
    @Volatile internal var isMusicPlaying: Boolean = false

    // High-speed RAM cache for instant (<10ms) edge gestures, swipe gestures, and shortcuts menu binding
    private val cachedEdgeGestures = ConcurrentHashMap<EdgeGestureDetector.EdgeGesture, String>()
    private val cachedSwipeGestures = ConcurrentHashMap<SwipeGestureHelper.SwipeDirection, String>()
    @Volatile private var cachedShortcutPages: List<List<String>> = emptyList()
    @Volatile private var cachedTopShortcuts: List<String> = emptyList()
    @Volatile private var cachedPopupWidthDp: Int = 250
    @Volatile private var cachedPopupHeightDp: Int = 250
    @Volatile private var cachedMenuAnimSpeedMs: Long = 0L
    @Volatile private var cachedAccentColorInt: Int = Color.parseColor("#00E5FF")
    @Volatile private var cachedIconPackStyle: String = PanelIconStyleHelper.DEFAULT_STYLE
    @Volatile private var cachedApplyCustomAccentColor: Boolean = false
    @Volatile private var cachedSidebarEdge: String = "Right"
    @Volatile private var cachedDotPositionLocked: Boolean = false
    @Volatile private var cachedDotSwipeThresholdDp: Int = 25
    @Volatile private var cachedHasVerticalEdgeGesture: Boolean = false
    @Volatile private var cachedGridRows: Int = 3
    @Volatile private var cachedGridCols: Int = 3
    @Volatile private var cachedHideShortcutLabels: Boolean = false
    @Volatile private var cachedShortcutIconSizePreset: String = "Extra Large"
    @Volatile private var cachedIconCircleSizeDp: Int = PanelIconStyleHelper.DEFAULT_ICON_CIRCLE_SIZE_DP
    @Volatile private var isPrefListenerRegistered: Boolean = false
    @Volatile private var isCachesInitialized: Boolean = false

    private val prefsChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        refreshInMemoryCaches()
    }

    private var isPrimaryClipListenerRegistered = false
    private val primaryClipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (::clipboardManager.isInitialized) {
            val captured = ClipboardSyncHelper.captureIfNew(
                context = this,
                clipboardManager = clipboardManager,
                scope = serviceScope,
                requireTimestampChange = false,
                bypassTimestampDedupe = true
            )
            if (!captured) {
                Handler(Looper.getMainLooper()).postDelayed({
                    if (::clipboardManager.isInitialized) {
                        ClipboardSyncHelper.captureIfNew(
                            context = this,
                            clipboardManager = clipboardManager,
                            scope = serviceScope,
                            requireTimestampChange = false,
                            bypassTimestampDedupe = true
                        )
                    }
                }, 140L)
            }
        }
    }

    private fun isDeviceLocked(): Boolean {
        val kg = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val keyguardLocked = runCatching { kg?.isKeyguardLocked == true }.getOrDefault(false)
        val screenOff = runCatching { pm != null && !pm.isInteractive }.getOrDefault(false)
        return keyguardLocked || screenOff
    }

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    reRegisterShakeSensor()
                    shakeDetector?.suppressFor(3000L)
                }
                Intent.ACTION_USER_PRESENT -> {
                    shakeDetector?.suppressFor(3000L)
                    FloatingAppUsageWindow.preloadInBackground(this@FloatingService, serviceScope)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    reRegisterShakeSensor()
                    shakeDetector?.reset()
                }
            }
        }
    }

    companion object {
        const val FLOATING_FG_NOTIF_ID = 1001
        const val MUSIC_NOTIF_ID = 1002
        const val ACTION_UPDATE_SETTINGS = "com.example.UPDATE_SETTINGS"
        const val ACTION_CLEAR_IDLE_NOTIFICATION = "com.example.ACTION_CLEAR_IDLE_NOTIFICATION"
        const val ACTION_EXECUTE_SHAKE_ACTION = "com.example.ACTION_EXECUTE_SHAKE_ACTION"
        const val EXTRA_SHAKE_ACTION_ID = "extra_shake_action_id"
        const val ACTION_SCREEN_RECORD_RESULT = "com.example.ACTION_SCREEN_RECORD_RESULT"
        const val ACTION_MUSIC_PLAY_PAUSE = "com.example.ACTION_MUSIC_PLAY_PAUSE"
        const val ACTION_MUSIC_STOP = "com.example.ACTION_MUSIC_STOP"
        const val EXTRA_RECORD_RESULT_CODE = "extra_record_result_code"
        const val EXTRA_RECORD_DATA = "extra_record_data"
        const val EXTRA_RECORD_WITH_AUDIO = "extra_record_with_audio"
        const val EXTRA_RECORD_PURPOSE = "extra_record_purpose"
        const val PREF_SHAKE_TORCH_ENABLED = "shake_torch_enabled"
        const val PREF_SHAKE_SENSITIVITY = "shake_sensitivity_threshold"
        const val PREF_HIDE_SHORTCUT_LABELS = "hide_shortcut_labels"
        var isRunning = false
            private set
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private val updateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_UPDATE_SETTINGS) {
                if (!::windowManager.isInitialized) {
                    windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
                }
                applyCustomizables()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("smart_dot_prefs", Context.MODE_PRIVATE)
        density = resources.displayMetrics.density
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        refreshInMemoryCaches()
        if (!isPrefListenerRegistered) {
            prefs.registerOnSharedPreferenceChangeListener(prefsChangeListener)
            isPrefListenerRegistered = true
        }
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        // Primary clip change listener disabled intentionally to prevent Android 12+
        // "Smart Shortcuts: All Features pasted from your clipboard" system toast.
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        if (!isScreenStateReceiverRegistered) {
            val screenFilter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            runCatching {
                ContextCompat.registerReceiver(
                    this,
                    screenStateReceiver,
                    screenFilter,
                    ContextCompat.RECEIVER_EXPORTED
                )
                isScreenStateReceiverRegistered = true
            }
        }
        syncShakeTorchListener()
        FloatingGalleryMusicHelper.preloadAllMediaAsync(this, serviceScope)
        FloatingMediaFilesHelper.preloadFoldersAsync(this, serviceScope)
        FloatingAppUsageWindow.preloadInBackground(this, serviceScope)
        runCatching { ScreenOcrHelper.prewarm(this) }
        runCatching { SmartDotTtsWarmup.prewarm(this) }
        Handler(Looper.getMainLooper()).post {
            prewarmFloatingWebViews()
        }
        FloatingGalleryMusicHelper.onBackgroundPlaybackChanged = { isPlaying, trackTitle, windowOpen ->
            Handler(Looper.getMainLooper()).post {
                updateMusicMiniPillAndNotification(isPlaying, trackTitle, windowOpen)
            }
        }
        SmartDotAccessibilityService.syncUserPausedFromPrefs(this)
        isShieldHidden = SmartDotAccessibilityService.isShieldActive
        SmartDotAccessibilityService.onShieldStateChangedListener = { shieldActive ->
            Handler(Looper.getMainLooper()).post {
                setBankingShieldHidden(shieldActive)
            }
        }
        SmartDotAccessibilityService.onSystemUiOverlayEventListener = {
            Handler(Looper.getMainLooper()).post {
                ensureEdgeSidebarVisibleForSystemUi()
            }
        }
        SmartDotAccessibilityService.onAccessibilityConnectionChangedListener = { connected ->
            Handler(Looper.getMainLooper()).post {
                syncShakeTorchListener()
                if (connected && screenRecorderManager?.isRecording != true) {
                    clearIdleForegroundNotification()
                }
            }
        }
    }

    private fun clearIdleForegroundNotification() {
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(FLOATING_FG_NOTIF_ID)
        }
    }

    internal fun getCurrentScreenBoundsPx(
        expectedOrientation: Int = resources.configuration.orientation
    ): Pair<Int, Int> {
        var widthPx = 0
        var heightPx = 0
        if (::windowManager.isInitialized) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    val b = windowManager.currentWindowMetrics.bounds
                    widthPx = b.width()
                    heightPx = b.height()
                }
            }
            if (widthPx <= 0 || heightPx <= 0) {
                runCatching {
                    val dm = android.util.DisplayMetrics()
                    @Suppress("DEPRECATION")
                    windowManager.defaultDisplay?.getRealMetrics(dm)
                    if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                        widthPx = dm.widthPixels
                        heightPx = dm.heightPixels
                    }
                }
            }
        }
        if (widthPx <= 0 || heightPx <= 0) {
            widthPx = resources.displayMetrics.widthPixels.coerceAtLeast(1)
            heightPx = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        }
        if (expectedOrientation == Configuration.ORIENTATION_LANDSCAPE && widthPx < heightPx) {
            return heightPx to widthPx
        }
        if (expectedOrientation == Configuration.ORIENTATION_PORTRAIT && widthPx > heightPx) {
            return heightPx to widthPx
        }
        return widthPx to heightPx
    }

    internal fun clampFloatingDotAndUpdateLayout(
        expectedOrientation: Int = resources.configuration.orientation
    ) {
        if (!::floatingView.isInitialized || !::params.isInitialized || !::windowManager.isInitialized) return
        if (!isFloatingViewAdded && !floatingView.isAttachedToWindow) return

        val (screenW, screenH) = getCurrentScreenBoundsPx(expectedOrientation)
        val dotW = when {
            floatingView.width > 0 -> floatingView.width
            ::imgFloatingDot.isInitialized && imgFloatingDot.layoutParams?.width ?: 0 > 0 ->
                imgFloatingDot.layoutParams.width
            else -> (56 * density).toInt().coerceAtLeast(1)
        }
        val dotH = when {
            floatingView.height > 0 -> floatingView.height
            ::imgFloatingDot.isInitialized && imgFloatingDot.layoutParams?.height ?: 0 > 0 ->
                imgFloatingDot.layoutParams.height
            else -> (56 * density).toInt().coerceAtLeast(1)
        }
        val maxX = (screenW - dotW).coerceAtLeast(0)
        val maxY = (screenH - dotH).coerceAtLeast(0)
        val clampedX = params.x.coerceIn(0, maxX)
        val clampedY = params.y.coerceIn(0, maxY)
        params.x = clampedX
        params.y = clampedY
        lastX = clampedX
        lastY = clampedY
        if (::prefs.isInitialized) {
            saveLocation(clampedX, clampedY)
        }
        if (!isShieldHidden) {
            floatingView.visibility = View.VISIBLE
            if (::imgFloatingDot.isInitialized) {
                imgFloatingDot.visibility = View.VISIBLE
            }
        }
        runCatching { windowManager.updateViewLayout(floatingView, params) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::windowManager.isInitialized) {
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        }
        if (!::prefs.isInitialized) {
            prefs = getSharedPreferences("smart_dot_prefs", Context.MODE_PRIVATE)
        }
        density = resources.displayMetrics.density
        clampFloatingDotAndUpdateLayout(newConfig.orientation)
        setupSidebarWidget(newConfig.orientation)
        if (activePopupWindow?.isShowing == true) {
            if (isPopupAlignedToEdge) {
                showSidebarPanel()
            } else {
                showAssistantSidebar()
            }
        }
        Handler(Looper.getMainLooper()).post {
            if (::windowManager.isInitialized && ::prefs.isInitialized) {
                clampFloatingDotAndUpdateLayout(newConfig.orientation)
                setupSidebarWidget(newConfig.orientation)
            }
        }
    }

    private fun ensureCachesInitialized() {
        if (!isCachesInitialized) {
            refreshInMemoryCaches()
        }
    }

    internal fun refreshInMemoryCaches() {
        if (!::prefs.isInitialized) {
            prefs = getSharedPreferences("smart_dot_prefs", Context.MODE_PRIVATE)
        }
        EdgeGestureDetector.EdgeGesture.entries.forEach { gesture ->
            cachedEdgeGestures[gesture] = EdgeGestureDetector.getAssignedAction(prefs, gesture)
        }
        SwipeGestureHelper.SwipeDirection.entries.forEach { dir ->
            cachedSwipeGestures[dir] = SwipeGestureHelper.getAssignedAction(prefs, dir)
        }
        val verticalGestures = listOf(
            EdgeGestureDetector.EdgeGesture.SWIPE_UP,
            EdgeGestureDetector.EdgeGesture.SWIPE_DOWN,
            EdgeGestureDetector.EdgeGesture.SWIPE_UP_HOLD,
            EdgeGestureDetector.EdgeGesture.SWIPE_DOWN_HOLD,
            EdgeGestureDetector.EdgeGesture.UP_THEN_LEFT,
            EdgeGestureDetector.EdgeGesture.DOWN_THEN_LEFT,
            EdgeGestureDetector.EdgeGesture.UP_THEN_DOWN,
            EdgeGestureDetector.EdgeGesture.DOWN_THEN_UP
        )
        cachedHasVerticalEdgeGesture = verticalGestures.any { (cachedEdgeGestures[it] ?: "none") != "none" }
        cachedPopupWidthDp = prefs.getInt("menu_width_dp", 250)
        cachedPopupHeightDp = prefs.getInt("menu_height_dp", 250)
        cachedMenuAnimSpeedMs = prefs.getInt("menu_anim_speed_ms", 0).coerceIn(0, 60).toLong()
        val accentHex = prefs.getString("dot_color", "#00E5FF") ?: "#00E5FF"
        cachedAccentColorInt = try {
            Color.parseColor(accentHex)
        } catch (_: Exception) {
            Color.parseColor("#00E5FF")
        }
        cachedIconPackStyle = prefs.getString("icon_pack", PanelIconStyleHelper.DEFAULT_STYLE)
            ?: PanelIconStyleHelper.DEFAULT_STYLE
        cachedApplyCustomAccentColor = PanelIconStyleHelper.isApplyCustomAccentColorEnabled(prefs)
        cachedSidebarEdge = resolveEffectiveSidebarEdge(resources.configuration.orientation)
        cachedDotPositionLocked = prefs.getBoolean("dot_position_locked", false)
        cachedDotSwipeThresholdDp = prefs.getInt("sidebar_sensitivity", 25).coerceAtLeast(22)
        cachedGridRows = prefs.getInt("menu_grid_rows", 3).coerceAtLeast(1)
        cachedGridCols = prefs.getInt("menu_grid_cols", 3).coerceIn(1, 5)
        cachedHideShortcutLabels = prefs.getBoolean(PREF_HIDE_SHORTCUT_LABELS, false)
        cachedShortcutIconSizePreset = prefs.getString("shortcut_icon_size_preset", "Extra Large") ?: "Extra Large"
        cachedIconCircleSizeDp = prefs.getInt(
            PanelIconStyleHelper.PREF_ICON_CIRCLE_SIZE,
            PanelIconStyleHelper.DEFAULT_ICON_CIRCLE_SIZE_DP
        ).coerceIn(PanelIconStyleHelper.MIN_ICON_CIRCLE_SIZE_DP, PanelIconStyleHelper.MAX_ICON_CIRCLE_SIZE_DP)
        val defaultTopShortcuts = "calculator,vpn,clipboard,notes,open_app_drawer,settings"
        val topSavedStr = prefs.getString("top_shortcuts_list", defaultTopShortcuts) ?: defaultTopShortcuts
        val parsedTop = topSavedStr.split(",").filter { it.isNotEmpty() }.toMutableList()
        // Replace legacy Translate icon immediately after Calculator (or any legacy "translate" tab) with One-Click VPN
        var topChanged = false
        val calcIdx = parsedTop.indexOf("calculator")
        if (calcIdx >= 0 && calcIdx + 1 < parsedTop.size &&
            parsedTop[calcIdx + 1] in setOf("translate", "screen_translate", "floating_translator")
        ) {
            parsedTop[calcIdx + 1] = "vpn"
            topChanged = true
        }
        for (i in parsedTop.indices) {
            if (parsedTop[i] == "translate") {
                parsedTop[i] = "vpn"
                topChanged = true
            }
        }
        if (topChanged) {
            prefs.edit().putString("top_shortcuts_list", parsedTop.joinToString(",")).apply()
        }
        cachedTopShortcuts = parsedTop
        cachedShortcutPages = computeShortcutsPages(prefs)
        isCachesInitialized = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val isScreenRecordResult = intent?.action == ACTION_SCREEN_RECORD_RESULT
        val recordResultCode = intent?.getIntExtra(EXTRA_RECORD_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val recordData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RECORD_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RECORD_DATA)
        }
        val recordPurpose = intent?.getStringExtra(EXTRA_RECORD_PURPOSE).orEmpty()
        val withAudioExtra = intent?.getBooleanExtra(EXTRA_RECORD_WITH_AUDIO, false) == true
        val canStartProjectionFgs = isScreenRecordResult &&
            recordResultCode == Activity.RESULT_OK &&
            recordData != null
        val a11yActive = SmartDotAccessibilityService.isAccessibilityServiceEnabled(this)
        val isAudioCaptureActive = FloatingAudioRecorder.state != FloatingAudioRecorder.RecorderState.IDLE
        if (intent?.action == ACTION_CLEAR_IDLE_NOTIFICATION) {
            if (a11yActive && screenRecorderManager?.isRecording != true && !isAudioCaptureActive) {
                clearIdleForegroundNotification()
            }
            if (isRunning) {
                return START_STICKY
            }
        }

        val hasMicPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val isRecordingActive = canStartProjectionFgs || (screenRecorderManager?.isRecording == true) || isAudioCaptureActive
        if (isRecordingActive || !a11yActive) {
            try {
                val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    var computed = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    if (canStartProjectionFgs ||
                        screenRecorderManager?.isRecording == true ||
                        (isAudioCaptureActive && FloatingAudioRecorder.isSystemSoundEnabled && FloatingAudioRecorder.hasActiveProjection())
                    ) {
                        computed = computed or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    }
                    if (hasMicPerm && (withAudioExtra || (isAudioCaptureActive && FloatingAudioRecorder.isMicEnabled))) {
                        computed = computed or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    }
                    computed
                } else {
                    0
                }
                ServiceCompat.startForeground(this, FLOATING_FG_NOTIF_ID, getForegroundNotification(), fgsType)
            } catch (e: Exception) {
                Log.e("FloatingService", "Failed starting foreground service", e)
                isRunning = false
                stopSelf()
                return START_NOT_STICKY
            }
        } else {
            clearIdleForegroundNotification()
        }

        if (intent?.action == ACTION_MUSIC_PLAY_PAUSE) {
            FloatingGalleryMusicHelper.toggleBackgroundPlayPause()
        } else if (intent?.action == ACTION_MUSIC_STOP) {
            stopMusicPlaybackAndCancelNotification()
        } else if (intent?.action == ACTION_EXECUTE_SHAKE_ACTION) {
            val shakeActionId = intent.getStringExtra(EXTRA_SHAKE_ACTION_ID)
            if (!shakeActionId.isNullOrBlank()) {
                executeAction(shakeActionId)
            }
        } else if (intent?.action == BootReceiver.ACTION_SHAKE_HEARTBEAT) {
            if (prefs.getBoolean(PREF_SHAKE_TORCH_ENABLED, false)) {
                reRegisterShakeSensor()
                if (!SmartDotAccessibilityService.isHandlingShakeTorch()) {
                    scheduleShakeHeartbeatAlarm(this)
                }
            } else {
                cancelShakeHeartbeatAlarm(this)
            }
        }

        if (isScreenRecordResult) {
            if (canStartProjectionFgs && recordData != null) {
                if (recordPurpose == FloatingAudioRecorder.PURPOSE_AUDIO_CAPTURE) {
                    FloatingAudioRecorder.onMediaProjectionGranted(this, recordResultCode, recordData)
                } else {
                    startScreenRecordingSession(recordResultCode, recordData, withAudioExtra)
                }
            } else {
                Toast.makeText(this, getString(R.string.screen_record_failed), Toast.LENGTH_SHORT).show()
            }
        }

        if (!Settings.canDrawOverlays(this)) {
            Log.w("FloatingService", "SYSTEM_ALERT_WINDOW permission not granted; stopping overlay service.")
            isRunning = false
            stopSelf()
            return START_NOT_STICKY
        }

        if (!::windowManager.isInitialized) {
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        }

        if (!isUpdateReceiverRegistered) {
            val filter = IntentFilter(ACTION_UPDATE_SETTINGS)
            try {
                ContextCompat.registerReceiver(
                    this,
                    updateReceiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
                )
                isUpdateReceiverRegistered = true
            } catch (e: Exception) {
                Log.e("FloatingService", "Failed registering settings updateReceiver", e)
            }
        }

        val dotEnabled = prefs.getBoolean("floating_dot_enabled", true)
        val sidebarEnabled = prefs.getBoolean("sidebar_enabled", true)
        if (!dotEnabled && !sidebarEnabled) {
            Log.i("FloatingService", "Both Floating Dot and Edge Sidebar are OFF; stopping service.")
            isRunning = false
            stopSelf()
            return START_NOT_STICKY
        }

        val dotMissing = dotEnabled && (!::floatingView.isInitialized || (!isFloatingViewAdded && !floatingView.isAttachedToWindow))
        val sidebarMissing = sidebarEnabled && sidebarView == null
        val needsOverlaySetup = !isRunning || dotMissing || sidebarMissing

        if (needsOverlaySetup) {
            val attached = setupFloatingWidget()
            isRunning = attached
            if (!attached) {
                Log.e("FloatingService", "Overlay setup failed; stopping service so state stays accurate.")
                stopSelf()
                return START_NOT_STICKY
            }
        } else {
            applyCustomizables()
        }

        val currentPaused = SmartDotAccessibilityService.syncUserPausedFromPrefs(this)
        setBankingShieldHidden(if (currentPaused) false else SmartDotAccessibilityService.isShieldActive)

        return START_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "smart_dot_channel",
                "Floating Shortcuts Active Widget",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the Floating Shortcuts overlay widget running smoothly in the background."
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun getForegroundNotification(): Notification {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        )

        return NotificationCompat.Builder(this, "smart_dot_channel")
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle("Floating Shortcuts Active")
            .setContentText("Tap to configure themes and sidebar utility layers.")
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
    }

    private fun setupFloatingWidget(): Boolean {
        val dotEnabled = prefs.getBoolean("floating_dot_enabled", true)
        val dotAdded = if (dotEnabled) {
            ensureFloatingDotAttached()
        } else {
            detachFloatingDot()
            false
        }
        setupSidebarWidget()
        return dotAdded || sidebarView != null
    }

    private fun detachFloatingDot() {
        if (::floatingView.isInitialized && (isFloatingViewAdded || floatingView.isAttachedToWindow)) {
            try {
                windowManager.removeView(floatingView)
            } catch (_: Exception) {}
        }
        isFloatingViewAdded = false
    }

    private fun ensureFloatingDotAttached(): Boolean {
        if (::floatingView.isInitialized && (isFloatingViewAdded || floatingView.isAttachedToWindow)) {
            val dotVis = if (isShieldHidden) View.GONE else View.VISIBLE
            floatingView.visibility = dotVis
            if (::imgFloatingDot.isInitialized) {
                imgFloatingDot.visibility = dotVis
            }
            applyDotCustomizables()
            return true
        }

        floatingView = LayoutInflater.from(this).inflate(R.layout.floating_dot_layout, null)
        imgFloatingDot = floatingView.findViewById(R.id.img_floating_dot)

        // Loading shared widget geometries
        lastX = prefs.getInt("last_x", 150)
        lastY = prefs.getInt("last_y", 350)

        params = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
        }

        params.gravity = Gravity.TOP or Gravity.START
        val (initialScreenW, initialScreenH) = getCurrentScreenBoundsPx()
        val approxDotSize = (prefs.getInt("dot_size", 56) * density).toInt().coerceAtLeast(1)
        lastX = lastX.coerceIn(0, (initialScreenW - approxDotSize).coerceAtLeast(0))
        lastY = lastY.coerceIn(0, (initialScreenH - approxDotSize).coerceAtLeast(0))
        params.x = lastX
        params.y = lastY

        applyDotCustomizables()

        imgFloatingDot.setOnTouchListener(object : View.OnTouchListener {
            private var maxX = 0
            private var maxY = 0
            private var velocityTracker: VelocityTracker? = null

            override fun onTouch(v: View?, event: MotionEvent?): Boolean {
                if (event == null) return false
                val isPositionLocked = prefs.getBoolean("dot_position_locked", false)

                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startTime = System.currentTimeMillis()
                        initialX = params.x
                        initialY = params.y
                        startRawX = event.rawX
                        startRawY = event.rawY
                        isDragging = false

                        velocityTracker?.recycle()
                        velocityTracker = VelocityTracker.obtain().also { tracker ->
                            val rawEvent = MotionEvent.obtain(event).apply {
                                setLocation(event.rawX, event.rawY)
                            }
                            tracker.addMovement(rawEvent)
                            rawEvent.recycle()
                        }

                        // Precalculate boundaries on touch down using real rotated window bounds
                        val (screenW, screenH) = getCurrentScreenBoundsPx()
                        val dotWidth = floatingView.width.coerceAtLeast((56 * density).toInt())
                        val dotHeight = floatingView.height.coerceAtLeast((56 * density).toInt())
                        maxX = (screenW - dotWidth).coerceAtLeast(0)
                        maxY = (screenH - dotHeight).coerceAtLeast(0)
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        velocityTracker?.let { tracker ->
                            val rawEvent = MotionEvent.obtain(event).apply {
                                setLocation(event.rawX, event.rawY)
                            }
                            tracker.addMovement(rawEvent)
                            rawEvent.recycle()
                        }

                        val diffX = event.rawX - startRawX
                        val diffY = event.rawY - startRawY

                        if (!isDragging && (abs(diffX) > dragDistanceThreshold || abs(diffY) > dragDistanceThreshold)) {
                            if (activePopupWindow?.isShowing == true) {
                                activePopupWindow?.dismiss()
                            }
                            isDragging = true
                        }

                        // When Lock Position is ON, keep the Floating Dot fixed in place so swipes trigger gestures cleanly
                        if (!isPositionLocked && isDragging) {
                            params.x = (initialX + diffX.toInt()).coerceIn(0, maxX)
                            params.y = (initialY + diffY.toInt()).coerceIn(0, maxY)

                            try {
                                windowManager.updateViewLayout(floatingView, params)
                            } catch (e: Exception) {
                                // Suppress trace log spam in high-frequency update loops
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        val duration = System.currentTimeMillis() - startTime
                        val finalDiffX = event.rawX - startRawX
                        val finalDiffY = event.rawY - startRawY

                        var speed = 0f
                        velocityTracker?.let { tracker ->
                            val rawEvent = MotionEvent.obtain(event).apply {
                                setLocation(event.rawX, event.rawY)
                            }
                            tracker.addMovement(rawEvent)
                            rawEvent.recycle()
                            tracker.computeCurrentVelocity(1000)
                            speed = hypot(tracker.xVelocity, tracker.yVelocity)
                            tracker.recycle()
                        }
                        velocityTracker = null

                        if (isPositionLocked) {
                            val dotSwipeThreshold = cachedDotSwipeThresholdDp * density
                            val direction = SwipeGestureHelper.detectSwipeDirection(
                                dx = finalDiffX,
                                dy = finalDiffY,
                                velocityPxPerSec = speed,
                                minDeltaPx = dotSwipeThreshold,
                                inwardIsRight = false
                            )
                            if (direction != null) {
                                executeSwipeGesture(direction, isSidebarOrigin = false)
                            } else if (abs(finalDiffX) < dragDistanceThreshold && abs(finalDiffY) < dragDistanceThreshold && duration < clickTimeThreshold) {
                                handleDotClick()
                            }
                        } else {
                            if (!isDragging || (abs(finalDiffX) < dragDistanceThreshold && abs(finalDiffY) < dragDistanceThreshold && duration < clickTimeThreshold)) {
                                lastX = params.x.coerceIn(0, maxX)
                                lastY = params.y.coerceIn(0, maxY)
                                handleDotClick()
                            } else {
                                lastX = params.x.coerceIn(0, maxX)
                                lastY = params.y.coerceIn(0, maxY)
                                saveLocation(lastX, lastY)
                            }
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        velocityTracker?.recycle()
                        velocityTracker = null
                        return true
                    }
                }
                return false
            }
        })

        return if (isShieldHidden) {
            floatingView.visibility = View.GONE
            if (::imgFloatingDot.isInitialized) {
                imgFloatingDot.visibility = View.GONE
            }
            isFloatingViewAdded = false
            true
        } else {
            try {
                floatingView.setLayerType(View.LAYER_TYPE_NONE, null)
                windowManager.addView(floatingView, params)
                isFloatingViewAdded = true
                true
            } catch (e: Exception) {
                Log.e("FloatingService", "Failed rendering floating dot overlay on display.", e)
                isFloatingViewAdded = false
                false
            }
        }
    }

    private fun handleDotClick() {
        if (activePopupWindow?.isShowing == true) {
            activePopupWindow?.dismiss()
            return
        }

        val clickTime = System.currentTimeMillis()
        if (clickTime - lastDismissTime < 60) {
            return
        }

        showAssistantSidebar()
    }

    private fun getShortcutsPages(prefs: SharedPreferences): List<List<String>> {
        if (isCachesInitialized && cachedShortcutPages.isNotEmpty()) {
            return cachedShortcutPages
        }
        return computeShortcutsPages(prefs)
    }

    private fun computeShortcutsPages(prefs: SharedPreferences): List<List<String>> {
        val defaultString = "home,back,recent_apps,floating_viewer,flashlight,screen_copy,accessibility_settings,google_ai_mode,floating_browser,floating_music,chrome,floating_youtube,floating_meta_ai,floating_facebook,chatgpt,floating_notes,find_song,floating_whatsapp"
        val legacy = prefs.getString("shortcuts_list", defaultString) ?: defaultString

        val cols = prefs.getInt("menu_grid_cols", 3).coerceIn(1, 5)
        val rows = prefs.getInt("menu_grid_rows", 3).coerceAtLeast(1)
        val pageSize = cols * rows

        // Split legacy flat shortcut layout with optional | character indicators
        val rawParts = if (legacy.contains("|")) {
            legacy.replace("|", ",").split(",")
        } else {
            legacy.split(",")
        }

        val flatList = ArrayList<String>()
        for (part in rawParts) {
            flatList.add(part.trim())
        }

        // Guarantee at least 3 pages
        val minPages = 3
        val requiredPagesCount = maxOf(minPages, (flatList.size + pageSize - 1) / pageSize)
        val totalRequiredSlots = requiredPagesCount * pageSize

        // Pad pages to have exactly physical pageSize dimensions
        while (flatList.size < totalRequiredSlots) {
            flatList.add("")
        }

        return flatList.take(totalRequiredSlots).chunked(pageSize)
    }

    private fun saveShortcutsPages(prefs: SharedPreferences, pages: List<List<String>>) {
        val savedString = pages.map { it.joinToString(",") }.joinToString("|")
        prefs.edit().apply {
            putString("shortcuts_list_pages", savedString)
            putString("shortcuts_list", pages.flatten().joinToString(","))
            apply()
        }
        refreshInMemoryCaches()
    }

    private fun showShortcutSelectorDialog(onShortcutSelected: (String) -> Unit) {
        val dialog = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Select Shortcut")
            .setCancelable(true)

        val allActions = getAllAvailableActions(prefs)
        val actionIds = allActions.map { it.id }.toTypedArray()
        val actionNames = allActions.map { it.name }.toTypedArray()

        dialog.setItems(actionNames) { d, which ->
            val selectedId = actionIds[which]
            d.dismiss()
            if (selectedId == "custom_app") {
                showCustomAppPickerDialog { savedActionId ->
                    onShortcutSelected(savedActionId)
                }
            } else {
                onShortcutSelected(selectedId)
            }
        }
        
        val alert = dialog.create()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            alert.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        } else {
            @Suppress("DEPRECATION")
            alert.window?.setType(WindowManager.LayoutParams.TYPE_PHONE)
        }
        alert.show()
    }

    private fun showCustomAppPickerDialog(onAppPicked: (String) -> Unit) {
        serviceScope.launch {
            val installedApps = withContext(Dispatchers.IO) {
                val pm = packageManager
                val queryIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val resolved = runCatching { pm.queryIntentActivities(queryIntent, 0) }.getOrDefault(emptyList())
                val seen = HashSet<String>()
                resolved.mapNotNull { info ->
                    val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg == packageName || !seen.add(pkg)) return@mapNotNull null
                    val label = runCatching { info.loadLabel(pm).toString().trim() }.getOrDefault(pkg).ifEmpty { pkg }
                    pkg to label
                }.sortedBy { it.second.lowercase(Locale.getDefault()) }
            }
            if (installedApps.isEmpty()) {
                Toast.makeText(this@FloatingService, "No launchable apps found", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val labels = installedApps.map { it.second }.toTypedArray()
            val alert = android.app.AlertDialog.Builder(this@FloatingService, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Add Installed App to Shortcuts")
                .setItems(labels) { d, which ->
                    val (pkg, label) = installedApps[which]
                    val saved = saveCustomAppShortcut(prefs, label, pkg)
                    d.dismiss()
                    if (saved != null) {
                        refreshInMemoryCaches()
                        Toast.makeText(this@FloatingService, "Added $label to Shortcuts", Toast.LENGTH_SHORT).show()
                        onAppPicked(saved.id)
                    }
                }
                .setNegativeButton("Cancel", null)
                .create()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                alert.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            } else {
                @Suppress("DEPRECATION")
                alert.window?.setType(WindowManager.LayoutParams.TYPE_PHONE)
            }
            runCatching { alert.show() }
        }
    }

    private fun getSystemDrawable(attrId: Int): Drawable? {
        val attrs = intArrayOf(attrId)
        val ta = obtainStyledAttributes(attrs)
        val drawable = ta.getDrawable(0)
        ta.recycle()
        return drawable
    }

    private fun isTabTool(shortcutId: String): Boolean {
        return when (shortcutId) {
            "calculator", "clipboard", "notes", "open_app_drawer", "settings" -> true
            else -> false
        }
    }

    private fun showAssistantSidebar() {
        showAssistantSidebarCustom(false)
    }

    private fun showSidebarPanel() {
        showAssistantSidebarCustom(true)
    }

    private fun hideFloatingMenu() {
        val popup = activePopupWindow
        activePopupWindow = null
        popupSessionJob?.cancel()
        popupSessionJob = null
        if (popup != null && popup.isShowing) {
            runCatching { popup.dismiss() }
        }
    }

    private fun showAssistantSidebarCustom(alignToEdge: Boolean) {
        if (isShieldHidden) return
        isPopupAlignedToEdge = alignToEdge
        Log.i("FloatingService", "Popup opened.")
        // Do NOT call primaryClip automatically here to prevent Android 12+ clipboard toast.

        hideFloatingMenu()
        popupSessionJob = Job(serviceScope.coroutineContext[Job])

        val anchorToken: View? = if (alignToEdge) {
            sidebarView?.takeIf { it.isAttachedToWindow }
                ?: (if (::imgFloatingDot.isInitialized && imgFloatingDot.isAttachedToWindow) imgFloatingDot else null)
        } else {
            (if (::imgFloatingDot.isInitialized && imgFloatingDot.isAttachedToWindow) imgFloatingDot else null)
                ?: sidebarView?.takeIf { it.isAttachedToWindow }
        }
        if (anchorToken == null) {
            Log.w("FloatingService", "Cannot show sidebar popup: overlay anchor view is not attached.")
            return
        }

        try {
            ensureCachesInitialized()
            val inflater = getSystemService(Context.LAYOUT_INFLATER_SERVICE) as LayoutInflater
            val popupView = inflater.inflate(R.layout.floating_popup_layout, null)

            val (screenWidth, screenHeight) = getCurrentScreenBoundsPx()
            val currentDensity = resources.displayMetrics.density

            val popupWidthDp = cachedPopupWidthDp
            val popupHeightDp = cachedPopupHeightDp

            val marginPx = (16 * currentDensity).toInt()
            val popupWidth = (popupWidthDp * currentDensity).toInt().coerceAtMost((screenWidth - marginPx).coerceAtLeast(100))
            val popupHeight = (popupHeightDp * currentDensity).toInt().coerceAtMost((screenHeight - marginPx).coerceAtLeast(100))

            // Active Theme/Accent setup from RAM cache
            val activeAccentColor = cachedAccentColorInt
            val iconPackStyle = cachedIconPackStyle

            // Configure Menu Card container: use window's native hardware pipeline (avoid offscreen LAYER_TYPE_HARDWARE
            // stalling SurfaceSyncGroup inside PopupWindow) + strictly consume clicks inside bounds
            val container = popupView.findViewById<LinearLayout>(R.id.ll_popup_container)
            container.setLayerType(View.LAYER_TYPE_NONE, null)
            container.isClickable = true
            container.isFocusable = true
            container.setOnClickListener {
                // Consume background card taps so they never leak to the outside rootBackdrop
            }
            applyPopupPanelStyle(container, iconPackStyle, activeAccentColor, currentDensity)

            // Bind unified tabs & tools identically for BOTH Floating Dot and Edge Sidebar
            bindSidebarTabs(popupView, activeAccentColor, currentDensity)
            bindCustomShortcutsGrid(popupView, activeAccentColor, currentDensity)
            bindAppsTab(popupView, activeAccentColor)
            bindClipboardTab(popupView, activeAccentColor)
            bindNotesTab(popupView, activeAccentColor)
            bindCalculatorTab(popupView, activeAccentColor)
            bindTranslateTab(popupView, activeAccentColor)
            bindAiAssistantTab(popupView, activeAccentColor)

            // Positions (respect system navigation bar and status/cutout insets)
            var safeTopInset = 0
            var safeBottomInset = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    val insets = WindowInsetsCompat.toWindowInsetsCompat(
                        windowManager.currentWindowMetrics.windowInsets
                    ).getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                    safeTopInset = insets.top
                    safeBottomInset = insets.bottom
                }
            }
            if (safeBottomInset <= 0) {
                val navId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
                if (navId > 0) safeBottomInset = runCatching { resources.getDimensionPixelSize(navId) }.getOrDefault(0)
            }
            val spacingPx = (8 * currentDensity).toInt()
            val minPosY = marginPx + safeTopInset
            val maxPosY = (screenHeight - safeBottomInset - popupHeight - marginPx).coerceAtLeast(minPosY)
            val maxPosX = (screenWidth - popupWidth).coerceAtLeast(0)

            var posX = 0
            var posY = 0

            if (alignToEdge) {
                val sidebarEdge = resolveEffectiveSidebarEdge(resources.configuration.orientation)
                posX = if (sidebarEdge == "Left") {
                    (4 * currentDensity).toInt()
                } else {
                    (screenWidth - popupWidth - (4 * currentDensity).toInt()).coerceAtLeast(0)
                }

                // Align next to the current vertical drag position of the sidebar handle
                val spar = sidebarParams
                if (spar != null) {
                    val currentY = spar.y
                    val handleHeight = (130 * currentDensity).toInt()
                    val centerY = currentY + handleHeight / 2
                    posY = (centerY - popupHeight / 2).coerceIn(minPosY, maxPosY)
                } else {
                    posY = ((screenHeight - popupHeight) / 2).coerceIn(minPosY, maxPosY)
                }
            } else {
                // Position alignment next to the floating dot safely
                val dotW = if (::imgFloatingDot.isInitialized) imgFloatingDot.width else (56 * currentDensity).toInt()
                val dotH = if (::imgFloatingDot.isInitialized) imgFloatingDot.height else (56 * currentDensity).toInt()
                val pX = if (lastX + dotW / 2 < screenWidth / 2) {
                    lastX + dotW + spacingPx
                } else {
                    lastX - popupWidth - spacingPx
                }
                posX = pX.coerceIn(0, maxPosX)
                val pY = lastY + (dotH / 2) - (popupHeight / 2)
                posY = pY.coerceIn(minPosY, maxPosY)
            }

            // Full-screen transparent backdrop root: ONLY outside taps dismiss the menu
            val rootBackdrop = FrameLayout(this).apply {
                tag = "popup_root_backdrop"
                setBackgroundColor(Color.TRANSPARENT)
                clipChildren = false
                clipToPadding = false
                isClickable = true
                isFocusable = true
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            val cardLp = FrameLayout.LayoutParams(popupWidth, popupHeight, Gravity.TOP or Gravity.START).apply {
                leftMargin = posX
                topMargin = posY
            }
            rootBackdrop.addView(popupView, cardLp)

            val popupWindow = PopupWindow(
                rootBackdrop,
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                true
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                popupWindow.windowLayoutType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                popupWindow.windowLayoutType = WindowManager.LayoutParams.TYPE_PHONE
            }

            popupWindow.isClippingEnabled = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                popupWindow.isAttachedInDecor = false
            }
            popupWindow.isOutsideTouchable = false
            popupWindow.isFocusable = true
            popupWindow.inputMethodMode = PopupWindow.INPUT_METHOD_NEEDED
            popupWindow.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

            rootBackdrop.setOnClickListener {
                hideFloatingMenu()
            }

            popupWindow.setOnDismissListener {
                lastDismissTime = System.currentTimeMillis()
                if (activePopupWindow === popupWindow) {
                    activePopupWindow = null
                    popupSessionJob?.cancel()
                    popupSessionJob = null
                }
            }

            // Thin 14dp bottom pill handle swipe gestures on Floating Shortcuts panel
            var isPopupMaximized = false
            fun applyPopupBounds(maximize: Boolean) {
                isPopupMaximized = maximize
                val targetW = if (maximize) (screenWidth - marginPx).coerceAtLeast(popupWidth) else popupWidth
                val targetH = if (maximize) {
                    (screenHeight - safeTopInset - safeBottomInset - marginPx).coerceAtLeast(popupHeight)
                } else {
                    popupHeight
                }
                val targetX = if (maximize) marginPx / 2 else posX
                val targetY = if (maximize) safeTopInset + (marginPx / 2) else posY
                val lp = container.layoutParams as? FrameLayout.LayoutParams
                    ?: FrameLayout.LayoutParams(targetW, targetH, Gravity.TOP or Gravity.START)
                lp.width = targetW
                lp.height = targetH
                lp.leftMargin = targetX
                lp.topMargin = targetY
                container.layoutParams = lp
                container.requestLayout()
            }
            popupView.findViewById<View>(R.id.popup_bottom_handle_pill)?.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 1.5f * currentDensity
                setColor(Color.argb(165, 148, 163, 184))
            }
            val swipeContainer = container as? BottomEdgeSwipeLinearLayout
            swipeContainer?.apply {
                bottomSwipeThresholdPx = 60f
                minClickSlopPx = 25f
                bottomEdgeZoneHeightPx = 16f * currentDensity
                excludedRightCornerPx = 36f * currentDensity
                onBottomSwipeUpClose = {
                    hideFloatingMenu()
                }
                onBottomSwipeDownMaximize = {
                    applyPopupBounds(!isPopupMaximized)
                }
                isMaximizedProvider = { isPopupMaximized }
                onMaximizedRestoreGesture = {
                    if (isPopupMaximized) {
                        applyPopupBounds(false)
                    }
                }
                onBottomLeftDiagonalShrink = {
                    hideFloatingMenu()
                }
                onWindowBackKey = {
                    hideFloatingMenu()
                    true
                }
            }

            // Zero-lag popup display (0ms instant reveal or fast <= 60ms fade)
            val animDurationMs = cachedMenuAnimSpeedMs
            container.scaleX = 1f
            container.scaleY = 1f
            container.alpha = if (animDurationMs <= 0L) 1f else 0f

            activePopupWindow = popupWindow
            popupWindow.showAtLocation(anchorToken, Gravity.TOP or Gravity.START, 0, 0)

            if (animDurationMs > 0L) {
                container.post {
                    if (activePopupWindow === popupWindow) {
                        container.animate()
                            .alpha(1f)
                            .setDuration(animDurationMs)
                            .start()
                    }
                }
            }

            // 36dp x 36dp bottom-right corner resize handle for Shortcuts Menu
            popupView.findViewById<ImageView>(R.id.btn_popup_resize_grip)?.let { resizeGrip ->
                resizeGrip.setColorFilter(
                    PanelIconStyleHelper.resolvePanelAccentColor(iconPackStyle, activeAccentColor, cachedApplyCustomAccentColor),
                    PorterDuff.Mode.SRC_IN
                )
                resizeGrip.setOnTouchListener(object : View.OnTouchListener {
                    private var downRawX = 0f
                    private var downRawY = 0f
                    private var startW = popupWidth
                    private var startH = popupHeight
                    private var curW = popupWidth
                    private var curH = popupHeight

                    override fun onTouch(v: View, event: MotionEvent): Boolean {
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                downRawX = event.rawX
                                downRawY = event.rawY
                                startW = container.width.takeIf { it > 0 } ?: curW
                                startH = container.height.takeIf { it > 0 } ?: curH
                                return true
                            }
                            MotionEvent.ACTION_MOVE -> {
                                val minW = (200 * currentDensity).toInt()
                                val minH = (220 * currentDensity).toInt()
                                val maxW = (screenWidth - posX - (8 * currentDensity).toInt()).coerceAtLeast(minW)
                                val maxH = (screenHeight - safeBottomInset - posY - (8 * currentDensity).toInt()).coerceAtLeast(minH)
                                curW = (startW + (event.rawX - downRawX).toInt()).coerceIn(minW, maxW)
                                curH = (startH + (event.rawY - downRawY).toInt()).coerceIn(minH, maxH)
                                val lp = container.layoutParams as? FrameLayout.LayoutParams
                                    ?: FrameLayout.LayoutParams(curW, curH, Gravity.TOP or Gravity.START)
                                lp.width = curW
                                lp.height = curH
                                container.layoutParams = lp
                                container.requestLayout()
                                return true
                            }
                            MotionEvent.ACTION_UP -> {
                                val newWidthDp = (curW / currentDensity.coerceAtLeast(1f)).roundToInt().coerceIn(200, 460)
                                val newHeightDp = (curH / currentDensity.coerceAtLeast(1f)).roundToInt().coerceIn(220, 760)
                                prefs.edit()
                                    .putInt("menu_width_dp", newWidthDp)
                                    .putInt("menu_height_dp", newHeightDp)
                                    .apply()
                                refreshInMemoryCaches()
                                return true
                            }
                        }
                        return false
                    }
                })
            }
        } catch (e: Exception) {
            Log.e("FloatingService", "Failed opening assistant sidebar popup", e)
            activePopupWindow = null
        }
    }

    // -------------------------------------------------------------
    // Core Sidebar Page Navigation
    // -------------------------------------------------------------
    private fun bindSidebarTabs(popupView: View, accentColor: Int, density: Float) {
        val tabBar = popupView.findViewById<LinearLayout>(R.id.tab_bar) ?: return
        tabBar.removeAllViews()
        tabBar.clipChildren = false
        tabBar.clipToPadding = false

        ensureCachesInitialized()
        val popupWidthDp = cachedPopupWidthDp
        val popupHeightDp = cachedPopupHeightDp
        val tabBarHeightDp = if (popupHeightDp <= 270) 36 else 42
        tabBar.layoutParams = tabBar.layoutParams?.apply {
            height = (tabBarHeightDp * density).toInt()
        }

        val layoutActions = popupView.findViewById<View>(R.id.layout_tab_actions)
        val layoutApps = popupView.findViewById<View>(R.id.layout_tab_apps)
        val layoutClipboard = popupView.findViewById<View>(R.id.layout_tab_clipboard)
        val layoutNotes = popupView.findViewById<View>(R.id.layout_tab_notes)
        val layoutCalc = popupView.findViewById<View>(R.id.layout_tab_calc)
        val layoutTranslate = popupView.findViewById<View>(R.id.layout_tab_translate)
        val layoutAi = popupView.findViewById<View>(R.id.layout_tab_ai)
        val btnOpenAiPanel = popupView.findViewById<View>(R.id.btn_open_ai_panel)
        val ivAiStripIcon = popupView.findViewById<ImageView>(R.id.iv_ai_strip_icon)
        val tvAiStripBadge = popupView.findViewById<TextView>(R.id.tv_ai_strip_badge)

        val isLightPanel = PanelIconStyleHelper.isLightPanelStyle(cachedIconPackStyle)
        val stylePanelAccent = PanelIconStyleHelper.resolvePanelAccentColor(
            style = cachedIconPackStyle,
            accentColor = accentColor,
            useCustomAccent = cachedApplyCustomAccentColor
        )
        // Hide extra AI strip inside popup so it doesn't waste vertical space
        btnOpenAiPanel?.visibility = View.GONE
        ivAiStripIcon?.setColorFilter(stylePanelAccent, PorterDuff.Mode.SRC_IN)
        tvAiStripBadge?.setTextColor(stylePanelAccent)

        val layouts = listOf(layoutActions, layoutApps, layoutClipboard, layoutNotes, layoutCalc, layoutTranslate, layoutAi)
        layouts.forEach { it?.visibility = View.GONE }
        layoutActions?.visibility = View.VISIBLE

        val activeTabColor = if (isLightPanel) {
            PanelIconStyleHelper.getDarkAdaptiveColor(accentColor)
        } else {
            stylePanelAccent
        }
        val inactiveTabColor = if (isLightPanel) {
            Color.parseColor("#475569")
        } else {
            Color.argb(175, Color.red(activeTabColor), Color.green(activeTabColor), Color.blue(activeTabColor))
        }
        val secondaryLayouts = listOfNotNull(layoutApps, layoutClipboard, layoutNotes, layoutCalc, layoutTranslate, layoutAi)
        if (isLightPanel) {
            secondaryLayouts.forEach { sec ->
                sec.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 12f * density
                    setColor(Color.parseColor("#F20F172A"))
                }
            }
        } else {
            secondaryLayouts.forEach { sec -> sec.background = null }
        }

        val topShortcuts = cachedTopShortcuts.map { id ->
            if (id == "translate") "vpn" else id
        }.toMutableList()

        var activeTabIndex = -1
        val tabButtons = ArrayList<ImageView>()

        fun updateTabStyles() {
            for (i in tabButtons.indices) {
                if (i == activeTabIndex) {
                    tabButtons[i].setColorFilter(activeTabColor, PorterDuff.Mode.SRC_IN)
                    tabButtons[i].scaleX = 1.12f
                    tabButtons[i].scaleY = 1.12f
                } else {
                    tabButtons[i].setColorFilter(inactiveTabColor, PorterDuff.Mode.SRC_IN)
                    tabButtons[i].scaleX = 1.0f
                    tabButtons[i].scaleY = 1.0f
                }
            }
        }

        btnOpenAiPanel?.setOnClickListener {
            activeTabIndex = -1
            layouts.forEach { it?.visibility = View.GONE }
            layoutAi?.visibility = View.VISIBLE
            updateTabStyles()
        }

        val presetScale = PanelIconStyleHelper.presetToScale(cachedShortcutIconSizePreset)
        val circleFactor = (cachedIconCircleSizeDp.toFloat() / PanelIconStyleHelper.DEFAULT_ICON_CIRCLE_SIZE_DP.toFloat())
            .coerceIn(0.75f, 1.35f)
        val baseTabPadDp = if (popupWidthDp <= 270 || popupHeightDp <= 270) 6.5f else 7.5f
        val tabPadPx = ((baseTabPadDp / (presetScale * 0.65f + circleFactor * 0.35f)).coerceIn(3f, 12f) * density).toInt()
        topShortcuts.forEachIndexed { index, shortcutId ->
            val iconRes = getActionIcon(shortcutId)
            val actionName = getActionName(shortcutId)

            val tabButton = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginStart = (1 * density).toInt()
                    marginEnd = (1 * density).toInt()
                }
                tag = iconRes
                setImageResource(iconRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
                setColorFilter(inactiveTabColor, PorterDuff.Mode.SRC_IN)
                setPadding(tabPadPx, tabPadPx, tabPadPx, tabPadPx)
                background = getSystemDrawable(android.R.attr.selectableItemBackgroundBorderless)
                isClickable = true
                isFocusable = true
                contentDescription = "$actionName Tab Button"

                setOnClickListener {
                    if (isTabTool(shortcutId)) {
                        if (activeTabIndex == index && shortcutId != "settings") {
                            activeTabIndex = -1
                            layouts.forEach { it?.visibility = View.GONE }
                            layoutActions?.visibility = View.VISIBLE
                            updateTabStyles()
                            return@setOnClickListener
                        }
                        activeTabIndex = index
                        layouts.forEach { it?.visibility = View.GONE }
                        when (shortcutId) {
                            "calculator" -> layoutCalc?.visibility = View.VISIBLE
                            "translate" -> layoutTranslate?.visibility = View.VISIBLE
                            "clipboard" -> layoutClipboard?.visibility = View.VISIBLE
                            "notes" -> layoutNotes?.visibility = View.VISIBLE
                            "open_app_drawer" -> layoutApps?.visibility = View.VISIBLE
                            "settings" -> {
                                activeTabIndex = -1
                                layoutActions?.visibility = View.VISIBLE
                                launchSettings()
                            }
                        }
                        updateTabStyles()
                    } else {
                        activeTabIndex = -1
                        layouts.forEach { it?.visibility = View.GONE }
                        layoutActions?.visibility = View.VISIBLE
                        updateTabStyles()
                        executeAction(shortcutId)
                    }
                }

                setOnLongClickListener {
                    showShortcutSelectorDialog { selectedId ->
                        topShortcuts[index] = selectedId
                        prefs.edit().putString("top_shortcuts_list", topShortcuts.joinToString(",")).apply()
                        if (isPopupAlignedToEdge) showSidebarPanel() else showAssistantSidebar()
                    }
                    true
                }
            }
            tabButtons.add(tabButton)
            tabBar.addView(tabButton)
        }
    }

    private fun switchActivePopupToAiTab(): Boolean {
        val popupContent = activePopupWindow?.takeIf { it.isShowing }?.contentView ?: return false
        val layoutAi = popupContent.findViewById<View>(R.id.layout_tab_ai) ?: return false
        listOf(
            R.id.layout_tab_actions,
            R.id.layout_tab_apps,
            R.id.layout_tab_clipboard,
            R.id.layout_tab_notes,
            R.id.layout_tab_calc,
            R.id.layout_tab_translate
        ).forEach { id ->
            popupContent.findViewById<View>(id)?.visibility = View.GONE
        }
        layoutAi.visibility = View.VISIBLE
        return true
    }

    private fun switchActivePopupToAppsTab(): Boolean {
        val popupContent = activePopupWindow?.takeIf { it.isShowing }?.contentView ?: return false
        val layoutActions = popupContent.findViewById<View>(R.id.layout_tab_actions)
        val layoutApps = popupContent.findViewById<View>(R.id.layout_tab_apps) ?: return false
        val layoutClipboard = popupContent.findViewById<View>(R.id.layout_tab_clipboard)
        val layoutNotes = popupContent.findViewById<View>(R.id.layout_tab_notes)
        val layoutCalc = popupContent.findViewById<View>(R.id.layout_tab_calc)
        val layoutTranslate = popupContent.findViewById<View>(R.id.layout_tab_translate)
        val layoutAi = popupContent.findViewById<View>(R.id.layout_tab_ai)

        listOf(layoutActions, layoutClipboard, layoutNotes, layoutCalc, layoutTranslate, layoutAi).forEach {
            it?.visibility = View.GONE
        }
        layoutApps.visibility = View.VISIBLE

        val tabBar = popupContent.findViewById<LinearLayout>(R.id.tab_bar)
        val accentHex = prefs.getString("dot_color", "#00E5FF") ?: "#00E5FF"
        val activeAccent = try {
            Color.parseColor(accentHex)
        } catch (_: Exception) {
            Color.parseColor("#00E5FF")
        }
        if (tabBar != null) {
            for (i in 0 until tabBar.childCount) {
                val child = tabBar.getChildAt(i) as? ImageView ?: continue
                val isAppsTab = child.contentDescription?.toString()?.contains("Drawer", ignoreCase = true) == true
                if (isAppsTab) {
                    child.setColorFilter(activeAccent, PorterDuff.Mode.SRC_IN)
                    child.scaleX = 1.15f
                    child.scaleY = 1.15f
                } else {
                    child.setColorFilter(Color.parseColor("#64748B"), PorterDuff.Mode.SRC_IN)
                    child.scaleX = 1.0f
                    child.scaleY = 1.0f
                }
            }
        }
        return true
    }

    // -------------------------------------------------------------
    // Tab 2: Unified Utility & Installed App Launcher (Freeform Window)
    // -------------------------------------------------------------
    private data class LaunchableAppEntry(
        val packageName: String,
        val activityName: String,
        val label: String,
        val icon: Drawable
    )

    private fun bindAppsTab(popupView: View, accentColor: Int) {
        val rowChrome = popupView.findViewById<LinearLayout>(R.id.row_chrome)
        val rowWhatsapp = popupView.findViewById<LinearLayout>(R.id.row_whatsapp)
        val rowCalculator = popupView.findViewById<LinearLayout>(R.id.row_calculator)
        val dynamicContainer = popupView.findViewById<LinearLayout>(R.id.dynamic_app_shortcuts)

        fun tintRowIcon(row: LinearLayout?) {
            val icon = row?.getChildAt(0) as? ImageView
            icon?.setColorFilter(accentColor, PorterDuff.Mode.SRC_IN)
        }
        tintRowIcon(rowChrome)
        tintRowIcon(rowWhatsapp)
        tintRowIcon(rowCalculator)

        rowChrome?.setOnClickListener {
            activePopupWindow?.dismiss()
            launchChrome()
        }
        rowWhatsapp?.setOnClickListener {
            activePopupWindow?.dismiss()
            launchWhatsApp()
        }
        rowCalculator?.setOnClickListener {
            activePopupWindow?.dismiss()
            launchCalculator()
        }

        if (dynamicContainer == null) return
        dynamicContainer.removeAllViews()

        val currentJob = popupSessionJob ?: serviceScope.coroutineContext[Job]
        serviceScope.launch(currentJob ?: Dispatchers.Main) {
            val apps = withContext(Dispatchers.IO) {
                val pm = packageManager
                val queryIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val resolved = runCatching { pm.queryIntentActivities(queryIntent, 0) }.getOrDefault(emptyList())
                val seenPackages = HashSet<String>()
                resolved.mapNotNull { info ->
                    val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg == packageName || !seenPackages.add(pkg)) return@mapNotNull null
                    val act = info.activityInfo.name ?: return@mapNotNull null
                    val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg)
                    val icon = runCatching { info.loadIcon(pm) }.getOrNull()
                        ?: ContextCompat.getDrawable(this@FloatingService, R.drawable.ic_tab_apps)
                        ?: return@mapNotNull null
                    LaunchableAppEntry(pkg, act, label, icon)
                }.sortedBy { it.label.lowercase(Locale.getDefault()) }
            }

            val activeContent = activePopupWindow?.contentView
            if (activeContent == null || (activeContent !== popupView && popupView.parent !== activeContent)) {
                return@launch
            }
            dynamicContainer.removeAllViews()

            if (apps.isEmpty()) {
                val emptyView = TextView(this@FloatingService).apply {
                    text = "No launchable apps discovered."
                    setTextColor(Color.parseColor("#64748B"))
                    textSize = 12f
                    setPadding((10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
                }
                dynamicContainer.addView(emptyView)
                return@launch
            }

            val rowHeightPx = (48 * density).toInt()
            val iconSizePx = (24 * density).toInt()
            val horizontalPadPx = (10 * density).toInt()
            val bottomMarginPx = (4 * density).toInt()

            for (app in apps) {
                val row = LinearLayout(this@FloatingService).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        rowHeightPx
                    ).apply {
                        bottomMargin = bottomMarginPx
                    }
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(horizontalPadPx, 0, horizontalPadPx, 0)
                    background = getSystemDrawable(android.R.attr.selectableItemBackground)
                    isClickable = true
                    isFocusable = true
                    tag = app.packageName
                    contentDescription = "Launch ${app.label}"
                }

                val iconView = ImageView(this@FloatingService).apply {
                    layoutParams = LinearLayout.LayoutParams(iconSizePx, iconSizePx)
                    setImageDrawable(app.icon)
                    contentDescription = null
                }

                val titleView = TextView(this@FloatingService).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = (12 * density).toInt()
                    }
                    text = app.label
                    setTextColor(Color.WHITE)
                    textSize = 13f
                    setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }

                row.addView(iconView)
                row.addView(titleView)

                row.setOnClickListener {
                    activePopupWindow?.dismiss()
                    val launchIntent = packageManager.getLaunchIntentForPackage(app.packageName)
                        ?: Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_LAUNCHER)
                            setClassName(app.packageName, app.activityName)
                        }
                    FreeformWindowLauncher.launchFullscreen(
                        this@FloatingService,
                        launchIntent,
                        app.label
                    )
                }

                dynamicContainer.addView(row)
            }
        }
    }

    // -------------------------------------------------------------
    // Tab 1: Custom Re-mappable 12-Slot Shortcuts Grid (3 Columns)
    // -------------------------------------------------------------
    private fun getActionIcon(actionId: String): Int {
        if (isCustomWhatsAppShortcut(actionId)) return R.drawable.ic_radial_whatsapp
        return when (actionId) {
            "home" -> R.drawable.ic_radial_home
            "back" -> R.drawable.ic_radial_back
            "recent_apps" -> R.drawable.ic_radial_recents
            "screenshot" -> R.drawable.ic_radial_screenshot
            "screen_copy" -> R.drawable.ic_screen_text_copy
            "screen_translate", "translate" -> R.drawable.ic_tab_translate
            "paste" -> R.drawable.ic_shortcut_paste
            "clipboard" -> R.drawable.ic_tab_clipboard
            "notes" -> R.drawable.ic_tab_notes
            "screen_record" -> android.R.drawable.presence_video_online
            "ask_ai" -> android.R.drawable.ic_btn_speak_now
            "notifications" -> R.drawable.ic_radial_notifications
            "quick_settings" -> R.drawable.ic_radial_quick_settings
            "lock_screen" -> android.R.drawable.ic_lock_lock
            "settings" -> R.drawable.ic_radial_settings
            "whatsapp" -> R.drawable.ic_radial_whatsapp
            "calculator" -> R.drawable.ic_tab_calc
            "chrome" -> R.drawable.ic_radial_chrome
            "flashlight" -> R.drawable.ic_app_flashlight
            "camera" -> android.R.drawable.ic_menu_camera
            "gallery" -> android.R.drawable.ic_menu_gallery
            "youtube" -> android.R.drawable.ic_menu_slideshow
            "gmail" -> android.R.drawable.ic_dialog_email
            "files" -> android.R.drawable.ic_menu_save
            "wifi" -> android.R.drawable.ic_menu_info_details
            "mobile_data" -> android.R.drawable.ic_menu_share
            "bluetooth" -> android.R.drawable.ic_menu_compass
            "brightness" -> android.R.drawable.ic_menu_view
            "volume" -> android.R.drawable.ic_lock_silent_mode_off
            "mute" -> android.R.drawable.ic_lock_silent_mode
            "dnd_mode" -> android.R.drawable.presence_busy
            "auto_rotate" -> android.R.drawable.ic_menu_rotate
            "dark_mode" -> android.R.drawable.ic_menu_day
            "airplane_mode" -> android.R.drawable.ic_menu_directions
            "hotspot" -> android.R.drawable.ic_menu_share
            "split_screen" -> android.R.drawable.ic_menu_crop
            "floating_window" -> R.drawable.ic_floating_window
            "open_menu" -> R.drawable.ic_tab_actions
            "realme_smart_sidebar" -> R.drawable.ic_floating_window
            "open_app_drawer" -> R.drawable.ic_tab_apps
            "voice_assistant" -> android.R.drawable.ic_btn_speak_now
            "about_app" -> android.R.drawable.ic_menu_info_details
            "clock" -> android.R.drawable.ic_menu_today
            "contacts" -> android.R.drawable.ic_menu_my_calendar
            "messages" -> android.R.drawable.ic_menu_send
            "custom_app" -> android.R.drawable.ic_menu_add
            "floating_browser" -> R.drawable.ic_radial_chrome
            "floating_youtube" -> android.R.drawable.ic_menu_slideshow
            "floating_notes" -> R.drawable.ic_tab_notes
            "floating_calculator" -> R.drawable.ic_tab_calc
            "floating_translator" -> R.drawable.ic_tab_translate
            "floating_viewer" -> android.R.drawable.ic_menu_gallery
            "floating_photos_videos" -> android.R.drawable.ic_menu_gallery
            "floating_music" -> android.R.drawable.ic_media_play
            "floating_media_files" -> android.R.drawable.ic_menu_gallery
            "floating_whatsapp" -> R.drawable.ic_radial_whatsapp
            "floating_meta_ai" -> R.drawable.ic_floating_meta_ai
            "floating_instagram", "floating_facebook", "floating_facebook_1", "floating_facebook_2", "floating_facebook_3", "floating_telegram" -> R.drawable.ic_floating_window
            "voice_link_video_to_text" -> android.R.drawable.ic_btn_speak_now
            "payment_history" -> android.R.drawable.ic_menu_recent_history
            "app_usage_history" -> android.R.drawable.ic_menu_recent_history
            "long_screenshot" -> R.drawable.ic_radial_screenshot
            "vpn" -> R.drawable.ic_tab_vpn
            "find_song" -> android.R.drawable.ic_btn_speak_now
            "audio_record" -> android.R.drawable.ic_btn_speak_now
            "google_ai_mode" -> R.drawable.ic_toolbar_ai_mode
            "gemini" -> R.drawable.ic_toolbar_gemini
            "chatgpt" -> R.drawable.ic_toolbar_chatgpt
            "google_lens" -> R.drawable.ic_toolbar_lens
            "auto_scroller" -> android.R.drawable.arrow_down_float
            "auto_clicker" -> android.R.drawable.ic_menu_mylocation
            "power_menu" -> android.R.drawable.ic_lock_power_off
            "volume_panel" -> android.R.drawable.ic_lock_silent_mode_off
            "media_play_pause" -> android.R.drawable.ic_media_play
            "media_next" -> android.R.drawable.ic_media_next
            "brightness_up", "brightness_down" -> android.R.drawable.ic_menu_day
            "qr_scanner" -> android.R.drawable.ic_menu_camera
            "chrome_incognito", "chrome_search" -> R.drawable.ic_radial_chrome
            "youtube_subscriptions", "youtube_search" -> android.R.drawable.ic_menu_slideshow
            "whatsapp_chat", "whatsapp_camera", "whatsapp_meta_ai" -> R.drawable.ic_radial_whatsapp
            "settings_wifi", "settings_bluetooth", "settings_battery", "settings_app_info", "accessibility_settings" -> R.drawable.ic_radial_settings
            "display_over_apps" -> R.drawable.ic_floating_window
            "custom_url_intent" -> android.R.drawable.ic_menu_directions
            else -> R.drawable.ic_radial_settings
        }
    }

    private fun getActionName(actionId: String): String = resolveShortcutShortLabel(actionId, prefs)

    private fun toggleFlashlight() {
        val cameraManager = getSystemService(Context.CAMERA_SERVICE) as? android.hardware.camera2.CameraManager ?: return
        try {
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                runCatching {
                    cameraManager.getCameraCharacteristics(id)
                        .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }.getOrDefault(false)
            } ?: cameraManager.cameraIdList.firstOrNull() ?: return
            SmartDotAccessibilityService.instance?.let { a11y ->
                isFlashlightOn = a11y.isTorchActive
            }
            isFlashlightOn = !isFlashlightOn
            cameraManager.setTorchMode(cameraId, isFlashlightOn)
            Toast.makeText(this, if (isFlashlightOn) "Flashlight ON" else "Flashlight OFF", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(this, "Torch control error: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setFlashlightEnabled(desiredOn: Boolean) {
        val cameraManager = getSystemService(Context.CAMERA_SERVICE) as? android.hardware.camera2.CameraManager ?: return
        try {
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                runCatching {
                    cameraManager.getCameraCharacteristics(id)
                        .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }.getOrDefault(false)
            } ?: cameraManager.cameraIdList.firstOrNull() ?: return
            isFlashlightOn = desiredOn
            cameraManager.setTorchMode(cameraId, desiredOn)
            Toast.makeText(this, if (desiredOn) "Flashlight ON" else "Flashlight OFF", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun executeSwipeGesture(
        direction: SwipeGestureHelper.SwipeDirection,
        isSidebarOrigin: Boolean
    ) {
        ensureCachesInitialized()
        val fallback = if (direction == SwipeGestureHelper.SwipeDirection.SWIPE_LEFT) "screen_copy" else "none"
        val actionId = cachedSwipeGestures[direction] ?: fallback
        if (actionId != "none") {
            executeAction(actionId)
        } else if (isSidebarOrigin && direction == SwipeGestureHelper.SwipeDirection.SWIPE_LEFT) {
            showSidebarPanel()
        }
    }

    private fun executeEdgeGesture(gesture: EdgeGestureDetector.EdgeGesture) {
        ensureCachesInitialized()
        val actionId = cachedEdgeGestures[gesture] ?: gesture.defaultActionId
        when {
            gesture == EdgeGestureDetector.EdgeGesture.TAP -> {
                if (actionId == "open_menu" || actionId == "none") {
                    showSidebarPanel()
                } else {
                    executeAction(actionId)
                }
            }
            gesture == EdgeGestureDetector.EdgeGesture.SWIPE_LEFT && actionId == "none" -> {
                showSidebarPanel()
            }
            actionId == "open_menu" -> showSidebarPanel()
            actionId != "none" -> executeAction(actionId)
        }
    }

    private fun getOrCreateFloatingWindowManager(): FloatingWindowManager {
        if (!::windowManager.isInitialized) {
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        }
        return floatingWindowManager ?: FloatingWindowManager(this, windowManager).also { mgr ->
            mgr.onWindowOrderChanged = {
                Handler(Looper.getMainLooper()).post {
                    reassertSidebarAndDotOnTop()
                }
            }
            floatingWindowManager = mgr
        }
    }

    internal fun reassertSidebarAndDotOnTop() {
        if (isShieldHidden || !::windowManager.isInitialized) return
        if (::floatingView.isInitialized && (isFloatingViewAdded || floatingView.isAttachedToWindow)) {
            runCatching {
                windowManager.removeView(floatingView)
                windowManager.addView(floatingView, params)
            }
        }
        val sbView = sidebarView
        val sbParams = sidebarParams
        if (sbView != null && sbParams != null && (isSidebarViewAdded || sbView.isAttachedToWindow)) {
            runCatching {
                windowManager.removeView(sbView)
                windowManager.addView(sbView, sbParams)
            }
        }
    }

    private fun prewarmFloatingWebViews() {
        runCatching {
            val webViewDir = (applicationContext ?: this).getDir("webview", Context.MODE_PRIVATE)
            listOf("variations_seed", "variations_seed_new").forEach { name ->
                val f = java.io.File(webViewDir, name)
                if (f.exists() && f.length() == 0L) {
                    f.delete()
                }
            }
        }
        runCatching { getOrCreateCachedBrowserWebView() }
        runCatching { getOrCreateCachedGoogleAiWebView() }
        runCatching { FloatingMiniApps.prewarmMetaAiWebView(this@FloatingService) }
        runCatching { FloatingMiniApps.prewarmWhatsAppWebView(this@FloatingService) }
    }

    private fun createPrewarmedWebView(initialUrl: String): WebView {
        val appCtx = applicationContext ?: this
        return WebView(appCtx).apply {
            setBackgroundColor(Color.WHITE)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            FloatingMiniApps.configureWebViewCommon(appCtx, this, desktopMode = false)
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
            }
            loadUrl(initialUrl)
        }
    }

    private fun getOrCreateCachedBrowserWebView(): WebView {
        return cachedBrowserWebView ?: createPrewarmedWebView("https://www.google.com").also {
            cachedBrowserWebView = it
        }
    }

    private fun getOrCreateCachedGoogleAiWebView(): WebView {
        return cachedGoogleAiWebView ?: createPrewarmedWebView("https://www.google.com/search?udm=50").also {
            cachedGoogleAiWebView = it
        }
    }

    private fun configureMetaAiWebView(webView: WebView) {
        webView.setBackgroundColor(Color.WHITE)
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            userAgentString = "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.6478.122 Mobile Safari/537.36"
            mediaPlaybackRequiresUserGesture = false
            loadsImagesAutomatically = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        runCatching {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(webView, true)
            cookieManager.flush()
        }
        val existingClient = webView.webViewClient
        webView.webViewClient = object : WebViewClient() {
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

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                existingClient?.onPageStarted(view, url, favicon) ?: super.onPageStarted(view, url, favicon)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                existingClient?.onPageFinished(view, url) ?: super.onPageFinished(view, url)
            }

            @Deprecated("Deprecated in Java")
            override fun shouldInterceptRequest(
                view: WebView?,
                url: String?
            ): android.webkit.WebResourceResponse? {
                @Suppress("DEPRECATION")
                return existingClient?.shouldInterceptRequest(view, url)
                    ?: super.shouldInterceptRequest(view, url)
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): android.webkit.WebResourceResponse? {
                return existingClient?.shouldInterceptRequest(view, request)
                    ?: super.shouldInterceptRequest(view, request)
            }
        }
    }

    private fun findFirstWebViewInHierarchy(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findFirstWebViewInHierarchy(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun getOrCreateProToolsManager(): ProToolsOverlayManager {
        if (!::windowManager.isInitialized) {
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        }
        return proToolsOverlayManager ?: ProToolsOverlayManager(this, windowManager).also {
            proToolsOverlayManager = it
        }
    }

    private fun setBankingShieldHidden(hidden: Boolean) {
        isShieldHidden = hidden
        if (hidden) {
            if (activePopupWindow?.isShowing == true) {
                activePopupWindow?.dismiss()
            }
            screenTextCopyController?.dismissOverlayIfShowing()
            screenTranslateController?.dismissOverlayIfShowing()

            if (::floatingView.isInitialized) {
                floatingView.visibility = View.GONE
                if (::imgFloatingDot.isInitialized) {
                    imgFloatingDot.visibility = View.GONE
                }
                if (isFloatingViewAdded || floatingView.isAttachedToWindow) {
                    runCatching { windowManager.removeView(floatingView) }
                }
                isFloatingViewAdded = false
            }

            sidebarView?.let { sb ->
                sb.visibility = View.GONE
                if (isSidebarViewAdded || sb.isAttachedToWindow) {
                    runCatching { windowManager.removeView(sb) }
                }
                isSidebarViewAdded = false
            }

            stopRecordingPillView?.let { pill ->
                pill.visibility = View.GONE
                if (pill.isAttachedToWindow) {
                    runCatching { windowManager.removeView(pill) }
                }
            }
        } else {
            val dotEnabled = prefs.getBoolean("floating_dot_enabled", true)
            if (dotEnabled && ::floatingView.isInitialized && ::params.isInitialized) {
                if (!isFloatingViewAdded && !floatingView.isAttachedToWindow) {
                    runCatching {
                        floatingView.setLayerType(View.LAYER_TYPE_NONE, null)
                        windowManager.addView(floatingView, params)
                        isFloatingViewAdded = true
                    }
                }
                floatingView.visibility = View.VISIBLE
                if (::imgFloatingDot.isInitialized) {
                    imgFloatingDot.visibility = View.VISIBLE
                }
            }

            val sidebarEnabled = prefs.getBoolean("sidebar_enabled", true)
            if (sidebarEnabled) {
                val sb = sidebarView
                val sp = sidebarParams
                if (sb != null && sp != null) {
                    if (!isSidebarViewAdded && !sb.isAttachedToWindow) {
                        runCatching {
                            sb.setLayerType(View.LAYER_TYPE_NONE, null)
                            windowManager.addView(sb, sp)
                            isSidebarViewAdded = true
                        }
                    }
                    sb.visibility = View.VISIBLE
                }
            }

            val pill = stopRecordingPillView
            val pillLp = stopRecordingPillParams
            if (pill != null && pillLp != null) {
                if (!pill.isAttachedToWindow) {
                    runCatching {
                        pill.setLayerType(View.LAYER_TYPE_NONE, null)
                        windowManager.addView(pill, pillLp)
                    }
                }
                pill.visibility = View.VISIBLE
            }
        }
        floatingWindowManager?.setShieldHidden(hidden)
        proToolsOverlayManager?.setShieldHidden(hidden)
    }

    private fun ensureEdgeSidebarVisibleForSystemUi() {
        if (isShieldHidden) return
        val sidebarEnabled = prefs.getBoolean("sidebar_enabled", true)
        val sb = sidebarView ?: return
        val sp = sidebarParams ?: return
        if (sidebarEnabled) {
            val screenHeight = resources.displayMetrics.heightPixels
            val navExclusionPx = (24f * density.coerceAtLeast(1f)).toInt().coerceAtMost(screenHeight / 8)
            val handleHeight = activeSidebarHeightPx.takeIf { it > 0 } ?: (130 * density).toInt()
            val yPercent = resolveSidebarVerticalPercent(prefs, screenHeight, handleHeight, navExclusionPx)
            sp.y = computeSidebarY(yPercent, screenHeight, handleHeight, navExclusionPx)
            if (!isSidebarViewAdded && !sb.isAttachedToWindow) {
                runCatching {
                    sb.setLayerType(View.LAYER_TYPE_NONE, null)
                    windowManager.addView(sb, sp)
                    isSidebarViewAdded = true
                }
            }
            sb.visibility = View.VISIBLE
            runCatching { windowManager.updateViewLayout(sb, sp) }
        }
    }

    private fun removeAllTextCopyOverlays() {
        if (activePopupWindow?.isShowing == true) {
            activePopupWindow?.dismiss()
        }
        screenTextCopyController?.dismissOverlayIfShowing()
        screenTranslateController?.dismissOverlayIfShowing()
        setOverlayViewsVisible(false)
    }

    private fun triggerGoogleLensOneTap() {
        removeAllTextCopyOverlays()
        val sInstance = SmartDotAccessibilityService.instance
        val mainHandler = Handler(Looper.getMainLooper())
        if (sInstance == null || SmartDotAccessibilityService.isUserPaused) {
            mainHandler.postDelayed({
                setOverlayViewsVisible(true)
                if (!SelectionToolbarHelper.launchNativeGoogleLens(this)) {
                    showAccessibilityDialog()
                }
            }, 180L)
            return
        }
        mainHandler.postDelayed({
            sInstance.captureScreenBitmapInMemory { bitmap ->
                mainHandler.post {
                    setOverlayViewsVisible(true)
                    if (bitmap != null) {
                        val launched = SelectionToolbarHelper.launchGoogleLensImage(this, bitmap)
                        if (!launched) {
                            Toast.makeText(this, "Google Lens not available on this device", Toast.LENGTH_SHORT).show()
                        }
                    } else if (!SelectionToolbarHelper.launchNativeGoogleLens(this)) {
                        Toast.makeText(this, "Google Lens not available on this device", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }, 180L)
    }

    private fun getConfiguredAccentColor(): Int {
        val hex = prefs.getString("dot_color", "#00E5FF") ?: "#00E5FF"
        return try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            Color.parseColor("#00E5FF")
        }
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val downEvent = KeyEvent(KeyEvent.ACTION_DOWN, keyCode)
        val upEvent = KeyEvent(KeyEvent.ACTION_UP, keyCode)
        audioManager.dispatchMediaKeyEvent(downEvent)
        audioManager.dispatchMediaKeyEvent(upEvent)
    }

    private fun launchClockAlarm() {
        activePopupWindow?.dismiss()
        val pm = packageManager
        val candidates = ArrayList<Intent>()
        candidates.add(Intent(AlarmClock.ACTION_SHOW_ALARMS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        candidates.add(Intent(AlarmClock.ACTION_SET_TIMER).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        val clockPackages = listOf(
            "com.coloros.alarmclock",
            "com.oplus.alarmclock",
            "com.google.android.deskclock",
            "com.android.deskclock",
            "com.sec.android.app.clockpackage"
        )
        clockPackages.forEach { pkg ->
            pm.getLaunchIntentForPackage(pkg)?.let { intent ->
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                candidates.add(intent)
            }
        }
        for (candidate in candidates) {
            val started = runCatching {
                startActivity(candidate)
                true
            }.getOrDefault(false)
            if (started) return
        }
        Toast.makeText(this, "Clock App not found.", Toast.LENGTH_SHORT).show()
    }

    private fun triggerQrScanner() {
        activePopupWindow?.dismiss()
        val scannerIntent = Intent(this, QrScannerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(scannerIntent) }
            .onFailure {
                Toast.makeText(this, "QR Scanner unavailable on this device.", Toast.LENGTH_SHORT).show()
            }
    }

    private fun triggerVoiceAssistant() {
        activePopupWindow?.dismiss()
        val pm = packageManager
        val explicitComponents = listOf(
            // Step 1: Official Google Assistant OpaActivity inside Google App
            ComponentName(
                "com.google.android.googlequicksearchbox",
                "com.google.android.apps.gsa.staticplugins.opa.OpaActivity"
            ),
            // Step 2: Standalone Google Assistant Activity
            ComponentName(
                "com.google.android.apps.googleassistant",
                "com.google.android.apps.googleassistant.AssistantActivity"
            )
        )
        for (comp in explicitComponents) {
            val queryIntent = Intent().apply {
                component = comp
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val isExportedAvailable = runCatching {
                pm.queryIntentActivities(queryIntent, 0)
                    .any { it.activityInfo?.exported == true }
            }.getOrDefault(false)
            if (isExportedAvailable) {
                val launchIntent = Intent(queryIntent).apply {
                    setPackage(comp.packageName)
                }
                val ok = runCatching {
                    startActivity(launchIntent)
                    true
                }.getOrDefault(false)
                if (ok) return
            }
        }

        // Step 2b: Standalone Google Assistant package launcher intent
        pm.getLaunchIntentForPackage("com.google.android.apps.googleassistant")?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }?.let { launchIntent ->
            val ok = runCatching {
                startActivity(launchIntent)
                true
            }.getOrDefault(false)
            if (ok) return
        }

        // Step 3: Voice command in Google App
        val voiceCommandIntent = Intent(Intent.ACTION_VOICE_COMMAND).apply {
            setPackage("com.google.android.googlequicksearchbox")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (voiceCommandIntent.resolveActivity(pm) != null) {
            val ok = runCatching {
                startActivity(voiceCommandIntent)
                true
            }.getOrDefault(false)
            if (ok) return
        }

        // Step 4: Generic Android ACTION_ASSIST fallback
        val assistIntent = Intent(Intent.ACTION_ASSIST).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val assistStarted = runCatching {
            startActivity(assistIntent)
            true
        }.getOrDefault(false)
        if (!assistStarted) {
            Toast.makeText(this, "Voice Assistant not found on this device", Toast.LENGTH_SHORT).show()
        }
    }

    private fun triggerOneTapQuickTileToggle(target: QuickTileAutomation.QuickTileTarget) {
        activePopupWindow?.dismiss()
        // 1. Native OS toggle first (Wi-Fi < Q, Bluetooth < Tiramisu, System Auto-Rotate)
        val silentResult = PrivilegedToggleHelper.toggleSilently(this, target)
        if (silentResult != null) {
            Toast.makeText(
                this,
                "${target.displayName} ${if (silentResult) "ON" else "OFF"}",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        // 2. Fast 80ms Accessibility Quick-Tile Clicker + auto-collapse if available & unpaused
        val a11yService = SmartDotAccessibilityService.instance
        if (a11yService != null && !SmartDotAccessibilityService.isUserPaused) {
            a11yService.performQuickTileToggle(target) { toggled ->
                if (!toggled) {
                    runCatching {
                        startActivity(QuickTileAutomation.buildFallbackSettingsIntent(target))
                    }
                }
            }
            return
        }

        // 3. Settings Panel fallback when Accessibility is disabled/paused
        runCatching {
            startActivity(QuickTileAutomation.buildFallbackSettingsIntent(target))
        }
    }

    private fun triggerPopOutActiveAppWindow() {
        activePopupWindow?.dismiss()
        val sInstance = SmartDotAccessibilityService.instance
        if (sInstance == null) {
            showAccessibilityDialog()
            return
        }
        val activePkg = sInstance.getActiveForegroundPackageName(excludedPackage = packageName)
        if (activePkg.isNullOrBlank()) {
            Toast.makeText(this, getString(R.string.floating_window_no_active_app), Toast.LENGTH_SHORT).show()
            return
        }
        val pm = packageManager
        val appLabel = runCatching {
            val appInfo = pm.getApplicationInfo(activePkg, 0)
            pm.getApplicationLabel(appInfo).toString()
        }.getOrNull() ?: activePkg
        val detectedUrl = sInstance.extractActiveBrowserUrl()

        val manager = getOrCreateFloatingWindowManager()
        val accentColor = getConfiguredAccentColor()
        when (val target = FreeformWindowLauncher.resolveFloatingTargetForPackage(activePkg, appLabel, detectedUrl)) {
            is FreeformWindowLauncher.FloatingAppTarget.SocialWeb -> {
                FloatingMiniApps.openFloatingSocialApp(this, manager, accentColor, target.appId)
            }
            is FreeformWindowLauncher.FloatingAppTarget.YouTube -> {
                FloatingMiniApps.openFloatingYouTube(this, manager, accentColor)
            }
            is FreeformWindowLauncher.FloatingAppTarget.AiWeb -> {
                FloatingMiniApps.openFloatingAiWebWindow(
                    context = this,
                    manager = manager,
                    accentColor = accentColor,
                    aiModeId = target.aiModeId,
                    stackNewInstance = true
                )
            }
            is FreeformWindowLauncher.FloatingAppTarget.Notes -> {
                FloatingMiniApps.openFloatingNotes(this, manager, serviceScope, accentColor)
            }
            is FreeformWindowLauncher.FloatingAppTarget.Calculator -> {
                FloatingMiniApps.openFloatingCalculator(this, manager, accentColor)
            }
            is FreeformWindowLauncher.FloatingAppTarget.MediaFiles -> {
                FloatingMiniApps.openFloatingMediaFiles(this, manager, accentColor)
            }
            is FreeformWindowLauncher.FloatingAppTarget.Browser -> {
                FloatingMiniApps.openFloatingBrowser(
                    context = this,
                    manager = manager,
                    accentColor = accentColor,
                    initialUrl = target.url,
                    navigateIfOpen = false,
                    stackNewInstance = true
                )
            }
        }
    }

    private fun executeAction(actionId: String) {
        if (isShieldHidden) return
        val context = this
        val pm = packageManager
        try {
            when (actionId) {
                "none" -> return
                "floating_browser" -> {
                    activePopupWindow?.dismiss()
                    val incognito = FloatingMiniApps.isBrowserIncognitoEnabled(this)
                    val rawCached = if (incognito) null else getOrCreateCachedBrowserWebView()
                    val canReuseCached = rawCached != null && rawCached.parent == null
                    FloatingMiniApps.openFloatingBrowser(
                        context = this,
                        manager = getOrCreateFloatingWindowManager(),
                        accentColor = getConfiguredAccentColor(),
                        initialUrl = "https://www.google.com",
                        prewarmedWebView = if (canReuseCached) rawCached else null,
                        retainCachedWebView = canReuseCached,
                        skipInitialReload = canReuseCached,
                        stackNewInstance = true
                    )
                }
                "floating_youtube" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingYouTube(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor())
                }
                "floating_notes" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingNotes(this, getOrCreateFloatingWindowManager(), serviceScope, getConfiguredAccentColor())
                }
                "floating_calculator" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingCalculator(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor())
                }
                "floating_translator" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingTranslator(this, getOrCreateFloatingWindowManager(), serviceScope, getConfiguredAccentColor())
                }
                "floating_viewer" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingViewer(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor())
                }
                "floating_photos_videos" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingPhotosVideosGallery(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor())
                }
                "floating_music" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingMusicPlayer(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor())
                }
                "floating_media_files" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingMediaFiles(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor())
                }
                "floating_whatsapp" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingSocialApp(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor(), "whatsapp")
                }
                "whatsapp_meta_ai" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openWhatsAppMetaAi(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor())
                }
                "floating_instagram" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingSocialApp(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor(), "instagram")
                }
                "floating_facebook", "floating_facebook_1" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingSocialApp(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor(), "facebook_1")
                }
                "floating_facebook_2" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingSocialApp(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor(), "facebook_2")
                }
                "floating_facebook_3" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingSocialApp(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor(), "facebook_3")
                }
                "voice_link_video_to_text" -> {
                    activePopupWindow?.dismiss()
                    FloatingVoiceLinkTextExtractor.open(this, getOrCreateFloatingWindowManager(), serviceScope, getConfiguredAccentColor())
                }
                "payment_history" -> {
                    activePopupWindow?.dismiss()
                    FloatingPaymentHistoryWindow.open(this, getOrCreateFloatingWindowManager(), serviceScope, getConfiguredAccentColor())
                }
                "app_usage_history" -> {
                    activePopupWindow?.dismiss()
                    FloatingAppUsageWindow.open(this, getOrCreateFloatingWindowManager(), serviceScope, getConfiguredAccentColor())
                }
                "long_screenshot" -> {
                    activePopupWindow?.dismiss()
                    LongScreenshotController.start(this, serviceScope, getConfiguredAccentColor())
                }
                "vpn" -> {
                    activePopupWindow?.dismiss()
                    VpnShortcutHelper.launchOneClickVpn(this)
                }
                "floating_telegram" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingSocialApp(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor(), "telegram")
                }
                "find_song" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.launchFindSong(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor())
                }
                "audio_record" -> {
                    activePopupWindow?.dismiss()
                    openFloatingAudioRecorder()
                }
                "google_ai_mode" -> {
                    activePopupWindow?.dismiss()
                    val incognito = FloatingMiniApps.isBrowserIncognitoEnabled(this)
                    val rawCached = if (incognito) null else getOrCreateCachedGoogleAiWebView()
                    val canReuseCached = rawCached != null && rawCached.parent == null
                    FloatingMiniApps.openFloatingBrowser(
                        context = this,
                        manager = getOrCreateFloatingWindowManager(),
                        accentColor = getConfiguredAccentColor(),
                        initialUrl = "https://www.google.com/search?udm=50",
                        navigateIfOpen = false,
                        prewarmedWebView = if (canReuseCached) rawCached else null,
                        retainCachedWebView = canReuseCached,
                        skipInitialReload = canReuseCached,
                        stackNewInstance = true
                    )
                }
                "chatgpt" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingBrowser(
                        context = this,
                        manager = getOrCreateFloatingWindowManager(),
                        accentColor = getConfiguredAccentColor(),
                        initialUrl = "https://chatgpt.com/",
                        navigateIfOpen = false,
                        stackNewInstance = true
                    )
                }
                "gemini" -> {
                    activePopupWindow?.dismiss()
                    FloatingMiniApps.openFloatingAiWebWindow(
                        context = this,
                        manager = getOrCreateFloatingWindowManager(),
                        accentColor = getConfiguredAccentColor(),
                        aiModeId = actionId,
                        stackNewInstance = true
                    )
                }
                "floating_meta_ai" -> {
                    activePopupWindow?.dismiss()
                    val metaWin = FloatingMiniApps.openFloatingBrowser(
                        context = this,
                        manager = getOrCreateFloatingWindowManager(),
                        accentColor = getConfiguredAccentColor(),
                        initialUrl = "https://www.meta.ai",
                        navigateIfOpen = false,
                        configureForMetaAi = true,
                        stackNewInstance = true
                    )
                    metaWin?.contentHost?.let { host ->
                        findFirstWebViewInHierarchy(host)?.let { wv ->
                            configureMetaAiWebView(wv)
                        }
                    }
                }
                "google_lens" -> triggerGoogleLensOneTap()
                "accessibility_settings" -> {
                    activePopupWindow?.dismiss()
                    val detailsIntent = SelectionToolbarHelper.createSmartDotAccessibilityDetailsIntent(this)
                    runCatching {
                        startActivity(detailsIntent)
                    }.onFailure {
                        startActivity(SelectionToolbarHelper.createSmartDotAccessibilityFragmentFallbackIntent(this))
                    }
                }
                "display_over_apps" -> {
                    activePopupWindow?.dismiss()
                    startActivity(SelectionToolbarHelper.createDisplayOverAppsIntent(this))
                }
                "auto_scroller" -> {
                    activePopupWindow?.dismiss()
                    getOrCreateProToolsManager().toggleAutoScroller()
                }
                "auto_clicker" -> {
                    activePopupWindow?.dismiss()
                    getOrCreateProToolsManager().toggleAutoClicker(getConfiguredAccentColor())
                }
                "home" -> performGlobalActionSafety(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
                "back" -> performGlobalActionSafety(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                "recent_apps" -> performGlobalActionSafety(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)
                "lock_screen" -> {
                    activePopupWindow?.dismiss()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        val sInstance = SmartDotAccessibilityService.instance
                        if (sInstance != null) {
                            sInstance.performLockScreen()
                        } else {
                            showAccessibilityDialog()
                        }
                    } else {
                        Toast.makeText(this, "Lock Screen requires Android 9 or above.", Toast.LENGTH_SHORT).show()
                    }
                }
                "power_menu" -> {
                    activePopupWindow?.dismiss()
                    val sInstance = SmartDotAccessibilityService.instance
                    if (sInstance != null) {
                        sInstance.dispatchPowerDialogAction()
                    } else {
                        showAccessibilityDialog()
                    }
                }
                "screenshot" -> triggerScreenshot()
                "screen_copy" -> startScreenTextCopy()
                "screen_translate" -> startScreenTranslate()
                "paste" -> triggerPasteShortcut()
                "screen_record" -> openFloatingAudioRecorder()
                "ask_ai" -> {
                    if (!switchActivePopupToAiTab()) {
                        if (isPopupAlignedToEdge) showSidebarPanel() else showAssistantSidebar()
                        switchActivePopupToAiTab()
                    }
                }
                "notifications" -> performGlobalActionSafety(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
                "quick_settings" -> performGlobalActionSafety(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                "split_screen" -> {
                    activePopupWindow?.dismiss()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        val sInstance = SmartDotAccessibilityService.instance
                        if (sInstance != null) {
                            sInstance.performSplitScreen()
                        } else {
                            showAccessibilityDialog()
                        }
                    } else {
                        Toast.makeText(this, "Split screen is supported on Nougat and above.", Toast.LENGTH_SHORT).show()
                    }
                }
                "floating_window" -> triggerPopOutActiveAppWindow()
                "open_menu" -> {
                    if (isPopupAlignedToEdge) showSidebarPanel() else showAssistantSidebar()
                }
                "realme_smart_sidebar" -> {
                    activePopupWindow?.dismiss()
                    if (!FreeformWindowLauncher.launchRealmeSmartSidebar(this)) {
                        Toast.makeText(this, getString(R.string.realme_sidebar_unavailable), Toast.LENGTH_SHORT).show()
                    }
                }
                "open_app_drawer" -> {
                    if (!switchActivePopupToAppsTab()) {
                        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_HOME)
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        startActivity(homeIntent)
                    }
                }
                "voice_assistant" -> triggerVoiceAssistant()
                "flashlight" -> toggleFlashlight()
                "wifi" -> triggerOneTapQuickTileToggle(QuickTileAutomation.QuickTileTarget.WIFI)
                "mobile_data" -> triggerOneTapQuickTileToggle(QuickTileAutomation.QuickTileTarget.MOBILE_DATA)
                "bluetooth" -> triggerOneTapQuickTileToggle(QuickTileAutomation.QuickTileTarget.BLUETOOTH)
                "brightness" -> {
                    val stepped = PrivilegedToggleHelper.adjustBrightnessByStep(this, +35)
                    if (stepped != null) {
                        Toast.makeText(this, "Brightness: ${(stepped * 100 / 255)}%", Toast.LENGTH_SHORT).show()
                    }
                }
                "brightness_up" -> {
                    val stepped = PrivilegedToggleHelper.adjustBrightnessByStep(this, +35)
                    if (stepped != null) {
                        Toast.makeText(this, "Brightness: ${(stepped * 100 / 255)}%", Toast.LENGTH_SHORT).show()
                    }
                }
                "brightness_down" -> {
                    val stepped = PrivilegedToggleHelper.adjustBrightnessByStep(this, -35)
                    if (stepped != null) {
                        Toast.makeText(this, "Brightness: ${(stepped * 100 / 255)}%", Toast.LENGTH_SHORT).show()
                    }
                }
                "volume_panel" -> {
                    activePopupWindow?.dismiss()
                    val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
                }
                "volume" -> {
                    activePopupWindow?.dismiss()
                    val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI)
                }
                "media_play_pause" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                "media_next" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                "qr_scanner" -> triggerQrScanner()
                "mute" -> {
                    val audioManager = getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                        if (!notificationManager.isNotificationPolicyAccessGranted) {
                            Toast.makeText(this, "Need Do Not Disturb permission.", Toast.LENGTH_SHORT).show()
                            val soundIntent = Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            startActivity(soundIntent)
                        } else {
                            audioManager.ringerMode = android.media.AudioManager.RINGER_MODE_SILENT
                            Toast.makeText(this, "Silenced (Mute Mode Enabled)", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        audioManager.ringerMode = android.media.AudioManager.RINGER_MODE_SILENT
                        Toast.makeText(this, "Silenced (Mute Mode Enabled)", Toast.LENGTH_SHORT).show()
                    }
                }
                "dnd_mode" -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                        if (!notificationManager.isNotificationPolicyAccessGranted) {
                            Toast.makeText(this, "Need Do Not Disturb permission.", Toast.LENGTH_SHORT).show()
                            val dndIntent = Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            startActivity(dndIntent)
                        } else {
                            val currentFilter = notificationManager.currentInterruptionFilter
                            if (currentFilter == android.app.NotificationManager.INTERRUPTION_FILTER_NONE) {
                                notificationManager.setInterruptionFilter(android.app.NotificationManager.INTERRUPTION_FILTER_ALL)
                                Toast.makeText(this, "DND Disabled", Toast.LENGTH_SHORT).show()
                            } else {
                                notificationManager.setInterruptionFilter(android.app.NotificationManager.INTERRUPTION_FILTER_NONE)
                                Toast.makeText(this, "DND Enabled", Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else {
                        Toast.makeText(this, "Not supported on this version of Android.", Toast.LENGTH_SHORT).show()
                    }
                }
                "auto_rotate" -> triggerOneTapQuickTileToggle(QuickTileAutomation.QuickTileTarget.AUTO_ROTATE)
                "dark_mode" -> {
                    val intent = Intent(android.provider.Settings.ACTION_DISPLAY_SETTINGS).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    startActivity(intent)
                }
                "airplane_mode" -> {
                    val intent = Intent(android.provider.Settings.ACTION_AIRPLANE_MODE_SETTINGS).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    startActivity(intent)
                }
                "hotspot" -> {
                    val intent = Intent().apply {
                        setClassName("com.android.settings", "com.android.settings.TetherSettings")
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    if (intent.resolveActivity(pm) != null) {
                        startActivity(intent)
                    } else {
                        val fallback = Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        startActivity(fallback)
                    }
                }
                "camera" -> {
                    val intent = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
                    val targetIntent = if (intent.resolveActivity(pm) != null) {
                        intent
                    } else {
                        pm.getLaunchIntentForPackage("com.android.camera")
                            ?: pm.getLaunchIntentForPackage("com.sec.android.app.camera")
                    }
                    if (targetIntent != null) {
                        activePopupWindow?.dismiss()
                        FreeformWindowLauncher.launchFullscreen(this, targetIntent, "Camera")
                    } else {
                        Toast.makeText(context, "Camera App could not be launched.", Toast.LENGTH_SHORT).show()
                    }
                }
                "gallery" -> {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        type = "image/*"
                    }
                    val targetIntent = if (intent.resolveActivity(pm) != null) {
                        intent
                    } else {
                        pm.getLaunchIntentForPackage("com.google.android.apps.photos")
                            ?: pm.getLaunchIntentForPackage("com.sec.android.gallery3d")
                    }
                    if (targetIntent != null) {
                        activePopupWindow?.dismiss()
                        FreeformWindowLauncher.launchFullscreen(this, targetIntent, "Gallery")
                    } else {
                        Toast.makeText(context, "Gallery App not found.", Toast.LENGTH_SHORT).show()
                    }
                }
                "calculator" -> {
                    activePopupWindow?.dismiss()
                    launchCalculator()
                }
                "chrome" -> {
                    activePopupWindow?.dismiss()
                    launchChrome()
                }
                "whatsapp" -> {
                    activePopupWindow?.dismiss()
                    launchWhatsApp()
                }
                "youtube" -> {
                    val targetIntent = pm.getLaunchIntentForPackage("com.google.android.youtube")
                    activePopupWindow?.dismiss()
                    if (targetIntent != null) {
                        FreeformWindowLauncher.launchFullscreen(this, targetIntent, "YouTube")
                    } else {
                        FloatingMiniApps.openFloatingYouTube(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor())
                    }
                }
                "gmail" -> {
                    val intent = pm.getLaunchIntentForPackage("com.google.android.gm")
                    if (intent != null) {
                        activePopupWindow?.dismiss()
                        FreeformWindowLauncher.launchFullscreen(this, intent, "Gmail")
                    } else {
                        Toast.makeText(context, "Gmail not installed.", Toast.LENGTH_SHORT).show()
                    }
                }
                "files" -> {
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "*/*"
                    }
                    val targetIntent = pm.getLaunchIntentForPackage("com.google.android.apps.nbu.files")
                        ?: pm.getLaunchIntentForPackage("com.android.documentsui")
                        ?: intent.takeIf { it.resolveActivity(pm) != null }
                    if (targetIntent != null) {
                        activePopupWindow?.dismiss()
                        FreeformWindowLauncher.launchFullscreen(this, targetIntent, "Files")
                    } else {
                        FloatingMiniApps.openFloatingViewer(this, getOrCreateFloatingWindowManager(), getConfiguredAccentColor())
                    }
                }
                "settings" -> launchSettings()
                "about_app" -> {
                    val homeIntent = Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        putExtra("open_tab", "about")
                    }
                    startActivity(homeIntent)
                }
                "clock" -> launchClockAlarm()
                "contacts" -> {
                    val intent = Intent(Intent.ACTION_VIEW, android.provider.ContactsContract.Contacts.CONTENT_URI)
                    activePopupWindow?.dismiss()
                    FreeformWindowLauncher.launchFullscreen(this, intent, "Contacts")
                }
                "messages" -> {
                    val intent = Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_APP_MESSAGING)
                    }
                    val targetIntent = if (intent.resolveActivity(pm) != null) {
                        intent
                    } else {
                        Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"))
                    }
                    activePopupWindow?.dismiss()
                    FreeformWindowLauncher.launchFullscreen(this, targetIntent, "Messages")
                }
                "custom_app" -> {
                    activePopupWindow?.dismiss()
                    showCustomAppPickerDialog { savedActionId ->
                        val pages = getShortcutsPages(prefs).map { it.toMutableList() }
                        var placed = false
                        outer@ for (pIdx in pages.indices) {
                            for (sIdx in pages[pIdx].indices) {
                                if (pages[pIdx][sIdx].isBlank() || pages[pIdx][sIdx] == "empty" || pages[pIdx][sIdx] == "add_shortcut") {
                                    pages[pIdx][sIdx] = savedActionId
                                    placed = true
                                    break@outer
                                }
                            }
                        }
                        if (!placed) {
                            val updatedLast = pages.last().toMutableList()
                            updatedLast[updatedLast.lastIndex] = savedActionId
                            val mutablePages = pages.toMutableList()
                            mutablePages[mutablePages.lastIndex] = updatedLast
                            saveShortcutsPages(prefs, mutablePages)
                        } else {
                            saveShortcutsPages(prefs, pages)
                        }
                        if (isPopupAlignedToEdge) showSidebarPanel() else showAssistantSidebar()
                    }
                }
                else -> {
                    when {
                        isCustomAppShortcut(actionId) -> {
                            val appShortcut = findCustomAppShortcut(prefs, actionId)
                            val targetPkg = appShortcut?.packageName ?: actionId.removePrefix(CUSTOM_APP_PREFIX)
                            val launchIntent = pm.getLaunchIntentForPackage(targetPkg)
                            if (launchIntent != null) {
                                activePopupWindow?.dismiss()
                                FreeformWindowLauncher.launchFullscreen(this, launchIntent, appShortcut?.label ?: targetPkg)
                            } else {
                                Toast.makeText(context, "App '$targetPkg' not found.", Toast.LENGTH_SHORT).show()
                            }
                        }
                        isCustomWhatsAppShortcut(actionId) -> {
                            activePopupWindow?.dismiss()
                            val waShortcut = findCustomWhatsAppShortcut(prefs, actionId)
                            if (waShortcut != null) {
                                FloatingMiniApps.openFloatingSocialApp(
                                    context = this,
                                    manager = getOrCreateFloatingWindowManager(),
                                    accentColor = getConfiguredAccentColor(),
                                    appId = "whatsapp",
                                    overrideUrl = waShortcut.buildDirectChatUrl(),
                                    overrideTitle = waShortcut.title
                                )
                            } else {
                                FloatingMiniApps.openFloatingSocialApp(
                                    context = this,
                                    manager = getOrCreateFloatingWindowManager(),
                                    accentColor = getConfiguredAccentColor(),
                                    appId = "whatsapp"
                                )
                            }
                        }
                        InAppShortcutLauncher.isInAppShortcut(actionId) -> {
                            activePopupWindow?.dismiss()
                            InAppShortcutLauncher.launch(this, actionId)
                        }
                        else -> {
                            Toast.makeText(context, "Action: $actionId executed", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(context, "Error executing action: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createShortcutItemView(
        actionId: String,
        accentColor: Int,
        density: Float,
        rowHeightDp: Float,
        gridCols: Int,
        hideShortcutLabels: Boolean = cachedHideShortcutLabels
    ): View {
        val isEmpty = actionId.isEmpty() || actionId == "add_shortcut" || actionId == "empty"
        val actionLabel = if (isEmpty) "Add" else getActionName(actionId)
        val actionIconRes = if (isEmpty) android.R.drawable.ic_menu_add else getActionIcon(actionId)

        val iconSizePreset = cachedShortcutIconSizePreset
        val presetFactor = PanelIconStyleHelper.presetToScale(iconSizePreset)
        val colScale = when {
            gridCols >= 5 -> 0.74f
            gridCols == 4 -> 0.86f
            else -> 1.0f
        }
        val labelTextSp = when {
            gridCols >= 5 -> 8.5f
            gridCols == 4 -> 9.0f
            else -> 9.5f
        }

        val iconPackStyle = cachedIconPackStyle
        val isBareIcon = PanelIconStyleHelper.isBareIconStyle(iconPackStyle)
        val isSquareOutline = PanelIconStyleHelper.isRoundedSquareOutlineStyle(iconPackStyle)
        val itemGapPx = (1.5f * density).toInt()
        val itemLayout = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.MATCH_PARENT,
                1f
            ).apply {
                setMargins(itemGapPx, if (isBareIcon) 0 else itemGapPx, itemGapPx, if (isBareIcon) 0 else itemGapPx)
            }
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            tag = "shortcut_tile_${iconPackStyle}_$actionId"
            val hPadPx = (1f * density).toInt()
            val vPadPx = (1f * density).toInt()
            setPadding(hPadPx, vPadPx, hPadPx, vPadPx)
            background = buildShortcutTileBackground(iconPackStyle, accentColor, isEmpty, density)
            isClickable = true
            isFocusable = true
            contentDescription = actionLabel
        }

        val labelReserveDp = if (hideShortcutLabels) 2f else 15f
        val maxCircleRoom = (rowHeightDp - labelReserveDp).coerceAtLeast(18f)
        val presetIconDp = PanelIconStyleHelper.presetToIconDp(iconSizePreset)
        val circleScaleFactor = cachedIconCircleSizeDp.toFloat() / PanelIconStyleHelper.DEFAULT_ICON_CIRCLE_SIZE_DP.toFloat()
        val desiredIconDp = presetIconDp * circleScaleFactor * colScale
        val desiredCircleDp = if (isBareIcon) desiredIconDp else desiredIconDp * 1.24f
        val configuredCircleDp = desiredCircleDp.coerceIn(18f, maxCircleRoom)
        val iconRatioCap = when {
            isBareIcon -> 1.0f
            isSquareOutline -> 0.88f
            else -> 0.82f
        }
        val effectiveIconRoom = desiredIconDp.coerceIn(
            if (isBareIcon || isSquareOutline) 13f else 12f,
            (configuredCircleDp * iconRatioCap).coerceAtLeast(13f)
        )
        val useCustomAccent = cachedApplyCustomAccentColor
        val iconTint = PanelIconStyleHelper.resolveIconTint(
            style = iconPackStyle,
            accentColor = accentColor,
            isEmpty = isEmpty,
            useCustomAccent = useCustomAccent
        )
        val labelColor = PanelIconStyleHelper.resolveTileLabelColor(
            style = iconPackStyle,
            isEmpty = isEmpty
        )
        val hideInnerCircle = isBareIcon || isSquareOutline
        val circlePx = (configuredCircleDp * density).toInt()
        val iconCircleBox = FrameLayout(this).apply {
            tag = "shortcut_icon_circle_$actionId"
            layoutParams = LinearLayout.LayoutParams(circlePx, circlePx).apply {
                bottomMargin = when {
                    hideShortcutLabels -> 0
                    iconSizePreset == "Extra Large" || rowHeightDp < 60f || gridCols >= 5 -> (0.5f * density).toInt()
                    else -> (1.5f * density).toInt()
                }
            }
            background = if (hideInnerCircle) {
                null
            } else {
                PanelIconStyleHelper.buildIconBadgeDrawable(
                    style = iconPackStyle,
                    accentColor = accentColor,
                    density = density,
                    isEmpty = isEmpty,
                    isCircularRing = true,
                    useCustomAccent = useCustomAccent
                )
            }
        }
        val iconImage = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                (effectiveIconRoom * density).toInt(),
                (effectiveIconRoom * density).toInt(),
                Gravity.CENTER
            )
            val customAppDrawable: Drawable? = if (!isEmpty && isCustomAppShortcut(actionId)) {
                val targetPkg = findCustomAppShortcut(prefs, actionId)?.packageName
                    ?: actionId.removePrefix(CUSTOM_APP_PREFIX)
                runCatching { packageManager.getApplicationIcon(targetPkg) }.getOrNull()
            } else {
                null
            }
            if (isEmpty) {
                PanelIconStyleHelper.applyIconDrawableWithStyle(
                    imageView = this,
                    iconRes = actionIconRes,
                    style = iconPackStyle,
                    accentColor = accentColor,
                    iconTint = Color.parseColor("#475569"),
                    density = density,
                    isEmpty = true,
                    useCustomAccent = useCustomAccent
                )
                alpha = 0.55f
            } else if (customAppDrawable != null) {
                clearColorFilter()
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(customAppDrawable)
            } else {
                PanelIconStyleHelper.applyIconDrawableWithStyle(
                    imageView = this,
                    iconRes = actionIconRes,
                    style = iconPackStyle,
                    accentColor = accentColor,
                    iconTint = iconTint,
                    density = density,
                    isEmpty = false,
                    useCustomAccent = useCustomAccent
                )
            }
        }
        iconCircleBox.addView(iconImage)

        val labelText = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            text = actionLabel
            setTextColor(labelColor)
            if (iconPackStyle == "Pure Liquid") {
                setShadowLayer(2.5f * density, 0f, 1f * density, Color.argb(180, 15, 23, 42))
            }
            textSize = labelTextSp
            includeFontPadding = false
            setLineSpacing(0f, 0.90f)
            setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER_HORIZONTAL
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setSingleLine(false)
            maxLines = 2
            ellipsize = null
            setHorizontallyScrolling(false)
            visibility = if (hideShortcutLabels) View.GONE else View.VISIBLE
        }

        itemLayout.addView(iconCircleBox)
        itemLayout.addView(labelText)
        return itemLayout
    }

    private fun applyPopupPanelStyle(
        container: LinearLayout,
        iconPackStyle: String,
        activeAccentColor: Int,
        currentDensity: Float
    ) {
        container.tag = "popup_panel_$iconPackStyle"
        container.setLayerType(View.LAYER_TYPE_NONE, null)
        val useCustomAccent = cachedApplyCustomAccentColor
        container.background = PanelIconStyleHelper.buildPanelBackground(
            style = iconPackStyle,
            accentColor = activeAccentColor,
            density = currentDensity,
            useCustomAccent = useCustomAccent
        )
        PanelIconStyleHelper.applyPanelOuterGlow(
            panelView = container,
            style = iconPackStyle,
            accentColor = activeAccentColor,
            density = currentDensity,
            useCustomAccent = useCustomAccent
        )
    }

    private fun buildShortcutTileBackground(
        iconPackStyle: String,
        accentColor: Int,
        isEmpty: Boolean,
        density: Float
    ): Drawable? {
        if (PanelIconStyleHelper.isRoundedSquareOutlineStyle(iconPackStyle)) {
            return PanelIconStyleHelper.buildIconBadgeDrawable(
                style = iconPackStyle,
                accentColor = accentColor,
                density = density,
                isEmpty = isEmpty,
                isHighlighted = false,
                cornerRadiusDp = 12f,
                isCircularRing = false,
                useCustomAccent = cachedApplyCustomAccentColor
            )
        }
        // Never draw outer square/rounded-rect containers around icons; keep borderless ripple only.
        return PanelIconStyleHelper.buildBorderlessRippleDrawable(iconPackStyle)
    }

    private fun bindCustomShortcutsGrid(popupView: View, accentColor: Int, density: Float) {
        val viewPager = popupView.findViewById<androidx.viewpager.widget.ViewPager>(R.id.vp_shortcuts_pager) ?: return
        val indicatorsContainer = popupView.findViewById<LinearLayout>(R.id.page_indicators_container)

        ensureCachesInitialized()
        val gridRows = cachedGridRows
        val gridCols = cachedGridCols
        val hideShortcutLabels = cachedHideShortcutLabels

        val pages = cachedShortcutPages
        val pagesList = ArrayList<View>()

        val popupHeightDp = cachedPopupHeightDp
        val overheadDp = if (hideShortcutLabels) 62f else 72f
        val rowHeightDp = ((popupHeightDp - overheadDp - gridRows * 2f) / gridRows.toFloat()).coerceAtLeast(36f)
        val pagePadPx = (2 * density).toInt()

        for (p in pages.indices) {
            val pageShortcuts = pages[p]
            Log.i("FloatingService", "Shortcuts loaded per page: pageIndex=$p, count=${pageShortcuts.size}")
            val pageLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                weightSum = gridRows.toFloat()
                setPadding(pagePadPx, pagePadPx, pagePadPx, pagePadPx)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }

            for (r in 0 until gridRows) {
                val rowLayout = LinearLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        0,
                        1f
                    ).apply {
                        bottomMargin = if (r < gridRows - 1) (2 * density).toInt() else 0
                    }
                    orientation = LinearLayout.HORIZONTAL
                    weightSum = gridCols.toFloat()
                }

                for (c in 0 until gridCols) {
                    val indexInPage = r * gridCols + c
                    if (indexInPage < pageShortcuts.size) {
                        val actionId = pageShortcuts[indexInPage]
                        val itemLayout = createShortcutItemView(
                            actionId = actionId,
                            accentColor = accentColor,
                            density = density,
                            rowHeightDp = rowHeightDp,
                            gridCols = gridCols,
                            hideShortcutLabels = hideShortcutLabels
                        )
                        
                        val isEmpty = actionId.isEmpty() || actionId == "add_shortcut" || actionId == "empty"
                        if (isEmpty) {
                            itemLayout.setOnClickListener {
                                showShortcutSelectorDialog { selectedId ->
                                    val updatedPages = getShortcutsPages(prefs).map { it.toMutableList() }
                                    if (p < updatedPages.size && indexInPage < updatedPages[p].size) {
                                        updatedPages[p][indexInPage] = selectedId
                                        saveShortcutsPages(prefs, updatedPages)
                                        // Refresh the correct initiator (sidebar or floating dot)
                                        if (isPopupAlignedToEdge) {
                                            showSidebarPanel()
                                        } else {
                                            showAssistantSidebar()
                                        }
                                    }
                                }
                            }
                        } else {
                            itemLayout.setOnClickListener {
                                executeAction(actionId)
                            }
                            itemLayout.setOnLongClickListener {
                                showShortcutSelectorDialog { selectedId ->
                                    val updatedPages = getShortcutsPages(prefs).map { it.toMutableList() }
                                    if (p < updatedPages.size && indexInPage < updatedPages[p].size) {
                                        updatedPages[p][indexInPage] = selectedId
                                        saveShortcutsPages(prefs, updatedPages)
                                        // Refresh the correct initiator (sidebar or floating dot)
                                        if (isPopupAlignedToEdge) {
                                            showSidebarPanel()
                                        } else {
                                            showAssistantSidebar()
                                        }
                                    }
                                }
                                true
                            }
                        }
                        
                        rowLayout.addView(itemLayout)
                    } else {
                        val emptyCell = View(this).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                0,
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                1f
                            )
                        }
                        rowLayout.addView(emptyCell)
                    }
                }
                pageLayout.addView(rowLayout)
            }
            pagesList.add(pageLayout)
        }

        val pagerAdapter = object : androidx.viewpager.widget.PagerAdapter() {
            override fun getCount(): Int = pagesList.size
            override fun isViewFromObject(view: View, `object`: Any): Boolean = view === `object`
            override fun instantiateItem(container: ViewGroup, position: Int): Any {
                val pView = pagesList[position]
                container.addView(pView)
                return pView
            }
            override fun destroyItem(container: ViewGroup, position: Int, `object`: Any) {
                container.removeView(`object` as View)
            }
        }
        viewPager.adapter = pagerAdapter

        val useCustomAccent = cachedApplyCustomAccentColor
        val activeDotColor = PanelIconStyleHelper.resolvePanelAccentColor(
            style = cachedIconPackStyle,
            accentColor = accentColor,
            useCustomAccent = useCustomAccent
        )
        val inactiveDotColor = when {
            !useCustomAccent && cachedIconPackStyle == "Quick Settings" ->
                Color.argb(102, 243, 239, 241)
            cachedIconPackStyle == "Neo Glow" ->
                Color.argb(115, Color.red(activeDotColor), Color.green(activeDotColor), Color.blue(activeDotColor))
            else ->
                Color.argb(102, Color.red(activeDotColor), Color.green(activeDotColor), Color.blue(activeDotColor))
        }

        indicatorsContainer?.removeAllViews()
        val dots = ArrayList<View>()
        if (pages.size > 1) {
            for (i in pages.indices) {
                val dot = View(this).apply {
                    val dotSize = (6 * density).toInt()
                    val margin = (4 * density).toInt()
                    layoutParams = LinearLayout.LayoutParams(dotSize, dotSize).apply {
                        setMargins(margin, 0, margin, 0)
                    }
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(if (i == 0) activeDotColor else inactiveDotColor)
                    }
                }
                indicatorsContainer?.addView(dot)
                dots.add(dot)
            }
        }

        viewPager.clearOnPageChangeListeners()
        viewPager.addOnPageChangeListener(object : androidx.viewpager.widget.ViewPager.OnPageChangeListener {
            private var lastSelectedPage = 0
            override fun onPageScrolled(p: Int, pOffset: Float, pOffsetPx: Int) {}
            override fun onPageSelected(position: Int) {
                val swipeDirection = if (position > lastSelectedPage) "Left (Next)" else "Right (Previous)"
                Log.i("FloatingService", "Page swipe direction: $swipeDirection")
                Log.i("FloatingService", "Current page number: $position")
                lastSelectedPage = position

                for (i in dots.indices) {
                    val dotBg = dots[i].background as? android.graphics.drawable.GradientDrawable
                    dotBg?.setColor(if (i == position) activeDotColor else inactiveDotColor)
                }
            }
            override fun onPageScrollStateChanged(state: Int) {}
        })
    }

    // -------------------------------------------------------------
    // Tab 3: Live Synchronized Clipboard Manager
    // -------------------------------------------------------------
    private fun bindClipboardTab(popupView: View, accentColor: Int) {
        val scrollerContainer = popupView.findViewById<LinearLayout>(R.id.ll_clipboard_scroller)
        val btnClear = popupView.findViewById<TextView>(R.id.btn_clear_clipboard)

        btnClear.setOnClickListener {
            serviceScope.launch {
                withContext(Dispatchers.IO) {
                    SmartDotDatabase.getDatabase(this@FloatingService).smartDotDao().clearAllClips()
                }
                Toast.makeText(this@FloatingService, "Clipboard history cleared.", Toast.LENGTH_SHORT).show()
            }
        }

        // Reactive DB collect streaming updates right inside active popup session scope
        val flowJob = popupSessionJob ?: serviceScope.coroutineContext[Job]
        serviceScope.launch(flowJob ?: Dispatchers.Main) {
            val db = withContext(Dispatchers.IO) { SmartDotDatabase.getDatabase(this@FloatingService) }
            db.smartDotDao().getAllClipsFlow()
                .flowOn(Dispatchers.IO)
                .collectLatest { clipList ->
                    if (activePopupWindow?.contentView == null) return@collectLatest
                    scrollerContainer.removeAllViews()
                    if (clipList.isEmpty()) {
                        val emptyText = TextView(this@FloatingService).apply {
                            text = "No clippings logged yet. Any text you copy anywhere is saved here!"
                            setTextColor(Color.parseColor("#475569"))
                            textSize = 11.5f
                            setPadding(12, 12, 12, 12)
                            gravity = Gravity.CENTER
                        }
                        scrollerContainer.addView(emptyText)
                    } else {
                        for (clip in clipList) {
                            val clipRow = buildClipRowView(clip, accentColor)
                            scrollerContainer.addView(clipRow)
                        }
                    }
                }
        }
    }

    private fun buildClipRowView(clip: ClipEntry, accentColor: Int): View {
        val density = resources.displayMetrics.density
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * density).toInt(), (6 * density).toInt(), (8 * density).toInt(), (6 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6 * density).toInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = 8 * density
            }
        }

        val textContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val clipText = TextView(this).apply {
            text = clip.text
            setTextColor(Color.WHITE)
            textSize = 11.5f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }

        textContainer.addView(clipText)

        // Utility: Copy Button
        val btnCopy = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams((28 * density).toInt(), (28 * density).toInt()).apply {
                marginEnd = 4
            }
            setImageResource(android.R.drawable.ic_menu_edit)
            setColorFilter(accentColor, PorterDuff.Mode.SRC_IN)
            setPadding(6, 6, 6, 6)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val clipData = android.content.ClipData.newPlainText("Copied from Floating Shortcuts", clip.text)
                clipboardManager.setPrimaryClip(clipData)
                Toast.makeText(this@FloatingService, "Clip copied to clipboard!", Toast.LENGTH_SHORT).show()
            }
        }

        // Utility: Delete Button
        val btnDelete = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams((28 * density).toInt(), (28 * density).toInt())
            setImageResource(android.R.drawable.ic_menu_delete)
            setColorFilter(Color.parseColor("#EF4444"), PorterDuff.Mode.SRC_IN)
            setPadding(6, 6, 6, 6)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                serviceScope.launch {
                    withContext(Dispatchers.IO) {
                        SmartDotDatabase.getDatabase(this@FloatingService).smartDotDao().deleteClipById(clip.id)
                    }
                    Toast.makeText(this@FloatingService, "Clip removed.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        row.addView(textContainer)
        row.addView(btnCopy)
        row.addView(btnDelete)
        return row
    }

    internal fun triggerPasteShortcut() {
        val hadPopup = activePopupWindow?.isShowing == true
        activePopupWindow?.dismiss()
        val sInstance = SmartDotAccessibilityService.instance
        if (sInstance == null) {
            showAccessibilityDialog()
            return
        }
        val pastedImmediately = !hadPopup && sInstance.performPasteAction()
        if (!pastedImmediately) {
            Handler(Looper.getMainLooper()).postDelayed({
                val pasted = SmartDotAccessibilityService.instance?.performPasteAction() == true
                if (!pasted) {
                    Toast.makeText(this, "Tap an input box first to paste.", Toast.LENGTH_SHORT).show()
                }
            }, if (hadPopup) 90L else 40L)
        }
    }

    // Explicit user-triggered copy helper only (no background primaryClip reads)

    private fun setOverlayViewsVisible(visible: Boolean) {
        val visibility = if (visible) View.VISIBLE else View.INVISIBLE
        if (::floatingView.isInitialized && isFloatingViewAdded) {
            floatingView.visibility = visibility
        }
        sidebarView?.visibility = visibility
    }

    private fun getOrCreateScreenTextCopyController(): ScreenTextCopyController {
        return screenTextCopyController ?: ScreenTextCopyController(
            context = this,
            serviceScope = serviceScope,
            clipboardManager = clipboardManager,
            getAccentColor = {
                val hex = prefs.getString("dot_color", "#00E5FF") ?: "#00E5FF"
                try {
                    Color.parseColor(hex)
                } catch (_: Exception) {
                    Color.parseColor("#00E5FF")
                }
            },
            dismissActivePopup = {
                if (activePopupWindow?.isShowing == true) {
                    activePopupWindow?.dismiss()
                }
            },
            setHostOverlaysVisible = { visible ->
                setOverlayViewsVisible(visible)
            },
            onAccessibilityRequired = {
                showAccessibilityDialog()
            },
            onFullScreenTranslateRequested = {
                startScreenTranslate()
            },
            getToolbarOrder = {
                SelectionToolbarHelper.getVisibleToolbarOrder(prefs)
            },
            floatingWindowManagerProvider = {
                getOrCreateFloatingWindowManager()
            },
            customVisualSearchLauncher = { cutoutBitmap ->
                FloatingMiniApps.openGoogleImageSearchInBrowser(
                    context = this,
                    manager = getOrCreateFloatingWindowManager(),
                    accentColor = getConfiguredAccentColor(),
                    fallbackQuery = "",
                    question = "",
                    cutoutBitmap = cutoutBitmap,
                    stackNewInstance = true
                ) != null
            },
            customFloatingAiBrowserLauncher = { providerId, textOrQuery, question, cutoutBitmap ->
                val fwm = getOrCreateFloatingWindowManager()
                val accent = getConfiguredAccentColor()
                when (providerId) {
                    "gemini" -> FloatingMiniApps.openGeminiInBrowser(
                        context = this,
                        manager = fwm,
                        accentColor = accent,
                        text = textOrQuery,
                        question = question,
                        cutoutBitmap = cutoutBitmap,
                        stackNewInstance = true
                    )
                    "chatgpt" -> FloatingMiniApps.openChatGptInBrowser(
                        context = this,
                        manager = fwm,
                        accentColor = accent,
                        text = textOrQuery,
                        question = question,
                        cutoutBitmap = cutoutBitmap,
                        stackNewInstance = true
                    )
                    "floating_browser" -> {
                        if (cutoutBitmap != null) {
                            FloatingMiniApps.openGoogleImageSearchInBrowser(
                                context = this,
                                manager = fwm,
                                accentColor = accent,
                                fallbackQuery = textOrQuery,
                                question = question,
                                cutoutBitmap = cutoutBitmap,
                                stackNewInstance = true
                            )
                        } else {
                            val cleanQuestion = question.trim()
                            val url = SelectionToolbarHelper.buildBrowserSearchOrOpenUrl(textOrQuery, cleanQuestion)
                            FloatingMiniApps.openFloatingBrowser(
                                context = this,
                                manager = fwm,
                                accentColor = accent,
                                initialUrl = url,
                                navigateIfOpen = false,
                                preloadPromptText = cleanQuestion.ifEmpty { null },
                                stackNewInstance = true
                            )
                        }
                    }
                    else -> FloatingMiniApps.openGoogleAiModeInBrowser(
                        context = this,
                        manager = fwm,
                        accentColor = accent,
                        query = textOrQuery,
                        question = question,
                        cutoutBitmap = cutoutBitmap,
                        stackNewInstance = true
                    )
                }
                true
            }
        ).also { screenTextCopyController = it }
    }

    private fun startScreenTextCopy() {
        getOrCreateScreenTextCopyController().start()
    }

    private fun getOrCreateScreenTranslateController(): ScreenTranslateController {
        return screenTranslateController ?: ScreenTranslateController(
            context = this,
            serviceScope = serviceScope,
            clipboardManager = clipboardManager,
            getAccentColor = {
                val hex = prefs.getString("dot_color", "#00E5FF") ?: "#00E5FF"
                try {
                    Color.parseColor(hex)
                } catch (_: Exception) {
                    Color.parseColor("#00E5FF")
                }
            },
            getSavedTargetLanguage = {
                prefs.getString("translate_target_language", "Hindi") ?: "Hindi"
            },
            saveTargetLanguage = { lang ->
                prefs.edit().putString("translate_target_language", lang).apply()
            },
            dismissActivePopup = {
                if (activePopupWindow?.isShowing == true) {
                    activePopupWindow?.dismiss()
                }
            },
            setHostOverlaysVisible = { visible ->
                setOverlayViewsVisible(visible)
            },
            onAccessibilityRequired = {
                showAccessibilityDialog()
            },
            getSavedOnlineMode = {
                prefs.getBoolean("translate_online_mode", true)
            },
            saveOnlineMode = { useOnline ->
                prefs.edit().putBoolean("translate_online_mode", useOnline).apply()
            }
        ).also { screenTranslateController = it }
    }

    private fun startScreenTranslate(targetLanguage: String? = null) {
        getOrCreateScreenTranslateController().start(targetLanguage)
    }

    // -------------------------------------------------------------
    // Tab 4: Dynamic Quick Jot-down Local + Cloud Notes (Pin, Edit & Cloud Sync)
    // -------------------------------------------------------------
    private fun bindNotesTab(popupView: View, accentColor: Int) {
        val notesScroller = popupView.findViewById<LinearLayout>(R.id.ll_notes_scroller)
        val etNote = popupView.findViewById<EditText>(R.id.et_note_input)
        val btnSaveNote = popupView.findViewById<Button>(R.id.btn_save_note)
        val editBanner = popupView.findViewById<LinearLayout>(R.id.ll_note_edit_banner)
        val editStatus = popupView.findViewById<TextView>(R.id.tv_note_edit_status)
        val btnCancelEdit = popupView.findViewById<TextView>(R.id.btn_cancel_note_edit)
        val selectionPill = popupView.findViewById<LinearLayout>(R.id.tab_notes_selection_pill)
        val btnPillCopy = popupView.findViewById<View>(R.id.btn_tab_notes_copy)
        val btnPillCut = popupView.findViewById<View>(R.id.btn_tab_notes_cut)
        val btnPillPaste = popupView.findViewById<View>(R.id.btn_tab_notes_paste)
        val btnPillSelectAll = popupView.findViewById<View>(R.id.btn_tab_notes_select_all)

        if (selectionPill != null && btnPillCopy != null && btnPillCut != null && btnPillPaste != null && btnPillSelectAll != null) {
            (selectionPill.background as? GradientDrawable)?.setStroke(1, accentColor)
            FloatingMiniApps.attachNotesSelectionSupport(
                context = this,
                editTexts = listOf(etNote),
                pillBar = selectionPill,
                btnCopy = btnPillCopy,
                btnCut = btnPillCut,
                btnPaste = btnPillPaste,
                btnSelectAll = btnPillSelectAll
            )
        }

        var editingNote: NoteEntry? = null

        fun exitEditMode() {
            editingNote = null
            editBanner?.visibility = View.GONE
            selectionPill?.visibility = View.GONE
            btnSaveNote.text = "Save"
            etNote.setText("")
        }

        fun enterEditMode(note: NoteEntry) {
            editingNote = note
            val firstLine = note.title.ifBlank {
                note.content.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            }
            editBanner?.visibility = View.VISIBLE
            editStatus?.text = "Editing: ${firstLine.take(18)}"
            btnSaveNote.text = "Update Note"
            val combinedBody = if (note.title.isNotBlank() && !note.content.startsWith(note.title)) {
                "${note.title}\n${note.content}"
            } else {
                note.content
            }
            etNote.setText(combinedBody)
            etNote.setSelection(etNote.text.length)
            etNote.requestFocus()
        }

        btnSaveNote.backgroundTintList = null
        btnSaveNote.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f * density
            setColor(accentColor)
        }
        btnSaveNote.setTextColor(Color.BLACK)
        btnCancelEdit?.setOnClickListener { exitEditMode() }

        btnSaveNote.setOnClickListener {
            val noteContent = etNote.text.toString().trim()
            if (noteContent.isEmpty()) {
                Toast.makeText(this, "Note can't be blank", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val currentEditing = editingNote
            val now = System.currentTimeMillis()
            serviceScope.launch {
                withContext(Dispatchers.IO) {
                    val dao = SmartDotDatabase.getDatabase(this@FloatingService).smartDotDao()
                    if (currentEditing != null) {
                        dao.updateNote(
                            currentEditing.copy(
                                title = "",
                                content = noteContent,
                                timestamp = now
                            )
                        )
                    } else {
                        dao.insertNoteReturningId(
                            NoteEntry(title = "", content = noteContent, timestamp = now)
                        )
                    }
                }
                NotesBackupManager.scheduleAutoSync(this@FloatingService)
                exitEditMode()
                Toast.makeText(
                    this@FloatingService,
                    if (currentEditing != null) "Note updated!" else "Note added!",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        // Handle streaming DB updates
        val flowJob = popupSessionJob ?: serviceScope.coroutineContext[Job]
        serviceScope.launch(flowJob ?: Dispatchers.Main) {
            val db = withContext(Dispatchers.IO) { SmartDotDatabase.getDatabase(this@FloatingService) }
            db.smartDotDao().getAllNotesFlow()
                .flowOn(Dispatchers.IO)
                .collectLatest { notesList ->
                    if (activePopupWindow?.contentView == null) return@collectLatest
                    notesScroller.removeAllViews()
                    if (notesList.isEmpty()) {
                        val emptyText = TextView(this@FloatingService).apply {
                            text = "You haven't added any notes yet. Write a note above to record it forever!"
                            setTextColor(Color.parseColor("#475569"))
                            textSize = 12f
                            setPadding(12, 12, 12, 12)
                            gravity = Gravity.CENTER
                        }
                        notesScroller.addView(emptyText)
                    } else {
                        for (note in notesList) {
                            val row = buildNoteRowView(note, onEditClicked = { selected ->
                                enterEditMode(selected)
                            }, onDeleted = { deletedId ->
                                if (editingNote?.id == deletedId) {
                                    exitEditMode()
                                }
                            })
                            notesScroller.addView(row)
                        }
                    }
                }
        }
    }

    private fun buildNoteRowView(
        note: NoteEntry,
        onEditClicked: (NoteEntry) -> Unit,
        onDeleted: (Long) -> Unit
    ): View {
        val density = resources.displayMetrics.density
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.parseColor("#1E293B"))
                cornerRadius = 10 * density
                if (note.pinned) {
                    setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor("#F59E0B"))
                }
            }
            isClickable = true
            isFocusable = true
            contentDescription = "Edit note ${note.title.ifBlank { note.content.take(20) }}"
            setOnClickListener { onEditClicked(note) }
        }

        val textContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val singleLineRaw = note.title.trim().ifEmpty {
            note.content.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: "Untitled Note"
        }.replace('\n', ' ').trim()
        val displayLine = if (note.pinned) "📌 $singleLineRaw" else singleLineRaw

        val noteText = TextView(this).apply {
            text = displayLine
            setTextColor(if (note.pinned) Color.parseColor("#38BDF8") else Color.WHITE)
            textSize = 12.5f
            setTypeface(android.graphics.Typeface.DEFAULT, if (note.pinned) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            maxLines = 1
            isSingleLine = true
            setHorizontallyScrolling(false)
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        textContainer.addView(noteText)

        // Pin button
        val btnPinNote = TextView(this).apply {
            tag = "tab_note_pin_${note.id}"
            text = "📌"
            textSize = 12f
            gravity = Gravity.CENTER
            alpha = if (note.pinned) 1.0f else 0.4f
            layoutParams = LinearLayout.LayoutParams((28 * density).toInt(), (28 * density).toInt())
            isClickable = true
            isFocusable = true
            contentDescription = if (note.pinned) "Unpin note" else "Pin note"
            setOnClickListener {
                val newPinned = !note.pinned
                val now = System.currentTimeMillis()
                serviceScope.launch {
                    withContext(Dispatchers.IO) {
                        val dao = SmartDotDatabase.getDatabase(this@FloatingService).smartDotDao()
                        dao.setNotePinned(note.id, newPinned, now)
                    }
                    NotesBackupManager.scheduleAutoSync(this@FloatingService)
                }
            }
        }

        // Delete button
        val btnDeleteNote = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams((28 * density).toInt(), (28 * density).toInt())
            setImageResource(android.R.drawable.ic_menu_delete)
            setColorFilter(Color.parseColor("#EF4444"), PorterDuff.Mode.SRC_IN)
            setPadding(6, 6, 6, 6)
            isClickable = true
            isFocusable = true
            contentDescription = "Delete note"
            setOnClickListener {
                serviceScope.launch {
                    withContext(Dispatchers.IO) {
                        SmartDotDatabase.getDatabase(this@FloatingService).smartDotDao().deleteNoteById(note.id)
                    }
                    NotesBackupManager.scheduleAutoSync(this@FloatingService)
                    onDeleted(note.id)
                    Toast.makeText(this@FloatingService, "Note deleted.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        row.addView(textContainer)
        row.addView(btnPinNote)
        row.addView(btnDeleteNote)
        return row
    }

    // -------------------------------------------------------------
    // Tab 5: Real Working Mini-Calculator UI Logic (Grid Layout + History)
    // -------------------------------------------------------------
    private var currentExpr = ""

    private fun bindCalculatorTab(popupView: View, accentColor: Int) {
        val screen = popupView.findViewById<TextView>(R.id.tv_calc_screen)
        val previewScreen = popupView.findViewById<TextView>(R.id.tv_calc_preview)
        val btnHistoryToggle = popupView.findViewById<TextView>(R.id.btn_calc_history_toggle)
        val historyPanel = popupView.findViewById<LinearLayout>(R.id.calc_history_panel)
        val historyList = popupView.findViewById<LinearLayout>(R.id.calc_history_list)
        val btnClearHistory = popupView.findViewById<TextView>(R.id.btn_calc_clear_history)
        val calcKeypadGrid = popupView.findViewById<View>(R.id.calc_keypad_grid)
        var isHistoryVisible = false

        fun updateDisplay(hidePreview: Boolean = false) {
            screen.text = if (currentExpr.isEmpty()) "0" else currentExpr
            if (hidePreview) {
                previewScreen?.text = ""
                previewScreen?.visibility = View.GONE
                return
            }
            val livePreview = CalculatorEvaluator.evaluateLivePreview(currentExpr)
            if (livePreview != null) {
                previewScreen?.text = "= $livePreview"
                previewScreen?.setTextColor(accentColor)
                previewScreen?.visibility = View.VISIBLE
            } else {
                previewScreen?.text = ""
                previewScreen?.visibility = View.GONE
            }
        }

        lateinit var renderTabCalcHistory: () -> Unit

        fun applyHistoryVisibility() {
            val panel = historyPanel ?: return
            if (isHistoryVisible) {
                renderTabCalcHistory()
                panel.visibility = View.VISIBLE
                calcKeypadGrid?.visibility = View.GONE
            } else {
                panel.visibility = View.GONE
                calcKeypadGrid?.visibility = View.VISIBLE
            }
        }

        renderTabCalcHistory = {
            val container = historyList
            if (container != null) {
                container.removeAllViews()
                val items = FloatingMiniApps.getCalcHistory(this)
                if (items.isEmpty()) {
                    container.addView(TextView(this).apply {
                        tag = "tab_calc_history_empty"
                        text = "No calculations saved yet."
                        textSize = 11f
                        setTextColor(Color.parseColor("#94A3B8"))
                        setPadding(8, 8, 8, 8)
                    })
                } else {
                    items.forEachIndexed { idx, entry ->
                        val row = TextView(this).apply {
                            tag = "tab_calc_history_row_$idx"
                            text = entry
                            textSize = 11.5f
                            setTextColor(Color.WHITE)
                            setPadding(10, 8, 10, 8)
                            background = GradientDrawable().apply {
                                cornerRadius = 6f * density
                                setColor(Color.parseColor("#1E293B"))
                            }
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply {
                                bottomMargin = (4 * density).toInt()
                            }
                            setOnClickListener {
                                val reusedResult = entry.substringAfterLast('=').trim()
                                if (reusedResult.isNotEmpty() && !reusedResult.equals("Error", ignoreCase = true)) {
                                    currentExpr = reusedResult
                                    updateDisplay()
                                }
                                isHistoryVisible = false
                                applyHistoryVisibility()
                            }
                        }
                        container.addView(row)
                    }
                }
            }
        }

        btnHistoryToggle?.setTextColor(accentColor)
        btnHistoryToggle?.setOnClickListener {
            isHistoryVisible = !isHistoryVisible
            applyHistoryVisibility()
        }
        btnClearHistory?.setOnClickListener {
            FloatingMiniApps.clearCalcHistory(this)
            renderTabCalcHistory()
        }

        applyHistoryVisibility()
        updateDisplay()
        renderTabCalcHistory()

        fun appendCalc(char: String) {
            if (isHistoryVisible) {
                isHistoryVisible = false
                applyHistoryVisibility()
            }
            if (currentExpr == "0" || currentExpr == "Error" || currentExpr == "Div By Zero") {
                currentExpr = ""
            }
            currentExpr += char
            updateDisplay()
        }

        val btnIds = listOf(
            R.id.btn_calc_0, R.id.btn_calc_1, R.id.btn_calc_2,
            R.id.btn_calc_3, R.id.btn_calc_4, R.id.btn_calc_5,
            R.id.btn_calc_6, R.id.btn_calc_7, R.id.btn_calc_8, R.id.btn_calc_9
        )

        for (i in 0..9) {
            popupView.findViewById<Button>(btnIds[i]).setOnClickListener {
                appendCalc(i.toString())
            }
        }

        popupView.findViewById<Button>(R.id.btn_calc_dot).setOnClickListener { appendCalc(".") }
        popupView.findViewById<Button>(R.id.btn_calc_add).setOnClickListener { appendCalc("+") }
        popupView.findViewById<Button>(R.id.btn_calc_sub).setOnClickListener { appendCalc("-") }
        popupView.findViewById<Button>(R.id.btn_calc_mul).setOnClickListener { appendCalc("*") }
        popupView.findViewById<Button>(R.id.btn_calc_div).setOnClickListener { appendCalc("/") }
        popupView.findViewById<Button>(R.id.btn_calc_percent).setOnClickListener { appendCalc("%") }

        popupView.findViewById<Button>(R.id.btn_calc_clear).setOnClickListener {
            if (isHistoryVisible) {
                isHistoryVisible = false
                applyHistoryVisibility()
            }
            currentExpr = ""
            updateDisplay(hidePreview = true)
        }

        popupView.findViewById<Button>(R.id.btn_calc_back).setOnClickListener {
            if (isHistoryVisible) {
                isHistoryVisible = false
                applyHistoryVisibility()
            }
            if (currentExpr.isNotEmpty()) {
                currentExpr = currentExpr.substring(0, currentExpr.length - 1)
            }
            updateDisplay()
        }

        // Core interactive evaluation algorithm
        popupView.findViewById<Button>(R.id.btn_calc_eq).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 8f * density
                setColor(accentColor)
            }
            backgroundTintList = null
            setOnClickListener {
                if (isHistoryVisible) {
                    isHistoryVisible = false
                    applyHistoryVisibility()
                }
                if (currentExpr.isNotEmpty()) {
                    val rawFormula = currentExpr
                    val normalized = rawFormula.replace('×', '*').replace('÷', '/')
                    val result = CalculatorEvaluator.evaluateFinal(normalized)
                    if (!result.equals("Error", ignoreCase = true) && !result.equals("Div By Zero", ignoreCase = true)) {
                        val prettyFormula = FloatingMiniApps.formatCalcHistoryFormula(rawFormula)
                        FloatingMiniApps.addCalcHistoryEntry(this@FloatingService, "$prettyFormula = $result")
                        renderTabCalcHistory()
                    }
                    currentExpr = result
                    updateDisplay(hidePreview = true)
                }
            }
        }
    }

    private fun evaluateMathExpression(expr: String): String {
        return CalculatorEvaluator.evaluateFinal(expr)
    }

    // -------------------------------------------------------------
    // Tab 6: Google Lens-style Screen & Phrase Translator (Fast Online + Offline ML Kit Fallback)
    // -------------------------------------------------------------
    private fun bindTranslateTab(popupView: View, accentColor: Int) {
        val spTarget = popupView.findViewById<Spinner>(R.id.sp_lang_target)
        val btnTranslateScreen = popupView.findViewById<Button>(R.id.btn_translate_screen)
        val etInput = popupView.findViewById<EditText>(R.id.et_translate_input)
        val btnRun = popupView.findViewById<Button>(R.id.btn_trigger_translate)
        val tvOutput = popupView.findViewById<TextView>(R.id.tv_translate_output)
        val btnCopy = popupView.findViewById<Button>(R.id.btn_copy_translation)

        etInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        tvOutput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        btnCopy.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)

        btnTranslateScreen?.apply {
            backgroundTintList = null
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(accentColor)
                cornerRadius = 8f * resources.displayMetrics.density
            }
        }

        btnRun.backgroundTintList = null
        btnRun.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        btnRun.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(accentColor)
            cornerRadius = 8f * resources.displayMetrics.density
        }

        val spinnerAdapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, translateLanguages) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getView(position, convertView, parent) as TextView
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                tv.setTextColor(Color.WHITE)
                tv.setPadding((6 * density).toInt(), (3 * density).toInt(), (6 * density).toInt(), (3 * density).toInt())
                return tv
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = super.getDropDownView(position, convertView, parent) as TextView
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                return tv
            }
        }
        spTarget.adapter = spinnerAdapter
        val savedTarget = prefs.getString("translate_target_language", "Hindi") ?: "Hindi"
        val defaultIdx = translateLanguages.indexOf(savedTarget).takeIf { it >= 0 } ?: 0
        spTarget.setSelection(defaultIdx)
        spTarget.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = translateLanguages.getOrNull(position) ?: return
                prefs.edit().putString("translate_target_language", chosen).apply()
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        btnTranslateScreen?.setOnClickListener {
            val selection = spTarget.selectedItem?.toString() ?: "Hindi"
            prefs.edit()
                .putString("translate_target_language", selection)
                .putBoolean("translate_online_mode", true)
                .apply()
            startScreenTranslate(selection)
        }

        btnRun.setOnClickListener {
            val text = etInput.text.toString().trim()
            if (text.isEmpty()) {
                Toast.makeText(this, "Type a phrase to translate.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val selection = spTarget.selectedItem?.toString() ?: "Hindi"
            tvOutput.text = "Translating..."
            serviceScope.launch {
                try {
                    val helper = getOrCreateScreenTranslateController().getTranslateHelper()
                    val translated = helper.translateSingleText(
                        text = text,
                        targetLanguageName = selection,
                        preferOnline = true,
                        onModelDownloading = {
                            Handler(Looper.getMainLooper()).post {
                                Toast.makeText(
                                    this@FloatingService,
                                    getString(R.string.screen_translate_downloading_model),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    )
                    tvOutput.text = translated
                } catch (e: Exception) {
                    Log.e("FloatingService", "On-device phrase translation failed", e)
                    tvOutput.text = "Translation failed: ${e.localizedMessage ?: "Check connection for first model download"}"
                }
            }
        }

        btnCopy.setOnClickListener {
            val translatedResponse = tvOutput.text.toString()
            if (translatedResponse.isNotEmpty() && translatedResponse != "..." && translatedResponse != "Translating...") {
                val clipData = android.content.ClipData.newPlainText("Translated text", translatedResponse)
                clipboardManager.setPrimaryClip(clipData)
                Toast.makeText(this, "Translation copied to clipboard!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // -------------------------------------------------------------
    // Tab 7: Built-in Free AI Assistant (Ask AI & Screen Summary)
    // -------------------------------------------------------------
    private fun bindAiAssistantTab(popupView: View, accentColor: Int) {
        val tvStatus = popupView.findViewById<TextView>(R.id.tv_ai_mode_status)
        val btnSummarize = popupView.findViewById<Button>(R.id.btn_ai_summarize_screen)
        val etPrompt = popupView.findViewById<EditText>(R.id.et_ai_prompt)
        val btnSend = popupView.findViewById<Button>(R.id.btn_ai_send)
        val tvOutput = popupView.findViewById<TextView>(R.id.tv_ai_output)
        val btnExternal = popupView.findViewById<Button>(R.id.btn_ai_external)
        val btnCopy = popupView.findViewById<Button>(R.id.btn_ai_copy)

        val apiKey = AiAssistantHelper.getSavedApiKey(this)
        tvStatus?.text = if (apiKey.isNotEmpty()) "Gemini Ready" else "Free Web Fallback"
        tvStatus?.setTextColor(accentColor)

        val applyAccentButton: Button.() -> Unit = {
            backgroundTintList = null
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(accentColor)
                cornerRadius = 8f * resources.displayMetrics.density
            }
        }
        btnSummarize?.applyAccentButton()
        btnSend?.applyAccentButton()

        fun runAiPrompt(prompt: String) {
            val key = AiAssistantHelper.getSavedApiKey(this)
            if (key.isEmpty()) {
                tvOutput?.text = "No Gemini API key configured. Opening Gemini / ChatGPT..."
                if (!AiAssistantHelper.launchExternalAiFallback(this)) {
                    Toast.makeText(this, "No browser or AI app found.", Toast.LENGTH_SHORT).show()
                }
                return
            }
            tvOutput?.text = "Thinking with Gemini..."
            val flowJob = popupSessionJob ?: serviceScope.coroutineContext[Job]
            serviceScope.launch(flowJob ?: Dispatchers.Main) {
                val result = AiAssistantHelper.queryGemini(key, prompt)
                result.onSuccess { answer ->
                    tvOutput?.text = answer
                }.onFailure { err ->
                    tvOutput?.text = "AI error: ${err.localizedMessage ?: "Request failed"}\n\nTip: Tap 'Open Gemini / ChatGPT' below for free web fallback."
                }
            }
        }

        btnSummarize?.setOnClickListener {
            val screenText = AiAssistantHelper.collectVisibleScreenText()
            if (screenText.isBlank()) {
                tvOutput?.text = getString(R.string.ai_no_screen_text)
                Toast.makeText(this, getString(R.string.ai_no_screen_text), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val summaryPrompt = AiAssistantHelper.buildScreenSummaryPrompt(screenText)
            runAiPrompt(summaryPrompt)
        }

        btnSend?.setOnClickListener {
            val question = etPrompt?.text?.toString()?.trim().orEmpty()
            if (question.isEmpty()) {
                Toast.makeText(this, "Enter a question for AI.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            runAiPrompt(question)
        }

        btnExternal?.setOnClickListener {
            activePopupWindow?.dismiss()
            if (!AiAssistantHelper.launchExternalAiFallback(this)) {
                Toast.makeText(this, "No browser or AI app found.", Toast.LENGTH_SHORT).show()
            }
        }

        btnCopy?.setOnClickListener {
            val outputText = tvOutput?.text?.toString().orEmpty()
            if (outputText.isNotEmpty() && !outputText.startsWith("Tap 'Summarize")) {
                clipboardManager.setPrimaryClip(android.content.ClipData.newPlainText("AI Response", outputText))
                Toast.makeText(this, "AI answer copied!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // -------------------------------------------------------------
    // Floating MP3 Audio Recorder & MediaProjection Consent
    // -------------------------------------------------------------
    private fun openFloatingAudioRecorder() {
        activePopupWindow?.dismiss()
        FloatingAudioRecorder.openWindow(
            context = this,
            manager = getOrCreateFloatingWindowManager(),
            accentColor = getConfiguredAccentColor(),
            onEnsureFgsForAudio = { needsProjection, needsMic ->
                ensureAudioRecorderForeground(needsProjection, needsMic)
            }
        )
    }

    private fun ensureAudioRecorderForeground(needsProjection: Boolean, needsMic: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (needsProjection && FloatingAudioRecorder.hasActiveProjection()) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            }
            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (needsMic && hasMic) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            runCatching {
                ServiceCompat.startForeground(
                    this,
                    FLOATING_FG_NOTIF_ID,
                    getForegroundNotification(),
                    fgsType
                )
            }
        } else {
            runCatching {
                ServiceCompat.startForeground(
                    this,
                    FLOATING_FG_NOTIF_ID,
                    getForegroundNotification(),
                    0
                )
            }
        }
    }

    private fun triggerScreenRecording() {
        activePopupWindow?.dismiss()
        val existingManager = screenRecorderManager
        if (existingManager?.isRecording == true) {
            stopScreenRecordingSession()
            return
        }
        if (existingManager?.hasActiveProjection() == true) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching {
                    ServiceCompat.startForeground(
                        this,
                        1001,
                        getForegroundNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                }
            }
            setOverlayViewsVisible(false)
            Handler(Looper.getMainLooper()).postDelayed({
                setOverlayViewsVisible(true)
                val reused = existingManager.startRecordingWithExistingProjection(lastRecordWithAudio)
                if (reused) {
                    Toast.makeText(this, getString(R.string.screen_record_started), Toast.LENGTH_SHORT).show()
                } else {
                    val permIntent = Intent(this, ScreenRecordPermissionActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(permIntent)
                }
            }, 120L)
            return
        }
        val permIntent = Intent(this, ScreenRecordPermissionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(permIntent)
    }

    private fun startScreenRecordingSession(resultCode: Int, data: Intent, withAudio: Boolean) {
        lastRecordWithAudio = withAudio
        val manager = screenRecorderManager ?: ScreenRecorderManager(
            context = this,
            onRecordingStateChanged = { recording ->
                Handler(Looper.getMainLooper()).post {
                    if (recording) {
                        showStopRecordingPill()
                    } else {
                        removeStopRecordingPill()
                    }
                }
            },
            onRecordingSaved = { uri ->
                Handler(Looper.getMainLooper()).post {
                    if (uri != null) {
                        Toast.makeText(this, getString(R.string.screen_record_saved), Toast.LENGTH_LONG).show()
                    }
                }
            },
            onRecordingError = { msg ->
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }
        ).also { screenRecorderManager = it }

        setOverlayViewsVisible(false)
        Handler(Looper.getMainLooper()).postDelayed({
            setOverlayViewsVisible(true)
            val started = manager.startRecording(resultCode, data, withAudio)
            if (started) {
                Toast.makeText(this, getString(R.string.screen_record_started), Toast.LENGTH_SHORT).show()
            }
        }, 120L)
    }

    private fun stopScreenRecordingSession() {
        screenRecorderManager?.stopRecording()
        removeStopRecordingPill()
        if (SmartDotAccessibilityService.isAccessibilityServiceEnabled(this)) {
            clearIdleForegroundNotification()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                ServiceCompat.startForeground(
                    this,
                    FLOATING_FG_NOTIF_ID,
                    getForegroundNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            }
        }
    }

    private fun showStopRecordingPill() {
        if (stopRecordingPillView != null || !::windowManager.isInitialized) return
        val pill = TextView(this).apply {
            id = View.generateViewId()
            tag = "btn_stop_recording_pill"
            text = "■ ${getString(R.string.screen_record_stop)}"
            setTextColor(Color.WHITE)
            textSize = 12f
            setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            val padH = (12 * density).toInt()
            val padV = (8 * density).toInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.parseColor("#E11D48"))
                cornerRadius = 20 * density
                setStroke((1.5f * density).toInt(), Color.WHITE)
            }
            setOnClickListener {
                stopScreenRecordingSession()
            }
        }

        val pillParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (12 * density).toInt()
            y = (80 * density).toInt()
        }

        stopRecordingPillView = pill
        stopRecordingPillParams = pillParams
        if (isShieldHidden) {
            pill.visibility = View.GONE
            return
        }
        pill.setLayerType(View.LAYER_TYPE_NONE, null)
        runCatching { windowManager.addView(pill, pillParams) }.onFailure {
            stopRecordingPillView = null
            stopRecordingPillParams = null
        }
    }

    private fun removeStopRecordingPill() {
        stopRecordingPillView?.let { pill ->
            if (::windowManager.isInitialized) {
                runCatching { windowManager.removeView(pill) }
            }
        }
        stopRecordingPillView = null
        stopRecordingPillParams = null
    }

    // -------------------------------------------------------------
    // Triple-Shake Phone & Double/Triple Back-Tap Detectors (Zero Vibration, Lock-Screen Safe)
    // -------------------------------------------------------------
    private fun createShakeDetector(sensitivity: Float): ShakeDetector {
        return ShakeDetector(
            thresholdAccel = sensitivity,
            requiredShakes = 3,
            isScreenLocked = {
                if (ScreenOffGestureHelper.isShakeScreenOffEnabled(prefs)) false else isDeviceLocked()
            }
        ) {
            Handler(Looper.getMainLooper()).post {
                val allowOff = ScreenOffGestureHelper.isShakeScreenOffEnabled(prefs)
                if (allowOff || !isDeviceLocked()) {
                    val actionId = ScreenOffGestureHelper.getShakeAction(prefs)
                    executeAction(actionId)
                }
            }
        }
    }

    internal fun reRegisterShakeSensor() {
        if (!::prefs.isInitialized) {
            prefs = getSharedPreferences("smart_dot_prefs", Context.MODE_PRIVATE)
        }
        if (SmartDotAccessibilityService.isHandlingShakeTorch()) {
            if (isShakeListenerRegistered) {
                shakeDetector?.let { sensorManager?.unregisterListener(it) }
                shakeDetector?.reset()
                isShakeListenerRegistered = false
            }
            releaseShakeWakeLock()
            cancelShakeHeartbeatAlarm(this)
            SmartDotAccessibilityService.instance?.reRegisterShakeSensor()
            return
        }
        if (!prefs.getBoolean(PREF_SHAKE_TORCH_ENABLED, false)) return
        val manager = sensorManager ?: (getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.also {
            sensorManager = it
        } ?: return
        acquireShakeWakeLock()
        if (isShakeListenerRegistered) {
            shakeDetector?.let { manager.unregisterListener(it) }
            isShakeListenerRegistered = false
        }
        val sensitivity = prefs.getFloat(PREF_SHAKE_SENSITIVITY, 36f).coerceIn(12f, 45f)
        val detector = shakeDetector ?: createShakeDetector(sensitivity).also { shakeDetector = it }
        detector.setThreshold(sensitivity)
        val accelerometer = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        isShakeListenerRegistered = manager.registerListener(detector, accelerometer, SensorManager.SENSOR_DELAY_GAME)
    }

    private fun syncShakeTorchListener() {
        val manager = sensorManager ?: (getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.also {
            sensorManager = it
        } ?: return
        if (SmartDotAccessibilityService.isHandlingShakeTorch()) {
            if (isShakeListenerRegistered) {
                shakeDetector?.let { manager.unregisterListener(it) }
                shakeDetector?.reset()
                isShakeListenerRegistered = false
            }
            releaseShakeWakeLock()
            cancelShakeHeartbeatAlarm(this)
            SmartDotAccessibilityService.instance?.syncShakeTorchListener()
            return
        }
        val sensitivity = prefs.getFloat(PREF_SHAKE_SENSITIVITY, 36f).coerceIn(12f, 45f)
        val enabled = prefs.getBoolean(PREF_SHAKE_TORCH_ENABLED, false)
        if (enabled) {
            acquireShakeWakeLock()
            val detector = shakeDetector ?: createShakeDetector(sensitivity).also { shakeDetector = it }
            detector.setThreshold(sensitivity)
            if (!isShakeListenerRegistered) {
                val accelerometer = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
                isShakeListenerRegistered = manager.registerListener(detector, accelerometer, SensorManager.SENSOR_DELAY_GAME)
            }
            scheduleShakeHeartbeatAlarm(this)
        } else {
            if (isShakeListenerRegistered) {
                shakeDetector?.let { manager.unregisterListener(it) }
                shakeDetector?.reset()
                isShakeListenerRegistered = false
            }
            releaseShakeWakeLock()
            cancelShakeHeartbeatAlarm(this)
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireShakeWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val wl = shakeWakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SmartDot:Shake247").apply {
            setReferenceCounted(false)
        }.also { shakeWakeLock = it }
        if (!wl.isHeld) {
            runCatching { wl.acquire() }
        }
    }

    private fun releaseShakeWakeLock() {
        shakeWakeLock?.let { wl ->
            runCatching {
                if (wl.isHeld) wl.release()
            }
        }
        shakeWakeLock = null
    }

    private fun scheduleShakeHeartbeatAlarm(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val heartbeatIntent = Intent(context, BootReceiver::class.java).apply {
            action = BootReceiver.ACTION_SHAKE_HEARTBEAT
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            1003,
            heartbeatIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val triggerAt = SystemClock.elapsedRealtime() + 900_000L
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
        } else {
            alarmManager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
        }
    }

    private fun cancelShakeHeartbeatAlarm(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val heartbeatIntent = Intent(context, BootReceiver::class.java).apply {
            action = BootReceiver.ACTION_SHAKE_HEARTBEAT
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            1003,
            heartbeatIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching { alarmManager.cancel(pendingIntent) }
    }

    // -------------------------------------------------------------
    // Background Music Mini-Pill & Notification Sync
    // -------------------------------------------------------------
    internal fun stopMusicPlaybackAndCancelNotification() {
        isMusicPlaying = false
        lastNotificationPlaying = false
        lastNotificationTrackTitle = null
        FloatingGalleryMusicHelper.stopBackgroundPlayback()
        removeMusicMiniPill()
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(MUSIC_NOTIF_ID)
        }
    }

    internal fun updateMusicNotification(trackTitle: String? = lastNotificationTrackTitle) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (!isMusicPlaying || trackTitle.isNullOrBlank()) {
            nm?.cancel(MUSIC_NOTIF_ID)
            return
        }
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this, 20, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val toggleIntent = Intent(this, FloatingService::class.java).apply { action = ACTION_MUSIC_PLAY_PAUSE }
        val togglePi = PendingIntent.getService(
            this, 21, toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopMusicIntent = Intent(this, FloatingService::class.java).apply { action = ACTION_MUSIC_STOP }
        val stopPi = PendingIntent.getService(
            this, 22, stopMusicIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopMusicPendingIntent = PendingIntent.getService(
            this, 23, stopMusicIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val musicNotif = NotificationCompat.Builder(this, "smart_dot_channel")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Playing: $trackTitle")
            .setContentText("Tap Mini-Pill to reopen Floating Music")
            .setContentIntent(pendingIntent)
            .setDeleteIntent(stopMusicPendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(false)
            .setAutoCancel(true)
            .addAction(android.R.drawable.ic_media_pause, "Pause", togglePi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPi)
            .build()

        runCatching {
            nm?.notify(MUSIC_NOTIF_ID, musicNotif)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun updateMusicMiniPillAndNotification(
        isPlaying: Boolean,
        trackTitle: String?,
        isMusicWindowOpen: Boolean
    ) {
        isMusicPlaying = isPlaying && !trackTitle.isNullOrBlank()
        lastNotificationPlaying = isMusicPlaying
        lastNotificationTrackTitle = if (isMusicPlaying) trackTitle else null
        updateMusicNotification(lastNotificationTrackTitle)

        if (!isMusicPlaying || trackTitle.isNullOrBlank() || isMusicWindowOpen || isShieldHidden) {
            removeMusicMiniPill()
            return
        }

        if (!::windowManager.isInitialized || !Settings.canDrawOverlays(this)) return

        val existingPill = musicMiniPillView
        if (existingPill != null) {
            musicMiniTitleView?.text = "🎵 $trackTitle"
            musicMiniPlayBtn?.text = if (isPlaying) "⏸" else "▶"
            return
        }

        val accentColor = getConfiguredAccentColor()
        val pill = LinearLayout(this).apply {
            tag = "fw_music_mini_pill"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * density).toInt(), (6 * density).toInt(), (6 * density).toInt(), (6 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 22f * density
                setColor(Color.parseColor("#EE0F172A"))
                setStroke((1.5f * density).toInt().coerceAtLeast(1), accentColor)
            }
            elevation = 10f * density
        }

        val openMusicPlayer: () -> Unit = {
            FloatingGalleryMusicHelper.openFloatingMusicPlayer(
                context = this@FloatingService,
                manager = getOrCreateFloatingWindowManager(),
                accentColor = getConfiguredAccentColor()
            )
        }

        val tvTitle = TextView(this).apply {
            tag = "fw_music_mini_title"
            text = "🎵 $trackTitle"
            textSize = 11.5f
            setTextColor(Color.parseColor("#F8FAFC"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                (110 * density).toInt(),
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val btnPlayPause = TextView(this).apply {
            tag = "fw_music_mini_play_pause"
            text = if (isPlaying) "⏸" else "▶"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(accentColor)
            layoutParams = LinearLayout.LayoutParams((32 * density).toInt(), (32 * density).toInt())
            setOnClickListener { FloatingGalleryMusicHelper.toggleBackgroundPlayPause() }
        }
        val btnStop = TextView(this).apply {
            tag = "fw_music_mini_stop"
            text = "✕"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#94A3B8"))
            layoutParams = LinearLayout.LayoutParams((28 * density).toInt(), (32 * density).toInt())
            setOnClickListener {
                stopMusicPlaybackAndCancelNotification()
            }
        }
        pill.addView(tvTitle)
        pill.addView(btnPlayPause)
        pill.addView(btnStop)

        val dm = resources.displayMetrics
        val defaultX = (16 * density).toInt()
        val defaultY = (140 * density).toInt()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (lastMusicMiniPillX != Int.MIN_VALUE) lastMusicMiniPillX else defaultX
            y = if (lastMusicMiniPillY != Int.MIN_VALUE) lastMusicMiniPillY else defaultY
        }

        val dragListener = object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var downRawX = 0f
            private var downRawY = 0f
            private var moved = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = lp.x
                        startY = lp.y
                        downRawX = event.rawX
                        downRawY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (hypot(dx.toDouble(), dy.toDouble()) >= 15.0) {
                            moved = true
                        }
                        if (moved) {
                            val pillW = pill.width.takeIf { it > 0 } ?: (186 * density).toInt()
                            val pillH = pill.height.takeIf { it > 0 } ?: (44 * density).toInt()
                            val maxX = (dm.widthPixels - pillW).coerceAtLeast(0)
                            val maxY = (dm.heightPixels - pillH).coerceAtLeast(0)
                            lp.x = (startX + dx.roundToInt()).coerceIn(0, maxX)
                            lp.y = (startY + dy.roundToInt()).coerceIn(0, maxY)
                            lastMusicMiniPillX = lp.x
                            lastMusicMiniPillY = lp.y
                            runCatching { windowManager.updateViewLayout(pill, lp) }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            openMusicPlayer()
                        }
                        return true
                    }
                }
                return false
            }
        }
        pill.setOnTouchListener(dragListener)
        tvTitle.setOnTouchListener(dragListener)

        musicMiniTitleView = tvTitle
        musicMiniPlayBtn = btnPlayPause
        musicMiniPillView = pill
        musicMiniPillParams = lp
        pill.setLayerType(View.LAYER_TYPE_NONE, null)
        runCatching { windowManager.addView(pill, lp) }.onFailure {
            removeMusicMiniPill()
        }
    }

    private fun removeMusicMiniPill() {
        musicMiniPillView?.let { v ->
            if (::windowManager.isInitialized) {
                runCatching { windowManager.removeView(v) }
            }
        }
        musicMiniPillView = null
        musicMiniPillParams = null
        musicMiniTitleView = null
        musicMiniPlayBtn = null
    }

    // -------------------------------------------------------------
    // Core Utilities and Infrastructure Actions
    // -------------------------------------------------------------
    private fun performGlobalActionSafety(actionId: Int) {
        val sInstance = SmartDotAccessibilityService.instance
        if (sInstance != null) {
            sInstance.performGlobalAction(actionId)
        } else {
            showAccessibilityDialog()
        }
    }

    private fun showAccessibilityDialog() {
        if (isDialogShowing) return
        isDialogShowing = true

        val inflater = getSystemService(Context.LAYOUT_INFLATER_SERVICE) as LayoutInflater
        val dialogView = inflater.inflate(R.layout.dialog_accessibility_prompt, null)

        val dialogParams = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
        }

        dialogView.findViewById<View>(R.id.btn_cancel).setOnClickListener {
            try {
                windowManager.removeView(dialogView)
            } catch (e: Exception) {
                Log.e("FloatingService", "Discard dialog overlay failed", e)
            }
            isDialogShowing = false
        }

        dialogView.findViewById<View>(R.id.btn_enable).setOnClickListener {
            try {
                windowManager.removeView(dialogView)
            } catch (e: Exception) {
                Log.e("FloatingService", "Discard dialog overlay failed", e)
            }
            isDialogShowing = false

            try {
                val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
                Toast.makeText(this, "Find 'Floating Shortcuts' inside Accessibility -> Shared / Downloaded Services and enable it.", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Unable to load settings window.", Toast.LENGTH_SHORT).show()
            }
        }

        dialogView.findViewById<View>(R.id.dialog_root).setOnClickListener {
            try {
                windowManager.removeView(dialogView)
            } catch (e: Exception) {
                Log.e("FloatingService", "Discard dialog overlay failed", e)
            }
            isDialogShowing = false
        }

        try {
            dialogView.setLayerType(View.LAYER_TYPE_NONE, null)
            windowManager.addView(dialogView, dialogParams)
        } catch (e: Exception) {
            Log.e("FloatingService", "Hosting accessibility permissions overlay failed", e)
            isDialogShowing = false
        }
    }

    private fun triggerScreenshot() {
        activePopupWindow?.dismiss()
        val dotWasVisible = ::floatingView.isInitialized && floatingView.visibility == View.VISIBLE
        val sidebarWasVisible = sidebarView?.visibility == View.VISIBLE

        if (::floatingView.isInitialized) {
            floatingView.visibility = View.GONE
        }
        sidebarView?.visibility = View.GONE

        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.postDelayed({
            val sInstance = SmartDotAccessibilityService.instance
            if (sInstance != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                sInstance.dispatchScreenshotAction()
                Toast.makeText(this, "Screenshot captured!", Toast.LENGTH_SHORT).show()
            } else {
                triggerScreenshotEmulation()
            }
        }, 180L)

        mainHandler.postDelayed({
            if (::floatingView.isInitialized && (isFloatingViewAdded || floatingView.isAttachedToWindow) &&
                prefs.getBoolean("floating_dot_enabled", true) && dotWasVisible
            ) {
                floatingView.visibility = View.VISIBLE
            }
            if (prefs.getBoolean("sidebar_enabled", true) && sidebarWasVisible) {
                sidebarView?.visibility = View.VISIBLE
            }
        }, 600L)
    }

    private fun triggerScreenshotEmulation() {
        val flash = View(this).apply {
            setBackgroundColor(Color.WHITE)
        }
        val flashParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )

        try {
            windowManager.addView(flash, flashParams)
            flash.alpha = 0.82f
            flash.animate()
                .alpha(0f)
                .setDuration(350)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        try {
                            windowManager.removeView(flash)
                        } catch (e: Exception) {
                            Log.e("FloatingService", "Error clearing visual flash helper.", e)
                        }
                    }
                })
                .start()
        } catch (e: Exception) {
            Log.e("FloatingService", "Screenshot emulation trigger error", e)
        }

        Toast.makeText(this, "Screenshot captured successfully! (emulated)", Toast.LENGTH_SHORT).show()
    }

    private fun launchCalculator() {
        val packages = listOf(
            "com.google.android.calculator",
            "com.android.calculator2",
            "com.sec.android.app.popupcalculator",
            "com.miui.calculator",
            "com.sharp.android.calculator"
        )
        val pm = packageManager
        var launched = false

        for (pkg in packages) {
            try {
                val intent = pm.getLaunchIntentForPackage(pkg)
                if (intent != null) {
                    launched = FreeformWindowLauncher.launchFullscreen(this, intent, "Calculator")
                    if (launched) break
                }
            } catch (_: Exception) {}
        }

        if (!launched) {
            try {
                val intent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_APP_CALCULATOR)
                }
                if (!FreeformWindowLauncher.launchFullscreen(this, intent, "Calculator")) {
                    Toast.makeText(this, "Standalone calculator package not discovered.", Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                Toast.makeText(this, "Standalone calculator package not discovered.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun launchChrome() {
        val pm = packageManager
        val intent = pm.getLaunchIntentForPackage("com.android.chrome")
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))
        if (!FreeformWindowLauncher.launchFullscreen(this, intent, "Chrome")) {
            Toast.makeText(this, "Web browser activity not found.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchWhatsApp() {
        val pm = packageManager
        val intent = pm.getLaunchIntentForPackage("com.whatsapp")
        if (intent != null) {
            FreeformWindowLauncher.launchFullscreen(this, intent, "WhatsApp")
        } else {
            Toast.makeText(this, "WhatsApp package is not configured on your emulator/device.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchSettings() {
        val homeIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(homeIntent)
    }

    private fun saveLocation(x: Int, y: Int) {
        prefs.edit()
            .putInt("last_x", x)
            .putInt("last_y", y)
            .apply()
    }

    private fun applyDotCustomizables() {
        if (!::imgFloatingDot.isInitialized) return

        val sizeDp = prefs.getInt("dot_size", 56)
        val alpha = prefs.getFloat("dot_transparency", 0.9f)
        val colorHex = prefs.getString("dot_color", "#00E5FF") ?: "#00E5FF"
        val dotStyle = prefs.getString("dot_style", "Normal Circle") ?: "Normal Circle"

        val density = resources.displayMetrics.density
        val sizePx = (sizeDp * density).toInt()
        val parsedColor = try {
            Color.parseColor(colorHex)
        } catch (_: Exception) {
            Color.parseColor("#00E5FF")
        }

        val targetWidthPx: Int
        val targetHeightPx: Int
        when (dotStyle) {
            "Vertical Line" -> {
                targetWidthPx = (sizeDp * 0.22f * density).toInt().coerceAtLeast((8 * density).toInt())
                targetHeightPx = (sizeDp * 1.35f * density).toInt().coerceAtLeast((36 * density).toInt())
                imgFloatingDot.clearColorFilter()
                imgFloatingDot.setImageDrawable(GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = targetWidthPx / 2f
                    setColor(parsedColor)
                    setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(140, 255, 255, 255))
                })
            }
            "Three Dots" -> {
                targetWidthPx = (sizeDp * 0.48f * density).toInt().coerceAtLeast((20 * density).toInt())
                targetHeightPx = (sizeDp * 1.25f * density).toInt().coerceAtLeast((38 * density).toInt())
                imgFloatingDot.clearColorFilter()
                val dotRadius = (targetWidthPx * 0.34f).toInt().coerceAtLeast((4 * density).toInt())
                val dotDiameter = dotRadius * 2
                val horizInset = ((targetWidthPx - dotDiameter) / 2).coerceAtLeast(0)
                val step = (targetHeightPx - dotDiameter) / 2
                val d1 = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(parsedColor) }
                val d2 = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(parsedColor) }
                val d3 = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(parsedColor) }
                val layer = android.graphics.drawable.LayerDrawable(arrayOf(d1, d2, d3)).apply {
                    setLayerInset(0, horizInset, 0, horizInset, targetHeightPx - dotDiameter)
                    setLayerInset(1, horizInset, step, horizInset, targetHeightPx - step - dotDiameter)
                    setLayerInset(2, horizInset, targetHeightPx - dotDiameter, horizInset, 0)
                }
                imgFloatingDot.setImageDrawable(layer)
            }
            "Small Pill" -> {
                targetWidthPx = (sizeDp * 0.42f * density).toInt().coerceAtLeast((16 * density).toInt())
                targetHeightPx = (sizeDp * 0.90f * density).toInt().coerceAtLeast((30 * density).toInt())
                imgFloatingDot.clearColorFilter()
                imgFloatingDot.setImageDrawable(GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = targetWidthPx / 2f
                    setColor(parsedColor)
                    setStroke((1.2f * density).toInt().coerceAtLeast(1), Color.argb(150, 255, 255, 255))
                })
            }
            "Rounded Bar" -> {
                targetWidthPx = (sizeDp * 0.30f * density).toInt().coerceAtLeast((12 * density).toInt())
                targetHeightPx = (sizeDp * 1.60f * density).toInt().coerceAtLeast((44 * density).toInt())
                imgFloatingDot.clearColorFilter()
                imgFloatingDot.setImageDrawable(GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 10f * density
                    setColor(parsedColor)
                    setStroke((1.2f * density).toInt().coerceAtLeast(1), Color.argb(140, 255, 255, 255))
                })
            }
            else -> {
                // "Normal Circle"
                targetWidthPx = sizePx
                targetHeightPx = sizePx
                imgFloatingDot.setImageResource(R.drawable.ic_smart_dot)
                imgFloatingDot.setColorFilter(parsedColor, PorterDuff.Mode.SRC_IN)
            }
        }

        val dotParams = imgFloatingDot.layoutParams
        dotParams.width = targetWidthPx
        dotParams.height = targetHeightPx
        imgFloatingDot.layoutParams = dotParams
        imgFloatingDot.alpha = alpha
        imgFloatingDot.tag = "dot_style_$dotStyle"

        if (::floatingView.isInitialized && (isFloatingViewAdded || floatingView.isAttachedToWindow)) {
            runCatching { windowManager.updateViewLayout(floatingView, params) }
        }
    }

    private fun applyCustomizables() {
        refreshInMemoryCaches()
        val dotEnabled = prefs.getBoolean("floating_dot_enabled", true)
        val sidebarEnabled = prefs.getBoolean("sidebar_enabled", true)
        if (!dotEnabled && !sidebarEnabled) {
            isRunning = false
            detachFloatingDot()
            sidebarView?.let {
                try {
                    windowManager.removeView(it)
                } catch (_: Exception) {}
                sidebarView = null
                sidebarPillView = null
                sidebarParams = null
                activeSidebarEdge = null
            }
            stopSelf()
            return
        }

        if (dotEnabled) {
            ensureFloatingDotAttached()
        } else {
            detachFloatingDot()
        }
        setupSidebarWidget()
        activePopupWindow?.takeIf { it.isShowing }?.contentView?.let { popupRoot ->
            val currentDensity = resources.displayMetrics.density
            val activeAccent = cachedAccentColorInt
            val style = cachedIconPackStyle
            popupRoot.findViewById<LinearLayout>(R.id.ll_popup_container)?.let { container ->
                applyPopupPanelStyle(container, style, activeAccent, currentDensity)
            }
            popupRoot.findViewById<ImageView>(R.id.btn_popup_resize_grip)?.setColorFilter(
                PanelIconStyleHelper.resolvePanelAccentColor(style, activeAccent, cachedApplyCustomAccentColor),
                PorterDuff.Mode.SRC_IN
            )
            bindSidebarTabs(popupRoot, activeAccent, currentDensity)
            bindCustomShortcutsGrid(popupRoot, activeAccent, currentDensity)
        }
        screenTextCopyController?.refreshToolbarIconSizes()
        syncShakeTorchListener()
    }

    private fun buildSidebarPillBackground(
        activeColor: Int,
        visualPillWidthPx: Int,
        sidebarStyle: String,
        sidebarEdge: String
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(activeColor)

            val r = when (sidebarStyle) {
                "Block" -> 0f
                "Notch" -> visualPillWidthPx * 0.8f
                "Capsule" -> visualPillWidthPx / 2f
                else -> visualPillWidthPx / 2f
            }

            if (sidebarEdge == "Right") {
                cornerRadii = floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
            } else {
                cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
            }
        }
    }

    private fun removeSidebarViewInternal() {
        edgeGestureDetector?.cancelAll()
        edgeGestureDetector = null
        sidebarView?.let {
            if (isSidebarViewAdded || it.isAttachedToWindow) {
                try {
                    windowManager.removeView(it)
                } catch (_: Exception) {}
            }
        }
        isSidebarViewAdded = false
        sidebarView = null
        sidebarPillView = null
        sidebarParams = null
        activeSidebarEdge = null
    }

    private fun resolveSidebarVerticalPercent(
        prefs: SharedPreferences,
        screenHeight: Int,
        handleHeight: Int,
        navExclusionPx: Int
    ): Int {
        if (prefs.contains("sidebar_y_position")) {
            return prefs.getInt("sidebar_y_position", 50).coerceIn(0, 100)
        }
        val maxSafeY = (screenHeight - handleHeight - navExclusionPx).coerceAtLeast(1)
        if (prefs.contains("sidebar_last_y")) {
            val savedY = prefs.getInt("sidebar_last_y", maxSafeY / 2).coerceIn(0, maxSafeY)
            return ((savedY.toFloat() / maxSafeY) * 100f).roundToInt().coerceIn(0, 100)
        }
        return 50
    }

    private fun computeSidebarY(
        yPercent: Int,
        screenHeight: Int,
        handleHeight: Int,
        navExclusionPx: Int
    ): Int {
        val maxSafeSidebarY = (screenHeight - handleHeight - navExclusionPx).coerceAtLeast(0)
        return ((yPercent.coerceIn(0, 100) / 100f) * maxSafeSidebarY).roundToInt().coerceIn(0, maxSafeSidebarY)
    }

    private fun resolveEffectiveSidebarEdge(
        expectedOrientation: Int = resources.configuration.orientation
    ): String {
        return if (expectedOrientation == Configuration.ORIENTATION_LANDSCAPE) {
            "Left"
        } else {
            prefs.getString("sidebar_edge", "Right") ?: "Right"
        }
    }

    private fun setupSidebarWidget(
        expectedOrientation: Int = resources.configuration.orientation
    ) {
        val sidebarEnabled = prefs.getBoolean("sidebar_enabled", true)
        val sidebarEdge = resolveEffectiveSidebarEdge(expectedOrientation)
        cachedSidebarEdge = sidebarEdge
        val accentColorHex = prefs.getString("dot_color", "#00E5FF") ?: "#00E5FF"
        val activeColor = try {
            Color.parseColor(accentColorHex)
        } catch (_: Exception) {
            Color.parseColor("#00E5FF")
        }

        val sidebarHeight = prefs.getInt("sidebar_height", 130)
        val sidebarWidthDp = prefs.getInt("sidebar_width", 14).coerceIn(3, 16)
        val sidebarOpacityPercent = prefs.getInt("sidebar_opacity", 70)
        val sidebarTouchSensitivity = 100
        val sidebarStyle = prefs.getString("sidebar_style", "Capsule") ?: "Capsule"
        val sidebarAutoHide = prefs.getBoolean("sidebar_autohide", false)

        if (!sidebarEnabled) {
            removeSidebarViewInternal()
            return
        }

        val screenHeight = getCurrentScreenBoundsPx(expectedOrientation).second
        val navExclusionPx = (24f * density.coerceAtLeast(1f)).toInt().coerceAtMost(screenHeight / 8)
        // Touch zone stays ergonomic (25..45px) while the visible bar scales cleanly 3dp..16dp
        val touchWidthPx = EdgeGestureDetector.mapSidebarWidthDpToTouchPx(sidebarWidthDp)
        val rawHandleHeight = (sidebarHeight * density).toInt().coerceAtLeast(1)
        val maxVisibleHandleHeight = (screenHeight - navExclusionPx).coerceAtLeast((36f * density).toInt())
        val handleHeight = rawHandleHeight.coerceAtMost(maxVisibleHandleHeight)
        val minVisualPx = (3f * density).roundToInt().coerceAtLeast(3)
        val visualPillWidthPx = (sidebarWidthDp * density).roundToInt().coerceIn(minVisualPx, touchWidthPx)
        val pillGravity = if (sidebarEdge == "Right") {
            Gravity.END or Gravity.CENTER_VERTICAL
        } else {
            Gravity.START or Gravity.CENTER_VERTICAL
        }
        val yPercent = resolveSidebarVerticalPercent(prefs, screenHeight, handleHeight, navExclusionPx)
        val targetSidebarY = computeSidebarY(yPercent, screenHeight, handleHeight, navExclusionPx)

        activeSidebarHeightPx = handleHeight
        activeSidebarOpacityPercent = sidebarOpacityPercent
        activeSidebarAutoHide = sidebarAutoHide

        val targetIdleAlpha = if (sidebarOpacityPercent == 0) {
            0f
        } else if (sidebarAutoHide) {
            0.20f
        } else {
            (sidebarOpacityPercent / 100f)
        }

        val existingContainer = sidebarView
        val existingPill = sidebarPillView
        val existingParams = sidebarParams
        if (existingContainer != null &&
            existingPill != null &&
            existingParams != null &&
            activeSidebarEdge == sidebarEdge &&
            (existingContainer.isAttachedToWindow || isRunning)
        ) {
            existingParams.width = touchWidthPx
            existingParams.height = handleHeight
            existingParams.gravity = if (sidebarEdge == "Right") {
                Gravity.TOP or Gravity.END
            } else {
                Gravity.TOP or Gravity.START
            }
            existingParams.x = 0
            existingParams.y = targetSidebarY

            val pillLp = (existingPill.layoutParams as? FrameLayout.LayoutParams)
                ?: FrameLayout.LayoutParams(visualPillWidthPx, FrameLayout.LayoutParams.MATCH_PARENT, pillGravity)
            pillLp.width = visualPillWidthPx
            pillLp.height = FrameLayout.LayoutParams.MATCH_PARENT
            pillLp.gravity = pillGravity
            existingPill.layoutParams = pillLp
            existingPill.background = buildSidebarPillBackground(activeColor, visualPillWidthPx, sidebarStyle, sidebarEdge)
            existingContainer.alpha = targetIdleAlpha
            if (!isShieldHidden) {
                existingContainer.visibility = View.VISIBLE
            }

            edgeGestureDetector?.apply {
                minStep1DistancePx = EdgeGestureDetector.sensitivityToStep1Px(sidebarTouchSensitivity)
                inwardIsRight = (sidebarEdge != "Right")
            }

            runCatching { windowManager.updateViewLayout(existingContainer, existingParams) }
            return
        }

        // Rebuild cleanly if edge flipped or view doesn't exist yet
        removeSidebarViewInternal()

        val pillView = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                visualPillWidthPx,
                FrameLayout.LayoutParams.MATCH_PARENT,
                pillGravity
            )
            background = buildSidebarPillBackground(activeColor, visualPillWidthPx, sidebarStyle, sidebarEdge)
        }

        val handle = FrameLayout(this).apply {
            alpha = targetIdleAlpha
            visibility = if (isShieldHidden) View.GONE else View.VISIBLE
            addView(pillView)
        }

        val sparams = WindowManager.LayoutParams(
            touchWidthPx,
            handleHeight,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = if (sidebarEdge == "Right") {
                Gravity.TOP or Gravity.END
            } else {
                Gravity.TOP or Gravity.START
            }
            y = targetSidebarY
            x = 0
        }

        val detector = EdgeGestureDetector(
            density = density,
            screenHeightProvider = { getCurrentScreenBoundsPx().second },
            onGestureDetected = { gesture ->
                executeEdgeGesture(gesture)
            },
            onTapWindowCheck = { gesture ->
                ensureCachesInitialized()
                (cachedEdgeGestures[gesture] ?: gesture.defaultActionId) != "none"
            }
        ).apply {
            minStep1DistancePx = EdgeGestureDetector.sensitivityToStep1Px(sidebarTouchSensitivity)
            inwardIsRight = (sidebarEdge != "Right")
        }
        edgeGestureDetector = detector

        handle.setOnTouchListener(object : View.OnTouchListener {
            override fun onTouch(v: View, event: MotionEvent): Boolean {
                val fullAlpha = activeSidebarOpacityPercent / 100f
                val autoHide = activeSidebarAutoHide
                // Edge Sidebar position is permanently locked; vertical dragging is disabled so gestures never misfire.
                val isPositionLocked = true

                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        if (autoHide && fullAlpha > 0f) {
                            handle.animate().alpha(fullAlpha).setDuration(120).start()
                        } else if (fullAlpha == 0f) {
                            handle.alpha = 0f
                        }
                        return detector.onTouchEvent(event)
                    }

                    MotionEvent.ACTION_MOVE -> {
                        if (isPositionLocked) {
                            return detector.onTouchEvent(event)
                        }
                        return false
                    }

                    MotionEvent.ACTION_UP -> {
                        val targetRestAlpha = if (activeSidebarOpacityPercent == 0) 0f else 0.20f
                        if (fullAlpha == 0f) {
                            handle.alpha = 0f
                        } else if (autoHide) {
                            handle.animate().alpha(targetRestAlpha).setDuration(250).setStartDelay(1200).start()
                        }
                        return detector.onTouchEvent(event)
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        val targetRestAlpha = if (activeSidebarOpacityPercent == 0) 0f else 0.20f
                        if (fullAlpha == 0f) {
                            handle.alpha = 0f
                        } else if (autoHide) {
                            handle.animate().alpha(targetRestAlpha).setDuration(250).start()
                        }
                        return detector.onTouchEvent(event)
                    }
                }
                return false
            }
        })

        sidebarView = handle
        sidebarPillView = pillView
        sidebarParams = sparams
        activeSidebarEdge = sidebarEdge

        if (isShieldHidden) {
            isSidebarViewAdded = false
            handle.visibility = View.GONE
            return
        }

        try {
            handle.setLayerType(View.LAYER_TYPE_NONE, null)
            windowManager.addView(handle, sparams)
            isSidebarViewAdded = true
        } catch (e: Exception) {
            Log.e("FloatingService", "Failed rendering sidebar overlay", e)
            isSidebarViewAdded = false
            sidebarView = null
            sidebarPillView = null
            sidebarParams = null
            activeSidebarEdge = null
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val dotEnabled = prefs.getBoolean("floating_dot_enabled", true)
        val sidebarEnabled = prefs.getBoolean("sidebar_enabled", true)
        if (dotEnabled || sidebarEnabled) {
            scheduleRestartAlarm(this)
        }
    }

    private fun scheduleRestartAlarm(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val restartIntent = Intent(context, BootReceiver::class.java).apply {
            action = BootReceiver.ACTION_RESTART_SERVICE
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            1002,
            restartIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val triggerAt = SystemClock.elapsedRealtime() + 1000L
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
        } else {
            alarmManager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        if (isPrefListenerRegistered && ::prefs.isInitialized) {
            runCatching { prefs.unregisterOnSharedPreferenceChangeListener(prefsChangeListener) }
            isPrefListenerRegistered = false
        }
        if (isPrimaryClipListenerRegistered && ::clipboardManager.isInitialized) {
            runCatching { clipboardManager.removePrimaryClipChangedListener(primaryClipChangedListener) }
            isPrimaryClipListenerRegistered = false
        }
        SmartDotAccessibilityService.onShieldStateChangedListener = null
        SmartDotAccessibilityService.onSystemUiOverlayEventListener = null
        SmartDotAccessibilityService.onAccessibilityConnectionChangedListener = null
        serviceScope.cancel()

        if (isShakeListenerRegistered) {
            shakeDetector?.let { sensorManager?.unregisterListener(it) }
            isShakeListenerRegistered = false
        }
        cancelShakeHeartbeatAlarm(this)
        releaseShakeWakeLock()
        AudioRecorderHelper.stopRecording(this, showToasts = false)
        FloatingAudioRecorder.release(this)
        FloatingGalleryMusicHelper.onBackgroundPlaybackChanged = null
        stopMusicPlaybackAndCancelNotification()
        removeStopRecordingPill()
        if (screenRecorderManager?.isRecording == true) {
            screenRecorderManager?.stopRecording()
        }
        screenRecorderManager?.releaseProjection()
        screenRecorderManager = null
        floatingWindowManager?.closeAllWindows()
        floatingWindowManager = null
        cachedBrowserWebView?.let { wv ->
            runCatching {
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.destroy()
            }
        }
        cachedBrowserWebView = null
        cachedGoogleAiWebView?.let { wv ->
            runCatching {
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.destroy()
            }
        }
        cachedGoogleAiWebView = null
        FloatingMiniApps.releaseCachedWhatsAppWebView()
        proToolsOverlayManager?.releaseAll()
        proToolsOverlayManager = null

        SmartDotTtsWarmup.shutdown()

        if (isUpdateReceiverRegistered) {
            try {
                unregisterReceiver(updateReceiver)
            } catch (e: Exception) {
                Log.e("FloatingService", "Receiver clean failed", e)
            }
            isUpdateReceiverRegistered = false
        }
        if (isScreenStateReceiverRegistered) {
            runCatching { unregisterReceiver(screenStateReceiver) }
            isScreenStateReceiverRegistered = false
        }

        edgeGestureDetector?.cancelAll()
        edgeGestureDetector = null

        screenTextCopyController?.release()
        screenTextCopyController = null
        screenTranslateController?.release()
        screenTranslateController = null

        popupSessionJob?.cancel()
        popupSessionJob = null
        if (activePopupWindow?.isShowing == true) {
            activePopupWindow?.dismiss()
        }

        if (::floatingView.isInitialized && ::windowManager.isInitialized) {
            try {
                windowManager.removeView(floatingView)
            } catch (e: Exception) {
                Log.e("FloatingService", "Removing floating dot fail", e)
            }
        }
        isFloatingViewAdded = false

        sidebarView?.let {
            try {
                windowManager.removeView(it)
            } catch (e: Exception) {
                Log.e("FloatingService", "Removing sidebar handle fail", e)
            }
        }
        sidebarView = null
        sidebarPillView = null
        sidebarParams = null
        activeSidebarEdge = null
    }
}
