package com.example

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.ContextCompat

/**
 * True One-Click Background VPN toggle helper.
 * Never opens Proton VPN or any third-party VPN app UI screen.
 * Toggles SmartDotVpnService silently in the background via Android's VpnService API and
 * inspects real active VPN transport via ConnectivityManager.
 */
object VpnShortcutHelper {

    fun isSystemVpnActive(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val active = cm.activeNetwork
                if (active != null) {
                    val caps = cm.getNetworkCapabilities(active)
                    if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return@runCatching true
                }
            }
            @Suppress("DEPRECATION")
            cm.allNetworks.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        }.getOrDefault(false)
    }

    /**
     * Kept as public entry point used by FloatingService.
     * Performs a direct 1-tap background VPN connect/disconnect toggle without opening any external app UI.
     */
    fun launchOneClickVpn(context: Context) {
        toggleOneClickVpn(context)
    }

    fun toggleOneClickVpn(context: Context) {
        // 1. If our background SmartDotVpnService is active -> disconnect silently in 1 tap
        if (SmartDotVpnService.isRunning) {
            val stopIntent = Intent(context, SmartDotVpnService::class.java).apply {
                action = SmartDotVpnService.ACTION_DISCONNECT
            }
            runCatching {
                context.startService(stopIntent)
            }.onFailure {
                Toast.makeText(context, "VPN Disconnected", Toast.LENGTH_SHORT).show()
            }
            return
        }

        // 2. If an external VPN (e.g. Proton VPN) is already active, do NOT launch its UI screen
        if (isSystemVpnActive(context)) {
            Toast.makeText(
                context,
                "External VPN active — Android requires Quick Settings to disconnect it",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        // 3. Connect SmartDotVpnService directly in the background (one-time system consent only if never granted)
        val prepareIntent = runCatching { VpnService.prepare(context) }.getOrNull()
        if (prepareIntent == null) {
            val startIntent = Intent(context, SmartDotVpnService::class.java).apply {
                action = SmartDotVpnService.ACTION_CONNECT
            }
            runCatching {
                ContextCompat.startForegroundService(context, startIntent)
            }.onFailure {
                Toast.makeText(context, "Unable to start background VPN", Toast.LENGTH_SHORT).show()
            }
        } else {
            val reqIntent = Intent(context, VpnPrepareActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching {
                context.startActivity(reqIntent)
            }.onFailure {
                Toast.makeText(context, "Could not request VPN permission", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun openVpnSettings(context: Context) {
        val intent = Intent(Settings.ACTION_VPN_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = runCatching { context.startActivity(intent) }.isSuccess
        if (!ok) {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        }
    }
}
