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
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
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
 * - Scans ALL Telephony.Sms.Inbox messages matching Indian Bank / UPI debit-credit alerts
 *   (debited, credited, paid, received, UPI, Rs, INR, ₹, A/c) without dropping bank sender IDs.
 * - Selects BOTH 'All' date tab and 'All' source tab by default so every transaction shows immediately.
 * - Merges live NotificationListenerService alerts from Navi, GPay, WhatsApp Pay, PhonePe, Paytm,
 *   BHIM, and bank apps so filter tabs show complete real transaction histories.
 * - Renders inside a recycled RecyclerView for lag-free scrolling with no row truncation.
 */
object FloatingPaymentHistoryWindow {

    enum class TxType { CREDIT, DEBIT }

    private enum class DateRangeFilter(val label: String) {
        ALL_TIME("All"),
        TODAY("Today"),
        YESTERDAY("Yesterday"),
        LAST_7("7 Days"),
        LAST_28("28 Days"),
        LAST_90("90 Days"),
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

    private val AMOUNT_PATTERNS = listOf(
        Pattern.compile("(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("([0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s*(?:rs\\.?|inr|₹)\\b", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(?:amt|amount|debited(?:\\s+by|\\s+for)?|credited(?:\\s+by|\\s+with)?|paid|received|sent)\\s*[:\\-]?\\s*(?:rs\\.?|inr|₹)?\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)", Pattern.CASE_INSENSITIVE)
    )
    private val DEBIT_REGEX = Pattern.compile(
        "\\b(debited|debit|dr\\.?|spent|paid|sent|withdrawn|purchase|deducted|transferred|autopay|payment)\\b",
        Pattern.CASE_INSENSITIVE
    )
    private val CREDIT_REGEX = Pattern.compile(
        "\\b(credited|credit|cr\\.?|received|recd|recvd|deposited|refund|cashback|salary|reversed)\\b",
        Pattern.CASE_INSENSITIVE
    )
    private val CURRENCY_OR_TX_REGEX = Pattern.compile(
        "(?:rs\\.?|inr|₹|\\bupi\\b|\\ba/c\\b|\\bacct\\b|\\baccount\\b|\\bimps\\b|\\bneft\\b|\\brtgs\\b)",
        Pattern.CASE_INSENSITIVE
    )
    private val MERCHANT_PATTERNS = listOf(
        Pattern.compile("(?:to|at|towards|for|merchant|info:)\\s+([A-Za-z0-9 &._@/-]{2,30})(?:\\s+on|\\s+ref|\\s+upi|\\s+via|\\s+avl|\\.|,|$)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(?:from|by)\\s+([A-Za-z0-9 &._@/-]{2,30})(?:\\s+on|\\s+ref|\\s+upi|\\s+via|\\s+avl|\\.|,|$)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("([a-zA-Z0-9._-]+@[a-zA-Z]{2,})", Pattern.CASE_INSENSITIVE)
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
            var activeDateFilter = DateRangeFilter.ALL_TIME
            var customDayStartMs = 0L
            var customDayEndMs = 0L
            var searchDebounce: Runnable? = null

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#0F172A"))
                setPadding(dp(10f), dp(8f), dp(10f), dp(18f))
            }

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

            val dateScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4f) }
            }
            val dateRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            dateScroll.addView(dateRow)

            val filterScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(5f) }
            }
            val filterRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            filterScroll.addView(filterRow)

            val permBannerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(5f) }
            }

            val tvEmpty = TextView(context).apply {
                text = "Scanning all SMS & live payment alerts..."
                textSize = 11.5f
                setTextColor(Color.parseColor("#94A3B8"))
                gravity = Gravity.CENTER
                setPadding(dp(12f), dp(22f), dp(12f), dp(22f))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }

            val adapter = PaymentTxAdapter(dateFmt, timeFmt, rupeeFmt, d)
            val recyclerView = RecyclerView(context).apply {
                layoutManager = LinearLayoutManager(context)
                this.adapter = adapter
                itemAnimator = null
                setHasFixedSize(false)
                clipToPadding = false
                setPadding(0, 0, 0, dp(8f))
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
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
                    DateRangeFilter.ALL_TIME -> 0L to Long.MAX_VALUE
                    DateRangeFilter.TODAY -> todayStart to nowMs
                    DateRangeFilter.YESTERDAY -> (todayStart - 86_400_000L) to (todayStart - 1L)
                    DateRangeFilter.LAST_7 -> (todayStart - 6L * 86_400_000L) to nowMs
                    DateRangeFilter.LAST_28 -> (todayStart - 27L * 86_400_000L) to nowMs
                    DateRangeFilter.LAST_90 -> (todayStart - 89L * 86_400_000L) to nowMs
                    DateRangeFilter.CUSTOM -> {
                        if (customDayStartMs > 0L) customDayStartMs to customDayEndMs
                        else 0L to Long.MAX_VALUE
                    }
                }
            }

            fun renderFilteredRows(filtered: List<PaymentTx>, totalCredit: Double, totalDebit: Double) {
                tvCreditTotal.text = "₹${rupeeFmt.format(totalCredit)}"
                tvDebitTotal.text = "₹${rupeeFmt.format(totalDebit)}"
                if (filtered.isEmpty()) {
                    recyclerView.visibility = View.GONE
                    tvEmpty.visibility = View.VISIBLE
                    tvEmpty.text = if (allTxs.isEmpty()) {
                        "No real transactions found yet.\nGrant SMS & Live Alerts above to capture all Bank, Navi, GPay & WhatsApp payments."
                    } else {
                        "No transactions in this filter/date range."
                    }
                } else {
                    tvEmpty.visibility = View.GONE
                    recyclerView.visibility = View.VISIBLE
                    adapter.submitList(filtered)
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
                            if (tx.timestampMs !in startMs..endMs) return@filter false
                            val matchesSource = when (sourceSnap) {
                                "CREDIT" -> tx.type == TxType.CREDIT
                                "DEBIT" -> tx.type == TxType.DEBIT
                                "NAVI" -> tx.sourceTag.equals("Navi", true) ||
                                    tx.snippet.contains("navi", ignoreCase = true)
                                "GPAY" -> tx.sourceTag.equals("GPay", true) ||
                                    tx.snippet.contains("gpay", ignoreCase = true) ||
                                    tx.snippet.contains("google pay", ignoreCase = true)
                                "WHATSAPP" -> tx.sourceTag.equals("WhatsApp Pay", true) ||
                                    tx.snippet.contains("whatsapp", ignoreCase = true)
                                "PHONEPE" -> tx.sourceTag.equals("PhonePe", true) ||
                                    tx.snippet.contains("phonepe", ignoreCase = true)
                                "PAYTM" -> tx.sourceTag.equals("Paytm", true) ||
                                    tx.snippet.contains("paytm", ignoreCase = true)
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
                recyclerView.visibility = View.GONE
                tvEmpty.visibility = View.VISIBLE
                tvEmpty.text = "Scanning all SMS & live payment alerts..."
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
            root.addView(tvEmpty)
            root.addView(recyclerView)
            refreshPermissionBanner()
            loadAllTransactions()
            root to {
                searchDebounce?.let { mainHandler.removeCallbacks(it) }
            }
        }
    }

    private class PaymentTxAdapter(
        private val dateFmt: SimpleDateFormat,
        private val timeFmt: SimpleDateFormat,
        private val rupeeFmt: NumberFormat,
        private val density: Float
    ) : RecyclerView.Adapter<PaymentTxAdapter.TxHolder>() {

        private var items: List<PaymentTx> = emptyList()

        fun submitList(next: List<PaymentTx>) {
            items = next
            notifyDataSetChanged()
        }

        private fun dp(v: Float) = (v * density).toInt()

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TxHolder {
            val ctx = parent.context
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8f).toFloat()
                    setColor(Color.parseColor("#1E293B"))
                }
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4f) }
            }
            val left = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8f)
                }
            }
            val titleRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tvBadge = TextView(ctx).apply {
                textSize = 9f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                setPadding(dp(5f), dp(1f), dp(5f), dp(1f))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6f) }
            }
            val tvMerchant = TextView(ctx).apply {
                textSize = 11.5f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            titleRow.addView(tvBadge)
            titleRow.addView(tvMerchant)

            val tvMeta = TextView(ctx).apply {
                textSize = 9.5f
                setTextColor(Color.parseColor("#94A3B8"))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            left.addView(titleRow)
            left.addView(tvMeta)

            val tvAmount = TextView(ctx).apply {
                textSize = 12.5f
                setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            }

            row.addView(left)
            row.addView(tvAmount)
            return TxHolder(row, tvBadge, tvMerchant, tvMeta, tvAmount)
        }

        override fun onBindViewHolder(holder: TxHolder, position: Int) {
            val tx = items[position]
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
            holder.tvBadge.text = tx.sourceTag
            holder.tvBadge.background = GradientDrawable().apply {
                cornerRadius = dp(4f).toFloat()
                setColor(Color.parseColor(badgeColor))
            }
            holder.tvMerchant.text = tx.merchant
            val date = Date(tx.timestampMs)
            val placeSuffix = if (!tx.locationLabel.isNullOrBlank()) " • 📍 ${tx.locationLabel}" else ""
            holder.tvMeta.text = "${dateFmt.format(date)} • ${timeFmt.format(date)}$placeSuffix"
            holder.tvAmount.text = (if (isCredit) "+" else "-") + "₹${rupeeFmt.format(tx.amount)}"
            holder.tvAmount.setTextColor(Color.parseColor(if (isCredit) "#34D399" else "#F87171"))
        }

        class TxHolder(
            view: View,
            val tvBadge: TextView,
            val tvMerchant: TextView,
            val tvMeta: TextView,
            val tvAmount: TextView
        ) : RecyclerView.ViewHolder(view)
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
            } else {
                val cur = merged[dupIdx]
                merged[dupIdx] = cur.copy(
                    locationLabel = cur.locationLabel ?: sms.locationLabel,
                    snippet = if (cur.snippet.length >= sms.snippet.length) cur.snippet else sms.snippet
                )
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
        val hasTxKeyword = CURRENCY_OR_TX_REGEX.matcher(body).find()
        val debitMatcher = DEBIT_REGEX.matcher(body)
        val isDebit = debitMatcher.find()
        val creditMatcher = CREDIT_REGEX.matcher(body)
        val isCredit = creditMatcher.find()

        // Skip pure OTP/verification messages that aren't actual debit/credit alerts
        if ((lower.contains("otp") || lower.contains("one time password") || lower.contains("verification code")) &&
            !lower.contains("debited") && !lower.contains("credited") && !lower.contains("paid") && !lower.contains("received")
        ) {
            return null
        }

        if (!isDebit && !isCredit) return null
        if (!hasTxKeyword && !lower.contains("debited") && !lower.contains("credited")) return null

        var amount = 0.0
        for (p in AMOUNT_PATTERNS) {
            val m = p.matcher(body)
            if (m.find()) {
                val parsed = m.group(1)?.replace(",", "")?.toDoubleOrNull()
                if (parsed != null && parsed > 0.0) {
                    amount = parsed
                    break
                }
            }
        }
        if (amount <= 0.0) return null

        val type = when {
            isDebit && !isCredit -> TxType.DEBIT
            isCredit && !isDebit -> TxType.CREDIT
            lower.indexOf("debited").let { it >= 0 && (lower.indexOf("credited") < 0 || it < lower.indexOf("credited")) } -> TxType.DEBIT
            lower.indexOf("paid").let { it >= 0 && (lower.indexOf("received") < 0 || it < lower.indexOf("received")) } -> TxType.DEBIT
            else -> TxType.CREDIT
        }

        val combined = "$sender $body".lowercase(Locale.ROOT)
        val sourceTag = when {
            combined.contains("navi") || combined.contains("@naviaxis") -> "Navi"
            combined.contains("gpay") || combined.contains("google pay") || combined.contains("googlepay") ||
                combined.contains("@okaxis") || combined.contains("@okhdfcbank") ||
                combined.contains("@okicici") || combined.contains("@oksbi") -> "GPay"
            combined.contains("whatsapp") || combined.contains("wa pay") ||
                combined.contains("@waaxis") || combined.contains("@wahdfcbank") ||
                combined.contains("@waicici") || combined.contains("@wasbi") -> "WhatsApp Pay"
            combined.contains("phonepe") || combined.contains("@ybl") ||
                combined.contains("@ibl") || combined.contains("@axl") -> "PhonePe"
            combined.contains("paytm") || combined.contains("@ptsbi") ||
                combined.contains("@pthdfc") || combined.contains("@ptaxis") || combined.contains("@ptyes") -> "Paytm"
            combined.contains("bhim") || combined.contains("@upi") -> "BHIM"
            combined.contains("amazon pay") || combined.contains("@apl") ||
                combined.contains("@yapl") || combined.contains("@rapl") -> "Amazon Pay"
            else -> resolveBankLabel(sender) ?: "Bank UPI"
        }

        var merchant = ""
        for (p in MERCHANT_PATTERNS) {
            val mm = p.matcher(body)
            if (mm.find()) {
                val cand = mm.group(1)?.trim().orEmpty()
                val cl = cand.lowercase(Locale.ROOT)
                if (cand.length >= 2 && !cl.startsWith("your") && !cl.startsWith("a/c") && !cl.startsWith("rs")) {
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

    private fun resolveBankLabel(sender: String): String? {
        val s = sender.uppercase(Locale.ROOT)
        return when {
            s.contains("INDBNK") || s.contains("INDIAN") -> "Indian Bank"
            s.contains("SBI") -> "SBI"
            s.contains("HDFC") -> "HDFC"
            s.contains("ICICI") -> "ICICI"
            s.contains("AXIS") -> "Axis"
            s.contains("KOTAK") -> "Kotak"
            s.contains("PNB") -> "PNB"
            s.contains("BOB") || s.contains("BARODA") -> "BoB"
            s.contains("CANBNK") || s.contains("CANARA") -> "Canara"
            s.contains("UNION") || s.contains("UBOI") -> "Union Bank"
            s.contains("IDFC") -> "IDFC"
            s.contains("INDUS") -> "IndusInd"
            s.contains("YES") -> "Yes Bank"
            s.contains("FED") -> "Federal"
            s.contains("IPPB") -> "IPPB"
            else -> null
        }
    }
}
