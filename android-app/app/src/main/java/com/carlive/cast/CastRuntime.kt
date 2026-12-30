package com.carlive.cast

import android.content.Context
import com.carlive.cast.vdisplay.BgVirtualDisplayBridge
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

data class RuntimeSnapshot(
    val serverRunning: Boolean,
    val port: Int,
    val mirrorActive: Boolean,
    val bgCastActive: Boolean,
    val bgDisplayId: Int,
    val bgActiveAppName: String,
    val bgActivePackage: String,
    val touchControlEnabled: Boolean,
    val clientCount: Int,
    val captureWidth: Int,
    val captureHeight: Int,
    val config: CastConfig,
    val dlna: DlnaStatusSnapshot,
    val pinEnabled: Boolean,
    val accessPin: String
)

object CastRuntime {
    private var initialized = false
    lateinit var settings: CastSettings
        private set
    lateinit var mediaRepository: MediaRepository
        private set
    lateinit var captureEngine: ScreenCaptureEngine
        private set
    lateinit var bgVirtualDisplay: BgVirtualDisplayBridge
        private set
    lateinit var dlnaReceiver: DlnaCastReceiver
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
        bgVirtualDisplay = BgVirtualDisplayBridge(
            context = appCtx,
            onFrameReceived = { jpeg, w, h ->
                captureEngine.publishExternalFrame(jpeg, w, h)
            },
            onStateChanged = {
                if (!bgVirtualDisplay.isRunning) {
                    captureEngine.clearExternalFrames()
                }
                if (::server.isInitialized && server.isRunning) {
                    server.broadcastMeta()
                }
                notifyListeners()
            },
            onToastEvent = { msg ->
                if (::server.isInitialized && server.isRunning) {
                    server.broadcastJson(JSONObject().put("type", "launch_result").put("ok", true).put("message", msg))
                }
            }
        )
        dlnaReceiver = DlnaCastReceiver(
            context = appCtx,
            settings = settings,
            onPlayRequested = { sessionId, title, rawUri, isHls ->
                if (::server.isInitialized && server.isRunning) {
                    server.broadcastJson(JSONObject().apply {
                        put("type", "dlna_play")
                        put("sessionId", sessionId)
                        put("title", title)
                        put("directUrl", rawUri)
                        put("relayUrl", "/api/dlna/media?sid=$sessionId")
                        put("url", rawUri)
                        put("isHls", isHls)
                    })
                }
                notifyListeners()
            },
            onControlCommand = { action, posSec, vol, muted ->
                if (::server.isInitialized && server.isRunning) {
                    server.broadcastJson(JSONObject().apply {
                        put("type", "dlna_command")
                        put("action", action)
                        if (posSec != null) put("positionSec", posSec)
                        if (vol != null) put("volume", vol)
                        if (muted != null) put("muted", muted)
                    })
                }
            },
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
            bgVirtualDisplay = bgVirtualDisplay,
            dlnaReceiver = dlnaReceiver,
            onClientCountChanged = { notifyListeners() },
            onConfigChangedFromWeb = { notifyListeners() }
        )
        initialized = true
    }

    fun isAnyCastActive(): Boolean {
        if (!initialized) return false
        return captureEngine.isRunning || bgVirtualDisplay.isRunning
    }

    fun stopAnyCasting() {
        if (!initialized) return
        captureEngine.stop()
        bgVirtualDisplay.stop()
        captureEngine.clearExternalFrames()
        notifyListeners()
    }

    fun startBgVirtualDisplay(
        context: Context,
        packageName: String? = null,
        appName: String? = null,
        connectPort: Int = settings.adbConnectPort
    ): Pair<Boolean, String> {
        init(context)
        ensureServerStarted(context)
        // Stop foreground screen capture cleanly so frames never clash
        if (captureEngine.isRunning) {
            captureEngine.stop()
        }
        val res = bgVirtualDisplay.start(
            connectPort = connectPort,
            config = settings.config,
            initialPackage = packageName,
            initialAppName = appName
        )
        if (res.first) {
            CastForegroundService.ensureKeepAlive(context)
        }
        notifyListeners()
        return res
    }

    fun stopBgVirtualDisplay() {
        if (!initialized) return
        bgVirtualDisplay.stop()
        captureEngine.clearExternalFrames()
        notifyListeners()
    }

    fun setPinSecurityEnabled(enabled: Boolean) {
        if (!initialized) return
        settings.pinEnabled = enabled
        server.revokeAllSessions()
        notifyListeners()
    }

    fun regeneratePin(): String {
        val next = settings.regenerateAccessPin()
        if (::server.isInitialized) {
            server.revokeAllSessions()
        }
        notifyListeners()
        return next
    }

    fun ensureServerStarted(context: Context): Boolean {
        init(context)
        val ok = if (!server.isRunning) server.start(settings.port) else true
        if (ok && settings.dlnaEnabled && !dlnaReceiver.isRunning) {
            dlnaReceiver.start(server.boundPort)
        }
        notifyListeners()
        return ok
    }

    fun restartServer(port: Int): Boolean {
        settings.port = port
        val ok = server.start(port)
        if (ok) {
            if (settings.dlnaEnabled) {
                if (dlnaReceiver.isRunning) dlnaReceiver.updatePort(port) else dlnaReceiver.start(port)
            }
        }
        notifyListeners()
        return ok
    }

    fun setDlnaEnabled(enabled: Boolean) {
        if (!initialized) return
        settings.dlnaEnabled = enabled
        if (enabled) {
            dlnaReceiver.start(server.boundPort)
        } else {
            dlnaReceiver.stop()
        }
        if (server.isRunning) {
            server.broadcastMeta()
        }
        notifyListeners()
    }

    fun updateConfig(config: CastConfig) {
        settings.config = config
        captureEngine.updateConfig(config)
        bgVirtualDisplay.updateConfig(config)
        if (server.isRunning) {
            server.broadcastMeta()
        }
        notifyListeners()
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
        val bgRunning = bgVirtualDisplay.isRunning
        return RuntimeSnapshot(
            serverRunning = server.isRunning,
            port = server.boundPort,
            mirrorActive = captureEngine.isRunning || bgRunning,
            bgCastActive = bgRunning,
            bgDisplayId = bgVirtualDisplay.virtualDisplayId,
            bgActiveAppName = bgVirtualDisplay.activeAppName,
            bgActivePackage = bgVirtualDisplay.activePackage,
            touchControlEnabled = CarTouchAccessibilityService.isEnabled || bgRunning,
            clientCount = server.connectedClientCount,
            captureWidth = if (bgRunning) bgVirtualDisplay.width else captureEngine.captureWidth,
            captureHeight = if (bgRunning) bgVirtualDisplay.height else captureEngine.captureHeight,
            config = settings.config,
            dlna = dlnaReceiver.getStatusSnapshot(),
            pinEnabled = settings.pinEnabled,
            accessPin = settings.accessPin
        )
    }

    fun notifyListeners() {
        if (!initialized) return
        val snap = currentSnapshot()
        listeners.forEach { it(snap) }
    }
}
