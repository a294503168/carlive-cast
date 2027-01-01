package com.carlive.cast.vdisplay

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.annotation.Keep
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.system.exitProcess

/**
 * Multi-Slot High-Resolution Shizuku UserService for Concurrent Background VirtualDisplay Streaming.
 *
 * Security & Architecture invariants:
 * - Bound EXCLUSIVELY to com.carlive.cast via Shizuku authenticated Binder IPC (zero TCP ports, zero ADB 5555).
 * - Frames for all active slots (0..3) travel over ONE multiplexed anonymous in-memory kernel pipe.
 * - ZERO arbitrary shell execution (/runShell does not exist); strict package regex & nav-key allowlist.
 * - Uses UID-matched Context (com.android.shell on UID 2000) + 5-tier VirtualDisplay flag fallback.
 * - Automatically tears down all VirtualDisplays on stopAllDisplays(), pipe EOF, or Shizuku destroy().
 */
@Keep
@SuppressLint("PrivateApi,BlockedPrivateApi,SoonBlockedPrivateApi,DiscouragedPrivateApi")
class ShizukuBgCastService : IBgCastService.Stub {

    private var serviceContext: Context? = null

    private val writeLock = Any()
    private val inputExecutor = Executors.newSingleThreadExecutor()
    private val slots = ConcurrentHashMap<Int, VdSlot>()

    @Volatile
    private var framePfd: ParcelFileDescriptor? = null

    @Volatile
    private var frameOut: DataOutputStream? = null

    @Volatile
    private var lastErrorMsg: String = ""

    @Volatile
    private var physicalScreenForcedOff: Boolean = false

    private var displayControlCls: Class<*>? = null
    private var displayControlLoaded: Boolean = false

    private var inputManagerObj: Any? = null
    private var injectInputMethod: Method? = null
    private var setDisplayIdMethod: Method? = null

    @Keep
    constructor() {
        initReflectionSafely()
    }

    @Keep
    constructor(context: Context) {
        serviceContext = context
        initReflectionSafely()
    }

    private inner class VdSlot(
        val slotId: Int,
        @Volatile var width: Int,
        @Volatile var height: Int,
        @Volatile var dpi: Int,
        @Volatile var targetFps: Int,
        @Volatile var jpegQuality: Int
    ) {
        val active = AtomicBoolean(false)
        @Volatile var vdId: Int = -1
        var thread: HandlerThread? = null
        var handler: Handler? = null
        var virtualDisplay: VirtualDisplay? = null
        var imageReader: ImageReader? = null
        var paddedBitmap: Bitmap? = null
        var cleanBitmap: Bitmap? = null
        val jpegBuffer = ByteArrayOutputStream(327680)
        var lastFrameNs: Long = 0L
        var lastSentMs: Long = 0L
        var lastJpegBytes: ByteArray? = null
        var hasTrailingFrame: Boolean = false

        val trailingFlushRunnable = Runnable {
            if (!active.get() || !hasTrailingFrame) return@Runnable
            hasTrailingFrame = false
            val bmp = cleanBitmap ?: return@Runnable
            encodeAndWrite(this, bmp)
        }

        val keepaliveRunnable = object : Runnable {
            override fun run() {
                if (!active.get()) return
                val now = System.currentTimeMillis()
                val prev = lastJpegBytes
                if (prev != null && now - lastSentMs >= 1400L) {
                    writeFramePacket(slotId, width, height, prev)
                    lastSentMs = now
                }
                handler?.postDelayed(this, 1200L)
            }
        }
    }

    override fun destroy() {
        stopAllDisplays()
        try { inputExecutor.shutdownNow() } catch (_: Exception) {}
        exitProcess(0)
    }

    override fun getLastError(): String = lastErrorMsg

    override fun attachFramePipe(frameWriteFd: ParcelFileDescriptor?): Boolean {
        if (frameWriteFd == null) {
            lastErrorMsg = "缺少视频帧通道"
            return false
        }
        synchronized(writeLock) {
            closePipeLocked()
            framePfd = frameWriteFd
            frameOut = DataOutputStream(
                BufferedOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(frameWriteFd), 131072)
            )
        }
        return true
    }

    override fun startSlotDisplay(
        slotId: Int,
        width: Int,
        height: Int,
        dpi: Int,
        fps: Int,
        quality: Int
    ): Int {
        if (slotId !in 0 until MAX_SLOTS) {
            lastErrorMsg = "无效的虚拟屏槽位 #$slotId"
            return -1
        }
        if (frameOut == null) {
            lastErrorMsg = "视频帧管道未初始化"
            return -1
        }

        stopSlotDisplay(slotId)
        lastErrorMsg = ""

        val w = (width.coerceIn(320, 2560) and 0x7FFFFFFE)
        val h = (height.coerceIn(320, 2560) and 0x7FFFFFFE)
        val d = dpi.coerceIn(120, 480)
        val slot = VdSlot(
            slotId = slotId,
            width = w,
            height = h,
            dpi = d,
            targetFps = fps.coerceIn(10, 60),
            jpegQuality = quality.coerceIn(50, 96)
        )

        val thread = HandlerThread("CarLiveVdSlot-$slotId", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        val handler = Handler(thread.looper)
        slot.thread = thread
        slot.handler = handler
        slots[slotId] = slot

        val latch = CountDownLatch(1)
        handler.post {
            try {
                val uidCtx = resolveUidMatchedContext()
                val dm = createDisplayManager(uidCtx)

                val reader = createReader(slot, w, h, handler)
                slot.imageReader = reader
                val vd = createVirtualDisplayWithFallback(dm, "CarLiveBgSlot$slotId", w, h, d, reader.surface)
                slot.virtualDisplay = vd
                slot.vdId = vd.display.displayId
                slot.active.set(true)
                slot.lastSentMs = System.currentTimeMillis()
                handler.postDelayed(slot.keepaliveRunnable, 1200L)
            } catch (t: Throwable) {
                val root = unwrapThrowable(t)
                lastErrorMsg = "创建后台虚拟屏 #$slotId 失败: ${root.javaClass.simpleName}: ${root.message}"
                slot.vdId = -1
                slot.active.set(false)
            } finally {
                latch.countDown()
            }
        }

        try { latch.await(4500L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
        if (slot.vdId <= 0) {
            stopSlotDisplay(slotId)
            return -1
        }
        return slot.vdId
    }

    override fun launchAppOnSlot(slotId: Int, packageName: String?): String {
        val pkg = (packageName ?: "").trim()
        val slot = slots[slotId]
        if (slot == null || slot.vdId <= 0 || !slot.active.get()) {
            return "ERR:后台虚拟屏模块 #${slotId + 1} 尚未启动"
        }
        if (!PKG_REGEX.matches(pkg)) return "ERR:非法应用包名"

        val vdId = slot.vdId
        val component = resolveMainComponent(pkg)
        // Strict ProcessBuilder arg-array — ZERO shell interpolation!
        val primaryArgs = if (component != null && ACT_REGEX.matches(component)) {
            listOf(
                "/system/bin/am", "start",
                "--display", vdId.toString(),
                "--user", "0",
                "--activity-single-top",
                "-n", "$pkg/$component"
            )
        } else {
            null
        }
        val fallbackArgs = listOf(
            "/system/bin/am", "start",
            "--display", vdId.toString(),
            "--user", "0",
            "-a", "android.intent.action.MAIN",
            "-c", "android.intent.category.LAUNCHER",
            "-p", pkg
        )

        val candidates = if (primaryArgs != null) listOf(primaryArgs, fallbackArgs) else listOf(fallbackArgs)
        var lastErr = "启动失败"
        for (cmdArgs in candidates) {
            try {
                val proc = ProcessBuilder(cmdArgs).redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader().use { it.readText() }
                val code = proc.waitFor()
                if (code == 0 && !out.contains("Error:", ignoreCase = true)) {
                    return "OK:已在后台虚拟屏 #$vdId 启动"
                }
                lastErr = out.lineSequence().firstOrNull { it.isNotBlank() }?.take(100) ?: "exit=$code"
            } catch (t: Throwable) {
                lastErr = t.message ?: t.javaClass.simpleName
            }
        }
        return "ERR:$lastErr"
    }

    override fun resizeSlotDisplay(slotId: Int, width: Int, height: Int, dpi: Int) {
        val slot = slots[slotId] ?: return
        if (!slot.active.get()) return
        val w = (width.coerceIn(320, 2560) and 0x7FFFFFFE)
        val h = (height.coerceIn(320, 2560) and 0x7FFFFFFE)
        val d = dpi.coerceIn(120, 480)
        slot.handler?.post {
            val vd = slot.virtualDisplay ?: return@post
            val handler = slot.handler ?: return@post
            if (w == slot.width && h == slot.height && d == slot.dpi) return@post
            val sizeChanged = (w != slot.width || h != slot.height)
            slot.width = w
            slot.height = h
            slot.dpi = d
            try {
                if (sizeChanged) {
                    val oldReader = slot.imageReader
                    val newReader = createReader(slot, w, h, handler)
                    slot.imageReader = newReader
                    vd.surface = newReader.surface
                    vd.resize(w, h, d)
                    handler.postDelayed({
                        try { oldReader?.close() } catch (_: Exception) {}
                    }, 220L)
                } else {
                    vd.resize(w, h, d)
                }
            } catch (_: Throwable) {}
        }
    }

    override fun updateSlotConfig(slotId: Int, fps: Int, quality: Int) {
        val cleanFps = fps.coerceIn(10, 60)
        val cleanQ = quality.coerceIn(50, 96)
        if (slotId < 0) {
            slots.values.forEach {
                it.targetFps = cleanFps
                it.jpegQuality = cleanQ
            }
        } else {
            slots[slotId]?.let {
                it.targetFps = cleanFps
                it.jpegQuality = cleanQ
            }
        }
    }

    override fun injectTapOnSlot(slotId: Int, normX: Float, normY: Float, durationMs: Long) {
        val slot = slots[slotId] ?: return
        val vdId = slot.vdId
        if (!slot.active.get() || vdId <= 0) return
        val x = normX.coerceIn(0f, 1f) * slot.width
        val y = normY.coerceIn(0f, 1f) * slot.height
        val dur = durationMs.coerceIn(30L, 1200L)
        inputExecutor.execute {
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            injectEventOnVd(vdId, down)
            down.recycle()

            try { Thread.sleep(dur) } catch (_: InterruptedException) {}

            val upTime = SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            injectEventOnVd(vdId, up)
            up.recycle()
        }
    }

    override fun injectSwipeOnSlot(slotId: Int, xs: FloatArray?, ys: FloatArray?, durationMs: Long) {
        val slot = slots[slotId] ?: return
        val vdId = slot.vdId
        if (!slot.active.get() || vdId <= 0 || xs == null || ys == null) return
        val count = min(min(xs.size, ys.size), 36)
        if (count < 2) return
        val dur = durationMs.coerceIn(60L, 1500L)
        val w = slot.width
        val h = slot.height
        inputExecutor.execute {
            val downTime = SystemClock.uptimeMillis()
            val stepDelay = max(8L, dur / (count - 1))
            for (i in 0 until count) {
                val px = xs[i].coerceIn(0f, 1f) * w
                val py = ys[i].coerceIn(0f, 1f) * h
                val action = when (i) {
                    0 -> MotionEvent.ACTION_DOWN
                    count - 1 -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                val now = SystemClock.uptimeMillis()
                val ev = MotionEvent.obtain(downTime, now, action, px, py, 0).apply {
                    source = InputDevice.SOURCE_TOUCHSCREEN
                }
                injectEventOnVd(vdId, ev)
                ev.recycle()
                if (i < count - 1) {
                    try { Thread.sleep(stepDelay) } catch (_: InterruptedException) {}
                }
            }
        }
    }

    override fun injectNavKeyOnSlot(slotId: Int, key: String?) {
        val slot = slots[slotId] ?: return
        val vdId = slot.vdId
        if (!slot.active.get() || vdId <= 0 || key.isNullOrBlank()) return
        // Strict keycode allowlist only!
        val keyCode = when (key.lowercase()) {
            "back" -> KeyEvent.KEYCODE_BACK
            "home" -> KeyEvent.KEYCODE_HOME
            "recents" -> KeyEvent.KEYCODE_APP_SWITCH
            "play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> return
        }
        inputExecutor.execute {
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
            val up = KeyEvent(now, now + 35L, KeyEvent.ACTION_UP, keyCode, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
            injectEventOnVd(vdId, down)
            injectEventOnVd(vdId, up)
        }
    }

    override fun stopSlotDisplay(slotId: Int) {
        val slot = slots.remove(slotId) ?: return
        releaseSlotResources(slot)
    }

    override fun stopAllDisplays() {
        val all = slots.values.toList()
        slots.clear()
        all.forEach { releaseSlotResources(it) }
        if (physicalScreenForcedOff) {
            try { setPhysicalScreenPower(true) } catch (_: Throwable) {}
        }
        synchronized(writeLock) {
            closePipeLocked()
        }
    }

    override fun setPhysicalScreenPower(screenOn: Boolean): Boolean {
        val mode = if (screenOn) 2 else 0 // SurfaceControl.POWER_MODE_NORMAL (2) / POWER_MODE_OFF (0)
        return try {
            val scCls = Class.forName("android.view.SurfaceControl")
            val setPower = scCls.getMethod("setDisplayPowerMode", android.os.IBinder::class.java, Int::class.javaPrimitiveType)
            val tokens = resolvePhysicalDisplayTokens(scCls)
            if (tokens.isEmpty()) {
                lastErrorMsg = "未获取到物理屏幕 Token，无法切换息屏状态"
                return false
            }
            for (token in tokens) {
                setPower.invoke(null, token, mode)
            }
            physicalScreenForcedOff = !screenOn
            true
        } catch (t: Throwable) {
            val root = unwrapThrowable(t)
            lastErrorMsg = "息屏控制失败: ${root.javaClass.simpleName}: ${root.message}"
            false
        }
    }

    private fun resolvePhysicalDisplayTokens(scCls: Class<*>): List<android.os.IBinder> {
        val tokens = mutableListOf<android.os.IBinder>()

        // Path A: Android 14+ (API 34+) com.android.server.display.DisplayControl inside /system/framework/services.jar
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                val dc = loadDisplayControlClass()
                if (dc != null) {
                    val ids = dc.getDeclaredMethod("getPhysicalDisplayIds").invoke(null) as? LongArray
                    val getToken = dc.getDeclaredMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
                    if (ids != null && ids.isNotEmpty()) {
                        for (id in ids) {
                            (getToken.invoke(null, id) as? android.os.IBinder)?.let { tokens.add(it) }
                        }
                        if (tokens.isNotEmpty()) return tokens
                    }
                }
            } catch (_: Throwable) {}
        }

        // Path B: Android 10–13 SurfaceControl.getPhysicalDisplayIds / getPhysicalDisplayToken
        try {
            val ids = scCls.getMethod("getPhysicalDisplayIds").invoke(null) as? LongArray
            val getToken = scCls.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
            if (ids != null && ids.isNotEmpty()) {
                for (id in ids) {
                    (getToken.invoke(null, id) as? android.os.IBinder)?.let { tokens.add(it) }
                }
                if (tokens.isNotEmpty()) return tokens
            }
        } catch (_: Throwable) {}

        // Path C: Legacy SurfaceControl.getInternalDisplayToken / getBuiltInDisplay(0)
        try {
            (scCls.getMethod("getInternalDisplayToken").invoke(null) as? android.os.IBinder)?.let {
                tokens.add(it)
                return tokens
            }
        } catch (_: Throwable) {}
        try {
            (scCls.getMethod("getBuiltInDisplay", Int::class.javaPrimitiveType).invoke(null, 0) as? android.os.IBinder)?.let {
                tokens.add(it)
            }
        } catch (_: Throwable) {}
        return tokens
    }

    private fun loadDisplayControlClass(): Class<*>? {
        if (displayControlLoaded) return displayControlCls
        displayControlLoaded = true
        displayControlCls = try {
            val factoryCls = Class.forName("com.android.internal.os.ClassLoaderFactory")
            val createCl = factoryCls.getDeclaredMethod(
                "createClassLoader",
                String::class.java,
                String::class.java,
                String::class.java,
                ClassLoader::class.java,
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                String::class.java
            )
            val cl = createCl.invoke(
                null,
                "/system/framework/services.jar",
                null,
                null,
                ClassLoader.getSystemClassLoader(),
                0,
                true,
                null
            ) as ClassLoader
            val dc = cl.loadClass("com.android.server.display.DisplayControl")
            val loadLib0 = Runtime::class.java.getDeclaredMethod("loadLibrary0", Class::class.java, String::class.java).apply {
                isAccessible = true
            }
            loadLib0.invoke(Runtime.getRuntime(), dc, "android_servers")
            dc
        } catch (_: Throwable) {
            try {
                Class.forName("com.android.server.display.DisplayControl")
            } catch (_: Throwable) {
                null
            }
        }
        return displayControlCls
    }

    private fun releaseSlotResources(slot: VdSlot) {
        slot.active.set(false)
        slot.vdId = -1
        val handler = slot.handler
        val thread = slot.thread
        val vd = slot.virtualDisplay
        val reader = slot.imageReader
        slot.handler = null
        slot.thread = null
        slot.virtualDisplay = null
        slot.imageReader = null
        slot.lastJpegBytes = null
        slot.hasTrailingFrame = false

        val cleanup = Runnable {
            try { vd?.release() } catch (_: Exception) {}
            try { reader?.close() } catch (_: Exception) {}
            try { slot.paddedBitmap?.recycle() } catch (_: Exception) {}
            try { slot.cleanBitmap?.recycle() } catch (_: Exception) {}
            slot.paddedBitmap = null
            slot.cleanBitmap = null
            try { thread?.quitSafely() } catch (_: Exception) {}
        }

        if (handler != null) {
            handler.removeCallbacksAndMessages(null)
            handler.post(cleanup)
        } else {
            cleanup.run()
        }
    }

    private fun closePipeLocked() {
        val out = frameOut
        val pfd = framePfd
        frameOut = null
        framePfd = null
        try { out?.close() } catch (_: Exception) {}
        try { pfd?.close() } catch (_: Exception) {}
    }

    private fun resolveBaseContext(): Context {
        serviceContext?.let { return it }
        val atCls = Class.forName("android.app.ActivityThread")
        val cur = atCls.getDeclaredMethod("currentActivityThread").invoke(null)
            ?: atCls.getDeclaredMethod("systemMain").invoke(null)
        val sysCtx = atCls.getDeclaredMethod("getSystemContext").invoke(cur) as Context
        serviceContext = sysCtx
        return sysCtx
    }

    private fun resolveCallingPackageName(baseCtx: Context): String {
        val uid = Process.myUid()
        if (uid == Process.SHELL_UID) return "com.android.shell"
        val pkgs = try {
            baseCtx.packageManager?.getPackagesForUid(uid)
        } catch (_: Throwable) {
            null
        }
        if (!pkgs.isNullOrEmpty()) return pkgs[0]
        if (uid == 0 || uid == Process.SYSTEM_UID) return "android"
        return baseCtx.packageName
    }

    /**
     * Shizuku UserService runs as shell (UID 2000) or root (UID 0).
     * DisplayManagerService enforces validatePackageName(callingUid, packageName), so we present
     * a Context whose packageName/opPackageName/AttributionSource matches Process.myUid().
     */
    private fun resolveUidMatchedContext(): Context {
        val base = resolveBaseContext()
        val targetPkg = resolveCallingPackageName(base)
        val inner = try {
            if (base.packageName == targetPkg) {
                base
            } else {
                base.createPackageContext(targetPkg, Context.CONTEXT_IGNORE_SECURITY)
            }
        } catch (_: Throwable) {
            base
        }
        return UidMatchedContext(inner, targetPkg)
    }

    private fun createDisplayManager(uidCtx: Context): DisplayManager {
        return try {
            DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
                .apply { isAccessible = true }
                .newInstance(uidCtx)
        } catch (_: Throwable) {
            (uidCtx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
                ?: throw IllegalStateException("无法获取 DisplayManager")
        }
    }

    private fun createVirtualDisplayWithFallback(
        dm: DisplayManager,
        name: String,
        w: Int,
        h: Int,
        dpi: Int,
        surface: Surface
    ): VirtualDisplay {
        var lastError: Throwable? = null
        for (flags in buildVirtualDisplayFlagTiers()) {
            try {
                val vd = dm.createVirtualDisplay(name, w, h, dpi, surface, flags)
                if (vd != null && vd.display != null && vd.display.displayId > 0) {
                    return vd
                }
                try { vd?.release() } catch (_: Throwable) {}
            } catch (t: Throwable) {
                lastError = unwrapThrowable(t)
            }
        }
        throw lastError ?: IllegalStateException("VirtualDisplay 返回为空")
    }

    private fun unwrapThrowable(t: Throwable): Throwable {
        var cur = t
        while (cur is InvocationTargetException && cur.targetException != null) {
            cur = cur.targetException
        }
        return cur
    }

    private fun resolveMainComponent(pkg: String): String? {
        return try {
            resolveUidMatchedContext().packageManager.getLaunchIntentForPackage(pkg)?.component?.className
        } catch (_: Throwable) {
            try {
                resolveBaseContext().packageManager.getLaunchIntentForPackage(pkg)?.component?.className
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun buildVirtualDisplayFlagTiers(): List<Int> {
        val flagPublic = 1
        val flagPresentation = 1 shl 1
        val flagOwnContentOnly = 1 shl 3
        val flagSupportsTouch = 1 shl 6
        val flagRotatesWithContent = 1 shl 7
        val flagDestroyOnRemoval = 1 shl 8
        val flagTrusted = 1 shl 10
        val flagOwnDisplayGroup = 1 shl 11
        val flagAlwaysUnlocked = 1 shl 12
        val flagTouchFeedbackDisabled = 1 shl 13

        val interactiveBase = flagPublic or flagPresentation or flagOwnContentOnly or
            flagSupportsTouch or flagRotatesWithContent or flagDestroyOnRemoval

        val tiers = mutableListOf<Int>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            tiers.add(
                interactiveBase or flagTrusted or flagOwnDisplayGroup or
                    flagAlwaysUnlocked or flagTouchFeedbackDisabled
            )
            tiers.add(interactiveBase or flagTrusted or flagOwnDisplayGroup)
            tiers.add(interactiveBase or flagTrusted)
        }
        tiers.add(interactiveBase)
        tiers.add(flagPublic or flagPresentation or flagOwnContentOnly)
        return tiers
    }

    private class UidMatchedContext(
        base: Context,
        private val matchedPackageName: String
    ) : ContextWrapper(base) {
        override fun getPackageName(): String = matchedPackageName
        override fun getOpPackageName(): String = matchedPackageName
        override fun getApplicationContext(): Context = this

        @SuppressLint("NewApi")
        override fun getAttributionSource(): AttributionSource {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AttributionSource.Builder(Process.myUid())
                    .setPackageName(matchedPackageName)
                    .build()
            } else {
                super.getAttributionSource()
            }
        }
    }

    private fun createReader(slot: VdSlot, w: Int, h: Int, handler: Handler): ImageReader {
        return ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3).apply {
            setOnImageAvailableListener({ r -> onFrameAvailable(slot, r) }, handler)
        }
    }

    private fun effectiveFpsForSlot(slot: VdSlot): Int {
        val activeCount = slots.size.coerceAtLeast(1)
        val requested = slot.targetFps.coerceIn(10, 60)
        return when {
            activeCount <= 1 -> requested
            activeCount == 2 -> if (slot.slotId == 0) requested.coerceAtMost(40) else requested.coerceAtMost(30)
            else -> if (slot.slotId == 0) requested.coerceAtMost(30) else requested.coerceAtMost(22)
        }
    }

    private fun onFrameAvailable(slot: VdSlot, reader: ImageReader) {
        val image = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            if (!slot.active.get()) return
            val w = image.width
            val h = image.height
            val plane = image.planes[0]
            val buf = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val paddedW = w + (rowStride - pixelStride * w) / pixelStride

            var src = slot.paddedBitmap
            if (src == null || src.width != paddedW || src.height != h) {
                src?.recycle()
                src = Bitmap.createBitmap(paddedW, h, Bitmap.Config.ARGB_8888)
                slot.paddedBitmap = src
            }
            buf.rewind()
            src.copyPixelsFromBuffer(buf)

            val clean = if (paddedW == w) {
                src
            } else {
                var crop = slot.cleanBitmap
                if (crop == null || crop === src || crop.width != w || crop.height != h) {
                    if (crop != null && crop !== src) crop.recycle()
                    crop = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                }
                Canvas(crop).drawBitmap(src, 0f, 0f, null)
                crop
            }
            slot.cleanBitmap = clean

            val nowNs = System.nanoTime()
            val minIntervalNs = 1_000_000_000L / effectiveFpsForSlot(slot)
            val elapsedNs = nowNs - slot.lastFrameNs
            if (elapsedNs < minIntervalNs) {
                slot.hasTrailingFrame = true
                val waitMs = ((minIntervalNs - elapsedNs) / 1_000_000L).coerceIn(8L, 85L)
                slot.handler?.removeCallbacks(slot.trailingFlushRunnable)
                slot.handler?.postDelayed(slot.trailingFlushRunnable, waitMs)
                return
            }
            slot.hasTrailingFrame = false
            slot.handler?.removeCallbacks(slot.trailingFlushRunnable)
            encodeAndWrite(slot, clean)
        } catch (_: Throwable) {
        } finally {
            try { image.close() } catch (_: Exception) {}
        }
    }

    private fun encodeAndWrite(slot: VdSlot, bmp: Bitmap) {
        if (!slot.active.get() || bmp.isRecycled) return
        slot.jpegBuffer.reset()
        bmp.compress(Bitmap.CompressFormat.JPEG, slot.jpegQuality.coerceIn(50, 96), slot.jpegBuffer)
        val bytes = slot.jpegBuffer.toByteArray()
        slot.lastFrameNs = System.nanoTime()
        slot.lastSentMs = System.currentTimeMillis()
        slot.lastJpegBytes = bytes
        writeFramePacket(slot.slotId, bmp.width, bmp.height, bytes)
    }

    private fun writeFramePacket(slotId: Int, w: Int, h: Int, jpeg: ByteArray) {
        synchronized(writeLock) {
            val out = frameOut ?: return
            try {
                out.writeInt(MAGIC_FRM)
                out.writeInt(slotId)
                out.writeInt(w)
                out.writeInt(h)
                out.writeInt(jpeg.size)
                out.write(jpeg)
                out.flush()
            } catch (_: Throwable) {
                // Pipe closed by app -> immediately release all VirtualDisplays!
                stopAllDisplays()
            }
        }
    }

    private fun initReflectionSafely() {
        try {
            val imCls = try {
                Class.forName("android.hardware.input.InputManagerGlobal")
            } catch (_: ClassNotFoundException) {
                android.hardware.input.InputManager::class.java
            }
            inputManagerObj = imCls.getDeclaredMethod("getInstance").invoke(null)
            injectInputMethod = inputManagerObj?.javaClass?.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            setDisplayIdMethod = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
        } catch (_: Throwable) {}
    }

    private fun injectEventOnVd(vdId: Int, ev: InputEvent) {
        try {
            setDisplayIdMethod?.invoke(ev, vdId)
            injectInputMethod?.invoke(inputManagerObj, ev, 0)
        } catch (_: Throwable) {}
    }

    companion object {
        const val MAGIC_FRM = 0x46524D45 // "FRME"
        const val MAX_SLOTS = 4
        private val PKG_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
        private val ACT_REGEX = Regex("^[a-zA-Z0-9_.$]+$")
    }
}
