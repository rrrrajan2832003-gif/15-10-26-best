package com.example

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 3-Day Reverse-Chronological App Usage & Unlock Timeline (Pre-loaded, lag-free RecyclerView):
 * - Excludes any app session lasting less than 10 seconds (durationMs < 10_000L).
 * - Merges consecutive sessions of the same app separated by <= 30 seconds.
 * - Formats timestamps strictly as hh:mm a (no :ss seconds).
 * - Displays newest sessions at the top, oldest at the bottom.
 */
object FloatingAppUsageWindow {

    private const val MIN_SESSION_DURATION_MS = 10_000L
    private const val MERGE_GAP_MS = 30_000L

    sealed class TimelineItem {
        data class AppSession(
            val packageName: String,
            val label: String,
            val icon: Drawable?,
            val startMs: Long,
            val endMs: Long,
            val durationMs: Long
        ) : TimelineItem()

        data class UnlockEvent(
            val timestampMs: Long,
            val isUnlocked: Boolean
        ) : TimelineItem()
    }

    data class DayTimelineData(
        val items: List<TimelineItem>,
        val totalScreenTimeMs: Long,
        val sessionCount: Int,
        val unlockCount: Int
    )

    @Volatile
    private var cachedDays: Map<Int, DayTimelineData> = emptyMap()

    @Volatile
    private var cachedAtMs: Long = 0L

    private val iconCache = java.util.concurrent.ConcurrentHashMap<String, Drawable>()
    private val labelCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun hasUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun preloadInBackground(context: Context, scope: CoroutineScope) {
        if (!hasUsageStatsPermission(context)) return
        scope.launch(Dispatchers.IO) {
            val map = HashMap<Int, DayTimelineData>(3)
            for (dayOffset in 0..2) {
                map[dayOffset] = buildTimelineForDay(context, dayOffset)
            }
            cachedDays = map
            cachedAtMs = System.currentTimeMillis()
        }
    }

    fun open(
        context: Context,
        manager: FloatingWindowManager,
        scope: CoroutineScope,
        accentColor: Int
    ): FloatingWindowManager.ManagedWindow? {
        return manager.openOrFocusWindow(
            windowId = "app_usage_history",
            title = context.getString(R.string.floating_window_title_app_usage),
            accentColor = accentColor,
            iconRes = android.R.drawable.ic_menu_recent_history,
            requiresTextInput = false
        ) { _ ->
            val d = context.resources.displayMetrics.density
            fun dp(v: Float) = (v * d).toInt()
            val timeFmt = SimpleDateFormat("hh:mm a", Locale.getDefault())

            var selectedDayOffset = 0 // 0 = Today, 1 = Yesterday, 2 = Day Before Yesterday

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#0F172A"))
                setPadding(dp(10f), dp(8f), dp(10f), dp(18f))
            }

            val tabsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6f) }
            }
            val tabViews = LinkedHashMap<Int, TextView>()
            fun styleTabs() {
                tabViews.forEach { (offset, tv) ->
                    val active = offset == selectedDayOffset
                    tv.setTextColor(if (active) Color.BLACK else Color.parseColor("#E2E8F0"))
                    tv.background = GradientDrawable().apply {
                        cornerRadius = dp(8f).toFloat()
                        setColor(if (active) accentColor else Color.parseColor("#1E293B"))
                    }
                }
            }

            val tvSummary = TextView(context).apply {
                text = "Screen Time: 0m • 0 sessions • 0 unlocks"
                textSize = 11.5f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(accentColor)
                setPadding(dp(2f), 0, dp(2f), dp(6f))
            }

            val permContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }

            val tvEmpty = TextView(context).apply {
                text = "No usage sessions (10s+) recorded for this day."
                textSize = 12f
                setTextColor(Color.parseColor("#94A3B8"))
                gravity = Gravity.CENTER
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }

            val adapter = UsageTimelineAdapter(timeFmt, d)
            val recyclerView = RecyclerView(context).apply {
                layoutManager = LinearLayoutManager(context)
                this.adapter = adapter
                itemAnimator = null
                setHasFixedSize(false)
                clipToPadding = false
                setPadding(0, 0, 0, dp(8f))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }

            fun renderPermissionPrompt() {
                tvSummary.text = "Usage Access Needed"
                recyclerView.visibility = View.GONE
                tvEmpty.visibility = View.GONE
                permContainer.visibility = View.VISIBLE
                permContainer.removeAllViews()
                permContainer.addView(TextView(context).apply {
                    text = "Enable 'Usage Access' for Smart Shortcuts: All Features to view your exact 3-day app & unlock timeline."
                    textSize = 12f
                    setTextColor(Color.parseColor("#CBD5E1"))
                    gravity = Gravity.CENTER
                    setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
                })
                permContainer.addView(Button(context).apply {
                    text = "Open Usage Access Settings"
                    textSize = 12f
                    isAllCaps = false
                    setTextColor(Color.BLACK)
                    backgroundTintList = null
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8f).toFloat()
                        setColor(accentColor)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        dp(40f)
                    )
                    setOnClickListener {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            })
                        }
                    }
                })
            }

            fun renderDayData(data: DayTimelineData) {
                permContainer.visibility = View.GONE
                tvSummary.text = "Screen Time: ${formatDuration(data.totalScreenTimeMs)} • ${data.sessionCount} sessions • ${data.unlockCount} unlocks"
                if (data.items.isEmpty()) {
                    recyclerView.visibility = View.GONE
                    tvEmpty.visibility = View.VISIBLE
                } else {
                    tvEmpty.visibility = View.GONE
                    recyclerView.visibility = View.VISIBLE
                    adapter.submitList(data.items)
                }
            }

            fun showSelectedDayInstantThenRefresh() {
                if (!hasUsageStatsPermission(context)) {
                    renderPermissionPrompt()
                    return
                }
                val daySnap = selectedDayOffset
                cachedDays[daySnap]?.let { cached ->
                    renderDayData(cached)
                }
                scope.launch {
                    val fresh = withContext(Dispatchers.IO) {
                        buildTimelineForDay(context, daySnap)
                    }
                    val updated = cachedDays.toMutableMap()
                    updated[daySnap] = fresh
                    cachedDays = updated
                    cachedAtMs = System.currentTimeMillis()
                    if (selectedDayOffset == daySnap) {
                        renderDayData(fresh)
                    }
                }
            }

            listOf(
                0 to "Today",
                1 to "Yesterday",
                2 to "Day Before"
            ).forEach { (offset, label) ->
                val tab = TextView(context).apply {
                    text = label
                    textSize = 10.5f
                    gravity = Gravity.CENTER
                    setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    setPadding(dp(6f), dp(7f), dp(6f), dp(7f))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (offset < 2) marginEnd = dp(4f)
                    }
                    setOnClickListener {
                        selectedDayOffset = offset
                        styleTabs()
                        showSelectedDayInstantThenRefresh()
                    }
                }
                tabViews[offset] = tab
                tabsRow.addView(tab)
            }
            styleTabs()

            root.addView(tabsRow)
            root.addView(tvSummary)
            root.addView(permContainer)
            root.addView(tvEmpty)
            root.addView(recyclerView)
            showSelectedDayInstantThenRefresh()
            root to {}
        }
    }

    private class UsageTimelineAdapter(
        private val timeFmt: SimpleDateFormat,
        private val density: Float
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private var items: List<TimelineItem> = emptyList()

        fun submitList(next: List<TimelineItem>) {
            items = next
            notifyDataSetChanged()
        }

        private fun dp(v: Float) = (v * density).toInt()

        override fun getItemCount(): Int = items.size

        override fun getItemViewType(position: Int): Int = when (items[position]) {
            is TimelineItem.AppSession -> 1
            is TimelineItem.UnlockEvent -> 2
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val ctx = parent.context
            return if (viewType == 2) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(7f).toFloat()
                        setColor(Color.parseColor("#172554"))
                    }
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(4f) }
                }
                val tv = TextView(ctx).apply {
                    textSize = 10.5f
                    setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    setTextColor(Color.parseColor("#93C5FD"))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                row.addView(tv)
                UnlockHolder(row, tv)
            } else {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8f), dp(6f), dp(10f), dp(6f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8f).toFloat()
                        setColor(Color.parseColor("#1E293B"))
                    }
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(4f) }
                }
                val icon = ImageView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(26f), dp(26f)).apply {
                        marginEnd = dp(8f)
                    }
                }
                val tv = TextView(ctx).apply {
                    textSize = 11f
                    setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                row.addView(icon)
                row.addView(tv)
                SessionHolder(row, icon, tv)
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = items[position]) {
                is TimelineItem.UnlockEvent -> {
                    (holder as UnlockHolder).tv.text = "${timeFmt.format(Date(item.timestampMs))} • 🔓 Phone Unlocked"
                }
                is TimelineItem.AppSession -> {
                    val h = holder as SessionHolder
                    if (item.icon != null) h.icon.setImageDrawable(item.icon)
                    else h.icon.setImageResource(android.R.drawable.sym_def_app_icon)
                    val rangeText = "${timeFmt.format(Date(item.startMs))} - ${timeFmt.format(Date(item.endMs))} (${formatDuration(item.durationMs)})"
                    h.tv.text = "$rangeText • ${item.label}"
                }
            }
        }

        class SessionHolder(view: View, val icon: ImageView, val tv: TextView) : RecyclerView.ViewHolder(view)
        class UnlockHolder(view: View, val tv: TextView) : RecyclerView.ViewHolder(view)
    }

    private fun buildTimelineForDay(context: Context, dayOffset: Int): DayTimelineData {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return DayTimelineData(emptyList(), 0L, 0, 0)
        val pm = context.packageManager

        val cal = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, -dayOffset)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startMs = cal.timeInMillis
        val endMs = if (dayOffset == 0) {
            System.currentTimeMillis()
        } else {
            cal.apply {
                set(Calendar.HOUR_OF_DAY, 23)
                set(Calendar.MINUTE, 59)
                set(Calendar.SECOND, 59)
                set(Calendar.MILLISECOND, 999)
            }.timeInMillis
        }

        val rawSessions = ArrayList<TimelineItem.AppSession>()
        val unlockEvents = ArrayList<TimelineItem.UnlockEvent>()

        var activePkg: String? = null
        var activeStartMs = 0L

        fun closeActiveSession(closeAtMs: Long) {
            val pkg = activePkg ?: return
            val dur = (closeAtMs - activeStartMs).coerceAtLeast(0L)
            activePkg = null
            if (dur <= 0L || activeStartMs < startMs) return
            val label = labelCache.getOrPut(pkg) {
                runCatching {
                    val ai = pm.getApplicationInfo(pkg, 0)
                    pm.getApplicationLabel(ai).toString()
                }.getOrDefault(pkg)
            }
            val icon = iconCache[pkg] ?: runCatching {
                pm.getApplicationIcon(pkg).also { iconCache[pkg] = it }
            }.getOrNull()
            rawSessions.add(
                TimelineItem.AppSession(
                    packageName = pkg,
                    label = label,
                    icon = icon,
                    startMs = activeStartMs,
                    endMs = closeAtMs,
                    durationMs = dur
                )
            )
        }

        runCatching {
            val events = usm.queryEvents(startMs, endMs)
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val ts = event.timeStamp
                when (event.eventType) {
                    UsageEvents.Event.KEYGUARD_HIDDEN -> {
                        unlockEvents.add(TimelineItem.UnlockEvent(ts, isUnlocked = true))
                    }
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE,
                    UsageEvents.Event.KEYGUARD_SHOWN -> {
                        closeActiveSession(ts)
                    }
                    UsageEvents.Event.ACTIVITY_RESUMED -> {
                        val pkg = event.packageName ?: continue
                        if (activePkg != pkg) {
                            closeActiveSession(ts)
                            activePkg = pkg
                            activeStartMs = ts
                        }
                    }
                    @Suppress("DEPRECATION")
                    UsageEvents.Event.MOVE_TO_FOREGROUND -> {
                        val pkg = event.packageName ?: continue
                        if (activePkg != pkg) {
                            closeActiveSession(ts)
                            activePkg = pkg
                            activeStartMs = ts
                        }
                    }
                    UsageEvents.Event.ACTIVITY_PAUSED -> {
                        val pkg = event.packageName ?: continue
                        if (activePkg == pkg) {
                            closeActiveSession(ts)
                        }
                    }
                    @Suppress("DEPRECATION")
                    UsageEvents.Event.MOVE_TO_BACKGROUND -> {
                        val pkg = event.packageName ?: continue
                        if (activePkg == pkg) {
                            closeActiveSession(ts)
                        }
                    }
                }
            }
            if (activePkg != null) {
                closeActiveSession(endMs)
            }
        }

        // 1. Merge consecutive same-app sessions separated by <= 30 seconds
        val mergedSessions = ArrayList<TimelineItem.AppSession>(rawSessions.size)
        for (sess in rawSessions) {
            val prev = mergedSessions.lastOrNull()
            if (prev != null &&
                prev.packageName == sess.packageName &&
                (sess.startMs - prev.endMs) in 0L..MERGE_GAP_MS
            ) {
                mergedSessions[mergedSessions.lastIndex] = prev.copy(
                    endMs = maxOf(prev.endMs, sess.endMs),
                    durationMs = prev.durationMs + sess.durationMs
                )
            } else {
                mergedSessions.add(sess)
            }
        }

        // 2. Strictly hide/exclude any session lasting less than 10 seconds
        val validSessions = mergedSessions.filter { it.durationMs >= MIN_SESSION_DURATION_MS }
        val totalScreenTimeMs = validSessions.sumOf { it.durationMs }

        // 3. Combine sessions + unlocks and sort NEWEST FIRST (reverse chronological)
        val combined = ArrayList<TimelineItem>(validSessions.size + unlockEvents.size)
        combined.addAll(validSessions)
        combined.addAll(unlockEvents)
        combined.sortByDescending {
            when (it) {
                is TimelineItem.AppSession -> it.startMs
                is TimelineItem.UnlockEvent -> it.timestampMs
            }
        }

        return DayTimelineData(
            items = combined,
            totalScreenTimeMs = totalScreenTimeMs,
            sessionCount = validSessions.size,
            unlockCount = unlockEvents.size
        )
    }

    private fun formatDuration(ms: Long): String {
        val totalSecs = (ms / 1000L).coerceAtLeast(0L)
        val hrs = totalSecs / 3600L
        val mins = (totalSecs % 3600L) / 60L
        val secs = totalSecs % 60L
        return when {
            hrs > 0 && mins > 0 -> "${hrs}h ${mins}m"
            hrs > 0 -> "${hrs}h"
            mins > 0 -> "${mins}m"
            else -> "${secs}s"
        }
    }
}
