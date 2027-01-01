package com.example

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Real-time NotificationListenerService hook capturing genuine Debit/Credit alerts from
 * Navi, Google Pay (GPay), WhatsApp Pay, PhonePe, Paytm, BHIM, and all Bank/UPI apps.
 * Tags captured real-time payments with the current city/area via LocationManager + Geocoder
 * when location permission is granted. Zero mock or dummy transactions.
 */
class PaymentNotificationListenerService : NotificationListenerService() {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        private const val STORE_FILE_NAME = "payment_history_store.json"
        private const val MAX_STORED_ENTRIES = 5000

        private val PAYMENT_PACKAGES = mapOf(
            "com.naviapp" to "Navi",
            "com.navi.app" to "Navi",
            "com.google.android.apps.nbu.paisa.user" to "GPay",
            "com.whatsapp" to "WhatsApp Pay",
            "com.whatsapp.w4b" to "WhatsApp Pay",
            "com.phonepe.app" to "PhonePe",
            "net.one97.paytm" to "Paytm",
            "in.org.npci.upiapp" to "BHIM",
            "com.amazon.mShop.android.shopping" to "Amazon Pay",
            "in.amazon.mShop.android.shopping" to "Amazon Pay",
            "com.dreamplug.androidapp" to "CRED",
            "com.sbi.lotusintouch" to "SBI",
            "com.hdfcbank.payzapp" to "HDFC",
            "com.csam.icici.bank.imobile" to "ICICI",
            "com.axis.mobile" to "Axis",
            "com.msf.kbank.mobile" to "Kotak",
            "com.indianbank.indsmart" to "Indian Bank",
            "com.indusind.indie" to "IndusInd"
        )

        private val BANK_KEYWORDS = listOf(
            "bank", "sbi", "hdfc", "icici", "axis", "kotak", "pnb", "bob", "canara",
            "union", "indusind", "yesbank", "idfc", "federal", "upi", "pay", "wallet", "navi", "indian"
        )

        fun isNotificationAccessEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            return flat.contains(context.packageName)
        }

        fun loadStoredNotificationTransactions(context: Context): List<FloatingPaymentHistoryWindow.PaymentTx> {
            val file = File(context.filesDir, STORE_FILE_NAME)
            if (!file.exists()) return emptyList()
            return runCatching {
                val arr = JSONArray(file.readText())
                val out = ArrayList<FloatingPaymentHistoryWindow.PaymentTx>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val typeStr = obj.optString("type")
                    val type = if (typeStr == "CREDIT") {
                        FloatingPaymentHistoryWindow.TxType.CREDIT
                    } else {
                        FloatingPaymentHistoryWindow.TxType.DEBIT
                    }
                    out.add(
                        FloatingPaymentHistoryWindow.PaymentTx(
                            id = obj.optLong("id"),
                            sender = obj.optString("sender"),
                            merchant = obj.optString("merchant"),
                            sourceTag = obj.optString("sourceTag"),
                            type = type,
                            amount = obj.optDouble("amount", 0.0),
                            timestampMs = obj.optLong("timestampMs"),
                            snippet = obj.optString("snippet"),
                            locationLabel = obj.optString("locationLabel").ifBlank { null },
                            origin = "NOTIFICATION"
                        )
                    )
                }
                out
            }.getOrDefault(emptyList())
        }

        @Synchronized
        private fun appendTransactionIfNew(
            context: Context,
            tx: FloatingPaymentHistoryWindow.PaymentTx
        ) {
            val existing = loadStoredNotificationTransactions(context).toMutableList()
            // Deduplicate matching transactions within 2 minutes
            val isDup = existing.any {
                it.type == tx.type &&
                    kotlin.math.abs(it.amount - tx.amount) < 0.01 &&
                    kotlin.math.abs(it.timestampMs - tx.timestampMs) <= 120_000L &&
                    it.sourceTag.equals(tx.sourceTag, ignoreCase = true)
            }
            if (isDup) return
            existing.add(0, tx)
            val trimmed = if (existing.size > MAX_STORED_ENTRIES) {
                existing.subList(0, MAX_STORED_ENTRIES)
            } else {
                existing
            }
            val arr = JSONArray()
            trimmed.forEach { item ->
                arr.put(JSONObject().apply {
                    put("id", item.id)
                    put("sender", item.sender)
                    put("merchant", item.merchant)
                    put("sourceTag", item.sourceTag)
                    put("type", item.type.name)
                    put("amount", item.amount)
                    put("timestampMs", item.timestampMs)
                    put("snippet", item.snippet)
                    put("locationLabel", item.locationLabel.orEmpty())
                })
            }
            runCatching {
                File(context.filesDir, STORE_FILE_NAME).writeText(arr.toString())
            }
        }

        fun resolveCurrentPlaceName(context: Context): String? {
            val hasFine = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val hasCoarse = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasFine && !hasCoarse) return null

            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            val providers = listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
            var bestLoc: Location? = null
            for (p in providers) {
                val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
                if (bestLoc == null || loc.time > bestLoc.time) {
                    bestLoc = loc
                }
            }
            val location = bestLoc ?: return null
            return runCatching {
                val geocoder = Geocoder(context, Locale.getDefault())
                @Suppress("DEPRECATION")
                val list = geocoder.getFromLocation(location.latitude, location.longitude, 1)
                val addr = list?.firstOrNull() ?: return@runCatching null
                val parts = listOfNotNull(
                    addr.subLocality?.takeIf { it.isNotBlank() },
                    addr.locality?.takeIf { it.isNotBlank() } ?: addr.subAdminArea?.takeIf { it.isNotBlank() }
                ).distinct()
                if (parts.isNotEmpty()) parts.joinToString(", ")
                else addr.adminArea?.takeIf { it.isNotBlank() }
            }.getOrNull()
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val posted = sbn ?: return
        val pkg = posted.packageName.orEmpty()
        if (pkg == packageName) return

        val pkgLower = pkg.lowercase(Locale.ROOT)
        val knownSource = PAYMENT_PACKAGES[pkg]
        val isPotentialBankApp = knownSource != null || BANK_KEYWORDS.any { pkgLower.contains(it) }
        val extras = posted.notification?.extras ?: return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty().trim()

        val body = buildString {
            if (title.isNotEmpty()) append(title).append(' ')
            if (bigText.isNotEmpty()) append(bigText)
            else if (text.isNotEmpty()) append(text)
            if (subText.isNotEmpty()) append(' ').append(subText)
        }.trim()
        if (body.isBlank()) return

        val bodyLower = body.lowercase(Locale.ROOT)
        val hasPaymentCue = bodyLower.contains("₹") || bodyLower.contains("inr") ||
            bodyLower.contains("rs.") || bodyLower.contains("rs ") ||
            bodyLower.contains("upi") || bodyLower.contains("debited") ||
            bodyLower.contains("credited") || bodyLower.contains("paid") ||
            bodyLower.contains("payment")
        if (!isPotentialBankApp && !hasPaymentCue) {
            return
        }
        if (knownSource == "WhatsApp Pay" && !hasPaymentCue) {
            return
        }

        val parsed = FloatingPaymentHistoryWindow.parseTransactionSms(
            id = posted.postTime xor pkg.hashCode().toLong(),
            sender = knownSource ?: title.ifBlank { pkg },
            body = body,
            dateMs = posted.postTime
        ) ?: return

        val explicitApps = setOf("Navi", "GPay", "WhatsApp Pay", "PhonePe", "Paytm", "BHIM", "Amazon Pay")
        val withSource = if (knownSource != null && parsed.sourceTag !in explicitApps) {
            parsed.copy(sourceTag = knownSource, origin = "NOTIFICATION")
        } else {
            parsed.copy(origin = "NOTIFICATION")
        }

        ioScope.launch {
            val place = resolveCurrentPlaceName(applicationContext)
            appendTransactionIfNew(
                applicationContext,
                withSource.copy(locationLabel = place)
            )
        }
    }
}
