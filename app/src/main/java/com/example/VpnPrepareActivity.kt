package com.example

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.ContextCompat

/**
 * Transparent one-time system consent launcher for SmartDotVpnService.
 * Only shown if the user has never granted Android VPN permission before.
 */
class VpnPrepareActivity : Activity() {

    companion object {
        private const val REQ_VPN_PREPARE = 9102
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent == null) {
            startVpnNow()
            finish()
        } else {
            @Suppress("DEPRECATION")
            startActivityForResult(prepareIntent, REQ_VPN_PREPARE)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN_PREPARE) {
            if (resultCode == RESULT_OK) {
                startVpnNow()
            } else {
                Toast.makeText(this, "VPN permission cancelled", Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }

    private fun startVpnNow() {
        val intent = Intent(this, SmartDotVpnService::class.java).apply {
            action = SmartDotVpnService.ACTION_CONNECT
        }
        runCatching {
            ContextCompat.startForegroundService(this, intent)
        }.onFailure {
            Toast.makeText(this, "Could not start VPN service", Toast.LENGTH_SHORT).show()
        }
    }
}
