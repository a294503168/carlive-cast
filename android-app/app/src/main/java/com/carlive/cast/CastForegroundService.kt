package com.carlive.cast

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

/**
 * Permanent Foreground Service keeping LocalCastServer, DLNA TV-cast receiver,
 * background phone video streaming, and MediaProjection alive on Android / HyperOS.
 * - ACTION_KEEP_ALIVE: runs with FOREGROUND_SERVICE_TYPE_DATA_SYNC (so going to background NEVER stops playback!)
 * - ACTION_START_MIRROR: promotes to MEDIA_PROJECTION | DATA_SYNC
 * - ACTION_STOP_CAST: stops screen capture and smoothly stays in DATA_SYNC server keep-alive
 * - ACTION_SHUTDOWN: fully stops service, DLNA receiver & server when explicitly requested from notification
 */
class CastForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        CastRuntime.init(this)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHUTDOWN -> {
                CastRuntime.stopAnyCasting()
                CastRuntime.dlnaReceiver.stop()
                releaseLocks()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_STOP_CAST -> {
                CastRuntime.stopAnyCasting()
                CastRuntime.ensureServerStarted(this)
                promoteDataSyncForeground()
                acquireLocks()
                return START_STICKY
            }

            ACTION_KEEP_ALIVE -> {
                CastRuntime.ensureServerStarted(this)
                promoteDataSyncForeground()
                acquireLocks()
                return START_STICKY
            }

            ACTION_START_MIRROR -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    promoteDataSyncForeground()
                    return START_STICKY
                }

                promoteMediaProjectionForeground()
                acquireLocks()
                CastRuntime.ensureServerStarted(this)

                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                val projection = mpm.getMediaProjection(resultCode, resultData)
                if (projection != null) {
                    CastRuntime.bgVirtualDisplay.stop()
                    CastRuntime.captureEngine.start(projection, CastRuntime.settings.config)
                } else {
                    promoteDataSyncForeground()
                }
                return START_STICKY
            }

            else -> {
                CastRuntime.ensureServerStarted(this)
                promoteDataSyncForeground()
                acquireLocks()
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        CastRuntime.stopAnyCasting()
        releaseLocks()
        super.onDestroy()
    }

    private fun promoteDataSyncForeground() {
        val notif = buildNotification(isCasting = CastRuntime.isAnyCastActive())
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, notif)
            }
        } catch (_: Throwable) {}
    }

    private fun promoteMediaProjectionForeground() {
        val notif = buildNotification(isCasting = true)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIFICATION_ID, notif)
            }
        } catch (_: Throwable) {
            promoteDataSyncForeground()
        }
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CarLiveCast::CastWakeLock")
                wakeLock?.setReferenceCounted(false)
            }
            if (wakeLock?.isHeld != true) {
                wakeLock?.acquire(10 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {}

        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (wifiLock == null) {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "CarLiveCast::WifiLock")
                wifiLock?.setReferenceCounted(false)
            }
            if (wifiLock?.isHeld != true) {
                wifiLock?.acquire()
            }
        } catch (_: Exception) {}
    }

    private fun releaseLocks() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) {}
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "极屏投屏后台保活服务",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持局域网车机投屏、独立后台虚拟屏与车机视频播放在后台持续运行不被冻结"
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(isCasting: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopCastPending = PendingIntent.getService(
            this,
            1,
            Intent(this, CastForegroundService::class.java).apply { action = ACTION_STOP_CAST },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val shutdownPending = PendingIntent.getService(
            this,
            2,
            Intent(this, CastForegroundService::class.java).apply { action = ACTION_SHUTDOWN },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val bestIp = NetworkUtils.discoverLanAddresses().firstOrNull()?.ip ?: "局域网"
        val port = CastRuntime.settings.port
        val dlnaSnap = CastRuntime.dlnaReceiver.getStatusSnapshot()
        val modeDesc = when {
            CastRuntime.bgVirtualDisplay.isRunning ->
                "后台虚拟屏流转中（${CastRuntime.bgVirtualDisplay.activeAppName.ifBlank { "独立副屏" }}）"
            CastRuntime.captureEngine.isRunning -> "屏幕镜像推流中"
            dlnaSnap.transportState == "PLAYING" && dlnaSnap.currentTitle.isNotBlank() ->
                "视频直推中：${dlnaSnap.currentTitle}"
            dlnaSnap.running -> "后台常驻中（屏幕镜像 + 后台虚拟屏 + 视频直推就绪）"
            else -> "后台服务运行中（车机播放不断流）"
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cast_notif)
            .setContentTitle("极屏投屏 · $modeDesc")
            .setContentText("车机浏览器访问：http://$bestIp:$port")
            .setOngoing(true)
            .setContentIntent(openPending)

        if (isCasting) {
            builder.addAction(0, "停止镜像", stopCastPending)
        }
        builder.addAction(0, "退出服务", shutdownPending)
        return builder.build()
    }

    companion object {
        const val ACTION_KEEP_ALIVE = "com.carlive.cast.action.KEEP_ALIVE"
        const val ACTION_START_MIRROR = "com.carlive.cast.action.START_MIRROR"
        const val ACTION_STOP_CAST = "com.carlive.cast.action.STOP_CAST"
        const val ACTION_SHUTDOWN = "com.carlive.cast.action.SHUTDOWN"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        private const val CHANNEL_ID = "carlive_cast_channel"
        private const val NOTIFICATION_ID = 1001

        fun ensureKeepAlive(context: Context) {
            try {
                val intent = Intent(context, CastForegroundService::class.java).apply {
                    action = ACTION_KEEP_ALIVE
                }
                context.startForegroundService(intent)
            } catch (_: Throwable) {}
        }

        fun startCasting(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, CastForegroundService::class.java).apply {
                action = ACTION_START_MIRROR
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            context.startForegroundService(intent)
        }

        fun stopCasting(context: Context) {
            try {
                val intent = Intent(context, CastForegroundService::class.java).apply {
                    action = ACTION_STOP_CAST
                }
                context.startService(intent)
            } catch (_: Throwable) {
                CastRuntime.stopAnyCasting()
            }
        }
    }
}
