package com.carlive.cast

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

data class RuntimeSnapshot(
    val serverRunning: Boolean,
    val port: Int,
    val mirrorActive: Boolean,
    val virtualDisplayActive: Boolean,
    val virtualDisplayId: Int,
    val shizukuAvailable: Boolean,
    val shizukuGranted: Boolean,
    val touchControlEnabled: Boolean,
    val clientCount: Int,
    val captureWidth: Int,
    val captureHeight: Int,
    val config: CastConfig
)

object CastRuntime {
    private var initialized = false
    lateinit var settings: CastSettings
        private set
    lateinit var mediaRepository: MediaRepository
        private set
    lateinit var captureEngine: ScreenCaptureEngine
        private set
    lateinit var virtualDisplay: VirtualDisplayManager
        private set
    lateinit var server: LocalCastServer
        private set

    private val listeners = CopyOnWriteArrayList<(RuntimeSnapshot) -> Unit>()

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val appCtx = context.applicationContext
        settings = CastSettings(appCtx)
        mediaRepository = MediaRepository(appCtx, settings)
        captureEngine = ScreenCaptureEngine(
            context = appCtx,
            onStateChanged = { _, _, _ ->
                if (::server.isInitialized && server.isRunning) {
                    server.broadcastMeta()
                }
                notifyListeners()
            },
            onStoppedBySystem = {
                try {
                    CastForegroundService.stopCasting(appCtx)
                } catch (_: Exception) {}
                notifyListeners()
            }
        )
        virtualDisplay = VirtualDisplayManager(
            context = appCtx,
            onStateChanged = {
                if (::server.isInitialized && server.isRunning) {
                    server.broadcastMeta()
                }
                notifyListeners()
            }
        )
        server = LocalCastServer(
            context = appCtx,
            settings = settings,
            mediaRepository = mediaRepository,
            captureEngine = captureEngine,
            virtualDisplay = virtualDisplay,
            onClientCountChanged = { notifyListeners() },
            onConfigChangedFromWeb = { notifyListeners() }
        )
        initialized = true
    }

    fun isAnyCastActive(): Boolean {
        if (!initialized) return false
        return virtualDisplay.isRunning || captureEngine.isRunning
    }

    fun activeWidth(): Int {
        if (!initialized) return 720
        return if (virtualDisplay.isRunning) virtualDisplay.displayWidth else captureEngine.captureWidth
    }

    fun activeHeight(): Int {
        if (!initialized) return 1600
        return if (virtualDisplay.isRunning) virtualDisplay.displayHeight else captureEngine.captureHeight
    }

    fun stopAnyCasting() {
        if (!initialized) return
        virtualDisplay.stop()
        captureEngine.stop()
        notifyListeners()
    }

    fun ensureServerStarted(context: Context): Boolean {
        init(context)
        val ok = if (!server.isRunning) server.start(settings.port) else true
        notifyListeners()
        return ok
    }

    fun restartServer(port: Int): Boolean {
        settings.port = port
        val ok = server.start(port)
        notifyListeners()
        return ok
    }

    fun updateConfig(config: CastConfig) {
        settings.config = config
        captureEngine.updateConfig(config)
        virtualDisplay.updateConfig(config)
        if (server.isRunning) {
            server.broadcastMeta()
        }
        notifyListeners()
    }

    fun startVirtualDisplayCast(
        context: Context,
        width: Int = 720,
        height: Int = 1280,
        dpi: Int = 300,
        initialPackage: String? = null,
        onResult: (Boolean, String) -> Unit
    ) {
        init(context)
        captureEngine.stop()
        CastForegroundService.ensureKeepAlive(context)
        virtualDisplay.start(width, height, dpi, settings.config, initialPackage) { ok, msg ->
            if (ok) CastForegroundService.ensureKeepAlive(context)
            notifyListeners()
            onResult(ok, msg)
        }
    }

    fun pushUrlToCarPlayer(title: String, url: String, saveToPlaylist: Boolean = true) {
        val isLive = url.contains(".m3u8", ignoreCase = true)
        if (saveToPlaylist) {
            settings.prependStreamToPlaylist(title, url, isLive)
        }
        if (server.isRunning) {
            server.broadcastJson(JSONObject().apply {
                put("type", "play_media")
                put("title", title)
                put("url", url)
                put("isLive", isLive)
                put("saveToPlaylist", saveToPlaylist)
            })
        }
    }

    fun notifyMediaChanged() {
        if (initialized && server.isRunning) {
            server.broadcastJson(JSONObject().put("type", "playlist_updated"))
        }
    }

    fun pushWallpaperToCar(item: LocalMediaItem) {
        if (initialized && server.isRunning) {
            server.broadcastJson(JSONObject().apply {
                put("type", "set_video_wallpaper")
                put("id", item.id)
                put("title", item.title)
                put("url", "/api/media/stream/${item.id}")
                put("thumbUrl", "/api/media/thumb/${item.id}")
                put("mimeType", item.mimeType)
                put("size", item.size)
            })
        }
    }

    fun notifyTouchControlStateChanged() {
        if (initialized && server.isRunning) {
            server.broadcastMeta()
        }
        notifyListeners()
    }

    fun addListener(listener: (RuntimeSnapshot) -> Unit) {
        listeners.add(listener)
        if (initialized) {
            listener(currentSnapshot())
        }
    }

    fun removeListener(listener: (RuntimeSnapshot) -> Unit) {
        listeners.remove(listener)
    }

    fun currentSnapshot(): RuntimeSnapshot {
        val vdActive = virtualDisplay.isRunning
        return RuntimeSnapshot(
            serverRunning = server.isRunning,
            port = server.boundPort,
            mirrorActive = vdActive || captureEngine.isRunning,
            virtualDisplayActive = vdActive,
            virtualDisplayId = virtualDisplay.virtualDisplayId,
            shizukuAvailable = virtualDisplay.isShizukuAvailable(),
            shizukuGranted = virtualDisplay.isShizukuGranted(),
            touchControlEnabled = vdActive || CarTouchAccessibilityService.isEnabled,
            clientCount = server.connectedClientCount,
            captureWidth = activeWidth(),
            captureHeight = activeHeight(),
            config = settings.config
        )
    }

    fun notifyListeners() {
        if (!initialized) return
        val snap = currentSnapshot()
        listeners.forEach { it(snap) }
    }
}
