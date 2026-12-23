package com.keyboard2543.wifiautoreconnect

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Prefs.isServiceEnabled(context)) {
            val svcIntent = Intent(context, KeepAliveService::class.java).apply {
                action = KeepAliveService.ACTION_START
            }
            ContextCompat.startForegroundService(context, svcIntent)
        }
    }
}
