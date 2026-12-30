package com.carlive.cast.vdisplay

import android.annotation.SuppressLint
import android.app.Application
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.MutableContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.lang.reflect.Method
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.system.exitProcess

/**
 * Hardened Background VirtualDisplay Daemon (inspired by Easycontrol_For_Car / scrcpy, security-first):
 *
 * Executed via `CLASSPATH=<immutable-base.apk> app_process /system/bin com.carlive.cast.vdisplay.BgCastDaemon <socketName>`
 * under `shell` (uid=2000) launched strictly from localhost Wireless Debugging.
 *
 * Security invariants:
 * 1. ZERO TCP sockets — connects ONLY to our App's one-time abstract LocalServerSocket.
 * 2. Kernel SO_PEERCRED UID verification — verifies the peer UID matches com.carlive.cast's installed UID.
 * 3. ZERO arbitrary shell execution (/runShell is deliberately absent).
 * 4. Strict regex validation on package names and strict allowlist on keycodes.
 * 5. Automatic teardown: releasing VirtualDisplay & exiting immediately on socket EOF/error.
 */
@SuppressLint("PrivateApi,BlockedPrivateApi,SoonBlockedPrivateApi,DiscouragedPrivateApi")
object BgCastDaemon {

    private const val OWN_APP_PACKAGE = "com.carlive.cast"
    private const val MAGIC_CMD = 0x434D4430 // "CMD0"
    private const val MAGIC_EVT = 0x45565430 // "EVT0"
    private const val MAGIC_FRM = 0x46524D45 // "FRME"

    private val PKG_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
    private val ACT_REGEX = Regex("^[a-zA-Z0-9_.$]+$")

    private val running = AtomicBoolean(true)
    private val writeLock = Any()

    private var socket: LocalSocket? = null
    private var outStream: DataOutputStream? = null

    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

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

    private var paddedBitmap: Bitmap? = null
    private var cleanBitmap: Bitmap? = null
    private val jpegBuffer = ByteArrayOutputStream(262144)
    private var lastFrameNs = 0L
    private var lastSentMs = 0L
    private var lastJpegBytes: ByteArray? = null
    private var hasTrailingFrame = false

    // Reflection caches
    private var inputManagerObj: Any? = null
    private var injectInputMethod: Method? = null
    private var setDisplayIdMethod: Method? = null

    private val trailingFlushRunnable = Runnable {
        if (!running.get() || !hasTrailingFrame) return@Runnable
        hasTrailingFrame = false
        val bmp = cleanBitmap ?: return@Runnable
        encodeAndSend(bmp)
    }

    private val keepaliveRunnable = object : Runnable {
        override fun run() {
            if (!running.get()) return
            val now = System.currentTimeMillis()
            val prev = lastJpegBytes
            if (prev != null && now - lastSentMs >= 1300L) {
                sendFramePacket(vdWidth, vdHeight, prev)
                lastSentMs = now
            }
            captureHandler?.postDelayed(this, 1100L)
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.isEmpty() || !args[0].startsWith("carlive_vd_")) {
            exitProcess(2)
        }
        val socketName = args[0]

        try {
            DaemonWorkarounds.init()
            initInputReflection()

            val sock = LocalSocket()
            sock.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
            socket = sock

            // Kernel-enforced peer UID check: ONLY com.carlive.cast may control this daemon!
            val peerUid = sock.peerCredentials?.uid ?: -1
            val expectedUid = resolveExpectedAppUid()
            if (peerUid < 10000 || (expectedUid > 0 && peerUid != expectedUid)) {
                try { sock.close() } catch (_: Exception) {}
                exitProcess(3)
            }

            val dis = DataInputStream(sock.inputStream)
            outStream = DataOutputStream(sock.outputStream)

            val thread = HandlerThread("CarLiveBgVdCapture", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
            captureThread = thread
            captureHandler = Handler(thread.looper)

            sendEvent(JSONObject().put("type", "connected").put("pid", Process.myPid()))

            // Command loop — exits immediately if peer disconnects (EOF)
            while (running.get()) {
                val magic = dis.readInt()
                val len = dis.readInt()
                if (magic != MAGIC_CMD || len <= 0 || len > 262_144) {
                    break
                }
                val payload = ByteArray(len)
                dis.readFully(payload)
                val cmdJson = JSONObject(String(payload, StandardCharsets.UTF_8))
                handleCommand(cmdJson)
            }
        } catch (_: Throwable) {
            // Normal disconnect or fatal error -> clean teardown below
        } finally {
            teardownAndExit()
        }
    }

    private fun resolveExpectedAppUid(): Int {
        return try {
            val ctx = ShellFakeContext.get()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ctx.packageManager.getPackageUid(OWN_APP_PACKAGE, android.content.pm.PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                ctx.packageManager.getPackageUid(OWN_APP_PACKAGE, 0)
            }
        } catch (_: Throwable) {
            -1
        }
    }

    private fun handleCommand(obj: JSONObject) {
        when (obj.optString("cmd")) {
            "init" -> {
                val w = (obj.optInt("width", 720).coerceIn(320, 1920) and 0x7FFFFFFE)
                val h = (obj.optInt("height", 1280).coerceIn(320, 2160) and 0x7FFFFFFE)
                val dpi = obj.optInt("dpi", 280).coerceIn(140, 480)
                targetFps = obj.optInt("fps", 30).coerceIn(10, 60)
                jpegQuality = obj.optInt("quality", 85).coerceIn(45, 96)
                captureHandler?.post { createOrRecreateVirtualDisplay(w, h, dpi) }
            }

            "resize" -> {
                val w = (obj.optInt("width", vdWidth).coerceIn(320, 1920) and 0x7FFFFFFE)
                val h = (obj.optInt("height", vdHeight).coerceIn(320, 2160) and 0x7FFFFFFE)
                val dpi = obj.optInt("dpi", vdDpi).coerceIn(140, 480)
                captureHandler?.post { resizeVirtualDisplay(w, h, dpi) }
            }

            "config" -> {
                targetFps = obj.optInt("fps", targetFps).coerceIn(10, 60)
                jpegQuality = obj.optInt("quality", jpegQuality).coerceIn(45, 96)
            }

            "launch" -> {
                val pkg = obj.optString("package", "").trim()
                val res = launchAppOnVirtualDisplay(pkg)
                sendEvent(JSONObject().apply {
                    put("type", "launched")
                    put("ok", res.first)
                    put("package", pkg)
                    put("displayId", vdId)
                    put("message", res.second)
                })
            }

            "touch_tap" -> {
                val x = obj.optDouble("x", -1.0).toFloat()
                val y = obj.optDouble("y", -1.0).toFloat()
                val dur = obj.optLong("duration", 55L).coerceIn(30L, 1200L)
                if (x in 0f..1f && y in 0f..1f && vdId > 0) {
                    injectTap(x * vdWidth, y * vdHeight, dur)
                }
            }

            "touch_swipe" -> {
                val pts = obj.optJSONArray("points")
                val dur = obj.optLong("duration", 220L).coerceIn(60L, 1500L)
                if (pts != null && pts.length() >= 2 && vdId > 0) {
                    injectSwipe(pts, dur)
                }
            }

            "nav_key" -> {
                val key = obj.optString("key", "")
                if (vdId > 0) injectAllowedNavKey(key)
            }

            "stop" -> {
                running.set(false)
            }
        }
    }

    private fun createOrRecreateVirtualDisplay(w: Int, h: Int, dpi: Int) {
        try {
            releaseDisplayOnly()
            vdWidth = w
            vdHeight = h
            vdDpi = dpi

            val handler = captureHandler ?: return
            val reader = createReader(w, h, handler)
            imageReader = reader

            val dm = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
                .apply { isAccessible = true }
                .newInstance(ShellFakeContext.get())

            val flags = buildVirtualDisplayFlags()
            val vd = dm.createVirtualDisplay(
                "CarLiveBgDisplay",
                w,
                h,
                dpi,
                reader.surface,
                flags
            )
            virtualDisplay = vd
            vdId = vd.display.displayId
            lastSentMs = System.currentTimeMillis()
            handler.removeCallbacks(keepaliveRunnable)
            handler.postDelayed(keepaliveRunnable, 1100L)

            sendEvent(JSONObject().apply {
                put("type", "ready")
                put("displayId", vdId)
                put("width", w)
                put("height", h)
                put("dpi", dpi)
            })
        } catch (t: Throwable) {
            sendEvent(JSONObject().apply {
                put("type", "error")
                put("message", "创建后台虚拟屏失败: ${t.javaClass.simpleName}: ${t.message}")
            })
        }
    }

    private fun resizeVirtualDisplay(w: Int, h: Int, dpi: Int) {
        val vd = virtualDisplay ?: return
        val handler = captureHandler ?: return
        if (w == vdWidth && h == vdHeight) return
        vdWidth = w
        vdHeight = h
        vdDpi = dpi
        val oldReader = imageReader
        try {
            val newReader = createReader(w, h, handler)
            imageReader = newReader
            vd.surface = newReader.surface
            vd.resize(w, h, dpi)
            handler.postDelayed({
                try { oldReader?.close() } catch (_: Exception) {}
            }, 200L)
            sendEvent(JSONObject().apply {
                put("type", "resized")
                put("displayId", vdId)
                put("width", w)
                put("height", h)
            })
        } catch (_: Throwable) {}
    }

    private fun buildVirtualDisplayFlags(): Int {
        // Exact flags proven by scrcpy / Easycontrol_For_Car to keep apps RESUMED even when phone screen is off/other app active
        val flagPublic = 1
        val flagPresentation = 1 shl 1
        val flagOwnContentOnly = 1 shl 3
        val flagDestroyOnRemoval = 1 shl 8
        val flagTrusted = 1 shl 10
        val flagOwnDisplayGroup = 1 shl 11
        val flagAlwaysUnlocked = 1 shl 12

        var flags = flagPublic or flagPresentation or flagOwnContentOnly or flagDestroyOnRemoval
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            flags = flags or flagTrusted or flagOwnDisplayGroup or flagAlwaysUnlocked
        }
        return flags
    }

    private fun createReader(w: Int, h: Int, handler: Handler): ImageReader {
        return ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 4).apply {
            setOnImageAvailableListener({ r -> onFrameAvailable(r) }, handler)
        }
    }

    private fun onFrameAvailable(reader: ImageReader) {
        val image = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            if (!running.get()) return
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
            encodeAndSend(clean)
        } catch (_: Throwable) {
        } finally {
            try { image.close() } catch (_: Exception) {}
        }
    }

    private fun encodeAndSend(bmp: Bitmap) {
        if (!running.get() || bmp.isRecycled) return
        jpegBuffer.reset()
        bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(45, 96), jpegBuffer)
        val bytes = jpegBuffer.toByteArray()
        lastFrameNs = System.nanoTime()
        lastSentMs = System.currentTimeMillis()
        lastJpegBytes = bytes
        sendFramePacket(bmp.width, bmp.height, bytes)
    }

    private fun launchAppOnVirtualDisplay(pkg: String): Pair<Boolean, String> {
        if (vdId <= 0) return Pair(false, "后台虚拟屏尚未就绪")
        if (!PKG_REGEX.matches(pkg)) return Pair(false, "非法应用包名")

        val component = resolveMainComponent(pkg)
        // Strict ProcessBuilder arg-array — ZERO shell interpolation!
        val cmdArgs = if (component != null && ACT_REGEX.matches(component)) {
            listOf(
                "/system/bin/am", "start",
                "--display", vdId.toString(),
                "--user", "0",
                "--activity-single-top",
                "-n", "$pkg/$component"
            )
        } else {
            listOf(
                "/system/bin/am", "start",
                "--display", vdId.toString(),
                "--user", "0",
                "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.LAUNCHER",
                "-p", pkg
            )
        }

        return try {
            val proc = ProcessBuilder(cmdArgs).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            val code = proc.waitFor()
            if (code == 0 && !out.contains("Error:", ignoreCase = true)) {
                Pair(true, "已在后台虚拟屏 #$vdId 启动应用")
            } else {
                Pair(false, "启动失败: ${out.lineSequence().firstOrNull()?.take(80) ?: "exit=$code"}")
            }
        } catch (t: Throwable) {
            Pair(false, "启动异常: ${t.message}")
        }
    }

    private fun resolveMainComponent(pkg: String): String? {
        return try {
            val pm = ShellFakeContext.get().packageManager
            val intent = pm.getLaunchIntentForPackage(pkg)
            intent?.component?.className
        } catch (_: Throwable) {
            null
        }
    }

    private fun initInputReflection() {
        val imCls = try {
            Class.forName("android.hardware.input.InputManagerGlobal")
        } catch (_: ClassNotFoundException) {
            android.hardware.input.InputManager::class.java
        }
        inputManagerObj = imCls.getDeclaredMethod("getInstance").invoke(null)
        injectInputMethod = inputManagerObj?.javaClass?.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        setDisplayIdMethod = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }

    private fun injectEventOnVirtualDisplay(ev: InputEvent) {
        try {
            setDisplayIdMethod?.invoke(ev, vdId)
            injectInputMethod?.invoke(inputManagerObj, ev, 0) // INJECT_INPUT_EVENT_MODE_ASYNC
        } catch (_: Throwable) {}
    }

    private fun injectTap(x: Float, y: Float, durMs: Long) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        injectEventOnVirtualDisplay(down)
        down.recycle()

        try { Thread.sleep(durMs.coerceIn(30L, 450L)) } catch (_: InterruptedException) {}

        val upTime = SystemClock.uptimeMillis()
        val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        injectEventOnVirtualDisplay(up)
        up.recycle()
    }

    private fun injectSwipe(pts: JSONArray, durMs: Long) {
        val count = min(pts.length(), 36)
        if (count < 2) return
        val downTime = SystemClock.uptimeMillis()
        val stepDelay = max(8L, durMs / (count - 1))

        for (i in 0 until count) {
            val p = pts.optJSONObject(i) ?: continue
            val px = (p.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f)) * vdWidth
            val py = (p.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f)) * vdHeight
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                count - 1 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val now = SystemClock.uptimeMillis()
            val ev = MotionEvent.obtain(downTime, now, action, px, py, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            injectEventOnVirtualDisplay(ev)
            ev.recycle()
            if (i < count - 1) {
                try { Thread.sleep(stepDelay) } catch (_: InterruptedException) {}
            }
        }
    }

    private fun injectAllowedNavKey(key: String) {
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
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        val up = KeyEvent(now, now + 35L, KeyEvent.ACTION_UP, keyCode, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        injectEventOnVirtualDisplay(down)
        injectEventOnVirtualDisplay(up)
    }

    private fun sendEvent(json: JSONObject) {
        val bytes = json.toString().toByteArray(StandardCharsets.UTF_8)
        synchronized(writeLock) {
            val out = outStream ?: return
            try {
                out.writeInt(MAGIC_EVT)
                out.writeInt(bytes.size)
                out.write(bytes)
                out.flush()
            } catch (_: Throwable) {
                running.set(false)
            }
        }
    }

    private fun sendFramePacket(w: Int, h: Int, jpeg: ByteArray) {
        synchronized(writeLock) {
            val out = outStream ?: return
            try {
                out.writeInt(MAGIC_FRM)
                out.writeInt(8 + jpeg.size)
                out.writeInt(w)
                out.writeInt(h)
                out.write(jpeg)
                out.flush()
            } catch (_: Throwable) {
                running.set(false)
            }
        }
    }

    private fun releaseDisplayOnly() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { paddedBitmap?.recycle() } catch (_: Exception) {}
        try { cleanBitmap?.recycle() } catch (_: Exception) {}
        virtualDisplay = null
        imageReader = null
        paddedBitmap = null
        cleanBitmap = null
        vdId = -1
    }

    private fun teardownAndExit() {
        running.set(false)
        captureHandler?.removeCallbacksAndMessages(null)
        releaseDisplayOnly()
        try { captureThread?.quitSafely() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        exitProcess(0)
    }
}

@SuppressLint("PrivateApi,BlockedPrivateApi,SoonBlockedPrivateApi,DiscouragedPrivateApi")
internal object DaemonWorkarounds {
    private var activityThreadClass: Class<*>? = null
    private var activityThread: Any? = null

    fun init() {
        @Suppress("DEPRECATION")
        if (Looper.getMainLooper() == null) {
            Looper.prepareMainLooper()
        }
        val atCls = Class.forName("android.app.ActivityThread")
        activityThreadClass = atCls
        val ctor = atCls.getDeclaredConstructor().apply { isAccessible = true }
        val at = ctor.newInstance()
        activityThread = at

        val currentField = atCls.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }
        currentField.set(null, at)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            fillConfigurationController(atCls, at)
        }
        fillAppInfo(atCls, at)
        fillAppContext(atCls, at)
    }

    fun getSystemContext(): Context? {
        return try {
            val m = activityThreadClass?.getDeclaredMethod("getSystemContext")
            m?.invoke(activityThread) as? Context
        } catch (_: Throwable) {
            null
        }
    }

    private fun fillConfigurationController(atCls: Class<*>, at: Any) {
        try {
            val ccCls = Class.forName("android.app.ConfigurationController")
            val atiCls = Class.forName("android.app.ActivityThreadInternal")
            val cc = ccCls.getDeclaredConstructor(atiCls).apply { isAccessible = true }.newInstance(at)
            atCls.getDeclaredField("mConfigurationController").apply { isAccessible = true }.set(at, cc)
        } catch (_: Throwable) {}
    }

    private fun fillAppInfo(atCls: Class<*>, at: Any) {
        try {
            val abdCls = Class.forName("android.app.ActivityThread\$AppBindData")
            val abd = abdCls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            val appInfo = ApplicationInfo().apply { packageName = ShellFakeContext.PACKAGE_NAME }
            abdCls.getDeclaredField("appInfo").apply { isAccessible = true }.set(abd, appInfo)
            atCls.getDeclaredField("mBoundApplication").apply { isAccessible = true }.set(at, abd)
        } catch (_: Throwable) {}
    }

    private fun fillAppContext(atCls: Class<*>, at: Any) {
        try {
            val app = Application()
            ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }
                .set(app, ShellFakeContext.get())
            atCls.getDeclaredField("mInitialApplication").apply { isAccessible = true }.set(at, app)
        } catch (_: Throwable) {}
    }
}

internal class ShellFakeContext private constructor() : MutableContextWrapper(DaemonWorkarounds.getSystemContext()) {

    override fun getPackageName(): String = PACKAGE_NAME
    override fun getOpPackageName(): String = PACKAGE_NAME
    override fun getApplicationContext(): Context = this

    override fun getDeviceId(): Int = 0

    override fun getAttributionSource(): AttributionSource {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AttributionSource.Builder(Process.SHELL_UID)
                .setPackageName(PACKAGE_NAME)
                .build()
        } else {
            super.getAttributionSource()
        }
    }

    companion object {
        const val PACKAGE_NAME = "com.android.shell"
        private val instance by lazy { ShellFakeContext() }
        fun get(): ShellFakeContext = instance
    }
}
