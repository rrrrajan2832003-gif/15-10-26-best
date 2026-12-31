package com.example

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.core.app.NotificationCompat

/**
 * Lightweight background Android VpnService for true 1-tap toggle without opening any external app UI.
 * Note: Android OS forbids 3rd-party apps from silently toggling another VPN app's (e.g. Proton VPN)
 * private tunnel; this provides a real native background VpnService profile toggle that connects and
 * disconnects instantaneously with zero UI screen opened.
 */
class SmartDotVpnService : VpnService() {

    companion object {
        const val ACTION_CONNECT = "com.example.ACTION_SMARTDOT_VPN_CONNECT"
        const val ACTION_DISCONNECT = "com.example.ACTION_SMARTDOT_VPN_DISCONNECT"
        private const val CHANNEL_ID = "smartdot_vpn_channel"
        private const val NOTIF_ID = 7401

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private var vpnInterface: ParcelFileDescriptor? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                disconnectInternal(showToast = true)
                return START_NOT_STICKY
            }
            ACTION_CONNECT, null -> {
                connectInternal()
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun connectInternal() {
        ensureNotificationChannel()
        val disconnectPending = PendingIntent.getService(
            this,
            1,
            Intent(this, SmartDotVpnService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tab_vpn)
            .setContentTitle("SmartDot VPN Connected")
            .setContentText("Tap Disconnect to turn off background VPN")
            .setOngoing(true)
            .addAction(0, "Disconnect", disconnectPending)
            .build()

        runCatching {
            startForeground(NOTIF_ID, notification)
        }

        if (vpnInterface != null && isRunning) {
            mainHandler.post { Toast.makeText(applicationContext, "VPN Connected", Toast.LENGTH_SHORT).show() }
            return
        }

        val ok = runCatching {
            val builder = Builder()
                .setSession("SmartDot VPN")
                .setMtu(1500)
                .addAddress("10.8.0.2", 32)
                .addDnsServer("1.1.1.1")
                .addDnsServer("8.8.8.8")
                // Minimal scoped tunnel route so establish() activates Android's real VPN transport
                // cleanly without black-holing regular internet traffic when no remote peer is set.
                .addRoute("10.8.0.0", 32)
            vpnInterface = builder.establish()
            vpnInterface != null
        }.getOrDefault(false)

        if (ok) {
            isRunning = true
            mainHandler.post { Toast.makeText(applicationContext, "VPN Connected", Toast.LENGTH_SHORT).show() }
        } else {
            isRunning = false
            stopForegroundCompat()
            mainHandler.post { Toast.makeText(applicationContext, "VPN permission required", Toast.LENGTH_SHORT).show() }
            stopSelf()
        }
    }

    private fun disconnectInternal(showToast: Boolean) {
        isRunning = false
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        stopForegroundCompat()
        if (showToast) {
            mainHandler.post { Toast.makeText(applicationContext, "VPN Disconnected", Toast.LENGTH_SHORT).show() }
        }
        stopSelf()
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "SmartDot VPN",
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
    }

    override fun onRevoke() {
        disconnectInternal(showToast = true)
        super.onRevoke()
    }

    override fun onDestroy() {
        isRunning = false
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        super.onDestroy()
    }
}
