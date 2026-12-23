package com.keyboard2543.wifiautoreconnect

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Prefs {
    private const val NAME = "wifi_auto_reconnect_prefs"
    private const val KEY_HOST = "portal_host"
    private const val KEY_USER = "username"
    private const val KEY_PASS = "password"
    private const val KEY_REFRESH_SEC = "refresh_before_expiry_sec"
    private const val KEY_ENABLED = "service_enabled"
    private const val KEY_LOGS = "logs"

    private fun sp(context: Context) = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun getPortalHost(context: Context): String =
        sp(context).getString(KEY_HOST, "192.168.100.1") ?: "192.168.100.1"

    fun getUsername(context: Context): String =
        sp(context).getString(KEY_USER, "") ?: ""

    fun getPassword(context: Context): String =
        sp(context).getString(KEY_PASS, "") ?: ""

    fun getRefreshBeforeExpirySec(context: Context): Int =
        sp(context).getInt(KEY_REFRESH_SEC, 120)

    fun isServiceEnabled(context: Context): Boolean =
        sp(context).getBoolean(KEY_ENABLED, false)

    fun saveConfig(
        context: Context,
        host: String,
        username: String,
        password: String,
        refreshBeforeSec: Int
    ) {
        sp(context).edit()
            .putString(KEY_HOST, host.trim().ifEmpty { "192.168.100.1" })
            .putString(KEY_USER, username.trim())
            .putString(KEY_PASS, password)
            .putInt(KEY_REFRESH_SEC, refreshBeforeSec.coerceAtLeast(0))
            .apply()
    }

    fun setServiceEnabled(context: Context, enabled: Boolean) {
        sp(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    @Synchronized
    fun appendLog(context: Context, message: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val line = "[$ts] $message"
        val existing = getLogs(context)
        val lines = (existing.split("\n").filter { it.isNotBlank() } + line).takeLast(40)
        sp(context).edit().putString(KEY_LOGS, lines.joinToString("\n")).apply()
    }

    fun getLogs(context: Context): String =
        sp(context).getString(KEY_LOGS, "") ?: ""

    fun clearLogs(context: Context) {
        sp(context).edit().remove(KEY_LOGS).apply()
    }
}
