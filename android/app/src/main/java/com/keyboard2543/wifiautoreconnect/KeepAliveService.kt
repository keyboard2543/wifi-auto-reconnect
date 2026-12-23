package com.keyboard2543.wifiautoreconnect

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class KeepAliveService : Service() {

    companion object {
        const val CHANNEL_ID = "wifi_auto_reconnect_channel"
        const val NOTIF_ID = 1001
        const val ACTION_START = "ACTION_START"
        const val ACTION_STOP = "ACTION_STOP"
        const val ACTION_REFRESH_NOW = "ACTION_REFRESH_NOW"
        const val ACTION_STATUS_UPDATED = "com.keyboard2543.wifiautoreconnect.STATUS_UPDATED"
    }

    private val executor = Executors.newSingleThreadScheduledExecutor()
    private var scheduledTask: ScheduledFuture<*>? = null
    private val isChecking = AtomicBoolean(false)

    @Volatile
    private var currentWifiNetwork: Network? = null
    private var lastStatusPollMs: Long = 0L
    private var wasOnPortalNetwork: Boolean = false

    private lateinit var connectivityManager: ConnectivityManager

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            currentWifiNetwork = network
            executor.execute { checkOnce(triggerReason = "WiFi connected") }
        }

        override fun onLost(network: Network) {
            if (currentWifiNetwork == network) {
                currentWifiNetwork = null
                if (wasOnPortalNetwork) {
                    wasOnPortalNetwork = false
                    Prefs.appendLog(this@KeepAliveService, "WiFi disconnected. Standing by...")
                    updateNotification("Waiting for WiFi...")
                    broadcastUpdate()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        createNotificationChannel()

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        connectivityManager.registerNetworkCallback(request, networkCallback)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Prefs.setServiceEnabled(this, false)
                Prefs.appendLog(this, "Service stopped.")
                broadcastUpdate()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_NOW -> {
                startForeground(NOTIF_ID, buildNotification("Refreshing session..."))
                executor.execute { manualRefresh() }
                return START_STICKY
            }
        }

        Prefs.setServiceEnabled(this, true)
        startForeground(NOTIF_ID, buildNotification("Monitoring WiFi..."))
        Prefs.appendLog(this, "=== Service started ===")
        broadcastUpdate()

        if (scheduledTask == null || scheduledTask!!.isCancelled) {
            scheduledTask = executor.scheduleWithFixedDelay(
                { checkOnce(triggerReason = null) },
                1,
                10,
                TimeUnit.SECONDS
            )
        }

        return START_STICKY
    }

    private fun getActiveWifiNetwork(): Network? {
        currentWifiNetwork?.let { return it }
        @Suppress("DEPRECATION")
        for (net in connectivityManager.allNetworks) {
            val caps = connectivityManager.getNetworkCapabilities(net)
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                return net
            }
        }
        return null
    }

    private fun manualRefresh() {
        val host = Prefs.getPortalHost(this)
        val user = Prefs.getUsername(this)
        val pass = Prefs.getPassword(this)
        val wifi = getActiveWifiNetwork()

        if (user.isBlank()) {
            Prefs.appendLog(this, "Cannot refresh: Username is empty.")
            updateNotification("Set username in app")
            broadcastUpdate()
            return
        }

        Prefs.appendLog(this, "Manual refresh requested...")
        updateNotification("Refreshing session...")
        broadcastUpdate()

        val res = PortalClient.reconnect(host, user, pass, wifi, forceLogoutFirst = true)
        if (res.online) {
            val left = res.timeLeft?.raw ?: "Online"
            Prefs.appendLog(this, "Manual refresh OK! Time left: $left")
            updateNotification("Online • $left left")
            lastStatusPollMs = System.currentTimeMillis()
        } else {
            Prefs.appendLog(this, "Manual refresh failed (portal unreachable or wrong credentials).")
            updateNotification("Refresh failed")
        }
        broadcastUpdate()
    }

    private fun checkOnce(triggerReason: String?) {
        if (!isChecking.compareAndSet(false, true)) return
        try {
            val wifi = getActiveWifiNetwork()
            if (wifi == null) {
                if (wasOnPortalNetwork) {
                    wasOnPortalNetwork = false
                    Prefs.appendLog(this, "WiFi not connected. Standing by...")
                    updateNotification("Waiting for WiFi...")
                    broadcastUpdate()
                }
                return
            }

            val host = Prefs.getPortalHost(this)
            val user = Prefs.getUsername(this)
            val pass = Prefs.getPassword(this)
            val refreshBeforeSec = Prefs.getRefreshBeforeExpirySec(this)

            val portalUp = PortalClient.isPortalReachable(host, wifi)
            if (!portalUp) {
                if (wasOnPortalNetwork) {
                    wasOnPortalNetwork = false
                    Prefs.appendLog(this, "Left portal network ($host). Standing by...")
                    updateNotification("Other WiFi • Standing by")
                    broadcastUpdate()
                }
                return
            }

            if (!wasOnPortalNetwork) {
                wasOnPortalNetwork = true
                val left = PortalClient.getSessionTimeLeft(host, wifi)
                lastStatusPollMs = System.currentTimeMillis()
                if (left != null) {
                    Prefs.appendLog(this, "Detected portal ($host). Time left: ${left.raw}")
                    updateNotification("Online • ${left.raw} left")
                } else {
                    Prefs.appendLog(this, "Detected portal ($host)${if (triggerReason != null) " ($triggerReason)" else ""}.")
                }
                broadcastUpdate()
            }

            if (user.isBlank()) {
                updateNotification("Set username in app")
                return
            }

            if (!PortalClient.isInternetOnline(wifi)) {
                Prefs.appendLog(this, "Internet offline on portal WiFi. Logging in...")
                updateNotification("Reconnecting...")
                broadcastUpdate()
                val res = PortalClient.reconnect(host, user, pass, wifi, forceLogoutFirst = false)
                if (res.online) {
                    val left = res.timeLeft?.raw ?: "Online"
                    Prefs.appendLog(this, "Reconnected! Time left: $left")
                    updateNotification("Online • $left left")
                    lastStatusPollMs = System.currentTimeMillis()
                } else {
                    Prefs.appendLog(this, "Reconnect failed. Will retry in 10s.")
                    updateNotification("Offline • Retrying...")
                }
                broadcastUpdate()
                return
            }

            val now = System.currentTimeMillis()
            if (refreshBeforeSec > 0 && (now - lastStatusPollMs) >= 60_000L) {
                lastStatusPollMs = now
                val left = PortalClient.getSessionTimeLeft(host, wifi)
                if (left != null) {
                    updateNotification("Online • ${left.raw} left")
                    if (left.seconds <= refreshBeforeSec) {
                        Prefs.appendLog(this, "Time left ${left.raw} <= ${refreshBeforeSec}s. Proactive refresh...")
                        updateNotification("Refreshing session...")
                        broadcastUpdate()
                        val res = PortalClient.reconnect(host, user, pass, wifi, forceLogoutFirst = true)
                        if (res.online) {
                            val newLeft = res.timeLeft?.raw ?: "Online"
                            Prefs.appendLog(this, "Proactive refresh OK! New time left: $newLeft")
                            updateNotification("Online • $newLeft left")
                        } else {
                            Prefs.appendLog(this, "Proactive refresh failed. Will retry.")
                            updateNotification("Offline • Retrying...")
                        }
                        broadcastUpdate()
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            isChecking.set(false)
        }
    }

    private fun broadcastUpdate() {
        sendBroadcast(Intent(ACTION_STATUS_UPDATED).setPackage(packageName))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "WiFi Auto-Reconnect",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps MikroTik Hotspot WiFi connected automatically"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingOpen = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val refreshIntent = Intent(this, KeepAliveService::class.java).apply {
            action = ACTION_REFRESH_NOW
        }
        val pendingRefresh = PendingIntent.getService(
            this, 1, refreshIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("WiFi Auto-Reconnect")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(pendingOpen)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_popup_sync, "Refresh Now", pendingRefresh)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        try {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {}
        scheduledTask?.cancel(true)
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
