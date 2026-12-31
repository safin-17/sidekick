package com.safin.sidekick.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.safin.sidekick.MainActivity
import com.safin.sidekick.SideKickApp
import com.safin.sidekick.automations.AutomationEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SideKickSyncService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wifiLock: WifiManager.WifiLock? = null
    private var unlockReceiver: BroadcastReceiver? = null
    private var automationEngine: AutomationEngine? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Starting LAN sync..."))
        acquireWifiLock()
        registerUnlockReceiver()
        val app = application as SideKickApp
        val engine = AutomationEngine(this, app.db.dao(), app.prefs, app.syncClient)
        automationEngine = engine
        engine.start()
        SideKickNotificationListener.onProgressOrNotificationPosted = { notif ->
            engine.onNotificationPosted(notif)
        }
        serviceScope.launch {
            app.syncClient.state.collect { state ->
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIFICATION_ID, buildNotification("${state.statusMessage} · ${state.pcDeviceName}"))
            }
        }
    }

    private fun acquireWifiLock() {
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "SideKick::LanWifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun registerUnlockReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_USER_PRESENT) {
                    (application as SideKickApp).syncClient.flushUnlockQueue()
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        unlockReceiver = receiver
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            (application as SideKickApp).syncClient.triggerKillSwitch()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        SideKickNotificationListener.onProgressOrNotificationPosted = null
        automationEngine?.stop()
        automationEngine = null
        unlockReceiver?.let { runCatching { unregisterReceiver(it) } }
        unlockReceiver = null
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "SideKick LAN Sync",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps your Android phone connected to SideKick PC Companion over LAN."
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, SideKickSyncService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("SideKick")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "sidekick_lan_sync"
        const val NOTIFICATION_ID = 4201
        const val ACTION_STOP = "com.safin.sidekick.ACTION_STOP"
    }
}
