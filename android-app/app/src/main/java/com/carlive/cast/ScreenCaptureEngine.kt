package com.carlive.cast

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class FramePacket(
    val id: Long,
    val jpeg: ByteArray,
    val width: Int,
    val height: Int,
    val timestampMs: Long
)

/**
 * Anti-freeze Screen Capture Engine for Android 8 - 15 (including Xiaomi HyperOS / Huawei / OPPO / vivo):
 * 1. Keeps VirtualDisplay + ImageReader (maxImages=4) stable at a base high-res surface without tearing down
 *    via `vd.surface = null` during viewport changes (which causes MediaProjection freeze on Android 14/15).
 * 2. Performs instant encoder-side viewport resolution scaling using bilinear filter Paint, so resizing the
 *    car browser split/home/fullscreen window adapts frame resolution in <15ms even on static screens.
 * 3. Includes trailing-edge frame flush + 1Hz keepalive re-emit so background casting never freezes or drops
 *    the last visual update when switching to navigation or other apps.
 */
class ScreenCaptureEngine(
    private val context: Context,
    private val onStateChanged: (active: Boolean, width: Int, height: Int) -> Unit,
    private val onStoppedBySystem: () -> Unit
) {
    private val appContext = context.applicationContext
    private val displayManager = appContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private val running = AtomicBoolean(false)
    private val frameIdGen = AtomicLong(0L)
    val latestFrame = AtomicReference<FramePacket?>(null)
    val frameSignal = Object()

    @Volatile
    private var currentConfig = CastConfig()

    @Volatile
    private var viewportHintWidth: Int = 0

    @Volatile
    private var viewportHintHeight: Int = 0

    @Volatile
    var captureWidth: Int = 720
        private set

    @Volatile
    var captureHeight: Int = 1600
        private set

    @Volatile
    var currentFps: Int = 0
        private set

    @Volatile
    var capturedContentVisible: Boolean = true
        private set

    @Volatile
    var singleAppModeDetected: Boolean = false
        private set

    private var baseSurfaceW: Int = 0
    private var baseSurfaceH: Int = 0
    private var lastRotation: Int = -1
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    // Reusable bitmaps strictly owned by captureThread
    private var paddedBitmap: Bitmap? = null
    private var cleanSourceBitmap: Bitmap? = null
    private var scaledOutputBitmap: Bitmap? = null
    private val scalePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val jpegStream = ByteArrayOutputStream(262144)

    private var lastEncodedNs = 0L
    private var lastPublishedMs = 0L
    private var lastRealFrameMs = 0L
    private var pendingRebindAfterResize = false
    private var hasTrailingFrame = false
    private var fpsCount = 0
    private var fpsWindowStartMs = 0L

    val isRunning: Boolean
        get() = running.get()

    /**
     * Publishes a JPEG frame coming from BgVirtualDisplayBridge into the shared live stream pipeline
     * so WebSocket / MJPEG clients receive background VirtualDisplay frames seamlessly.
     */
    fun publishExternalFrame(jpegBytes: ByteArray, width: Int, height: Int) {
        val nowMs = System.currentTimeMillis()
        val sizeChanged = (width != captureWidth || height != captureHeight)
        captureWidth = width
        captureHeight = height
        val packet = FramePacket(
            id = frameIdGen.incrementAndGet(),
            jpeg = jpegBytes,
            width = width,
            height = height,
            timestampMs = nowMs
        )
        latestFrame.set(packet)
        synchronized(frameSignal) {
            frameSignal.notifyAll()
        }
        fpsCount++
        if (fpsWindowStartMs == 0L) fpsWindowStartMs = nowMs
        if (nowMs - fpsWindowStartMs >= 1000L) {
            currentFps = ((fpsCount * 1000L) / (nowMs - fpsWindowStartMs)).toInt()
            fpsCount = 0
            fpsWindowStartMs = nowMs
        }
        if (sizeChanged) {
            onStateChanged(true, width, height)
        }
    }

    fun clearExternalFrames() {
        if (!running.get()) {
            latestFrame.set(null)
            currentFps = 0
            synchronized(frameSignal) { frameSignal.notifyAll() }
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stop()
            onStoppedBySystem()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (running.get() && width > 0 && height > 0) {
                captureHandler?.let { h ->
                    h.removeCallbacks(pendingOrientationRunnable)
                    h.postDelayed(pendingOrientationRunnable, 120L)
                }
            }
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            singleAppModeDetected = true
            capturedContentVisible = isVisible
            if (!running.get()) return
            onStateChanged(true, captureWidth, captureHeight)
            if (isVisible) {
                // On Android 14/15 HyperOS, returning a single-app capture to foreground/mini-window can stall BufferQueue;
                // arm the surface rebind watchdog and immediately re-publish latest frame.
                pendingRebindAfterResize = true
                captureHandler?.post {
                    try {
                        val vd = virtualDisplay
                        val reader = imageReader
                        if (vd != null && reader != null) {
                            vd.surface = reader.surface
                        }
                    } catch (_: Throwable) {}
                    val src = cleanSourceBitmap ?: return@post
                    encodeAndPublishBitmap(src)
                }
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY && running.get()) {
                captureHandler?.let { h ->
                    h.removeCallbacks(pendingOrientationRunnable)
                    h.postDelayed(pendingOrientationRunnable, 140L)
                }
            }
        }
    }

    private val pendingOrientationRunnable = Runnable {
        reconfigureOrientationIfNeeded()
    }

    private val trailingFlushRunnable = Runnable {
        if (!running.get() || !hasTrailingFrame) return@Runnable
        hasTrailingFrame = false
        val src = cleanSourceBitmap ?: return@Runnable
        encodeAndPublishBitmap(src)
    }

    private val keepaliveRunnable = object : Runnable {
        override fun run() {
            if (!running.get()) return
            val nowMs = System.currentTimeMillis()
            // Check orientation periodically in case OEM skipped DisplayListener in background
            val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
            val rot = try { display?.rotation ?: lastRotation } catch (_: Exception) { lastRotation }
            if (lastRotation != -1 && rot != lastRotation) {
                reconfigureOrientationIfNeeded()
            }
            // Watchdog: if VirtualDisplay stalled after an orientation resize on Android 14/15 HyperOS, re-bind surface once
            if (pendingRebindAfterResize && nowMs - lastRealFrameMs >= 1600L) {
                pendingRebindAfterResize = false
                try {
                    val vd = virtualDisplay
                    val reader = imageReader
                    if (vd != null && reader != null) {
                        vd.surface = reader.surface
                    }
                } catch (_: Throwable) {}
            }
            // Re-emit latest frame every 1.2s when screen is static so HyperOS/TCP never freezes idle socket
            val existing = latestFrame.get()
            if (existing != null && nowMs - lastPublishedMs >= 1200L) {
                val refreshed = existing.copy(
                    id = frameIdGen.incrementAndGet(),
                    timestampMs = nowMs
                )
                latestFrame.set(refreshed)
                lastPublishedMs = nowMs
                synchronized(frameSignal) { frameSignal.notifyAll() }
            }
            captureHandler?.postDelayed(this, 1000L)
        }
    }

    fun start(projection: MediaProjection, config: CastConfig) {
        if (!running.compareAndSet(false, true)) return
        running.set(true)
        capturedContentVisible = true
        singleAppModeDetected = false
        currentConfig = config

        val thread = HandlerThread("CarLiveCapture", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        captureThread = thread
        val handler = Handler(thread.looper)
        captureHandler = handler
        mediaProjection = projection

        projection.registerCallback(projectionCallback, handler)
        displayManager.registerDisplayListener(displayListener, handler)

        handler.post {
            try {
                val base = computeBaseCaptureSurface()
                baseSurfaceW = base.width
                baseSurfaceH = base.height
                lastRotation = base.rotation
                val (outW, outH) = computeOutputDimensions(base.width, base.height)
                captureWidth = outW
                captureHeight = outH

                val reader = createReader(base.width, base.height, handler)
                imageReader = reader
                virtualDisplay = projection.createVirtualDisplay(
                    "CarLiveCastDisplay",
                    base.width,
                    base.height,
                    base.dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    handler
                )
                fpsWindowStartMs = System.currentTimeMillis()
                lastPublishedMs = fpsWindowStartMs
                fpsCount = 0
                handler.postDelayed(keepaliveRunnable, 1000L)
                onStateChanged(true, outW, outH)
            } catch (_: Throwable) {
                stop()
            }
        }
    }

    fun updateConfig(newConfig: CastConfig) {
        currentConfig = newConfig
        if (running.get()) {
            captureHandler?.post {
                val src = cleanSourceBitmap ?: return@post
                encodeAndPublishBitmap(src)
            }
        }
    }

    fun updateViewportHint(widthPx: Int, heightPx: Int) {
        val w = widthPx.coerceIn(220, 3840)
        val h = heightPx.coerceIn(220, 3840)
        if (abs(w - viewportHintWidth) < 12 && abs(h - viewportHintHeight) < 12) {
            return
        }
        viewportHintWidth = w
        viewportHintHeight = h
        if (running.get() && currentConfig.maxSide <= 0) {
            captureHandler?.post {
                val src = cleanSourceBitmap ?: return@post
                encodeAndPublishBitmap(src)
            }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try {
            displayManager.unregisterDisplayListener(displayListener)
        } catch (_: Exception) {}

        val handler = captureHandler
        val thread = captureThread
        val vd = virtualDisplay
        val reader = imageReader
        val mp = mediaProjection

        virtualDisplay = null
        imageReader = null
        mediaProjection = null
        captureHandler = null
        captureThread = null
        latestFrame.set(null)
        currentFps = 0
        capturedContentVisible = true
        singleAppModeDetected = false
        lastRotation = -1
        hasTrailingFrame = false

        val cleanup = Runnable {
            try { vd?.release() } catch (_: Exception) {}
            try { reader?.close() } catch (_: Exception) {}
            try { mp?.unregisterCallback(projectionCallback) } catch (_: Exception) {}
            try { mp?.stop() } catch (_: Exception) {}
            try { paddedBitmap?.recycle() } catch (_: Exception) {}
            try { cleanSourceBitmap?.recycle() } catch (_: Exception) {}
            try { scaledOutputBitmap?.recycle() } catch (_: Exception) {}
            paddedBitmap = null
            cleanSourceBitmap = null
            scaledOutputBitmap = null
            synchronized(frameSignal) { frameSignal.notifyAll() }
            thread?.quitSafely()
        }

        if (handler != null) {
            handler.removeCallbacksAndMessages(null)
            handler.post(cleanup)
        } else {
            cleanup.run()
        }

        onStateChanged(false, captureWidth, captureHeight)
    }

    private data class SurfaceSpec(val width: Int, val height: Int, val dpi: Int, val rotation: Int)

    private fun computeBaseCaptureSurface(): SurfaceSpec {
        val (realW, realH, realDpi, rot) = getOrientedPhysicalDisplay()
        val shortSide = min(realW, realH).coerceAtLeast(1)
        val longSide = max(realW, realH).coerceAtLeast(1)

        // Stable crisp base capture surface up to 1080p short-side / 2160 long-side
        var scale = if (shortSide > 1080) 1080f / shortSide.toFloat() else 1f
        if (longSide * scale > 2160f) {
            scale = 2160f / longSide.toFloat()
        }
        val targetW = ((realW * scale).roundToInt() and 0x7FFFFFFE).coerceAtLeast(320)
        val targetH = ((realH * scale).roundToInt() and 0x7FFFFFFE).coerceAtLeast(320)
        val scaledDpi = (realDpi * scale).roundToInt().coerceIn(140, 560)
        return SurfaceSpec(targetW, targetH, scaledDpi, rot)
    }

    private fun computeOutputDimensions(srcW: Int, srcH: Int): Pair<Int, Int> {
        val cfg = currentConfig
        val shortSide = min(srcW, srcH).coerceAtLeast(1)
        val longSide = max(srcW, srcH).coerceAtLeast(1)

        var scale: Float
        if (cfg.maxSide <= 0 && viewportHintWidth > 0 && viewportHintHeight > 0) {
            // Match car browser visible viewport box cleanly (1.1x supersampling for crisp text)
            val fitScale = min(
                viewportHintWidth.toFloat() / srcW.toFloat(),
                viewportHintHeight.toFloat() / srcH.toFloat()
            )
            val minScale = 320f / shortSide.toFloat()
            scale = (fitScale * 1.1f).coerceIn(minScale, 1f)
        } else {
            val targetShort = if (cfg.maxSide <= 0) 720 else cfg.maxSide.coerceIn(360, 1440)
            scale = if (shortSide > targetShort) targetShort.toFloat() / shortSide.toFloat() else 1f
        }
        if (longSide * scale > 2160f) {
            scale = 2160f / longSide.toFloat()
        }

        val outW = ((srcW * scale).roundToInt() and 0x7FFFFFFE).coerceAtLeast(240).coerceAtMost(srcW)
        val outH = ((srcH * scale).roundToInt() and 0x7FFFFFFE).coerceAtLeast(240).coerceAtMost(srcH)
        return Pair(outW, outH)
    }

    private fun getOrientedPhysicalDisplay(): SurfaceSpec {
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
        val rotation = try {
            display?.rotation ?: Surface.ROTATION_0
        } catch (_: Exception) {
            Surface.ROTATION_0
        }
        val dpi = appContext.resources.displayMetrics.densityDpi.coerceAtLeast(160)

        var rawW = 1080
        var rawH = 2400
        try {
            if (display != null) {
                val mode = display.mode
                if (mode != null && mode.physicalWidth > 0 && mode.physicalHeight > 0) {
                    rawW = mode.physicalWidth
                    rawH = mode.physicalHeight
                } else {
                    val dm = DisplayMetrics()
                    @Suppress("DEPRECATION")
                    display.getRealMetrics(dm)
                    rawW = dm.widthPixels
                    rawH = dm.heightPixels
                }
            } else {
                val dm = DisplayMetrics()
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(dm)
                rawW = dm.widthPixels
                rawH = dm.heightPixels
            }
        } catch (_: Exception) {}

        val isLandscape = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        val orientedW = if (isLandscape) max(rawW, rawH) else min(rawW, rawH)
        val orientedH = if (isLandscape) min(rawW, rawH) else max(rawW, rawH)
        return SurfaceSpec(orientedW, orientedH, dpi, rotation)
    }

    private fun reconfigureOrientationIfNeeded() {
        if (!running.get()) return
        val handler = captureHandler ?: return
        val vd = virtualDisplay ?: return
        val base = computeBaseCaptureSurface()
        if (base.width == baseSurfaceW && base.height == baseSurfaceH && base.rotation == lastRotation) return

        baseSurfaceW = base.width
        baseSurfaceH = base.height
        lastRotation = base.rotation

        val oldReader = imageReader
        try {
            val newReader = createReader(base.width, base.height, handler)
            imageReader = newReader
            // Bind new reader surface first, then resize VirtualDisplay to avoid Android 14/15 BufferQueue stall
            vd.surface = newReader.surface
            vd.resize(base.width, base.height, base.dpi)
            pendingRebindAfterResize = true
            handler.postDelayed({
                try { oldReader?.close() } catch (_: Exception) {}
            }, 220L)
        } catch (_: Throwable) {}
    }

    private fun createReader(width: Int, height: Int, handler: Handler): ImageReader {
        return ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 4).apply {
            setOnImageAvailableListener({ reader ->
                processLatestImage(reader)
            }, handler)
        }
    }

    private fun processLatestImage(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return

        try {
            if (!running.get()) return
            lastRealFrameMs = System.currentTimeMillis()
            pendingRebindAfterResize = false

            val w = image.width
            val h = image.height
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * w
            val paddedWidth = w + rowPadding / pixelStride

            var srcBmp = paddedBitmap
            if (srcBmp == null || srcBmp.width != paddedWidth || srcBmp.height != h) {
                srcBmp?.recycle()
                srcBmp = Bitmap.createBitmap(paddedWidth, h, Bitmap.Config.ARGB_8888)
                paddedBitmap = srcBmp
            }
            buffer.rewind()
            srcBmp.copyPixelsFromBuffer(buffer)

            val cleanBmp: Bitmap = if (paddedWidth == w) {
                srcBmp
            } else {
                var crop = cleanSourceBitmap
                if (crop == null || crop === srcBmp || crop.width != w || crop.height != h) {
                    if (crop != null && crop !== srcBmp) crop.recycle()
                    crop = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                }
                Canvas(crop).drawBitmap(srcBmp, 0f, 0f, null)
                crop
            }
            cleanSourceBitmap = cleanBmp

            val cfg = currentConfig
            val nowNs = System.nanoTime()
            val minIntervalNs = 1_000_000_000L / cfg.fps.coerceIn(10, 60)
            val elapsedNs = nowNs - lastEncodedNs
            if (elapsedNs < minIntervalNs) {
                // Schedule trailing-edge flush so final static screen state is NEVER dropped!
                hasTrailingFrame = true
                val waitMs = ((minIntervalNs - elapsedNs) / 1_000_000L).coerceIn(8L, 80L)
                captureHandler?.removeCallbacks(trailingFlushRunnable)
                captureHandler?.postDelayed(trailingFlushRunnable, waitMs)
                return
            }

            hasTrailingFrame = false
            captureHandler?.removeCallbacks(trailingFlushRunnable)
            encodeAndPublishBitmap(cleanBmp)
        } catch (_: Throwable) {
            // Skip transient frame on rotation
        } finally {
            try {
                image.close()
            } catch (_: Exception) {}
        }
    }

    private fun encodeAndPublishBitmap(srcBmp: Bitmap) {
        if (!running.get() || srcBmp.isRecycled) return
        val cfg = currentConfig
        val srcW = srcBmp.width
        val srcH = srcBmp.height
        val (outW, outH) = computeOutputDimensions(srcW, srcH)

        val finalBmp: Bitmap = if (outW == srcW && outH == srcH) {
            srcBmp
        } else {
            var dst = scaledOutputBitmap
            if (dst == null || dst.isRecycled || dst.width != outW || dst.height != outH) {
                dst?.recycle()
                dst = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                scaledOutputBitmap = dst
            }
            Canvas(dst).drawBitmap(
                srcBmp,
                Rect(0, 0, srcW, srcH),
                Rect(0, 0, outW, outH),
                scalePaint
            )
            dst
        }

        val sizeChanged = (outW != captureWidth || outH != captureHeight)
        captureWidth = outW
        captureHeight = outH

        jpegStream.reset()
        finalBmp.compress(Bitmap.CompressFormat.JPEG, cfg.quality.coerceIn(45, 96), jpegStream)
        val jpegBytes = jpegStream.toByteArray()

        val nowMs = System.currentTimeMillis()
        lastEncodedNs = System.nanoTime()
        lastPublishedMs = nowMs

        val packet = FramePacket(
            id = frameIdGen.incrementAndGet(),
            jpeg = jpegBytes,
            width = outW,
            height = outH,
            timestampMs = nowMs
        )
        latestFrame.set(packet)
        synchronized(frameSignal) {
            frameSignal.notifyAll()
        }

        if (sizeChanged) {
            onStateChanged(true, outW, outH)
        }

        fpsCount++
        if (nowMs - fpsWindowStartMs >= 1000L) {
            currentFps = ((fpsCount * 1000L) / (nowMs - fpsWindowStartMs)).toInt()
            fpsCount = 0
            fpsWindowStartMs = nowMs
        }
    }
}
