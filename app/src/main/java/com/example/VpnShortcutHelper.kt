package com.example

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast

/**
 * Item 11: One-Click VPN shortcut helper.
 * Detects installed VPN apps via PackageManager (`android.net.VpnService` + known packages fallback),
 * remembers the user's preferred VPN app, and launches it in 1 tap (or opens Android VPN Settings).
 */
object VpnShortcutHelper {

    private const val PREFS_NAME = "smart_dot_prefs"
    const val PREF_SELECTED_VPN_PKG = "selected_vpn_package"

    private val KNOWN_VPN_PACKAGES = listOf(
        "ch.protonvpn.android",
        "com.nordvpn.android",
        "com.surfshark.vpnclient.android",
        "com.expressvpn.vpn",
        "com.cloudflare.onedotonedotonedotone",
        "com.tunnelbear.android",
        "com.windscribe.vpn",
        "com.psiphon3.subscription",
        "com.psiphon3",
        "com.hotspotshield.aff.android",
        "com.vpn.free.hotspot.secure.vpnify",
        "com.fast.free.unblock.secure.vpn",
        "com.supervpn.vpn.free.proxy",
        "com.wireguard.android",
        "net.openvpn.openvpn",
        "com.google.android.apps.subscriptions.red"
    )

    data class InstalledVpnApp(
        val packageName: String,
        val label: String
    )

    fun discoverInstalledVpnApps(context: Context): List<InstalledVpnApp> {
        val pm = context.packageManager
        val found = LinkedHashMap<String, InstalledVpnApp>()

        // 1. Discover apps declaring android.net.VpnService
        val vpnServiceIntent = Intent("android.net.VpnService")
        val services = runCatching { pm.queryIntentServices(vpnServiceIntent, 0) }.getOrDefault(emptyList())
        for (ri in services) {
            val pkg = ri.serviceInfo?.packageName ?: continue
            if (pkg == context.packageName || found.containsKey(pkg)) continue
            if (pm.getLaunchIntentForPackage(pkg) == null) continue
            val label = runCatching {
                val appInfo = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(appInfo).toString()
            }.getOrDefault(pkg)
            found[pkg] = InstalledVpnApp(pkg, label)
        }

        // 2. Fallback check known popular VPN packages
        for (pkg in KNOWN_VPN_PACKAGES) {
            if (found.containsKey(pkg)) continue
            if (pm.getLaunchIntentForPackage(pkg) != null) {
                val label = runCatching {
                    val appInfo = pm.getApplicationInfo(pkg, 0)
                    pm.getApplicationLabel(appInfo).toString()
                }.getOrDefault(pkg)
                found[pkg] = InstalledVpnApp(pkg, label)
            }
        }

        return found.values.sortedBy { it.label.lowercase() }
    }

    fun launchOneClickVpn(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val pm = context.packageManager
        val savedPkg = prefs.getString(PREF_SELECTED_VPN_PKG, null)?.trim().orEmpty()

        if (savedPkg.isNotEmpty()) {
            val intent = pm.getLaunchIntentForPackage(savedPkg)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val ok = runCatching { context.startActivity(intent) }.isSuccess
                if (ok) return
            }
        }

        val installed = discoverInstalledVpnApps(context)
        when {
            installed.isEmpty() -> {
                openVpnSettings(context)
                Toast.makeText(context, "No VPN app found — opened VPN settings", Toast.LENGTH_SHORT).show()
            }
            installed.size == 1 -> {
                val target = installed.first()
                prefs.edit().putString(PREF_SELECTED_VPN_PKG, target.packageName).apply()
                launchPackage(context, target.packageName, target.label)
            }
            else -> showVpnPickerDialog(context, installed) { chosen ->
                prefs.edit().putString(PREF_SELECTED_VPN_PKG, chosen.packageName).apply()
                launchPackage(context, chosen.packageName, chosen.label)
            }
        }
    }

    fun showVpnPickerDialog(
        context: Context,
        apps: List<InstalledVpnApp> = discoverInstalledVpnApps(context),
        onSelected: (InstalledVpnApp) -> Unit
    ) {
        if (apps.isEmpty()) {
            openVpnSettings(context)
            return
        }
        val labels = (apps.map { it.label } + "Open System VPN Settings").toTypedArray()
        val dialog = AlertDialog.Builder(context, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Select VPN App")
            .setItems(labels) { d, which ->
                if (which < apps.size) {
                    onSelected(apps[which])
                } else {
                    openVpnSettings(context)
                }
                d.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .create()

        if (context !is android.app.Activity) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            } else {
                @Suppress("DEPRECATION")
                dialog.window?.setType(WindowManager.LayoutParams.TYPE_PHONE)
            }
        }
        runCatching { dialog.show() }.onFailure { openVpnSettings(context) }
    }

    private fun launchPackage(context: Context, pkg: String, label: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching {
                context.startActivity(intent)
                Toast.makeText(context, "Opening $label...", Toast.LENGTH_SHORT).show()
            }.onFailure {
                openVpnSettings(context)
            }
        } else {
            openVpnSettings(context)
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
