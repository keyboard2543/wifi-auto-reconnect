package com.keyboard2543.wifiautoreconnect

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {

    private lateinit var etHost: EditText
    private lateinit var etUser: EditText
    private lateinit var etPass: EditText
    private lateinit var etRefreshSec: EditText
    private lateinit var switchService: MaterialSwitch
    private lateinit var btnSave: Button
    private lateinit var btnRefreshNow: Button
    private lateinit var btnBattery: Button
    private lateinit var tvLogs: TextView

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshLogView()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etHost = findViewById(R.id.etHost)
        etUser = findViewById(R.id.etUser)
        etPass = findViewById(R.id.etPass)
        etRefreshSec = findViewById(R.id.etRefreshSec)
        switchService = findViewById(R.id.switchService)
        btnSave = findViewById(R.id.btnSave)
        btnRefreshNow = findViewById(R.id.btnRefreshNow)
        btnBattery = findViewById(R.id.btnBattery)
        tvLogs = findViewById(R.id.tvLogs)

        loadFields()
        refreshLogView()

        btnSave.setOnClickListener {
            saveFields()
            Toast.makeText(this, "Saved settings", Toast.LENGTH_SHORT).show()
        }

        switchService.setOnCheckedChangeListener { _, isChecked ->
            saveFields()
            if (isChecked) {
                requestNotificationPermissionIfNeeded()
                val intent = Intent(this, KeepAliveService::class.java).apply {
                    action = KeepAliveService.ACTION_START
                }
                ContextCompat.startForegroundService(this, intent)
            } else {
                val intent = Intent(this, KeepAliveService::class.java).apply {
                    action = KeepAliveService.ACTION_STOP
                }
                startService(intent)
            }
        }

        btnRefreshNow.setOnClickListener {
            saveFields()
            requestNotificationPermissionIfNeeded()
            val intent = Intent(this, KeepAliveService::class.java).apply {
                action = KeepAliveService.ACTION_REFRESH_NOW
            }
            ContextCompat.startForegroundService(this, intent)
            Toast.makeText(this, "Refreshing session...", Toast.LENGTH_SHORT).show()
        }

        btnBattery.setOnClickListener {
            openBatteryOptimizationSettings()
        }
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(KeepAliveService.ACTION_STATUS_UPDATED)
        ContextCompat.registerReceiver(this, statusReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        refreshLogView()
    }

    override fun onPause() {
        super.onPause()
        try {
            unregisterReceiver(statusReceiver)
        } catch (_: Exception) {}
    }

    private fun loadFields() {
        etHost.setText(Prefs.getPortalHost(this))
        etUser.setText(Prefs.getUsername(this))
        etPass.setText(Prefs.getPassword(this))
        etRefreshSec.setText(Prefs.getRefreshBeforeExpirySec(this).toString())
        switchService.isChecked = Prefs.isServiceEnabled(this)
    }

    private fun saveFields() {
        val host = etHost.text.toString()
        val user = etUser.text.toString()
        val pass = etPass.text.toString()
        val sec = etRefreshSec.text.toString().toIntOrNull() ?: 120
        Prefs.saveConfig(this, host, user, pass, sec)
    }

    private fun refreshLogView() {
        val logs = Prefs.getLogs(this)
        tvLogs.text = if (logs.isBlank()) "No logs yet. Enable service or tap Refresh Now." else logs
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun openBatteryOptimizationSettings() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } else {
            Toast.makeText(this, "Battery optimization is already disabled!", Toast.LENGTH_SHORT).show()
        }
    }
}
