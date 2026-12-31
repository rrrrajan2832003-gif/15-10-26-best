package com.example

import android.Manifest
import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.provider.Telephony
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.abs

/**
 * 100% Real Floating Payment History Tracker (Zero Fake/Dummy Data):
 * - Full Telephony.Sms.Inbox scan (no 600-row cap) + real-time NotificationListenerService hook
 *   covering Navi, GPay, WhatsApp Pay, PhonePe, Paytm, BHIM, and all Bank/UPI alerts.
 * - Optional GPS/Geocoder place tagging for live payment alerts (graceful ACCESS_FINE_LOCATION request).
 * - Fast Date filters: Today, Yesterday, Last 7 Days, Last 28 Days, Last 90 Days, Custom Date Picker.
 * - Runs all IO & filtering off the main thread with debounced search for smooth first-tap response.
 */
object FloatingPaymentHistoryWindow {

    enum class TxType { CREDIT, DEBIT }

    private enum class DateRangeFilter(val label: String) {
        TODAY("Today"),
        YESTERDAY("Yesterday"),
        LAST_7("7 Days"),
        LAST_28("28 Days"),
        LAST_90("90 Days"),
        ALL_TIME("All"),
        CUSTOM("Custom Date")
    }

    data class PaymentTx(
        val id: Long,
        val sender: String,
        val merchant: String,
        val sourceTag: String,
        val type: TxType,
        val amount: Double,
        val timestampMs: Long,
        val snippet: String,
        val locationLabel: String? = null,
        val origin: String = "SMS"
    )

    private val AMOUNT_PATTERN = Pattern.compile(
        "(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)",
        Pattern.CASE_INSENSITIVE
    )
    private val DEBIT_KEYWORDS = listOf(
        "debited", "debit", "spent", "paid to", "sent rs", "sent inr", "sent ₹",
        "withdrawn", "purchase", "payment of", "deducted", "transferred to", "autopay",
        "you paid", "paid ₹", "paid rs", "paid inr"
    )
    private val CREDIT_KEYWORDS = listOf(
        "credited", "credit", "received", "deposited", "refund", "cashback",
        "paid you", "sent you", "salary", "reversed", "received ₹", "received rs", "received inr"
    )
    private val MERCHANT_PATTERNS = listOf(
        Pattern.compile("(?:to|at|towards|for|merchant)\\s+([A-Za-z0-9 &._-]{2,28})(?:\\s+on|\\s+ref|\\s+upi|\\s+via|\\.|,|$)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(?:from|by)\\s+([A-Za-z0-9 &._-]{2,28})(?:\\s+on|\\s+ref|\\s+upi|\\s+via|\\.|,|$)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("vpa\\s+([a-zA-Z0-9._-]+@[a-zA-Z]+)", Pattern.CASE_INSENSITIVE)
    )

    fun open(
        context: Context,
        manager: FloatingWindowManager,
        scope: CoroutineScope,
        accentColor: Int
    ): FloatingWindowManager.ManagedWindow? {
        return manager.openOrFocusWindow(
            windowId = "payment_history",
            title = context.getString(R.string.floating_window_title_payment_history),
            accentColor = accentColor,
            iconRes = android.R.drawable.ic_menu_recent_history,
            requiresTextInput = true
        ) { managed ->
            val d = context.resources.displayMetrics.density
            fun dp(v: Float) = (v * d).toInt()
            val themedCtx = ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault)
            val mainHandler = Handler(Looper.getMainLooper())
            val dateFmt = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
            val shortDateFmt = SimpleDateFormat("dd MMM", Locale.getDefault())
            val timeFmt = SimpleDateFormat("hh:mm a", Locale.getDefault())
            val rupeeFmt = NumberFormat.getNumberInstance(Locale("en", "IN")).apply {
                maximumFractionDigits = 2
                minimumFractionDigits = 0
            }

            var allTxs = emptyList<PaymentTx>()
            var activeSourceFilter = "ALL"
            var activeDateFilter = DateRangeFilter.LAST_28
            var customDayStartMs = 0L
            var customDayEndMs = 0L
            var searchDebounce: Runnable? = null

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#0F172A"))
                setPadding(dp(10f), dp(8f), dp(10f), dp(18f))
            }

            // Credit / Debit Summary Card + Refresh
            val summaryRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6f) }
            }
            fun makeSummaryBox(label: String, colorHex: String): Pair<LinearLayout, TextView> {
                val tvVal = TextView(context).apply {
                    text = "₹0"
                    textSize = 13f
                    setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    setTextColor(Color.parseColor(colorHex))
                }
                val box = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8f).toFloat()
                        setColor(Color.parseColor("#1E293B"))
                    }
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(context).apply {
                        text = label
                        textSize = 9.5f
                        setTextColor(Color.parseColor("#94A3B8"))
                    })
                    addView(tvVal)
                }
                return box to tvVal
            }
            val (creditBox, tvCreditTotal) = makeSummaryBox("Credit", "#34D399")
            (creditBox.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(5f)
            val (debitBox, tvDebitTotal) = makeSummaryBox("Debit", "#F87171")
            (debitBox.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(5f)
            val btnRefresh = TextView(context).apply {
                text = "↻"
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(Color.BLACK)
                contentDescription = "Refresh payment history"
                background = GradientDrawable().apply {
                    cornerRadius = dp(8f).toFloat()
                    setColor(accentColor)
                }
                layoutParams = LinearLayout.LayoutParams(dp(36f), dp(42f))
            }
            summaryRow.addView(creditBox)
            summaryRow.addView(debitBox)
            summaryRow.addView(btnRefresh)

            // Search box
            val etSearch = EditText(themedCtx).apply {
                hint = "Search Navi, GPay, WhatsApp, bank, place..."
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
                    dp(34f)
                ).apply { bottomMargin = dp(5f) }
                setOnTouchListener { v, ev ->
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                        manager.ensureInputFocusFlags(managed)
                        v.requestFocus()
                    }
                    false
                }
            }

            // Date Filter Chips Row
            val dateScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4f) }
            }
            val dateRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            dateScroll.addView(dateRow)

            // Source/Type Filter Chips Row
            val filterScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(5f) }
            }
            val filterRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            filterScroll.addView(filterRow)

            // Status / Permissions strip (compact, clickable first tap)
            val permBannerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(5f) }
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

            val dateChipViews = LinkedHashMap<DateRangeFilter, TextView>()
            val sourceChipViews = LinkedHashMap<String, TextView>()

            fun styleDateChips() {
                dateChipViews.forEach { (filter, tv) ->
                    val selected = filter == activeDateFilter
                    tv.setTextColor(if (selected) Color.BLACK else Color.parseColor("#E2E8F0"))
                    tv.text = if (filter == DateRangeFilter.CUSTOM && customDayStartMs > 0L) {
                        "📅 ${shortDateFmt.format(Date(customDayStartMs))}"
                    } else if (filter == DateRangeFilter.CUSTOM) {
                        "📅 Custom"
                    } else {
                        filter.label
                    }
                    tv.background = GradientDrawable().apply {
                        cornerRadius = dp(10f).toFloat()
                        setColor(if (selected) accentColor else Color.parseColor("#1E293B"))
                    }
                }
            }

            fun styleSourceChips() {
                sourceChipViews.forEach { (key, tv) ->
                    val selected = key == activeSourceFilter
                    tv.setTextColor(if (selected) Color.BLACK else Color.WHITE)
                    tv.background = GradientDrawable().apply {
                        cornerRadius = dp(10f).toFloat()
                        setColor(if (selected) Color.parseColor("#38BDF8") else Color.parseColor("#1E293B"))
                    }
                }
            }

            fun computeDateBounds(): Pair<Long, Long> {
                val cal = Calendar.getInstance()
                val nowMs = System.currentTimeMillis()
                cal.set(Calendar.HOUR_OF_DAY, 0)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                val todayStart = cal.timeInMillis
                return when (activeDateFilter) {
                    DateRangeFilter.TODAY -> todayStart to nowMs
                    DateRangeFilter.YESTERDAY -> (todayStart - 86_400_000L) to (todayStart - 1L)
                    DateRangeFilter.LAST_7 -> (todayStart - 6L * 86_400_000L) to nowMs
                    DateRangeFilter.LAST_28 -> (todayStart - 27L * 86_400_000L) to nowMs
                    DateRangeFilter.LAST_90 -> (todayStart - 89L * 86_400_000L) to nowMs
                    DateRangeFilter.ALL_TIME -> 0L to Long.MAX_VALUE
                    DateRangeFilter.CUSTOM -> {
                        if (customDayStartMs > 0L) customDayStartMs to customDayEndMs
                        else 0L to Long.MAX_VALUE
                    }
                }
            }

            fun renderFilteredRows(filtered: List<PaymentTx>, totalCredit: Double, totalDebit: Double) {
                tvCreditTotal.text = "₹${rupeeFmt.format(totalCredit)}"
                tvDebitTotal.text = "₹${rupeeFmt.format(totalDebit)}"
                listContainer.removeAllViews()

                if (filtered.isEmpty()) {
                    listContainer.addView(TextView(context).apply {
                        text = if (allTxs.isEmpty()) {
                            "No real transactions found yet.\nGrant SMS & Notification access above to capture Navi, GPay, WhatsApp & Bank payments."
                        } else {
                            "No transactions in this filter/date range."
                        }
                        textSize = 11.5f
                        setTextColor(Color.parseColor("#94A3B8"))
                        gravity = Gravity.CENTER
                        setPadding(dp(12f), dp(22f), dp(12f), dp(22f))
                    })
                    return
                }

                // Cap rendered views to 250 newest matching entries for silky-smooth scrolling
                val displaySlice = if (filtered.size > 250) filtered.subList(0, 250) else filtered
                displaySlice.forEach { tx ->
                    val isCredit = tx.type == TxType.CREDIT
                    val badgeColor = when (tx.sourceTag) {
                        "Navi" -> "#8B5CF6"
                        "GPay" -> "#3B82F6"
                        "WhatsApp Pay" -> "#22C55E"
                        "PhonePe" -> "#A855F7"
                        "Paytm" -> "#06B6D4"
                        "BHIM" -> "#F59E0B"
                        "Amazon Pay" -> "#F97316"
                        else -> "#475569"
                    }
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(8f).toFloat()
                            setColor(Color.parseColor("#1E293B"))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(4f) }
                    }
                    val left = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginEnd = dp(8f)
                        }
                    }
                    val titleRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    titleRow.addView(TextView(context).apply {
                        text = tx.sourceTag
                        textSize = 9f
                        setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        setPadding(dp(5f), dp(1f), dp(5f), dp(1f))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(4f).toFloat()
                            setColor(Color.parseColor(badgeColor))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = dp(6f) }
                    })
                    titleRow.addView(TextView(context).apply {
                        text = tx.merchant
                        textSize = 11.5f
                        setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    val date = Date(tx.timestampMs)
                    val placeSuffix = if (!tx.locationLabel.isNullOrBlank()) " • 📍 ${tx.locationLabel}" else ""
                    val tvMeta = TextView(context).apply {
                        text = "${dateFmt.format(date)} • ${timeFmt.format(date)}$placeSuffix"
                        textSize = 9.5f
                        setTextColor(Color.parseColor("#94A3B8"))
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    left.addView(titleRow)
                    left.addView(tvMeta)

                    val tvAmount = TextView(context).apply {
                        text = (if (isCredit) "+" else "-") + "₹${rupeeFmt.format(tx.amount)}"
                        textSize = 12.5f
                        setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                        setTextColor(Color.parseColor(if (isCredit) "#34D399" else "#F87171"))
                    }

                    row.addView(left)
                    row.addView(tvAmount)
                    listContainer.addView(row)
                }

                if (filtered.size > 250) {
                    listContainer.addView(TextView(context).apply {
                        text = "Showing newest 250 of ${filtered.size} transactions. Use search or date filters to narrow."
                        textSize = 10f
                        setTextColor(Color.parseColor("#64748B"))
                        gravity = Gravity.CENTER
                        setPadding(dp(8f), dp(8f), dp(8f), dp(12f))
                    })
                }
            }

            fun applyFiltersAsync() {
                val query = etSearch.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                val sourceSnap = activeSourceFilter
                val (startMs, endMs) = computeDateBounds()
                val snapshot = allTxs
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        val filtered = snapshot.filter { tx ->
                            val matchesDate = tx.timestampMs in startMs..endMs
                            if (!matchesDate) return@filter false
                            val matchesSource = when (sourceSnap) {
                                "CREDIT" -> tx.type == TxType.CREDIT
                                "DEBIT" -> tx.type == TxType.DEBIT
                                "NAVI" -> tx.sourceTag.equals("Navi", true)
                                "GPAY" -> tx.sourceTag.equals("GPay", true)
                                "WHATSAPP" -> tx.sourceTag.equals("WhatsApp Pay", true)
                                "PHONEPE" -> tx.sourceTag.equals("PhonePe", true)
                                "PAYTM" -> tx.sourceTag.equals("Paytm", true)
                                else -> true
                            }
                            if (!matchesSource) return@filter false
                            query.isEmpty() ||
                                tx.merchant.lowercase(Locale.ROOT).contains(query) ||
                                tx.sourceTag.lowercase(Locale.ROOT).contains(query) ||
                                tx.sender.lowercase(Locale.ROOT).contains(query) ||
                                tx.snippet.lowercase(Locale.ROOT).contains(query) ||
                                tx.locationLabel.orEmpty().lowercase(Locale.ROOT).contains(query)
                        }
                        val credit = filtered.filter { it.type == TxType.CREDIT }.sumOf { it.amount }
                        val debit = filtered.filter { it.type == TxType.DEBIT }.sumOf { it.amount }
                        Triple(filtered, credit, debit)
                    }
                    renderFilteredRows(result.first, result.second, result.third)
                }
            }

            fun makeMiniPermChip(label: String, bgHex: String, onClick: () -> Unit): TextView {
                return TextView(context).apply {
                    text = label
                    textSize = 10f
                    setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    setPadding(dp(8f), dp(5f), dp(8f), dp(5f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(6f).toFloat()
                        setColor(Color.parseColor(bgHex))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(5f) }
                    setOnClickListener { onClick() }
                }
            }

            lateinit var loadAllTransactions: () -> Unit

            fun refreshPermissionBanner() {
                permBannerRow.removeAllViews()
                val hasSms = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_SMS
                ) == PackageManager.PERMISSION_GRANTED
                val hasLoc = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                val hasNotif = PaymentNotificationListenerService.isNotificationAccessEnabled(context)

                if (!hasSms) {
                    permBannerRow.addView(makeMiniPermChip("Allow SMS", "#2563EB") {
                        MediaPermissionActivity.launchPermissionPrompt(
                            context,
                            arrayOf(Manifest.permission.READ_SMS)
                        ) { ok ->
                            refreshPermissionBanner()
                            if (ok) loadAllTransactions()
                        }
                    })
                }
                if (!hasNotif) {
                    permBannerRow.addView(makeMiniPermChip("Live Alerts", "#7C3AED") {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            })
                            Toast.makeText(context, "Enable SmartDot for real-time Navi/GPay/WhatsApp alerts", Toast.LENGTH_SHORT).show()
                        }
                    })
                }
                if (!hasLoc) {
                    permBannerRow.addView(makeMiniPermChip("📍 Location", "#0F766E") {
                        MediaPermissionActivity.launchPermissionPrompt(
                            context,
                            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                        ) {
                            refreshPermissionBanner()
                        }
                    })
                }
                permBannerRow.visibility = if (permBannerRow.childCount > 0) View.VISIBLE else View.GONE
            }

            loadAllTransactions = {
                listContainer.removeAllViews()
                listContainer.addView(TextView(context).apply {
                    text = "Scanning all SMS & live payment alerts..."
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#94A3B8"))
                    gravity = Gravity.CENTER
                    setPadding(dp(12f), dp(22f), dp(12f), dp(22f))
                })
                scope.launch {
                    val combined = withContext(Dispatchers.IO) {
                        val hasSms = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.READ_SMS
                        ) == PackageManager.PERMISSION_GRANTED
                        val smsTxs = if (hasSms) readAllPaymentSms(context) else emptyList()
                        val notifTxs = PaymentNotificationListenerService.loadStoredNotificationTransactions(context)
                        mergeAndDedupeTransactions(notifTxs, smsTxs)
                    }
                    allTxs = combined
                    refreshPermissionBanner()
                    applyFiltersAsync()
                }
            }

            fun openCustomDatePicker() {
                val cal = Calendar.getInstance()
                val dialog = DatePickerDialog(
                    themedCtx,
                    { _, year, month, dayOfMonth ->
                        val startCal = Calendar.getInstance().apply {
                            set(year, month, dayOfMonth, 0, 0, 0)
                            set(Calendar.MILLISECOND, 0)
                        }
                        val endCal = Calendar.getInstance().apply {
                            set(year, month, dayOfMonth, 23, 59, 59)
                            set(Calendar.MILLISECOND, 999)
                        }
                        customDayStartMs = startCal.timeInMillis
                        customDayEndMs = endCal.timeInMillis
                        activeDateFilter = DateRangeFilter.CUSTOM
                        styleDateChips()
                        applyFiltersAsync()
                    },
                    cal.get(Calendar.YEAR),
                    cal.get(Calendar.MONTH),
                    cal.get(Calendar.DAY_OF_MONTH)
                )
                if (context !is android.app.Activity) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
                    } else {
                        @Suppress("DEPRECATION")
                        dialog.window?.setType(WindowManager.LayoutParams.TYPE_PHONE)
                    }
                }
                runCatching { dialog.show() }
            }

            DateRangeFilter.values().forEach { filter ->
                val chip = TextView(context).apply {
                    text = if (filter == DateRangeFilter.CUSTOM) "📅 Custom" else filter.label
                    textSize = 10f
                    setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(4f) }
                    setOnClickListener {
                        if (filter == DateRangeFilter.CUSTOM) {
                            openCustomDatePicker()
                        } else {
                            activeDateFilter = filter
                            styleDateChips()
                            applyFiltersAsync()
                        }
                    }
                }
                dateChipViews[filter] = chip
                dateRow.addView(chip)
            }
            styleDateChips()

            listOf(
                "ALL" to "All",
                "CREDIT" to "Credit",
                "DEBIT" to "Debit",
                "NAVI" to "Navi",
                "GPAY" to "GPay",
                "WHATSAPP" to "WhatsApp",
                "PHONEPE" to "PhonePe",
                "PAYTM" to "Paytm"
            ).forEach { (key, label) ->
                val chip = TextView(context).apply {
                    text = label
                    textSize = 10f
                    setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    setPadding(dp(9f), dp(5f), dp(9f), dp(5f))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(4f) }
                    setOnClickListener {
                        activeSourceFilter = key
                        styleSourceChips()
                        applyFiltersAsync()
                    }
                }
                sourceChipViews[key] = chip
                filterRow.addView(chip)
            }
            styleSourceChips()

            btnRefresh.setOnClickListener {
                loadAllTransactions()
            }

            etSearch.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    searchDebounce?.let { mainHandler.removeCallbacks(it) }
                    val r = Runnable { applyFiltersAsync() }
                    searchDebounce = r
                    mainHandler.postDelayed(r, 180L)
                }
            })

            root.addView(summaryRow)
            root.addView(etSearch)
            root.addView(dateScroll)
            root.addView(filterScroll)
            root.addView(permBannerRow)
            root.addView(listScroll)
            refreshPermissionBanner()
            loadAllTransactions()
            root to {
                searchDebounce?.let { mainHandler.removeCallbacks(it) }
            }
        }
    }

    private fun mergeAndDedupeTransactions(
        notifTxs: List<PaymentTx>,
        smsTxs: List<PaymentTx>
    ): List<PaymentTx> {
        val merged = ArrayList<PaymentTx>(notifTxs.size + smsTxs.size)
        merged.addAll(notifTxs)
        for (sms in smsTxs) {
            val dupIdx = merged.indexOfFirst { existing ->
                existing.type == sms.type &&
                    abs(existing.amount - sms.amount) < 0.01 &&
                    abs(existing.timestampMs - sms.timestampMs) <= 180_000L
            }
            if (dupIdx < 0) {
                merged.add(sms)
            } else if (merged[dupIdx].locationLabel.isNullOrBlank() && !sms.locationLabel.isNullOrBlank()) {
                merged[dupIdx] = merged[dupIdx].copy(locationLabel = sms.locationLabel)
            }
        }
        return merged.sortedByDescending { it.timestampMs }
    }

    private fun readAllPaymentSms(context: Context): List<PaymentTx> {
        val out = ArrayList<PaymentTx>()
        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE
        )
        runCatching {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(Telephony.Sms._ID)
                val addrIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)
                // Full inbox scan (no small row limit)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idIdx)
                    val sender = cursor.getString(addrIdx).orEmpty()
                    val body = cursor.getString(bodyIdx).orEmpty()
                    val dateMs = cursor.getLong(dateIdx)
                    val tx = parseTransactionSms(id, sender, body, dateMs) ?: continue
                    out.add(tx)
                }
            }
        }
        return out
    }

    internal fun parseTransactionSms(id: Long, sender: String, body: String, dateMs: Long): PaymentTx? {
        if (body.isBlank()) return null
        val lower = body.lowercase(Locale.ROOT)
        val isCredit = CREDIT_KEYWORDS.any { lower.contains(it) }
        val isDebit = DEBIT_KEYWORDS.any { lower.contains(it) }
        if (!isCredit && !isDebit) return null
        if (lower.contains("otp") && !lower.contains("debited") && !lower.contains("credited")) return null

        val m = AMOUNT_PATTERN.matcher(body)
        if (!m.find()) return null
        val amount = m.group(1)?.replace(",", "")?.toDoubleOrNull() ?: return null
        if (amount <= 0.0) return null

        val type = when {
            isDebit && !isCredit -> TxType.DEBIT
            isCredit && !isDebit -> TxType.CREDIT
            lower.indexOf("debited") in 0..lower.indexOf("credited") -> TxType.DEBIT
            else -> TxType.CREDIT
        }

        val combined = "$sender $body".lowercase(Locale.ROOT)
        val sourceTag = when {
            combined.contains("navi") -> "Navi"
            combined.contains("gpay") || combined.contains("google pay") || combined.contains("okaxis") ||
                combined.contains("okhdfcbank") || combined.contains("okicici") || combined.contains("oksbi") -> "GPay"
            combined.contains("whatsapp") || combined.contains("wa pay") -> "WhatsApp Pay"
            combined.contains("phonepe") || combined.contains("ybl") -> "PhonePe"
            combined.contains("paytm") -> "Paytm"
            combined.contains("bhim") -> "BHIM"
            combined.contains("amazon pay") || combined.contains("apl") -> "Amazon Pay"
            else -> "Bank UPI"
        }

        var merchant = ""
        for (p in MERCHANT_PATTERNS) {
            val mm = p.matcher(body)
            if (mm.find()) {
                val cand = mm.group(1)?.trim().orEmpty()
                if (cand.length >= 2 && !cand.lowercase(Locale.ROOT).startsWith("your")) {
                    merchant = cand
                    break
                }
            }
        }
        if (merchant.isBlank()) {
            merchant = sender.ifBlank { sourceTag }
        }

        return PaymentTx(
            id = id,
            sender = sender,
            merchant = merchant,
            sourceTag = sourceTag,
            type = type,
            amount = amount,
            timestampMs = dateMs,
            snippet = body.replace('\n', ' ').trim(),
            origin = "SMS"
        )
    }
}
