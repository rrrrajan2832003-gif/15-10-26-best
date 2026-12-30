package com.example

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.provider.Telephony
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.regex.Pattern

/**
 * Item 5: Floating Payment History Tracker.
 * Gracefully requests READ_SMS when opened, parses device transaction SMS messages from
 * Telephony.Sms.Inbox, highlights Navi, Google Pay (GPay), WhatsApp Pay, and Bank UPI alerts
 * with exact amount, date, time, merchant/sender, and total credit/debit summary.
 */
object FloatingPaymentHistoryWindow {

    enum class TxType { CREDIT, DEBIT }

    data class PaymentTx(
        val id: Long,
        val sender: String,
        val merchant: String,
        val sourceTag: String,
        val type: TxType,
        val amount: Double,
        val timestampMs: Long,
        val snippet: String
    )

    private val AMOUNT_PATTERN = Pattern.compile(
        "(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)",
        Pattern.CASE_INSENSITIVE
    )
    private val DEBIT_KEYWORDS = listOf(
        "debited", "debit", "spent", "paid to", "sent rs", "sent inr", "sent ₹",
        "withdrawn", "purchase", "payment of", "deducted", "transferred to", "autopay"
    )
    private val CREDIT_KEYWORDS = listOf(
        "credited", "credit", "received", "deposited", "refund", "cashback",
        "paid you", "sent you", "salary", "reversed"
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
            val dateFmt = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
            val timeFmt = SimpleDateFormat("hh:mm a", Locale.getDefault())
            val rupeeFmt = NumberFormat.getNumberInstance(Locale("en", "IN")).apply {
                maximumFractionDigits = 2
                minimumFractionDigits = 0
            }

            var allTxs = emptyList<PaymentTx>()
            var activeFilter = "ALL"

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#0F172A"))
                setPadding(dp(10f), dp(8f), dp(10f), dp(18f))
            }

            // Credit / Debit Summary Card
            val summaryRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6f) }
            }
            fun makeSummaryBox(label: String, colorHex: String): Pair<LinearLayout, TextView> {
                val tvVal = TextView(context).apply {
                    text = "₹0"
                    textSize = 13.5f
                    setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    setTextColor(Color.parseColor(colorHex))
                }
                val box = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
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
            val (creditBox, tvCreditTotal) = makeSummaryBox("Total Credit", "#34D399")
            (creditBox.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(6f)
            val (debitBox, tvDebitTotal) = makeSummaryBox("Total Debit", "#F87171")
            summaryRow.addView(creditBox)
            summaryRow.addView(debitBox)

            // Search box
            val etSearch = EditText(themedCtx).apply {
                hint = "Search Navi, GPay, WhatsApp, merchant..."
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

            // Filter Chips Row
            val filterScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6f) }
            }
            val filterRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            filterScroll.addView(filterRow)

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

            val chipViews = LinkedHashMap<String, TextView>()
            fun styleChips() {
                chipViews.forEach { (key, tv) ->
                    val selected = key == activeFilter
                    tv.setTextColor(if (selected) Color.BLACK else Color.WHITE)
                    tv.background = GradientDrawable().apply {
                        cornerRadius = dp(12f).toFloat()
                        setColor(if (selected) accentColor else Color.parseColor("#1E293B"))
                    }
                }
            }

            fun renderList() {
                listContainer.removeAllViews()
                val query = etSearch.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                val filtered = allTxs.filter { tx ->
                    val matchesFilter = when (activeFilter) {
                        "CREDIT" -> tx.type == TxType.CREDIT
                        "DEBIT" -> tx.type == TxType.DEBIT
                        "NAVI" -> tx.sourceTag.equals("Navi", true)
                        "GPAY" -> tx.sourceTag.equals("GPay", true)
                        "WHATSAPP" -> tx.sourceTag.equals("WhatsApp Pay", true)
                        else -> true
                    }
                    val matchesQuery = query.isEmpty() ||
                        tx.merchant.lowercase(Locale.ROOT).contains(query) ||
                        tx.sourceTag.lowercase(Locale.ROOT).contains(query) ||
                        tx.sender.lowercase(Locale.ROOT).contains(query) ||
                        tx.snippet.lowercase(Locale.ROOT).contains(query)
                    matchesFilter && matchesQuery
                }

                val totalCredit = filtered.filter { it.type == TxType.CREDIT }.sumOf { it.amount }
                val totalDebit = filtered.filter { it.type == TxType.DEBIT }.sumOf { it.amount }
                tvCreditTotal.text = "₹${rupeeFmt.format(totalCredit)}"
                tvDebitTotal.text = "₹${rupeeFmt.format(totalDebit)}"

                if (filtered.isEmpty()) {
                    listContainer.addView(TextView(context).apply {
                        text = if (allTxs.isEmpty()) "No transaction SMS found." else "No matching transactions."
                        textSize = 12f
                        setTextColor(Color.parseColor("#94A3B8"))
                        gravity = Gravity.CENTER
                        setPadding(dp(12f), dp(24f), dp(12f), dp(24f))
                    })
                    return
                }

                filtered.forEach { tx ->
                    val isCredit = tx.type == TxType.CREDIT
                    val badgeColor = when (tx.sourceTag) {
                        "Navi" -> "#8B5CF6"
                        "GPay" -> "#3B82F6"
                        "WhatsApp Pay" -> "#22C55E"
                        "PhonePe" -> "#A855F7"
                        "Paytm" -> "#06B6D4"
                        else -> "#64748B"
                    }
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
                        background = GradientDrawable().apply {
                            cornerRadius = dp(8f).toFloat()
                            setColor(Color.parseColor("#1E293B"))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(5f) }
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
                        textSize = 12f
                        setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    val date = Date(tx.timestampMs)
                    val tvMeta = TextView(context).apply {
                        text = "${dateFmt.format(date)} • ${timeFmt.format(date)}"
                        textSize = 10f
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
            }

            listOf(
                "ALL" to "All",
                "CREDIT" to "Credit",
                "DEBIT" to "Debit",
                "NAVI" to "Navi",
                "GPAY" to "GPay",
                "WHATSAPP" to "WhatsApp"
            ).forEach { (key, label) ->
                val chip = TextView(context).apply {
                    text = label
                    textSize = 10.5f
                    setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                    setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(5f) }
                    setOnClickListener {
                        activeFilter = key
                        styleChips()
                        renderList()
                    }
                }
                chipViews[key] = chip
                filterRow.addView(chip)
            }
            styleChips()

            etSearch.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) { renderList() }
            })

            fun loadTransactions() {
                listContainer.removeAllViews()
                listContainer.addView(TextView(context).apply {
                    text = "Scanning SMS transactions..."
                    textSize = 12f
                    setTextColor(Color.parseColor("#94A3B8"))
                    gravity = Gravity.CENTER
                    setPadding(dp(12f), dp(24f), dp(12f), dp(24f))
                })
                scope.launch {
                    val parsed = withContext(Dispatchers.IO) { readPaymentSms(context) }
                    allTxs = parsed
                    renderList()
                }
            }

            fun checkPermissionAndLoad() {
                val hasSms = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_SMS
                ) == PackageManager.PERMISSION_GRANTED
                if (hasSms) {
                    loadTransactions()
                } else {
                    listContainer.removeAllViews()
                    listContainer.addView(TextView(context).apply {
                        text = "Allow SMS access to automatically list Navi, GPay, WhatsApp Pay & Bank UPI Debit/Credit history."
                        textSize = 12f
                        setTextColor(Color.parseColor("#CBD5E1"))
                        gravity = Gravity.CENTER
                        setPadding(dp(12f), dp(18f), dp(12f), dp(10f))
                    })
                    listContainer.addView(Button(context).apply {
                        text = "Grant SMS Permission"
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
                            MediaPermissionActivity.launchPermissionPrompt(
                                context,
                                arrayOf(Manifest.permission.READ_SMS)
                            ) { granted ->
                                if (granted) loadTransactions()
                            }
                        }
                    })
                }
            }

            root.addView(summaryRow)
            root.addView(etSearch)
            root.addView(filterScroll)
            root.addView(listScroll)
            checkPermissionAndLoad()
            root to {}
        }
    }

    private fun readPaymentSms(context: Context): List<PaymentTx> {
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
                var scanned = 0
                while (cursor.moveToNext() && scanned < 600) {
                    scanned++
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
            snippet = body.replace('\n', ' ').trim()
        )
    }
}
