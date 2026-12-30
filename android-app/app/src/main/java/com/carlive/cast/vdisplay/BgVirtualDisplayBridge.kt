package com.carlive.cast.vdisplay

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.carlive.cast.BuildConfig
import com.carlive.cast.CastConfig
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * App-side Shizuku Controller & Frame Pipe Bridge for EasyControl-style Background VirtualDisplay.
 *
 * Security model:
 * - Official Shizuku UserService (daemon=false) bound exclusively to com.carlive.cast via Binder IPC.
 * - Zero TCP ports, zero ADB 5555, zero mutable external jars, zero arbitrary shell execution.
 * - Uses anonymous in-memory kernel pipe (ParcelFileDescriptor.createPipe) for high-FPS JPEG streaming.
 */
class BgVirtualDisplayBridge(
    private val context: Context,
    private val onFrameReceived: (jpeg: ByteArray, width: Int, height: Int) -> Unit,
    private val onStateChanged: () -> Unit,
    private val onToastEvent: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)

    @Volatile
    private var remoteService: IBgCastService? = null

    @Volatile
    private var currentConn: ServiceConnection? = null

    @Volatile
    private var readPfd: ParcelFileDescriptor? = null

    @Volatile
    private var readerThread: Thread? = null

    @Volatile
    var virtualDisplayId: Int = -1
        private set

    @Volatile
    var activePackage: String = ""
        private set

    @Volatile
    var activeAppName: String = ""
        private set

    @Volatile
    var width: Int = 720
        private set

    @Volatile
    var height: Int = 1280
        private set

    @Volatile
    var lastError: String = ""
        private set

    val isRunning: Boolean
        get() = running.get()

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, ShizukuBgCastService::class.java.name))
            .daemon(false)
            .processNameSuffix("bgcast")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    fun isShizukuInstalled(): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(SHIZUKU_PKG, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(SHIZUKU_PKG, 0)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun isShizukuRunning(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
    }

    fun hasShizukuPermission(): Boolean {
        return try {
            Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun requestShizukuPermission(requestCode: Int): Pair<Boolean, String> {
        return try {
            if (!Shizuku.pingBinder()) {
                return if (isShizukuInstalled()) {
                    Pair(false, "检测到 Shizuku 尚未运行，请先打开 Shizuku 并启动服务")
                } else {
                    Pair(false, "手机未安装 Shizuku，请先安装并启动 Shizuku 后再授权")
                }
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                return Pair(true, "Shizuku 已授权，可直接开启后台虚拟屏流转")
            }
            if (Shizuku.isPreV11()) {
                return Pair(false, "Shizuku 版本过低，请升级到最新版本 Shizuku")
            }
            Shizuku.requestPermission(requestCode)
            Pair(true, "已弹出 Shizuku 授权框，请点击「始终允许」")
        } catch (t: Throwable) {
            Pair(false, "请求 Shizuku 授权失败: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun openShizukuApp(ctx: Context): Boolean {
        return try {
            val intent = ctx.packageManager.getLaunchIntentForPackage(SHIZUKU_PKG) ?: return false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun start(
        config: CastConfig,
        initialPackage: String? = null,
        initialAppName: String? = null,
        preferredWidth: Int = 720,
        preferredHeight: Int = 1280
    ): Pair<Boolean, String> {
        if (running.get() && remoteService != null) {
            if (!initialPackage.isNullOrBlank()) {
                val (ok, msg) = launchApp(initialPackage, initialAppName ?: initialPackage)
                return Pair(ok, msg)
            }
            return Pair(true, "Shizuku 后台虚拟屏已在运行")
        }

        if (!isShizukuRunning()) {
            val msg = if (isShizukuInstalled()) {
                "Shizuku 服务未运行，请先在 Shizuku App 中启动服务"
            } else {
                "请先安装并启动 Shizuku（无需 Root），再点「授权 Shizuku」"
            }
            lastError = msg
            onStateChanged()
            return Pair(false, msg)
        }
        if (!hasShizukuPermission()) {
            val msg = "尚未授予 Shizuku 权限，请先在手机 App 点「授权 Shizuku」"
            lastError = msg
            onStateChanged()
            return Pair(false, msg)
        }

        lastError = ""
        val boundLatch = CountDownLatch(1)
        var boundSvc: IBgCastService? = null

        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service != null && service.pingBinder()) {
                    boundSvc = IBgCastService.Stub.asInterface(service)
                    remoteService = boundSvc
                }
                boundLatch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                remoteService = null
                if (running.get()) {
                    stop()
                }
            }
        }
        currentConn = conn

        try {
            Shizuku.bindUserService(userServiceArgs, conn)
            if (!boundLatch.await(5000L, TimeUnit.MILLISECONDS) || boundSvc == null) {
                val msg = "连接 Shizuku 后台虚拟屏服务超时，请确认 Shizuku 正常运行"
                lastError = msg
                stop()
                return Pair(false, msg)
            }

            val svc = boundSvc!!
            val pipe = ParcelFileDescriptor.createPipe()
            val rFd = pipe[0]
            val wFd = pipe[1]
            readPfd = rFd

            val targetW = (preferredWidth.coerceIn(480, 1440) and 0x7FFFFFFE)
            val targetH = (preferredHeight.coerceIn(480, 1920) and 0x7FFFFFFE)
            width = targetW
            height = targetH

            val createdId = try {
                svc.startDisplay(wFd, targetW, targetH, 280, config.fps, config.quality)
            } finally {
                // Close local copy of write end; remote UserService owns its duplicated fd
                try { wFd.close() } catch (_: Exception) {}
            }

            if (createdId <= 0) {
                val err = try { svc.lastError } catch (_: Throwable) { "" }
                val msg = err.ifBlank { "Shizuku 创建后台虚拟屏失败（请确认 Android 11+ 系统兼容）" }
                lastError = msg
                stop()
                return Pair(false, msg)
            }

            virtualDisplayId = createdId
            running.set(true)

            readerThread = Thread({
                readPipeLoop(rFd)
            }, "CarLiveShizukuFrameReader").apply { start() }

            onStateChanged()

            if (!initialPackage.isNullOrBlank()) {
                val (launchOk, launchMsg) = launchApp(initialPackage, initialAppName ?: initialPackage)
                return if (launchOk) {
                    Pair(true, "已通过 Shizuku 在后台虚拟屏 #$createdId 启动「${initialAppName ?: initialPackage}」")
                } else {
                    Pair(true, "虚拟屏 #$createdId 已就绪，但启动应用提示：$launchMsg")
                }
            }
            return Pair(true, "Shizuku 后台虚拟屏 #$createdId 已就绪（切后台/锁屏不冻结）")
        } catch (t: Throwable) {
            val msg = "Shizuku 启动后台虚拟屏异常: ${t.message ?: t.javaClass.simpleName}"
            lastError = msg
            stop()
            return Pair(false, msg)
        }
    }

    fun launchApp(packageName: String, displayName: String = packageName): Pair<Boolean, String> {
        val svc = remoteService ?: return Pair(false, "后台虚拟屏尚未启动")
        if (!running.get()) return Pair(false, "后台虚拟屏尚未启动")
        if (!PKG_REGEX.matches(packageName)) return Pair(false, "非法应用包名")

        return try {
            val resp = svc.launchApp(packageName) ?: "ERR:无响应"
            if (resp.startsWith("OK:")) {
                activePackage = packageName
                activeAppName = displayName
                onStateChanged()
                Pair(true, "已在后台虚拟屏 #$virtualDisplayId 切换至「$displayName」")
            } else {
                val errMsg = resp.removePrefix("ERR:")
                onToastEvent(errMsg)
                Pair(false, errMsg)
            }
        } catch (t: Throwable) {
            Pair(false, "启动失败: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun injectTap(normX: Float, normY: Float, durationMs: Long) {
        if (!running.get()) return
        try {
            remoteService?.injectTap(normX.coerceIn(0f, 1f), normY.coerceIn(0f, 1f), durationMs.coerceIn(30L, 600L))
        } catch (_: Throwable) {}
    }

    fun injectSwipe(points: List<Pair<Float, Float>>, durationMs: Long) {
        if (!running.get() || points.size < 2) return
        val limited = points.take(36)
        val xs = FloatArray(limited.size) { limited[it].first.coerceIn(0f, 1f) }
        val ys = FloatArray(limited.size) { limited[it].second.coerceIn(0f, 1f) }
        try {
            remoteService?.injectSwipe(xs, ys, durationMs.coerceIn(60L, 1500L))
        } catch (_: Throwable) {}
    }

    fun injectNavKey(key: String) {
        if (!running.get()) return
        try {
            remoteService?.injectNavKey(key)
        } catch (_: Throwable) {}
    }

    fun updateConfig(config: CastConfig) {
        if (!running.get()) return
        try {
            remoteService?.updateConfig(config.fps, config.quality)
        } catch (_: Throwable) {}
    }

    fun updateViewportHint(vpW: Int, vpH: Int) {
        if (!running.get()) return
        val scale = minOf(1280f / maxOf(vpW, vpH).coerceAtLeast(1), 1f)
        val targetW = ((vpW * scale).toInt().coerceIn(480, 1280) and 0x7FFFFFFE)
        val targetH = ((vpH * scale).toInt().coerceIn(480, 1600) and 0x7FFFFFFE)
        if (abs(targetW - width) < 40 && abs(targetH - height) < 40) return
        width = targetW
        height = targetH
        try {
            remoteService?.resizeDisplay(targetW, targetH, if (targetW > targetH) 240 else 280)
        } catch (_: Throwable) {}
    }

    fun stop() {
        val wasRunning = running.getAndSet(false)
        val svc = remoteService
        val conn = currentConn
        val rFd = readPfd

        remoteService = null
        currentConn = null
        readPfd = null
        readerThread = null
        virtualDisplayId = -1
        activePackage = ""
        activeAppName = ""

        try { svc?.stopDisplay() } catch (_: Throwable) {}
        try { rFd?.close() } catch (_: Throwable) {}
        if (conn != null) {
            try { Shizuku.unbindUserService(userServiceArgs, conn, true) } catch (_: Throwable) {}
        }

        if (wasRunning) {
            onStateChanged()
        }
    }

    fun toStatusJson(): JSONObject = JSONObject().apply {
        put("active", running.get())
        put("displayId", virtualDisplayId)
        put("activePackage", activePackage)
        put("activeAppName", activeAppName)
        put("width", width)
        put("height", height)
        put("shizukuInstalled", isShizukuInstalled())
        put("shizukuRunning", isShizukuRunning())
        put("shizukuGranted", hasShizukuPermission())
        put("lastError", lastError)
    }

    private fun readPipeLoop(pfd: ParcelFileDescriptor) {
        try {
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { ins ->
                val dis = DataInputStream(BufferedInputStream(ins, 65536))
                while (running.get()) {
                    val magic = dis.readInt()
                    if (magic != ShizukuBgCastService.MAGIC_FRM) break
                    val w = dis.readInt()
                    val h = dis.readInt()
                    val len = dis.readInt()
                    if (w <= 0 || h <= 0 || len <= 0 || len > 8_388_608) break
                    val jpeg = ByteArray(len)
                    dis.readFully(jpeg)
                    width = w
                    height = h
                    onFrameReceived(jpeg, w, h)
                }
            }
        } catch (_: Throwable) {
            // Normal close or pipe EOF
        } finally {
            if (running.get()) {
                stop()
            }
        }
    }

    companion object {
        const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
        private val PKG_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
    }
}
