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
import androidx.annotation.Keep
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.lang.reflect.Method
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.system.exitProcess

/**
 * Hardened Shizuku UserService for EasyControl-style Background VirtualDisplay App Streaming.
 *
 * Security invariants:
 * - Bound EXCLUSIVELY to com.carlive.cast via Shizuku authenticated Binder IPC (zero TCP ports, zero ADB 5555).
 * - Frames travel over an anonymous in-memory kernel pipe (ParcelFileDescriptor.createPipe) — zero socket name/path.
 * - ZERO arbitrary shell execution (/runShell does not exist).
 * - Strict package-name regex validation and strict nav-key allowlist.
 * - Automatically tears down VirtualDisplay on stopDisplay(), pipe close, or Shizuku destroy().
 */
@Keep
@SuppressLint("PrivateApi,BlockedPrivateApi,SoonBlockedPrivateApi,DiscouragedPrivateApi")
class ShizukuBgCastService : IBgCastService.Stub {

    private var serviceContext: Context? = null

    private val active = AtomicBoolean(false)
    private val writeLock = Any()
    private val inputExecutor = Executors.newSingleThreadExecutor()

    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var framePfd: ParcelFileDescriptor? = null
    private var frameOut: DataOutputStream? = null

    @Volatile
    private var vdId: Int = -1

    @Volatile
    private var vdWidth: Int = 720

    @Volatile
    private var vdHeight: Int = 1280

    @Volatile
    private var vdDpi: Int = 280

    @Volatile
    private var targetFps: Int = 30

    @Volatile
    private var jpegQuality: Int = 85

    @Volatile
    private var lastErrorMsg: String = ""

    private var paddedBitmap: Bitmap? = null
    private var cleanBitmap: Bitmap? = null
    private val jpegBuffer = ByteArrayOutputStream(262144)
    private var lastFrameNs = 0L
    private var lastSentMs = 0L
    private var lastJpegBytes: ByteArray? = null
    private var hasTrailingFrame = false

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

    private val trailingFlushRunnable = Runnable {
        if (!active.get() || !hasTrailingFrame) return@Runnable
        hasTrailingFrame = false
        val bmp = cleanBitmap ?: return@Runnable
        encodeAndWrite(bmp)
    }

    private val keepaliveRunnable = object : Runnable {
        override fun run() {
            if (!active.get()) return
            val now = System.currentTimeMillis()
            val prev = lastJpegBytes
            if (prev != null && now - lastSentMs >= 1300L) {
                writeFramePacket(vdWidth, vdHeight, prev)
                lastSentMs = now
            }
            captureHandler?.postDelayed(this, 1100L)
        }
    }

    override fun destroy() {
        stopDisplay()
        try { inputExecutor.shutdownNow() } catch (_: Exception) {}
        exitProcess(0)
    }

    override fun getLastError(): String = lastErrorMsg

    override fun startDisplay(
        frameWriteFd: ParcelFileDescriptor?,
        width: Int,
        height: Int,
        dpi: Int,
        fps: Int,
        quality: Int
    ): Int {
        if (frameWriteFd == null) {
            lastErrorMsg = "缺少视频帧通道"
            return -1
        }
        stopDisplay()
        lastErrorMsg = ""

        val w = (width.coerceIn(320, 1920) and 0x7FFFFFFE)
        val h = (height.coerceIn(320, 2160) and 0x7FFFFFFE)
        val d = dpi.coerceIn(140, 480)
        vdWidth = w
        vdHeight = h
        vdDpi = d
        targetFps = fps.coerceIn(10, 60)
        jpegQuality = quality.coerceIn(45, 96)

        framePfd = frameWriteFd
        frameOut = DataOutputStream(BufferedOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(frameWriteFd), 65536))

        val thread = HandlerThread("CarLiveShizukuVd", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        captureThread = thread
        val handler = Handler(thread.looper)
        captureHandler = handler

        val latch = CountDownLatch(1)
        handler.post {
            try {
                val uidCtx = resolveUidMatchedContext()
                val dm = createDisplayManager(uidCtx)

                val reader = createReader(w, h, handler)
                imageReader = reader
                val vd = createVirtualDisplayWithFallback(dm, w, h, d, reader.surface)
                virtualDisplay = vd
                vdId = vd.display.displayId
                active.set(true)
                lastSentMs = System.currentTimeMillis()
                handler.postDelayed(keepaliveRunnable, 1100L)
            } catch (t: Throwable) {
                val root = unwrapThrowable(t)
                lastErrorMsg = "创建后台虚拟屏失败: ${root.javaClass.simpleName}: ${root.message}"
                vdId = -1
                active.set(false)
            } finally {
                latch.countDown()
            }
        }

        try { latch.await(4000L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
        if (vdId <= 0) {
            stopDisplay()
            return -1
        }
        return vdId
    }

    override fun launchApp(packageName: String?): String {
        val pkg = (packageName ?: "").trim()
        if (vdId <= 0 || !active.get()) return "ERR:后台虚拟屏尚未启动"
        if (!PKG_REGEX.matches(pkg)) return "ERR:非法应用包名"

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

    override fun resizeDisplay(width: Int, height: Int, dpi: Int) {
        if (!active.get()) return
        val w = (width.coerceIn(320, 1920) and 0x7FFFFFFE)
        val h = (height.coerceIn(320, 2160) and 0x7FFFFFFE)
        val d = dpi.coerceIn(140, 480)
        captureHandler?.post {
            val vd = virtualDisplay ?: return@post
            val handler = captureHandler ?: return@post
            if (w == vdWidth && h == vdHeight) return@post
            vdWidth = w
            vdHeight = h
            vdDpi = d
            val oldReader = imageReader
            try {
                val newReader = createReader(w, h, handler)
                imageReader = newReader
                vd.surface = newReader.surface
                vd.resize(w, h, d)
                handler.postDelayed({
                    try { oldReader?.close() } catch (_: Exception) {}
                }, 200L)
            } catch (_: Throwable) {}
        }
    }

    override fun updateConfig(fps: Int, quality: Int) {
        targetFps = fps.coerceIn(10, 60)
        jpegQuality = quality.coerceIn(45, 96)
    }

    override fun injectTap(normX: Float, normY: Float, durationMs: Long) {
        if (!active.get() || vdId <= 0) return
        val x = normX.coerceIn(0f, 1f) * vdWidth
        val y = normY.coerceIn(0f, 1f) * vdHeight
        val dur = durationMs.coerceIn(30L, 600L)
        inputExecutor.execute {
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            injectEventOnVd(down)
            down.recycle()

            try { Thread.sleep(dur) } catch (_: InterruptedException) {}

            val upTime = SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            injectEventOnVd(up)
            up.recycle()
        }
    }

    override fun injectSwipe(xs: FloatArray?, ys: FloatArray?, durationMs: Long) {
        if (!active.get() || vdId <= 0 || xs == null || ys == null) return
        val count = min(min(xs.size, ys.size), 36)
        if (count < 2) return
        val dur = durationMs.coerceIn(60L, 1500L)
        inputExecutor.execute {
            val downTime = SystemClock.uptimeMillis()
            val stepDelay = max(8L, dur / (count - 1))
            for (i in 0 until count) {
                val px = xs[i].coerceIn(0f, 1f) * vdWidth
                val py = ys[i].coerceIn(0f, 1f) * vdHeight
                val action = when (i) {
                    0 -> MotionEvent.ACTION_DOWN
                    count - 1 -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                val now = SystemClock.uptimeMillis()
                val ev = MotionEvent.obtain(downTime, now, action, px, py, 0).apply {
                    source = InputDevice.SOURCE_TOUCHSCREEN
                }
                injectEventOnVd(ev)
                ev.recycle()
                if (i < count - 1) {
                    try { Thread.sleep(stepDelay) } catch (_: InterruptedException) {}
                }
            }
        }
    }

    override fun injectNavKey(key: String?) {
        if (!active.get() || vdId <= 0 || key.isNullOrBlank()) return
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
            injectEventOnVd(down)
            injectEventOnVd(up)
        }
    }

    override fun stopDisplay() {
        active.set(false)
        vdId = -1
        val handler = captureHandler
        val thread = captureThread
        val vd = virtualDisplay
        val reader = imageReader
        val out = frameOut
        val pfd = framePfd

        captureHandler = null
        captureThread = null
        virtualDisplay = null
        imageReader = null
        frameOut = null
        framePfd = null
        lastJpegBytes = null
        hasTrailingFrame = false

        val cleanup = Runnable {
            try { vd?.release() } catch (_: Exception) {}
            try { reader?.close() } catch (_: Exception) {}
            try { paddedBitmap?.recycle() } catch (_: Exception) {}
            try { cleanBitmap?.recycle() } catch (_: Exception) {}
            paddedBitmap = null
            cleanBitmap = null
            synchronized(writeLock) {
                try { out?.close() } catch (_: Exception) {}
                try { pfd?.close() } catch (_: Exception) {}
            }
            try { thread?.quitSafely() } catch (_: Exception) {}
        }

        if (handler != null) {
            handler.removeCallbacksAndMessages(null)
            handler.post(cleanup)
        } else {
            cleanup.run()
        }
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
     * Shizuku UserService runs as shell (UID 2000) or root (UID 0), whereas Shizuku's injected
     * Context has packageName="com.carlive.cast" (and systemMain has "android").
     * DisplayManagerService enforces validatePackageName(callingUid, packageName), so we MUST
     * present a Context whose packageName/opPackageName/AttributionSource matches Process.myUid().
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
        // Construct DisplayManager directly with uidCtx so mContext.getPackageName() is guaranteed
        // to return the UID-matched package (e.g. "com.android.shell"), not the unwrapped ContextImpl.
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
        w: Int,
        h: Int,
        dpi: Int,
        surface: android.view.Surface
    ): VirtualDisplay {
        var lastError: Throwable? = null
        for (flags in buildVirtualDisplayFlagTiers()) {
            try {
                val vd = dm.createVirtualDisplay(
                    "CarLiveBgDisplay",
                    w,
                    h,
                    dpi,
                    surface,
                    flags
                )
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
        while (cur is java.lang.reflect.InvocationTargetException && cur.targetException != null) {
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
        val flagPublic = 1 // VIRTUAL_DISPLAY_FLAG_PUBLIC
        val flagPresentation = 1 shl 1 // VIRTUAL_DISPLAY_FLAG_PRESENTATION
        val flagOwnContentOnly = 1 shl 3 // VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        val flagSupportsTouch = 1 shl 6 // VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH
        val flagRotatesWithContent = 1 shl 7 // VIRTUAL_DISPLAY_FLAG_ROTATES_WITH_CONTENT
        val flagDestroyOnRemoval = 1 shl 8 // VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL
        val flagTrusted = 1 shl 10 // VIRTUAL_DISPLAY_FLAG_TRUSTED
        val flagOwnDisplayGroup = 1 shl 11 // VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP
        val flagAlwaysUnlocked = 1 shl 12 // VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED
        val flagTouchFeedbackDisabled = 1 shl 13 // VIRTUAL_DISPLAY_FLAG_TOUCH_FEEDBACK_DISABLED

        val interactiveBase = flagPublic or flagPresentation or flagOwnContentOnly or
            flagSupportsTouch or flagRotatesWithContent or flagDestroyOnRemoval

        val tiers = mutableListOf<Int>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Tier 1: Full independent always-unlocked display (keeps apps running while phone locked)
            tiers.add(
                interactiveBase or flagTrusted or flagOwnDisplayGroup or
                    flagAlwaysUnlocked or flagTouchFeedbackDisabled
            )
            // Tier 2: Trusted + independent display group (when ADD_ALWAYS_UNLOCKED_DISPLAY is denied)
            tiers.add(interactiveBase or flagTrusted or flagOwnDisplayGroup)
            // Tier 3: Trusted virtual display only
            tiers.add(interactiveBase or flagTrusted)
        }
        // Tier 4: Public interactive virtual display (Android 15 QPR2+/16 when ADD_TRUSTED_DISPLAY is restricted for shell)
        tiers.add(interactiveBase)
        // Tier 5: Minimal compatible public virtual display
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

    private fun createReader(w: Int, h: Int, handler: Handler): ImageReader {
        return ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 4).apply {
            setOnImageAvailableListener({ r -> onFrameAvailable(r) }, handler)
        }
    }

    private fun onFrameAvailable(reader: ImageReader) {
        val image = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            if (!active.get()) return
            val w = image.width
            val h = image.height
            val plane = image.planes[0]
            val buf = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val paddedW = w + (rowStride - pixelStride * w) / pixelStride

            var src = paddedBitmap
            if (src == null || src.width != paddedW || src.height != h) {
                src?.recycle()
                src = Bitmap.createBitmap(paddedW, h, Bitmap.Config.ARGB_8888)
                paddedBitmap = src
            }
            buf.rewind()
            src.copyPixelsFromBuffer(buf)

            val clean = if (paddedW == w) {
                src
            } else {
                var crop = cleanBitmap
                if (crop == null || crop === src || crop.width != w || crop.height != h) {
                    if (crop != null && crop !== src) crop.recycle()
                    crop = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                }
                Canvas(crop).drawBitmap(src, 0f, 0f, null)
                crop
            }
            cleanBitmap = clean

            val nowNs = System.nanoTime()
            val minIntervalNs = 1_000_000_000L / targetFps.coerceIn(10, 60)
            val elapsedNs = nowNs - lastFrameNs
            if (elapsedNs < minIntervalNs) {
                hasTrailingFrame = true
                val waitMs = ((minIntervalNs - elapsedNs) / 1_000_000L).coerceIn(8L, 80L)
                captureHandler?.removeCallbacks(trailingFlushRunnable)
                captureHandler?.postDelayed(trailingFlushRunnable, waitMs)
                return
            }
            hasTrailingFrame = false
            captureHandler?.removeCallbacks(trailingFlushRunnable)
            encodeAndWrite(clean)
        } catch (_: Throwable) {
        } finally {
            try { image.close() } catch (_: Exception) {}
        }
    }

    private fun encodeAndWrite(bmp: Bitmap) {
        if (!active.get() || bmp.isRecycled) return
        jpegBuffer.reset()
        bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(45, 96), jpegBuffer)
        val bytes = jpegBuffer.toByteArray()
        lastFrameNs = System.nanoTime()
        lastSentMs = System.currentTimeMillis()
        lastJpegBytes = bytes
        writeFramePacket(bmp.width, bmp.height, bytes)
    }

    private fun writeFramePacket(w: Int, h: Int, jpeg: ByteArray) {
        synchronized(writeLock) {
            val out = frameOut ?: return
            try {
                out.writeInt(MAGIC_FRM)
                out.writeInt(w)
                out.writeInt(h)
                out.writeInt(jpeg.size)
                out.write(jpeg)
                out.flush()
            } catch (_: Throwable) {
                // Pipe closed by app -> immediately release VirtualDisplay!
                stopDisplay()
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

    private fun injectEventOnVd(ev: InputEvent) {
        try {
            setDisplayIdMethod?.invoke(ev, vdId)
            injectInputMethod?.invoke(inputManagerObj, ev, 0)
        } catch (_: Throwable) {}
    }

    companion object {
        const val MAGIC_FRM = 0x46524D45 // "FRME"
        private val PKG_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
        private val ACT_REGEX = Regex("^[a-zA-Z0-9_.$]+$")
    }
}
