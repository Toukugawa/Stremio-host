package com.example.server

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.StreamBridgeApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class StreamBridgeService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lockConfigJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopBridgeAndSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                startBridgeServer()
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun startBridgeServer() {
        val app = application as StreamBridgeApp
        val lanIp = app.lanDiscoveryHelper.resolveLocalLanIp()

        // Immediately enter foreground to satisfy Android 14+ timing rules
        val initialNotif = buildNotification("Starting LAN bridge on $lanIp...")
        promoteToForeground(initialNotif)

        serviceScope.launch {
            val config = app.repository.getConfig()
            acquireLocksIfEnabled(
                enableWakeLock = config.keepWakeLock,
                enableWifiLowLatencyLock = config.keepWakeLock || config.highThroughputTcpEnabled
            )
            lockConfigJob?.cancel()
            lockConfigJob = serviceScope.launch {
                app.settingsRepository.configFlow
                    .map { it.keepWakeLock to (it.keepWakeLock || it.highThroughputTcpEnabled) }
                    .distinctUntilChanged()
                    .collect { (wakeEnabled, wifiLowLatencyEnabled) ->
                        acquireLocksIfEnabled(
                            enableWakeLock = wakeEnabled,
                            enableWifiLowLatencyLock = wifiLowLatencyEnabled
                        )
                    }
            }
            app.httpServer.updateDownstreamLimitMbps(config.downstreamLimitMbps)
            if (config.p2pEnabled) {
                app.torrentEngine.start(config)
            }

            app.httpServer.start(config.serverPort, lanIp)
            if (config.enableNsdDiscovery) {
                app.lanDiscoveryHelper.registerNsd(config.serverPort) { registered ->
                    app.httpServer.updateNsdRegistered(registered)
                }
            } else {
                app.lanDiscoveryHelper.unregisterNsd()
                app.httpServer.updateNsdRegistered(false)
            }

            val updatedNotif = buildNotification("Live at http://$lanIp:${config.serverPort} · ${config.tvProfile.title}")
            val canNotify = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    this@StreamBridgeService,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            if (canNotify) {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, updatedNotif)
            }
        }
    }

    private fun promoteToForeground(notification: Notification) {
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgType)
    }

    private fun stopBridgeAndSelf() {
        val app = application as StreamBridgeApp
        lockConfigJob?.cancel()
        lockConfigJob = null
        app.httpServer.stop()
        app.torrentEngine.stopAndPurgeAll()
        app.lanDiscoveryHelper.unregisterNsd()
        releaseLocks()
        app.runSessionCleanup(trigger = "Server Stopped", respectAutoSetting = true, onlyIfIdle = false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireLocksIfEnabled(enableWakeLock: Boolean, enableWifiLowLatencyLock: Boolean) {
        releaseLocks()
        val app = application as? StreamBridgeApp
        if (enableWakeLock) {
            runCatching {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StreamBridge::ServerWakeLock").apply {
                    setReferenceCounted(false)
                    acquire(6L * 60L * 60L * 1000L)
                }
            }
        }
        var acquiredWifi = false
        if (enableWifiLowLatencyLock) {
            runCatching {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "StreamBridge::WifiLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
                acquiredWifi = wifiLock?.isHeld == true
            }
        }
        app?.socPerformanceMonitor?.setWifiLockHeld(acquiredWifi)
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
        (application as? StreamBridgeApp)?.socPerformanceMonitor?.setWifiLockHeld(false)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, StreamBridgeService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop Server", stopIntent)
            .build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopBridgeAndSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val app = application as StreamBridgeApp
        app.runSessionCleanup(trigger = "App Swiped Closed", respectAutoSetting = true, onlyIfIdle = true)
    }

    override fun onDestroy() {
        super.onDestroy()
        val app = application as StreamBridgeApp
        app.httpServer.stop()
        app.torrentEngine.stopAndPurgeAll()
        app.lanDiscoveryHelper.unregisterNsd()
        releaseLocks()
        app.runSessionCleanup(trigger = "Service Destroyed", respectAutoSetting = true, onlyIfIdle = false)
        serviceScope.cancel()
    }

    companion object {
        const val ACTION_START = "com.example.streambridge.ACTION_START"
        const val ACTION_STOP = "com.example.streambridge.ACTION_STOP"
        private const val CHANNEL_ID = "streambridge_server_channel"
        private const val NOTIFICATION_ID = 11470

        fun start(context: Context) {
            val intent = Intent(context, StreamBridgeService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, StreamBridgeService::class.java))
        }
    }
}
