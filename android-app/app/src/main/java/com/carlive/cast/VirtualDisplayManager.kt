package com.carlive.cast

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Manages Xiaomi-Interconnectivity-style independent background VirtualDisplay casting via Shizuku.
 * Renders apps on an isolated secondary display (displayId > 0) whose exact dimensions dynamically resize
 * to match the car browser's dragged/resized window, with independent touch injection (never touches Display 0!).
 */
class VirtualDisplayManager(
    private val context: Context,
    private val onStateChanged: () -> Unit
) {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private val frameIdGen = AtomicLong(0L)
    val latestFrame = AtomicReference<FramePacket?>(null)
    val frameSignal = Object()

    @Volatile
    private var bridge: IVirtualDisplayBridge? = null

    @Volatile
    var virtualDisplayId: Int = -1
        private set

    @Volatile
    var displayWidth: Int = 720
        private set

    @Volatile
    var displayHeight: Int = 1280
        private set

    @Volatile
    var displayDpi: Int = 320
        private set

    @Volatile
    private var currentConfig = CastConfig()

    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var imageReader: ImageReader? = null
    private var paddedBitmap: Bitmap? = null
    private var cleanBitmap: Bitmap? = null
    private val jpegStream = ByteArrayOutputStream(262144)

    private var lastEncodedNs = 0L
    private var lastPublishedMs = 0L
    private var hasTrailingFrame = false
    private var touchDownTime = 0L

    val isRunning: Boolean
        get() = running.get() && virtualDisplayId > 0

    fun isShizukuAvailable(): Boolean {
        return try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
    }

    fun isShizukuGranted(): Boolean {
        return try {
            Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    fun requestShizukuPermission(requestCode: Int = 2001): Boolean {
        return try {
            if (!Shizuku.pingBinder()) return false
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return true
            Shizuku.requestPermission(requestCode)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(appContext.packageName, ShizukuVirtualDisplayService::class.java.name))
            .daemon(false)
            .processNameSuffix("vdisplay")
            .debuggable(false)
            .version(1)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            bridge = IVirtualDisplayBridge.Stub.asInterface(service)
            if (running.get()) {
                captureHandler?.post { createVirtualSurfaceInternal() }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bridge = null
            virtualDisplayId = -1
            if (running.get()) {
                stop()
            }
        }
    }

    private val trailingFlushRunnable = Runnable {
        if (!running.get() || !hasTrailingFrame) return@Runnable
        hasTrailingFrame = false
        val bmp = cleanBitmap ?: return@Runnable
        encodeAndPublish(bmp)
    }

    private val keepaliveRunnable = object : Runnable {
        override fun run() {
            if (!running.get()) return
            val nowMs = System.currentTimeMillis()
            val existing = latestFrame.get()
            if (existing != null && nowMs - lastPublishedMs >= 1200L) {
                latestFrame.set(existing.copy(id = frameIdGen.incrementAndGet(), timestampMs = nowMs))
                lastPublishedMs = nowMs
                synchronized(frameSignal) { frameSignal.notifyAll() }
            }
            captureHandler?.postDelayed(this, 1000L)
        }
    }

    fun start(
        width: Int,
        height: Int,
        dpi: Int,
        config: CastConfig,
        initialPackage: String? = null,
        onResult: (Boolean, String) -> Unit
    ) {
        if (!isShizukuGranted()) {
            onResult(false, "请先在 Shizuku 中授权本应用，才能开启独立后台虚拟屏")
            return
        }
        currentConfig = config
        displayWidth = (width and 0x7FFFFFFE).coerceIn(360, 1920)
        displayHeight = (height and 0x7FFFFFFE).coerceIn(360, 1920)
        displayDpi = dpi.coerceIn(160, 440)
        pendingInitialPackage = initialPackage
        pendingStartCallback = onResult

        if (!running.compareAndSet(false, true)) {
            onResult(true, "后台独立虚拟屏已在运行")
            return
        }

        val thread = HandlerThread("CarLiveVirtualDisplay").apply { start() }
        captureThread = thread
        captureHandler = Handler(thread.looper)

        if (bridge != null) {
            captureHandler?.post { createVirtualSurfaceInternal() }
        } else {
            try {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
            } catch (e: Throwable) {
                running.set(false)
                onResult(false, "绑定 Shizuku 虚拟屏服务失败：${e.message}")
            }
        }
    }

    @Volatile
    private var pendingInitialPackage: String? = null

    @Volatile
    private var pendingStartCallback: ((Boolean, String) -> Unit)? = null

    private fun createVirtualSurfaceInternal() {
        val svc = bridge ?: return
        val handler = captureHandler ?: return
        val reader = createReader(displayWidth, displayHeight, handler)
        imageReader = reader
        val did = try {
            svc.createDisplay(displayWidth, displayHeight, displayDpi, reader.surface)
        } catch (_: Throwable) {
            -1
        }
        if (did <= 0) {
            val cb = pendingStartCallback
            pendingStartCallback = null
            stop()
            cb?.invoke(false, "创建独立后台虚拟屏失败（请确认 Shizuku 运行正常）")
            return
        }
        virtualDisplayId = did
        lastPublishedMs = System.currentTimeMillis()
        handler.postDelayed(keepaliveRunnable, 1000L)

        // Launch an initial app or first installed CarLink/Nav app onto the virtual display so it's immediately populated!
        val pkg = pendingInitialPackage
            ?: CarLinkLauncher.scanApps(appContext).firstOrNull { it.installed }?.packageName
        if (!pkg.isNullOrBlank()) {
            try { svc.launchPackageOnDisplay(pkg) } catch (_: Throwable) {}
        }

        val cb = pendingStartCallback
        pendingStartCallback = null
        cb?.invoke(true, "独立后台虚拟屏已开启 (Display #$did · ${displayWidth}×${displayHeight})")
        onStateChanged()
    }

    fun updateConfig(config: CastConfig) {
        currentConfig = config
    }

    fun resizeToViewport(widthPx: Int, heightPx: Int) {
        if (!isRunning) return
        val targetW = (widthPx and 0x7FFFFFFE).coerceIn(360, 1920)
        val targetH = (heightPx and 0x7FFFFFFE).coerceIn(360, 1920)
        if (abs(targetW - displayWidth) < 28 && abs(targetH - displayHeight) < 28) return
        displayWidth = targetW
        displayHeight = targetH

        captureHandler?.let { handler ->
            handler.removeCallbacks(pendingResizeRunnable)
            handler.postDelayed(pendingResizeRunnable, 220L)
        }
    }

    private val pendingResizeRunnable = Runnable {
        if (!isRunning) return@Runnable
        val svc = bridge ?: return@Runnable
        val handler = captureHandler ?: return@Runnable
        val oldReader = imageReader
        try {
            val newReader = createReader(displayWidth, displayHeight, handler)
            imageReader = newReader
            svc.resizeDisplay(displayWidth, displayHeight, displayDpi, newReader.surface)
            handler.postDelayed({ try { oldReader?.close() } catch (_: Exception) {} }, 160L)
            onStateChanged()
        } catch (_: Throwable) {}
    }

    fun launchApp(packageName: String): Boolean {
        if (!isRunning) return false
        return try {
            bridge?.launchPackageOnDisplay(packageName) == true
        } catch (_: Throwable) {
            false
        }
    }

    fun performTap(nx: Float, ny: Float, durationMs: Long = 55L): Boolean {
        if (!isRunning) return false
        val svc = bridge ?: return false
        val px = nx.coerceIn(0f, 1f) * displayWidth
        val py = ny.coerceIn(0f, 1f) * displayHeight
        val downTs = SystemClock.uptimeMillis()
        captureHandler?.post {
            try {
                svc.injectTouch(MotionEvent.ACTION_DOWN, px, py, downTs)
                captureHandler?.postDelayed({
                    try { svc.injectTouch(MotionEvent.ACTION_UP, px, py, downTs) } catch (_: Throwable) {}
                }, durationMs.coerceIn(30L, 1200L))
            } catch (_: Throwable) {}
        }
        return true
    }

    fun performSwipe(points: List<Pair<Float, Float>>, durationMs: Long = 220L): Boolean {
        if (!isRunning || points.size < 2) return false
        val svc = bridge ?: return false
        val handler = captureHandler ?: return false
        val downTs = SystemClock.uptimeMillis()
        val stepDelay = (durationMs.coerceIn(60L, 1200L) / (points.size - 1)).coerceAtLeast(10L)

        handler.post {
            points.forEachIndexed { idx, (nx, ny) ->
                val px = nx.coerceIn(0f, 1f) * displayWidth
                val py = ny.coerceIn(0f, 1f) * displayHeight
                val action = when (idx) {
                    0 -> MotionEvent.ACTION_DOWN
                    points.lastIndex -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                handler.postDelayed({
                    try { svc.injectTouch(action, px, py, downTs) } catch (_: Throwable) {}
                }, idx * stepDelay)
            }
        }
        return true
    }

    fun performNavKey(key: String): Boolean {
        if (!isRunning) return false
        val keyCode = when (key.lowercase()) {
            "back" -> KeyEvent.KEYCODE_BACK
            "home" -> KeyEvent.KEYCODE_HOME
            "recents" -> KeyEvent.KEYCODE_APP_SWITCH
            else -> return false
        }
        captureHandler?.post {
            try { bridge?.injectKey(keyCode) } catch (_: Throwable) {}
        }
        return true
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        val handler = captureHandler
        val thread = captureThread
        val reader = imageReader
        val svc = bridge
        imageReader = null
        captureHandler = null
        captureThread = null
        virtualDisplayId = -1
        latestFrame.set(null)
        hasTrailingFrame = false

        val cleanup = Runnable {
            try { svc?.destroyDisplay() } catch (_: Throwable) {}
            try { reader?.close() } catch (_: Exception) {}
            try { paddedBitmap?.recycle() } catch (_: Exception) {}
            try { cleanBitmap?.recycle() } catch (_: Exception) {}
            paddedBitmap = null
            cleanBitmap = null
            synchronized(frameSignal) { frameSignal.notifyAll() }
            thread?.quitSafely()
        }
        if (handler != null) {
            handler.removeCallbacksAndMessages(null)
            handler.post(cleanup)
        } else {
            cleanup.run()
        }
        onStateChanged()
    }

    private fun createReader(w: Int, h: Int, handler: Handler): ImageReader {
        return ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 4).apply {
            setOnImageAvailableListener({ r -> processImage(r) }, handler)
        }
    }

    private fun processImage(reader: ImageReader) {
        val image = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            if (!running.get()) return
            val w = image.width
            val h = image.height
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val paddedW = w + (rowStride - pixelStride * w) / pixelStride

            var src = paddedBitmap
            if (src == null || src.width != paddedW || src.height != h) {
                src?.recycle()
                src = Bitmap.createBitmap(paddedW, h, Bitmap.Config.ARGB_8888)
                paddedBitmap = src
            }
            buffer.rewind()
            src.copyPixelsFromBuffer(buffer)

            val clean = if (paddedW == w) src else {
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
            val minIntervalNs = 1_000_000_000L / currentConfig.fps.coerceIn(10, 60)
            val elapsed = nowNs - lastEncodedNs
            if (elapsed < minIntervalNs) {
                hasTrailingFrame = true
                val waitMs = ((minIntervalNs - elapsed) / 1_000_000L).coerceIn(8L, 80L)
                captureHandler?.removeCallbacks(trailingFlushRunnable)
                captureHandler?.postDelayed(trailingFlushRunnable, waitMs)
                return
            }
            hasTrailingFrame = false
            captureHandler?.removeCallbacks(trailingFlushRunnable)
            encodeAndPublish(clean)
        } catch (_: Throwable) {
        } finally {
            try { image.close() } catch (_: Exception) {}
        }
    }

    private fun encodeAndPublish(bmp: Bitmap) {
        if (!running.get() || bmp.isRecycled) return
        jpegStream.reset()
        bmp.compress(Bitmap.CompressFormat.JPEG, currentConfig.quality.coerceIn(45, 96), jpegStream)
        val bytes = jpegStream.toByteArray()
        val nowMs = System.currentTimeMillis()
        lastEncodedNs = System.nanoTime()
        lastPublishedMs = nowMs
        latestFrame.set(FramePacket(frameIdGen.incrementAndGet(), bytes, bmp.width, bmp.height, nowMs))
        synchronized(frameSignal) { frameSignal.notifyAll() }
    }
}
