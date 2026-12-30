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
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Item 6: Floating App Usage History & Screen Time Tracker.
 * Powered by UsageStatsManager (guiding user to Usage Access Settings if not yet granted).
 * Shows every app used today/recently, exact launch timestamps, and total duration spent.
 */
object FloatingAppUsageWindow {

    data class AppUsageEntry(
        val packageName: String,
        val label: String,
        val icon: Drawable?,
        val totalTimeMs: Long,
        val lastLaunchMs: Long,
        val launchCount: Int
    )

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
            requiresTextInput = true
        ) { managed ->
            val d = context.resources.displayMetrics.density
            fun dp(v: Float) = (v * d).toInt()
            val themedCtx = ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault)
            val timeFmt = SimpleDateFormat("hh:mm a • dd MMM", Locale.getDefault())

            var entries = emptyList<AppUsageEntry>()
            var showTodayOnly = true

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#0F172A"))
                setPadding(dp(10f), dp(8f), dp(10f), dp(18f))
            }

            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6f) }
            }
            val tvTotalScreenTime = TextView(context).apply {
                text = "Screen Time: —"
                textSize = 12.5f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(accentColor)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnRange = TextView(context).apply {
                text = "Today ▾"
                textSize = 10.5f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(Color.BLACK)
                setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8f).toFloat()
                    setColor(accentColor)
                }
            }
            topRow.addView(tvTotalScreenTime)
            topRow.addView(btnRange)

            val etSearch = EditText(themedCtx).apply {
                hint = "Search app..."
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
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(35f)
                ).apply { bottomMargin = dp(6f) }
                setOnTouchListener { v, ev ->
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        manager.ensureInputFocusFlags(managed)
                        v.requestFocus()
                    }
                    false
                }
            }

            val listContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val listScroll = ScrollView(context).apply {
                isFillViewport = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
                addView(listContainer)
            }

            fun renderList() {
                listContainer.removeAllViews()
                val query = etSearch.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                val filtered = entries.filter {
                    query.isEmpty() ||
                        it.label.lowercase(Locale.ROOT).contains(query) ||
                        it.packageName.lowercase(Locale.ROOT).contains(query)
                }
                val totalMs = filtered.sumOf { it.totalTimeMs }
                tvTotalScreenTime.text = "Screen Time: ${formatDuration(totalMs)}"

                if (filtered.isEmpty()) {
                    listContainer.addView(TextView(context).apply {
                        text = "No app usage data found for this period."
                        textSize = 12f
                        setTextColor(Color.parseColor("#94A3B8"))
                        gravity = Gravity.CENTER
                        setPadding(dp(12f), dp(24f), dp(12f), dp(24f))
                    })
                    return
                }

                filtered.forEach { item ->
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(8f), dp(7f), dp(10f), dp(7f))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(8f).toFloat()
                            setColor(Color.parseColor("#1E293B"))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(5f) }
                    }
                    val iconView = ImageView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginEnd = dp(8f) }
                        if (item.icon != null) {
                            setImageDrawable(item.icon)
                        } else {
                            setImageResource(android.R.drawable.sym_def_app_icon)
                        }
                    }
                    val mid = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginEnd = dp(6f)
                        }
                    }
                    mid.addView(TextView(context).apply {
                        text = item.label
                        textSize = 12f
                        setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    val lastTimeStr = if (item.lastLaunchMs > 0) timeFmt.format(Date(item.lastLaunchMs)) else "—"
                    val launchInfo = if (item.launchCount > 0) " • ${item.launchCount}x" else ""
                    mid.addView(TextView(context).apply {
                        text = "Last: $lastTimeStr$launchInfo"
                        textSize = 9.5f
                        setTextColor(Color.parseColor("#94A3B8"))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    val tvDur = TextView(context).apply {
                        text = formatDuration(item.totalTimeMs)
                        textSize = 11.5f
                        setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                        setTextColor(accentColor)
                    }
                    row.addView(iconView)
                    row.addView(mid)
                    row.addView(tvDur)
                    listContainer.addView(row)
                }
            }

            fun loadUsage() {
                listContainer.removeAllViews()
                if (!hasUsageStatsPermission(context)) {
                    tvTotalScreenTime.text = "Usage Access Needed"
                    listContainer.addView(TextView(context).apply {
                        text = "Enable 'Usage Access' for Smart Shortcuts: All Features to view app launch times and screen time."
                        textSize = 12f
                        setTextColor(Color.parseColor("#CBD5E1"))
                        gravity = Gravity.CENTER
                        setPadding(dp(12f), dp(18f), dp(12f), dp(10f))
                    })
                    listContainer.addView(Button(context).apply {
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
                        ).apply { gravity = Gravity.CENTER_HORIZONTAL }
                        setOnClickListener {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                })
                            }
                        }
                    })
                    return
                }

                listContainer.addView(TextView(context).apply {
                    text = "Loading usage stats..."
                    textSize = 12f
                    setTextColor(Color.parseColor("#94A3B8"))
                    gravity = Gravity.CENTER
                    setPadding(dp(12f), dp(24f), dp(12f), dp(24f))
                })
                scope.launch {
                    val data = withContext(Dispatchers.IO) { queryUsageHistory(context, showTodayOnly) }
                    entries = data
                    renderList()
                }
            }

            btnRange.setOnClickListener {
                showTodayOnly = !showTodayOnly
                btnRange.text = if (showTodayOnly) "Today ▾" else "24h ▾"
                loadUsage()
            }
            etSearch.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { renderList() }
            })

            root.addView(topRow)
            root.addView(etSearch)
            root.addView(listScroll)
            loadUsage()
            root to {}
        }
    }

    private fun queryUsageHistory(context: Context, todayOnly: Boolean): List<AppUsageEntry> {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return emptyList()
        val pm = context.packageManager
        val endMs = System.currentTimeMillis()
        val startMs = if (todayOnly) {
            Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        } else {
            endMs - 24L * 60L * 60L * 1000L
        }

        val statsMap = usm.queryAndAggregateUsageStats(startMs, endMs)
        val launchTimes = HashMap<String, Long>()
        val launchCounts = HashMap<String, Int>()
        runCatching {
            val events = usm.queryEvents(startMs, endMs)
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                    @Suppress("DEPRECATION") (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND)
                ) {
                    val pkg = event.packageName ?: continue
                    val prev = launchTimes[pkg] ?: 0L
                    if (event.timeStamp > prev) launchTimes[pkg] = event.timeStamp
                    launchCounts[pkg] = (launchCounts[pkg] ?: 0) + 1
                }
            }
        }

        val result = ArrayList<AppUsageEntry>()
        statsMap.forEach { (pkg, stat) ->
            val fgMs = stat.totalTimeInForeground
            val lastMs = maxOf(launchTimes[pkg] ?: 0L, stat.lastTimeUsed)
            if (fgMs < 1000L && lastMs < startMs) return@forEach
            val label = runCatching {
                val ai = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(ai).toString()
            }.getOrDefault(pkg)
            val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
            result.add(
                AppUsageEntry(
                    packageName = pkg,
                    label = label,
                    icon = icon,
                    totalTimeMs = fgMs,
                    lastLaunchMs = lastMs,
                    launchCount = launchCounts[pkg] ?: 0
                )
            )
        }
        return result.sortedByDescending { it.totalTimeMs }
    }

    private fun formatDuration(ms: Long): String {
        val totalSecs = (ms / 1000L).coerceAtLeast(0L)
        val hrs = totalSecs / 3600L
        val mins = (totalSecs % 3600L) / 60L
        val secs = totalSecs % 60L
        return when {
            hrs > 0 -> "${hrs}h ${mins}m"
            mins > 0 -> "${mins}m ${secs}s"
            else -> "${secs}s"
        }
    }
}
