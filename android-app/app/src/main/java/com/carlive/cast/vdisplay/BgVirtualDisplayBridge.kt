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
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class SlotFramePacket(
    val id: Long,
    val slotId: Int,
    val width: Int,
    val height: Int,
    val jpeg: ByteArray
)

data class BgDisplaySlotInfo(
    val slotId: Int,
    val displayId: Int,
    val activePackage: String,
    val activeAppName: String,
    val width: Int,
    val height: Int,
    val dpi: Int
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("slotId", slotId)
        put("displayId", displayId)
        put("active", displayId > 0)
        put("activePackage", activePackage)
        put("activeAppName", activeAppName)
        put("width", width)
        put("height", height)
        put("dpi", dpi)
    }
}

/**
 * Multi-Slot High-Resolution Shizuku Controller & Multiplexed Frame Pipe Bridge.
 *
 * Supports up to 4 concurrent independent Background VirtualDisplays (slotId 0..3):
 * - Slot 0: Primary left cockpit module (or fullscreen), also mirrored into ScreenCaptureEngine for MJPEG/WS compatibility.
 * - Slots 1..3: Independent homepage cockpit modules running separate apps simultaneously with isolated touch & nav keys!
 */
class BgVirtualDisplayBridge(
    private val context: Context,
    private val onPrimaryFrameReceived: (jpeg: ByteArray, width: Int, height: Int) -> Unit,
    private val onAnyFrameReceived: (packet: SlotFramePacket) -> Unit,
    private val onStateChanged: () -> Unit,
    private val onToastEvent: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val serviceConnected = AtomicBoolean(false)
    private val bindLock = Any()

    @Volatile
    private var remoteService: IBgCastService? = null

    @Volatile
    private var currentConn: ServiceConnection? = null

    @Volatile
    private var readPfd: ParcelFileDescriptor? = null

    @Volatile
    private var readerThread: Thread? = null

    @Volatile
    private var lastConfig: CastConfig = CastConfig()

    private val slotInfos = ConcurrentHashMap<Int, BgDisplaySlotInfo>()
    private val latestSlotFrames = Array(MAX_SLOTS) { AtomicReference<SlotFramePacket?>(null) }
    private val frameSeq = AtomicLong(0L)
    val slotFrameSignal = Object()

    @Volatile
    var lastError: String = ""
        private set

    @Volatile
    var isPhysicalScreenOff: Boolean = false
        private set

    val isRunning: Boolean
        get() = slotInfos.isNotEmpty()

    val activeSlotCount: Int
        get() = slotInfos.size

    fun isSlotRunning(slotId: Int): Boolean = slotInfos.containsKey(slotId)

    fun getSlotInfo(slotId: Int): BgDisplaySlotInfo? = slotInfos[slotId]

    fun getLatestSlotFrame(slotId: Int): SlotFramePacket? {
        return if (slotId in 0 until MAX_SLOTS) latestSlotFrames[slotId].get() else null
    }

    private fun primarySlot(): BgDisplaySlotInfo? {
        return slotInfos[0] ?: slotInfos.values.minByOrNull { it.slotId }
    }

    val virtualDisplayId: Int
        get() = primarySlot()?.displayId ?: -1

    val activePackage: String
        get() = primarySlot()?.activePackage ?: ""

    val activeAppName: String
        get() = primarySlot()?.activeAppName ?: ""

    val width: Int
        get() = primarySlot()?.width ?: 1080

    val height: Int
        get() = primarySlot()?.height ?: 1920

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

    private fun ensureServiceBoundLocked(): Pair<IBgCastService?, String> {
        val existing = remoteService
        if (serviceConnected.get() && existing != null && existing.asBinder().pingBinder()) {
            return Pair(existing, "")
        }

        if (!isShizukuRunning()) {
            val msg = if (isShizukuInstalled()) {
                "Shizuku 服务未运行，请先在 Shizuku App 中启动服务"
            } else {
                "请先安装并启动 Shizuku（无需 Root），再点「授权 Shizuku」"
            }
            return Pair(null, msg)
        }
        if (!hasShizukuPermission()) {
            return Pair(null, "尚未授予 Shizuku 权限，请先在手机 App 点「授权 Shizuku」")
        }

        // Clean stale connection before rebinding
        teardownServiceConnectionLocked()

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
                serviceConnected.set(false)
                if (slotInfos.isNotEmpty()) {
                    stop()
                }
            }
        }
        currentConn = conn

        return try {
            Shizuku.bindUserService(userServiceArgs, conn)
            if (!boundLatch.await(5000L, TimeUnit.MILLISECONDS) || boundSvc == null) {
                teardownServiceConnectionLocked()
                return Pair(null, "连接 Shizuku 后台虚拟屏服务超时，请确认 Shizuku 正常运行")
            }

            val svc = boundSvc!!
            val pipe = ParcelFileDescriptor.createPipe()
            val rFd = pipe[0]
            val wFd = pipe[1]
            readPfd = rFd

            val attached = try {
                svc.attachFramePipe(wFd)
            } finally {
                try { wFd.close() } catch (_: Exception) {}
            }
            if (!attached) {
                val err = try { svc.lastError } catch (_: Throwable) { "" }
                teardownServiceConnectionLocked()
                return Pair(null, err.ifBlank { "建立 Shizuku 视频管道失败" })
            }

            serviceConnected.set(true)
            readerThread = Thread({
                readPipeLoop(rFd)
            }, "CarLiveShizukuFrameReader").apply { start() }
            Pair(svc, "")
        } catch (t: Throwable) {
            teardownServiceConnectionLocked()
            Pair(null, "连接 Shizuku 服务异常: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun start(
        config: CastConfig,
        initialPackage: String? = null,
        initialAppName: String? = null,
        preferredWidth: Int = 1080,
        preferredHeight: Int = 1920,
        slotId: Int = 0
    ): Pair<Boolean, String> {
        return startSlot(slotId, config, initialPackage, initialAppName, preferredWidth, preferredHeight)
    }

    fun startSlot(
        slotId: Int,
        config: CastConfig,
        initialPackage: String? = null,
        initialAppName: String? = null,
        preferredWidth: Int = 0,
        preferredHeight: Int = 0
    ): Pair<Boolean, String> {
        val cleanSlot = slotId.coerceIn(0, MAX_SLOTS - 1)
        lastConfig = config

        synchronized(bindLock) {
            val existingSlot = slotInfos[cleanSlot]
            if (existingSlot != null && serviceConnected.get() && remoteService != null) {
                if (preferredWidth >= 320 && preferredHeight >= 320) {
                    updateSlotViewportHint(cleanSlot, preferredWidth, preferredHeight, isFullscreen = false)
                }
                if (!initialPackage.isNullOrBlank()) {
                    return launchAppOnSlot(cleanSlot, initialPackage, initialAppName ?: initialPackage)
                }
                return Pair(true, "后台虚拟屏模块 #${cleanSlot + 1} 已在运行")
            }

            lastError = ""
            val (svc, errMsg) = ensureServiceBoundLocked()
            if (svc == null) {
                lastError = errMsg
                onStateChanged()
                return Pair(false, errMsg)
            }

            val defaultW = if (cleanSlot == 0) 1080 else 720
            val defaultH = if (cleanSlot == 0) 1920 else 1280
            val reqW = if (preferredWidth >= 320) preferredWidth else defaultW
            val reqH = if (preferredHeight >= 320) preferredHeight else defaultH
            val (targetW, targetH, targetDpi) = computeTargetMetrics(reqW, reqH, config, cleanSlot > 0 && max(reqW, reqH) < 1500)

            return try {
                val createdId = svc.startSlotDisplay(cleanSlot, targetW, targetH, targetDpi, config.fps, config.quality)
                if (createdId <= 0) {
                    val err = try { svc.lastError } catch (_: Throwable) { "" }
                    val msg = err.ifBlank { "Shizuku 创建后台虚拟屏失败（请确认 Android 11+ 系统兼容）" }
                    lastError = msg
                    if (slotInfos.isEmpty()) {
                        teardownServiceConnectionLocked()
                    }
                    onStateChanged()
                    return Pair(false, msg)
                }

                slotInfos[cleanSlot] = BgDisplaySlotInfo(
                    slotId = cleanSlot,
                    displayId = createdId,
                    activePackage = "",
                    activeAppName = "",
                    width = targetW,
                    height = targetH,
                    dpi = targetDpi
                )
                onStateChanged()

                if (!initialPackage.isNullOrBlank()) {
                    val (launchOk, launchMsg) = launchAppOnSlot(cleanSlot, initialPackage, initialAppName ?: initialPackage)
                    if (launchOk) {
                        Pair(true, "已在模块 #${cleanSlot + 1}（虚拟屏 #$createdId）启动「${initialAppName ?: initialPackage}」")
                    } else {
                        Pair(true, "模块 #${cleanSlot + 1} 已就绪，但启动应用提示：$launchMsg")
                    }
                } else {
                    Pair(true, "后台虚拟屏模块 #${cleanSlot + 1}（#$createdId）已就绪")
                }
            } catch (t: Throwable) {
                val msg = "Shizuku 启动后台虚拟屏异常: ${t.message ?: t.javaClass.simpleName}"
                lastError = msg
                if (slotInfos.isEmpty()) teardownServiceConnectionLocked()
                onStateChanged()
                Pair(false, msg)
            }
        }
    }

    fun launchApp(packageName: String, displayName: String = packageName): Pair<Boolean, String> {
        return launchAppOnSlot(0, packageName, displayName)
    }

    fun launchAppOnSlot(slotId: Int, packageName: String, displayName: String = packageName): Pair<Boolean, String> {
        val cleanSlot = slotId.coerceIn(0, MAX_SLOTS - 1)
        val svc = remoteService ?: return Pair(false, "后台虚拟屏尚未启动")
        val existing = slotInfos[cleanSlot] ?: return Pair(false, "后台虚拟屏模块 #${cleanSlot + 1} 尚未启动")
        if (!PKG_REGEX.matches(packageName)) return Pair(false, "非法应用包名")

        return try {
            val resp = svc.launchAppOnSlot(cleanSlot, packageName) ?: "ERR:无响应"
            if (resp.startsWith("OK:")) {
                slotInfos[cleanSlot] = existing.copy(
                    activePackage = packageName,
                    activeAppName = displayName
                )
                onStateChanged()
                Pair(true, "已在模块 #${cleanSlot + 1} 切换至「$displayName」")
            } else {
                val errMsg = resp.removePrefix("ERR:")
                onToastEvent(errMsg)
                Pair(false, errMsg)
            }
        } catch (t: Throwable) {
            Pair(false, "启动失败: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    fun injectTap(normX: Float, normY: Float, durationMs: Long, slotId: Int = 0) {
        if (!slotInfos.containsKey(slotId)) return
        try {
            remoteService?.injectTapOnSlot(slotId, normX.coerceIn(0f, 1f), normY.coerceIn(0f, 1f), durationMs.coerceIn(30L, 1200L))
        } catch (_: Throwable) {}
    }

    fun injectSwipe(points: List<Pair<Float, Float>>, durationMs: Long, slotId: Int = 0) {
        if (!slotInfos.containsKey(slotId) || points.size < 2) return
        val limited = points.take(36)
        val xs = FloatArray(limited.size) { limited[it].first.coerceIn(0f, 1f) }
        val ys = FloatArray(limited.size) { limited[it].second.coerceIn(0f, 1f) }
        try {
            remoteService?.injectSwipeOnSlot(slotId, xs, ys, durationMs.coerceIn(60L, 1500L))
        } catch (_: Throwable) {}
    }

    fun injectNavKey(key: String, slotId: Int = 0) {
        if (!slotInfos.containsKey(slotId)) return
        try {
            remoteService?.injectNavKeyOnSlot(slotId, key)
        } catch (_: Throwable) {}
    }

    fun updateConfig(config: CastConfig) {
        val prevDpi = lastConfig.customDpi
        lastConfig = config
        if (slotInfos.isEmpty()) return
        try {
            remoteService?.updateSlotConfig(-1, config.fps, config.quality)
        } catch (_: Throwable) {}
        if (prevDpi != config.customDpi) {
            // Live-apply custom PPI/DPI to all running slots immediately!
            slotInfos.values.toList().forEach { info ->
                val newDpi = if (config.customDpi in 120..480) config.customDpi else computeCrispDpi(info.width, info.height)
                if (newDpi != info.dpi) {
                    slotInfos[info.slotId] = info.copy(dpi = newDpi)
                    try { remoteService?.resizeSlotDisplay(info.slotId, info.width, info.height, newDpi) } catch (_: Throwable) {}
                }
            }
            onStateChanged()
        }
    }

    fun setPhysicalScreenOff(screenOff: Boolean): Pair<Boolean, String> {
        synchronized(bindLock) {
            val (svc, err) = ensureServiceBoundLocked()
            if (svc == null) {
                return Pair(false, err.ifBlank { "需要 Shizuku 权限才能控制手机息屏流转" })
            }
            return try {
                val ok = svc.setPhysicalScreenPower(!screenOff)
                if (ok) {
                    isPhysicalScreenOff = screenOff
                    onStateChanged()
                    Pair(true, if (screenOff) "手机已息屏，后台虚拟屏继续全速流转（按电源键或点亮屏恢复）" else "已点亮手机物理屏幕")
                } else {
                    val detail = try { svc.lastError } catch (_: Throwable) { "" }
                    Pair(false, detail.ifBlank { "当前系统不支持息屏指令" })
                }
            } catch (t: Throwable) {
                Pair(false, "息屏切换失败: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    fun updateViewportHint(vpW: Int, vpH: Int, isFullscreen: Boolean = false) {
        updateSlotViewportHint(0, vpW, vpH, isFullscreen)
    }

    fun updateSlotViewportHint(slotId: Int, vpW: Int, vpH: Int, isFullscreen: Boolean = false) {
        val existing = slotInfos[slotId] ?: return
        if (vpW < 180 || vpH < 180) return
        val isCompactSecondary = (slotId > 0 && !isFullscreen)
        val (targetW, targetH, targetDpi) = computeTargetMetrics(vpW, vpH, lastConfig, isCompactSecondary)

        if (abs(targetW - existing.width) < 32 && abs(targetH - existing.height) < 32 && abs(targetDpi - existing.dpi) < 8) {
            return
        }
        slotInfos[slotId] = existing.copy(width = targetW, height = targetH, dpi = targetDpi)
        try {
            remoteService?.resizeSlotDisplay(slotId, targetW, targetH, targetDpi)
        } catch (_: Throwable) {}
        onStateChanged()
    }

    /**
     * Computes sharp VirtualDisplay resolution and balanced automotive DPI (or user custom PPI/DPI).
     * - Auto mode (maxSide == 0): allows up to 2240px long side (full HD / 2K crispness in fullscreen!).
     * - Fixed mode (e.g., 1080p/720p): treats maxSide as short-side target (e.g., 1080p -> 1920x1080).
     */
    private fun computeTargetMetrics(
        reqW: Int,
        reqH: Int,
        config: CastConfig,
        isCompactSecondary: Boolean
    ): Triple<Int, Int, Int> {
        val maxSideConfig = config.maxSide
        val rawW = reqW.coerceAtLeast(320).toFloat()
        val rawH = reqH.coerceAtLeast(320).toFloat()
        val shortRaw = min(rawW, rawH)
        val longRaw = max(rawW, rawH)

        val maxLongCap = when {
            isCompactSecondary -> 1360f
            maxSideConfig <= 0 -> 2240f
            else -> (maxSideConfig * 1.95f).coerceIn(860f, 2240f)
        }
        val maxShortCap = when {
            isCompactSecondary -> 960f
            maxSideConfig <= 0 -> 1440f
            else -> maxSideConfig.toFloat().coerceIn(420f, 1440f)
        }

        val scale = minOf(1f, maxLongCap / longRaw, maxShortCap / shortRaw)
        val targetW = ((rawW * scale).toInt().coerceIn(420, 2240) and 0x7FFFFFFE)
        val targetH = ((rawH * scale).toInt().coerceIn(420, 2240) and 0x7FFFFFFE)
        val dpi = if (config.customDpi in 120..480) config.customDpi else computeCrispDpi(targetW, targetH)
        return Triple(targetW, targetH, dpi)
    }

    private fun computeCrispDpi(w: Int, h: Int): Int {
        val shortSide = min(w, h)
        val longSide = max(w, h)
        return when {
            shortSide >= 1200 -> 280
            shortSide >= 960 -> 240 // 1920x1080 -> 1280x720 dp: razor-sharp car fullscreen!
            shortSide >= 700 -> 210
            longSide >= 1000 -> 196
            else -> 176
        }
    }

    fun stopSlot(slotId: Int) {
        val cleanSlot = slotId.coerceIn(0, MAX_SLOTS - 1)
        val removed = slotInfos.remove(cleanSlot)
        latestSlotFrames[cleanSlot].set(null)
        try { remoteService?.stopSlotDisplay(cleanSlot) } catch (_: Throwable) {}
        if (slotInfos.isEmpty()) {
            synchronized(bindLock) {
                teardownServiceConnectionLocked()
            }
        }
        if (removed != null) {
            onStateChanged()
        }
    }

    fun stop() {
        val hadAny = slotInfos.isNotEmpty() || serviceConnected.get()
        slotInfos.clear()
        isPhysicalScreenOff = false
        for (i in 0 until MAX_SLOTS) latestSlotFrames[i].set(null)
        synchronized(bindLock) {
            try { remoteService?.stopAllDisplays() } catch (_: Throwable) {}
            teardownServiceConnectionLocked()
        }
        if (hadAny) {
            onStateChanged()
        }
    }

    private fun teardownServiceConnectionLocked() {
        serviceConnected.set(false)
        val conn = currentConn
        val rFd = readPfd
        remoteService = null
        currentConn = null
        readPfd = null
        readerThread = null
        try { rFd?.close() } catch (_: Throwable) {}
        if (conn != null) {
            try { Shizuku.unbindUserService(userServiceArgs, conn, true) } catch (_: Throwable) {}
        }
    }

    fun toStatusJson(): JSONObject = JSONObject().apply {
        val primary = primarySlot()
        put("active", slotInfos.isNotEmpty())
        put("activeCount", slotInfos.size)
        put("maxSlots", MAX_SLOTS)
        put("displayId", primary?.displayId ?: -1)
        put("activePackage", primary?.activePackage ?: "")
        put("activeAppName", primary?.activeAppName ?: "")
        put("width", primary?.width ?: 1080)
        put("height", primary?.height ?: 1920)
        put("shizukuInstalled", isShizukuInstalled())
        put("shizukuRunning", isShizukuRunning())
        put("shizukuGranted", hasShizukuPermission())
        put("physicalScreenOff", isPhysicalScreenOff)
        put("lastError", lastError)
        val arr = JSONArray()
        for (i in 0 until MAX_SLOTS) {
            val info = slotInfos[i]
            if (info != null) {
                arr.put(info.toJson())
            } else {
                arr.put(JSONObject().apply {
                    put("slotId", i)
                    put("displayId", -1)
                    put("active", false)
                    put("activePackage", "")
                    put("activeAppName", "")
                    put("width", 0)
                    put("height", 0)
                    put("dpi", 0)
                })
            }
        }
        put("slots", arr)
    }

    private fun readPipeLoop(pfd: ParcelFileDescriptor) {
        try {
            ParcelFileDescriptor.AutoCloseInputStream(pfd).use { ins ->
                val dis = DataInputStream(BufferedInputStream(ins, 131072))
                while (serviceConnected.get()) {
                    val magic = dis.readInt()
                    if (magic != ShizukuBgCastService.MAGIC_FRM) break
                    val slotId = dis.readInt()
                    val w = dis.readInt()
                    val h = dis.readInt()
                    val len = dis.readInt()
                    if (slotId !in 0 until MAX_SLOTS || w <= 0 || h <= 0 || len <= 0 || len > 12_582_912) break
                    val jpeg = ByteArray(len)
                    dis.readFully(jpeg)

                    val existing = slotInfos[slotId]
                    if (existing != null && (existing.width != w || existing.height != h)) {
                        slotInfos[slotId] = existing.copy(width = w, height = h)
                    }

                    val pkt = SlotFramePacket(
                        id = frameSeq.incrementAndGet(),
                        slotId = slotId,
                        width = w,
                        height = h,
                        jpeg = jpeg
                    )
                    latestSlotFrames[slotId].set(pkt)
                    synchronized(slotFrameSignal) {
                        slotFrameSignal.notifyAll()
                    }
                    if (slotId == 0) {
                        onPrimaryFrameReceived(jpeg, w, h)
                    }
                    onAnyFrameReceived(pkt)
                }
            }
        } catch (_: Throwable) {
            // Normal close or pipe EOF
        } finally {
            if (serviceConnected.get() && slotInfos.isNotEmpty()) {
                stop()
            }
        }
    }

    companion object {
        const val MAX_SLOTS = ShizukuBgCastService.MAX_SLOTS
        const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
        private val PKG_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
    }
}
