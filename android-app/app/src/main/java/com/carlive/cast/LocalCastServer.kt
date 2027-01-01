package com.carlive.cast

import android.content.Context
import android.os.Build
import android.util.Base64
import com.carlive.cast.vdisplay.BgVirtualDisplayBridge
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class LocalCastServer(
    private val context: Context,
    private val settings: CastSettings,
    private val mediaRepository: MediaRepository,
    private val captureEngine: ScreenCaptureEngine,
    private val bgVirtualDisplay: BgVirtualDisplayBridge,
    private val dlnaReceiver: DlnaCastReceiver,
    private val onClientCountChanged: (Int) -> Unit,
    private val onConfigChangedFromWeb: (CastConfig) -> Unit
) {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptExecutor: ExecutorService? = null
    private var clientExecutor: ExecutorService? = null
    private var broadcastExecutor: ExecutorService? = null

    private val wsClients = CopyOnWriteArrayList<WsClient>()

    // Security: Session tokens (token -> expiryMs) + per-IP PIN brute-force rate limiter
    private val secureRandom = SecureRandom()
    private val activeSessions = ConcurrentHashMap<String, Long>()
    private val pinFailTracker = ConcurrentHashMap<String, PinAttemptState>()

    private data class PinAttemptState(val failCount: Int, val lockedUntilMs: Long)

    fun revokeAllSessions() {
        activeSessions.clear()
        pinFailTracker.clear()
        wsClients.forEach { it.closeQuietly() }
        wsClients.clear()
        onClientCountChanged(0)
    }

    private fun issueSessionToken(): String {
        // Bound session table size
        val now = System.currentTimeMillis()
        activeSessions.entries.removeIf { it.value < now }
        if (activeSessions.size > 32) {
            activeSessions.clear()
        }
        val bytes = ByteArray(24).also { secureRandom.nextBytes(it) }
        val token = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        activeSessions[token] = now + SESSION_TTL_MS
        return token
    }

    private fun isTokenValid(token: String?): Boolean {
        if (token.isNullOrBlank()) return false
        val exp = activeSessions[token] ?: return false
        if (System.currentTimeMillis() > exp) {
            activeSessions.remove(token)
            return false
        }
        return true
    }

    private fun extractAuthToken(headers: Map<String, String>, queryParams: Map<String, String>): String? {
        headers["x-cast-token"]?.takeIf { it.isNotBlank() }?.let { return it.trim() }
        queryParams["token"]?.takeIf { it.isNotBlank() }?.let { return it.trim() }
        val cookieHeader = headers["cookie"] ?: return null
        for (part in cookieHeader.split(';')) {
            val eq = part.indexOf('=')
            if (eq > 0) {
                val k = part.substring(0, eq).trim()
                if (k == SESSION_COOKIE_NAME) {
                    return part.substring(eq + 1).trim()
                }
            }
        }
        return null
    }

    private fun isRequestAuthorized(headers: Map<String, String>, queryParams: Map<String, String>): Boolean {
        if (!settings.pinEnabled) return true
        return isTokenValid(extractAuthToken(headers, queryParams))
    }

    private fun verifyPinWithRateLimit(remoteIp: String, suppliedPin: String): Pair<Int, String> {
        val now = System.currentTimeMillis()
        val state = pinFailTracker[remoteIp]
        if (state != null && now < state.lockedUntilMs) {
            val waitSec = ((state.lockedUntilMs - now) / 1000L).coerceAtLeast(1L)
            return Pair(429, "输入错误过多，请 ${waitSec} 秒后再试")
        }
        val expected = settings.accessPin.toByteArray(StandardCharsets.UTF_8)
        val actual = suppliedPin.trim().toByteArray(StandardCharsets.UTF_8)
        if (expected.size == actual.size && MessageDigest.isEqual(expected, actual)) {
            pinFailTracker.remove(remoteIp)
            return Pair(200, "验证通过")
        }
        val nextCount = (if (state != null && now >= state.lockedUntilMs) 0 else (state?.failCount ?: 0)) + 1
        val lockUntil = if (nextCount >= MAX_PIN_FAILS) now + PIN_LOCKOUT_MS else 0L
        pinFailTracker[remoteIp] = PinAttemptState(nextCount, lockUntil)
        val remain = (MAX_PIN_FAILS - nextCount).coerceAtLeast(0)
        return if (lockUntil > 0L) {
            Pair(429, "连续输错 $MAX_PIN_FAILS 次，已锁定 30 秒")
        } else {
            Pair(401, "连接码错误（还可重试 $remain 次）")
        }
    }

    private fun isSafeRelayTarget(urlStr: String): Boolean {
        return try {
            val uri = URI(urlStr)
            val scheme = uri.scheme?.lowercase() ?: return false
            if (scheme != "http" && scheme != "https") return false
            val host = uri.host?.lowercase() ?: return false
            if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0.0.0.0") return false
            val addrs = InetAddress.getAllByName(host)
            for (addr in addrs) {
                if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isMulticastAddress) return false
                // Block cloud/link-local metadata range 169.254.0.0/16
                val b = addr.address
                if (b.size == 4 && (b[0].toInt() and 0xFF) == 169 && (b[1].toInt() and 0xFF) == 254) return false
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    @Volatile
    var boundPort: Int = 8080
        private set

    val isRunning: Boolean
        get() = running.get()

    val connectedClientCount: Int
        get() = wsClients.size

    fun start(port: Int): Boolean {
        if (running.get()) {
            if (boundPort == port) return true
            stop()
        }
        return try {
            val ss = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port))
            }
            serverSocket = ss
            boundPort = port
            running.set(true)
            acceptExecutor = Executors.newSingleThreadExecutor()
            clientExecutor = Executors.newCachedThreadPool()
            broadcastExecutor = Executors.newFixedThreadPool(2)

            acceptExecutor?.execute {
                while (running.get()) {
                    try {
                        val socket = ss.accept()
                        clientExecutor?.execute { handleClientSocket(socket) }
                    } catch (_: IOException) {
                        if (!running.get()) break
                    }
                }
            }
            true
        } catch (_: Exception) {
            stop()
            false
        }
    }

    fun stop() {
        running.set(false)
        wsClients.forEach { it.closeQuietly() }
        wsClients.clear()
        onClientCountChanged(0)
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        acceptExecutor?.shutdownNow()
        clientExecutor?.shutdownNow()
        broadcastExecutor?.shutdownNow()
        acceptExecutor = null
        clientExecutor = null
        broadcastExecutor = null
    }

    fun broadcastJson(json: JSONObject) {
        val payload = json.toString()
        // ALWAYS dispatch socket writes off the calling thread to prevent NetworkOnMainThreadException!
        val exec = broadcastExecutor ?: return
        if (exec.isShutdown) return
        try {
            exec.execute {
                wsClients.forEach { client ->
                    if (!client.sendText(payload)) {
                        client.closeQuietly()
                    }
                }
            }
        } catch (_: Exception) {}
    }

    fun broadcastMeta() {
        val slot0Bg = bgVirtualDisplay.isSlotRunning(0)
        val anyBg = bgVirtualDisplay.isRunning
        val meta = JSONObject().apply {
            put("type", "meta")
            put("phoneName", getPhoneDisplayName())
            put("mirrorActive", captureEngine.isRunning || slot0Bg)
            put("mirrorMode", if (slot0Bg) "bg_virtual" else "screen_mirror")
            put("bgVirtualDisplay", bgVirtualDisplay.toStatusJson())
            put("capturedContentVisible", if (slot0Bg) true else captureEngine.capturedContentVisible)
            put("singleAppMode", if (slot0Bg) false else captureEngine.singleAppModeDetected)
            put("touchControlEnabled", CarTouchAccessibilityService.isEnabled || anyBg)
            put("width", if (slot0Bg) (bgVirtualDisplay.getSlotInfo(0)?.width ?: bgVirtualDisplay.width) else captureEngine.captureWidth)
            put("height", if (slot0Bg) (bgVirtualDisplay.getSlotInfo(0)?.height ?: bgVirtualDisplay.height) else captureEngine.captureHeight)
            put("clients", wsClients.size)
            put("config", settings.config.toJson())
            put("dlna", dlnaReceiver.getStatusSnapshot().toJson())
        }
        broadcastJson(meta)
    }

    private fun getPhoneDisplayName(): String {
        val brand = Build.MANUFACTURER?.replaceFirstChar { it.uppercase() } ?: ""
        val model = Build.MODEL ?: "Android"
        return if (model.startsWith(brand, ignoreCase = true)) model else "$brand $model".trim()
    }

    private fun handleClientSocket(socket: Socket) {
        var keepOpenForWebSocket = false
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 15_000
            val input = BufferedInputStream(socket.getInputStream(), 16384)
            val output = socket.getOutputStream()

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawTarget = parts[1]

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase()
                    val value = line.substring(colon + 1).trim()
                    headers[key] = value
                }
            }

            val qIdx = rawTarget.indexOf('?')
            val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
            val query = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""
            val queryParams = parseQueryParams(query)
            val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"

            // Handle CORS preflight
            if (method == "OPTIONS") {
                sendSimpleResponse(output, 204, "No Content", "text/plain", ByteArray(0))
                return
            }

            // Auth state & PIN pairing endpoints (always public so browser can authenticate)
            if (path == "/api/auth/state" && method == "GET") {
                val authed = isRequestAuthorized(headers, queryParams)
                val json = JSONObject().apply {
                    put("pinRequired", settings.pinEnabled)
                    put("authenticated", authed)
                    put("phoneName", getPhoneDisplayName())
                }
                sendJson(output, 200, json.toString())
                return
            }
            if (path == "/api/auth/pair" && method == "POST") {
                val body = readBody(input, headers)
                val obj = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                if (!settings.pinEnabled) {
                    val token = issueSessionToken()
                    sendAuthSuccessJson(output, token)
                    return
                }
                val supplied = obj.optString("pin", "")
                val (code, msg) = verifyPinWithRateLimit(remoteIp, supplied)
                if (code == 200) {
                    val token = issueSessionToken()
                    sendAuthSuccessJson(output, token)
                } else {
                    sendJson(output, code, JSONObject().put("ok", false).put("message", msg).toString())
                }
                return
            }

            // UPnP / DLNA GENA event subscription endpoints
            if (path.startsWith("/dlna/event/") && (method == "SUBSCRIBE" || method == "UNSUBSCRIBE")) {
                handleDlnaEventSubscription(output, method, headers)
                return
            }

            // UPnP / DLNA MediaRenderer XML & SOAP Control endpoints
            when {
                path == "/dlna/description.xml" && method == "GET" -> {
                    sendSimpleResponse(
                        output, 200, "OK", "text/xml; charset=utf-8",
                        dlnaReceiver.buildDeviceDescriptionXml().toByteArray(StandardCharsets.UTF_8)
                    )
                    return
                }
                path == "/dlna/scpd/avtransport.xml" && method == "GET" -> {
                    sendSimpleResponse(
                        output, 200, "OK", "text/xml; charset=utf-8",
                        dlnaReceiver.buildAvTransportScpdXml().toByteArray(StandardCharsets.UTF_8)
                    )
                    return
                }
                path == "/dlna/scpd/renderingcontrol.xml" && method == "GET" -> {
                    sendSimpleResponse(
                        output, 200, "OK", "text/xml; charset=utf-8",
                        dlnaReceiver.buildRenderingControlScpdXml().toByteArray(StandardCharsets.UTF_8)
                    )
                    return
                }
                path == "/dlna/scpd/connectionmanager.xml" && method == "GET" -> {
                    sendSimpleResponse(
                        output, 200, "OK", "text/xml; charset=utf-8",
                        dlnaReceiver.buildConnectionManagerScpdXml().toByteArray(StandardCharsets.UTF_8)
                    )
                    return
                }
                path.startsWith("/dlna/control/") && method == "POST" -> {
                    val service = path.removePrefix("/dlna/control/")
                    if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                        output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                        output.flush()
                    }
                    val body = readBody(input, headers)
                    val remoteIp = socket.inetAddress?.hostAddress
                    val soapResp = dlnaReceiver.handleSoapAction(service, headers["soapaction"], body, remoteIp)
                    sendSoapXmlResponse(output, soapResp.toByteArray(StandardCharsets.UTF_8))
                    return
                }
            }

            // Public DLNA media relay (SSRF-guarded, needed by external players & browser)
            if (path == "/api/dlna/media" && (method == "GET" || method == "HEAD")) {
                handleDlnaMediaRelay(socket, output, query, headers["range"], headOnly = (method == "HEAD"))
                return
            }

            // Enforce PIN / session token authentication for all live control, WebSocket & private APIs
            val requiresAuth = path == "/ws/screen" || path == "/stream.mjpeg" || path.startsWith("/api/")
            if (requiresAuth && !isRequestAuthorized(headers, queryParams)) {
                sendJson(
                    output,
                    401,
                    JSONObject()
                        .put("ok", false)
                        .put("authRequired", true)
                        .put("message", "请先输入手机端 6 位局域网安全连接码")
                        .toString()
                )
                return
            }

            // WebSocket upgrade endpoint for low-latency phone screen / background VirtualDisplay frames
            if (path == "/ws/screen" && headers["upgrade"]?.equals("websocket", ignoreCase = true) == true) {
                val wsKey = headers["sec-websocket-key"] ?: return
                keepOpenForWebSocket = true
                handleWebSocket(socket, input, output, wsKey)
                return
            }

            // Classic MJPEG fallback endpoint
            if (path == "/stream.mjpeg") {
                handleMjpegStream(socket, output)
                return
            }

            // REST API endpoints
            when {
                path == "/api/status" && method == "GET" -> {
                    val slot0Bg = bgVirtualDisplay.isSlotRunning(0)
                    val anyBg = bgVirtualDisplay.isRunning
                    val json = JSONObject().apply {
                        put("phoneName", getPhoneDisplayName())
                        put("port", boundPort)
                        put("mirrorActive", captureEngine.isRunning || slot0Bg)
                        put("mirrorMode", if (slot0Bg) "bg_virtual" else "screen_mirror")
                        put("bgVirtualDisplay", bgVirtualDisplay.toStatusJson())
                        put("capturedContentVisible", if (slot0Bg) true else captureEngine.capturedContentVisible)
                        put("singleAppMode", if (slot0Bg) false else captureEngine.singleAppModeDetected)
                        put("touchControlEnabled", CarTouchAccessibilityService.isEnabled || anyBg)
                        put("pinEnabled", settings.pinEnabled)
                        put("width", if (slot0Bg) (bgVirtualDisplay.getSlotInfo(0)?.width ?: bgVirtualDisplay.width) else captureEngine.captureWidth)
                        put("height", if (slot0Bg) (bgVirtualDisplay.getSlotInfo(0)?.height ?: bgVirtualDisplay.height) else captureEngine.captureHeight)
                        put("fps", captureEngine.currentFps)
                        put("clientCount", wsClients.size)
                        put("config", settings.config.toJson())
                        put("dlna", dlnaReceiver.getStatusSnapshot().toJson())
                        put("addresses", NetworkUtils.toJsonArray(NetworkUtils.discoverLanAddresses()))
                    }
                    sendJson(output, 200, json.toString())
                }

                path == "/api/vdisplay/status" && method == "GET" -> {
                    sendJson(output, 200, bgVirtualDisplay.toStatusJson().toString())
                }

                path == "/api/vdisplay/launch" && method == "POST" -> {
                    val body = readBody(input, headers)
                    val obj = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                    val pkg = obj.optString("packageName", "").trim()
                    val name = obj.optString("name", pkg).trim()
                    val slotId = obj.optInt("slotId", 0).coerceIn(0, BgVirtualDisplayBridge.MAX_SLOTS - 1)
                    val prefW = obj.optInt("width", 0)
                    val prefH = obj.optInt("height", 0)
                    val (ok, msg) = if (pkg.isBlank()) {
                        Pair(false, "请选择要在后台虚拟屏运行的应用")
                    } else if (bgVirtualDisplay.isSlotRunning(slotId)) {
                        if (prefW >= 320 && prefH >= 320) {
                            bgVirtualDisplay.updateSlotViewportHint(slotId, prefW, prefH, obj.optBoolean("fullscreen", false))
                        }
                        bgVirtualDisplay.launchAppOnSlot(slotId, pkg, name)
                    } else {
                        CastRuntime.startBgVirtualDisplay(appContext, pkg, name, slotId, prefW, prefH)
                    }
                    sendJson(output, 200, JSONObject().put("ok", ok).put("slotId", slotId).put("message", msg).put("bgVirtualDisplay", bgVirtualDisplay.toStatusJson()).toString())
                }

                path == "/api/vdisplay/stop" && method == "POST" -> {
                    val body = readBody(input, headers)
                    val obj = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                    val slotId = if (obj.has("slotId")) obj.optInt("slotId", -1) else -1
                    if (slotId in 0 until BgVirtualDisplayBridge.MAX_SLOTS) {
                        CastRuntime.stopBgVirtualDisplaySlot(slotId)
                        sendJson(output, 200, JSONObject().put("ok", true).put("slotId", slotId).put("message", "已关闭流转模块 #${slotId + 1}").put("bgVirtualDisplay", bgVirtualDisplay.toStatusJson()).toString())
                    } else {
                        CastRuntime.stopBgVirtualDisplay()
                        sendJson(output, 200, JSONObject().put("ok", true).put("message", "已关闭全部后台虚拟屏").put("bgVirtualDisplay", bgVirtualDisplay.toStatusJson()).toString())
                    }
                }

                path == "/api/vdisplay/screen_off" && method == "POST" -> {
                    val body = readBody(input, headers)
                    val obj = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                    val screenOff = obj.optBoolean("screenOff", !bgVirtualDisplay.isPhysicalScreenOff)
                    val (ok, msg) = CastRuntime.setPhysicalScreenOff(screenOff)
                    sendJson(
                        output,
                        200,
                        JSONObject()
                            .put("ok", ok)
                            .put("screenOff", bgVirtualDisplay.isPhysicalScreenOff)
                            .put("message", msg)
                            .put("bgVirtualDisplay", bgVirtualDisplay.toStatusJson())
                            .toString()
                    )
                }

                path == "/api/dlna/saved" && method == "GET" -> {
                    sendJson(output, 200, settings.getSavedDlnaStreamsJson())
                }

                path == "/api/dlna/saved" && method == "POST" -> {
                    val body = readBody(input, headers)
                    settings.saveDlnaStreamsJson(body)
                    broadcastJson(JSONObject().put("type", "dlna_saved_updated"))
                    sendJson(output, 200, """{"ok":true}""")
                }

                path == "/api/dlna/status" && method == "GET" -> {
                    sendJson(output, 200, dlnaReceiver.getStatusSnapshot().toJson().toString())
                }

                path == "/api/dlna/toggle" && method == "POST" -> {
                    val body = readBody(input, headers)
                    val obj = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                    val enabled = obj.optBoolean("enabled", !dlnaReceiver.isRunning)
                    CastRuntime.setDlnaEnabled(enabled)
                    sendJson(output, 200, dlnaReceiver.getStatusSnapshot().toJson().toString())
                }

                path == "/api/phone/media" && method == "POST" -> {
                    val body = readBody(input, headers)
                    val obj = JSONObject(body)
                    val action = obj.optString("action", "")
                    val ok = PhoneMediaController.dispatchAction(appContext, action)
                    sendJson(output, 200, JSONObject().put("ok", ok).toString())
                }

                path == "/api/carlink/apps" && method == "GET" -> {
                    sendJson(output, 200, CarLinkLauncher.scanAppsJson(appContext, settings).toString())
                }

                path == "/api/apps/installed" && method == "GET" -> {
                    sendJson(output, 200, CarLinkLauncher.scanAllLaunchableAppsJson(appContext, settings).toString())
                }

                path == "/api/apps/custom" && method == "POST" -> {
                    val body = readBody(input, headers)
                    val obj = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                    val action = obj.optString("action", "add").lowercase()
                    when (action) {
                        "add" -> {
                            val pkg = obj.optString("packageName", "").trim()
                            if (pkg.isNotEmpty()) settings.addCustomStreamApp(pkg)
                        }
                        "remove" -> {
                            val pkg = obj.optString("packageName", "").trim()
                            if (pkg.isNotEmpty()) settings.removeCustomStreamApp(pkg)
                        }
                        "set" -> {
                            val arr = obj.optJSONArray("packages")
                            val list = mutableListOf<String>()
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val p = arr.optString(i, "").trim()
                                    if (p.isNotEmpty()) list.add(p)
                                }
                            }
                            settings.setCustomStreamApps(list)
                        }
                    }
                    CastRuntime.notifyAppsChanged()
                    sendJson(
                        output,
                        200,
                        JSONObject()
                            .put("ok", true)
                            .put("apps", CarLinkLauncher.scanAppsJson(appContext, settings))
                            .toString()
                    )
                }

                path == "/api/apps/icon" && method == "GET" -> {
                    val pkg = queryParams["pkg"]?.trim().orEmpty()
                    val png = CarLinkLauncher.getAppIconPng(appContext, pkg)
                    if (png != null) {
                        sendSimpleResponse(output, 200, "OK", "image/png", png, cacheSeconds = 3600)
                    } else {
                        sendSimpleResponse(output, 404, "Not Found", "text/plain", ByteArray(0))
                    }
                }

                path == "/api/carlink/inspect" && method == "GET" -> {
                    val pkg = parseQueryParams(query)["pkg"]?.trim().orEmpty().ifEmpty { "com.miui.carlink" }
                    sendJson(output, 200, CarLinkLauncher.inspectPackageJson(appContext, pkg).toString())
                }

                path == "/api/carlink/launch" && method == "POST" -> {
                    val body = readBody(input, headers)
                    val obj = JSONObject(body)
                    val pkg = obj.optString("packageName", "").trim()
                    val (ok, msg) = if (pkg.isEmpty()) {
                        Pair(false, "缺少 packageName 参数")
                    } else {
                        CarLinkLauncher.launchApp(appContext, pkg)
                    }
                    sendJson(output, 200, JSONObject().put("ok", ok).put("message", msg).toString())
                }

                path == "/api/config" && method == "POST" -> {
                    val body = readBody(input, headers)
                    val obj = JSONObject(body)
                    val cur = settings.config
                    val updated = CastConfig(
                        maxSide = obj.optInt("maxSide", cur.maxSide),
                        fps = obj.optInt("fps", cur.fps),
                        quality = obj.optInt("quality", cur.quality),
                        customDpi = obj.optInt("customDpi", cur.customDpi)
                    )
                    settings.config = updated
                    captureEngine.updateConfig(updated)
                    bgVirtualDisplay.updateConfig(updated)
                    onConfigChangedFromWeb(updated)
                    broadcastMeta()
                    sendJson(output, 200, JSONObject().put("ok", true).put("config", updated.toJson()).toString())
                }

                path == "/api/media/list" && method == "GET" -> {
                    sendJson(output, 200, mediaRepository.listMediaJson().toString())
                }

                path == "/api/wallpapers" && method == "GET" -> {
                    sendJson(output, 200, mediaRepository.listWallpapersJson().toString())
                }

                path.startsWith("/api/media/thumb/") && method == "GET" -> {
                    val id = URLDecoder.decode(path.removePrefix("/api/media/thumb/"), "UTF-8")
                    val bytes = mediaRepository.getThumbnailJpeg(id)
                    if (bytes != null) {
                        sendSimpleResponse(output, 200, "OK", "image/jpeg", bytes, cacheSeconds = 300)
                    } else {
                        sendSimpleResponse(output, 404, "Not Found", "text/plain", ByteArray(0))
                    }
                }

                path.startsWith("/api/media/stream/") && (method == "GET" || method == "HEAD") -> {
                    val id = URLDecoder.decode(path.removePrefix("/api/media/stream/"), "UTF-8")
                    handleMediaStream(socket, output, id, headers["range"], headOnly = (method == "HEAD"))
                }

                path == "/api/playlist" && method == "GET" -> {
                    sendJson(output, 200, settings.getPlaylistJson())
                }

                path == "/api/playlist" && method == "POST" -> {
                    val body = readBody(input, headers)
                    settings.savePlaylistJson(body)
                    broadcastJson(JSONObject().put("type", "playlist_updated"))
                    sendJson(output, 200, """{"ok":true}""")
                }

                method == "GET" -> {
                    serveWebAsset(output, path)
                }

                else -> {
                    sendSimpleResponse(output, 404, "Not Found", "text/plain", "Not Found".toByteArray())
                }
            }
        } catch (_: Exception) {
            // Client closed connection or bad request
        } finally {
            if (!keepOpenForWebSocket) {
                try { socket.close() } catch (_: Exception) {}
            }
        }
    }

    // ==================== Static Web Asset Serving ====================
    private fun serveWebAsset(output: OutputStream, rawPath: String) {
        val cleanPath = when {
            rawPath == "/" || rawPath.isEmpty() -> "index.html"
            else -> rawPath.trimStart('/')
        }
        if (cleanPath.contains("..")) {
            sendSimpleResponse(output, 403, "Forbidden", "text/plain", ByteArray(0))
            return
        }
        val assetPath = "web/$cleanPath"
        val bytes = try {
            appContext.assets.open(assetPath).use { it.readBytes() }
        } catch (_: IOException) {
            null
        }
        if (bytes == null) {
            sendSimpleResponse(output, 404, "Not Found", "text/plain; charset=utf-8", "404 Not Found".toByteArray())
            return
        }
        val mime = when {
            cleanPath.endsWith(".html") -> "text/html; charset=utf-8"
            cleanPath.endsWith(".css") -> "text/css; charset=utf-8"
            cleanPath.endsWith(".js") -> "application/javascript; charset=utf-8"
            cleanPath.endsWith(".svg") -> "image/svg+xml"
            cleanPath.endsWith(".png") -> "image/png"
            cleanPath.endsWith(".json") -> "application/json; charset=utf-8"
            else -> "application/octet-stream"
        }
        val cache = if (cleanPath.startsWith("vendor/")) 86400 else 0
        sendSimpleResponse(output, 200, "OK", mime, bytes, cacheSeconds = cache)
    }

    // ==================== HTTP 206 Partial Content Video Streaming ====================
    private fun handleMediaStream(
        socket: Socket,
        output: OutputStream,
        id: String,
        rangeHeader: String?,
        headOnly: Boolean
    ) {
        val item = mediaRepository.findById(id)
        if (item == null) {
            sendSimpleResponse(output, 404, "Not Found", "text/plain", "Media not found".toByteArray())
            return
        }

        val pfd = try {
            appContext.contentResolver.openFileDescriptor(item.uri, "r")
        } catch (_: Exception) {
            null
        }
        if (pfd == null) {
            sendSimpleResponse(output, 404, "Not Found", "text/plain", "Cannot open media".toByteArray())
            return
        }

        pfd.use { fd ->
            socket.soTimeout = 0
            val channelSize = try {
                FileInputStream(fd.fileDescriptor).channel.size()
            } catch (_: Exception) { 0L }
            val totalLength = when {
                fd.statSize > 0 -> fd.statSize
                channelSize > 0 -> channelSize
                else -> item.size
            }
            if (totalLength <= 0) {
                sendSimpleResponse(output, 500, "Internal Error", "text/plain", ByteArray(0))
                return
            }

            var start = 0L
            var end = totalLength - 1
            var isPartial = false

            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                isPartial = true
                val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
                val dash = spec.indexOf('-')
                if (dash >= 0) {
                    val startPart = spec.substring(0, dash).trim()
                    val endPart = spec.substring(dash + 1).trim()
                    if (startPart.isEmpty() && endPart.isNotEmpty()) {
                        val suffix = endPart.toLongOrNull() ?: 0L
                        start = (totalLength - suffix).coerceAtLeast(0L)
                    } else {
                        start = startPart.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                        if (endPart.isNotEmpty()) {
                            end = endPart.toLongOrNull()?.coerceAtMost(totalLength - 1) ?: (totalLength - 1)
                        }
                    }
                }
            }

            if (start > end || start >= totalLength) {
                val headers = buildString {
                    append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                    append("Content-Range: bytes */$totalLength\r\n")
                    append("Access-Control-Allow-Origin: *\r\n")
                    append("Connection: close\r\n\r\n")
                }
                output.write(headers.toByteArray(StandardCharsets.US_ASCII))
                output.flush()
                return
            }

            val contentLength = end - start + 1
            val statusLine = if (isPartial) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
            val headerStr = buildString {
                append("$statusLine\r\n")
                append("Content-Type: ${item.mimeType}\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Content-Length: $contentLength\r\n")
                if (isPartial) {
                    append("Content-Range: bytes $start-$end/$totalLength\r\n")
                }
                append("Access-Control-Allow-Origin: *\r\n")
                append("Access-Control-Allow-Private-Network: true\r\n")
                append("Connection: close\r\n\r\n")
            }
            output.write(headerStr.toByteArray(StandardCharsets.US_ASCII))
            output.flush()

            if (headOnly) return

            FileInputStream(fd.fileDescriptor).use { fis ->
                fis.channel.position(start)
                val buf = ByteArray(65536)
                var remaining = contentLength
                while (remaining > 0 && running.get()) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = fis.read(buf, 0, toRead)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    remaining -= n
                }
                output.flush()
            }
        }
    }

    // ==================== MJPEG Fallback Stream ====================
    private fun handleMjpegStream(socket: Socket, output: OutputStream) {
        socket.soTimeout = 0
        socket.sendBufferSize = 262144
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: multipart/x-mixed-replace; boundary=carliveframe\r\n")
            append("Cache-Control: no-store, no-cache, must-revalidate\r\n")
            append("Pragma: no-cache\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Private-Network: true\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(StandardCharsets.US_ASCII))
        output.flush()

        var lastSentId = -1L
        while (running.get() && !socket.isClosed) {
            val frame = waitForNextFrame(lastSentId, 1500L)
            if (frame == null) continue
            lastSentId = frame.id
            val partHeader = "--carliveframe\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.jpeg.size}\r\n\r\n"
            output.write(partHeader.toByteArray(StandardCharsets.US_ASCII))
            output.write(frame.jpeg)
            output.write("\r\n".toByteArray(StandardCharsets.US_ASCII))
            output.flush()
        }
    }

    // ==================== RFC 6455 WebSocket Live Screen Stream ====================
    private fun handleWebSocket(
        socket: Socket,
        input: BufferedInputStream,
        output: OutputStream,
        wsKey: String
    ) {
        socket.soTimeout = 0
        socket.sendBufferSize = 262144

        val acceptRaw = MessageDigest.getInstance("SHA-1")
            .digest((wsKey + WS_GUID).toByteArray(StandardCharsets.US_ASCII))
        val acceptKey = Base64.encodeToString(acceptRaw, Base64.NO_WRAP)

        val handshake = buildString {
            append("HTTP/1.1 101 Switching Protocols\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Accept: $acceptKey\r\n\r\n")
        }
        output.write(handshake.toByteArray(StandardCharsets.US_ASCII))
        output.flush()

        val client = WsClient(socket, output)
        wsClients.add(client)
        onClientCountChanged(wsClients.size)

        // Send initial device metadata immediately
        val slot0Bg = bgVirtualDisplay.isSlotRunning(0)
        val anyBg = bgVirtualDisplay.isRunning
        client.sendText(JSONObject().apply {
            put("type", "meta")
            put("phoneName", getPhoneDisplayName())
            put("mirrorActive", captureEngine.isRunning || slot0Bg)
            put("mirrorMode", if (slot0Bg) "bg_virtual" else "screen_mirror")
            put("bgVirtualDisplay", bgVirtualDisplay.toStatusJson())
            put("capturedContentVisible", if (slot0Bg) true else captureEngine.capturedContentVisible)
            put("singleAppMode", if (slot0Bg) false else captureEngine.singleAppModeDetected)
            put("touchControlEnabled", CarTouchAccessibilityService.isEnabled || anyBg)
            put("width", if (slot0Bg) (bgVirtualDisplay.getSlotInfo(0)?.width ?: bgVirtualDisplay.width) else captureEngine.captureWidth)
            put("height", if (slot0Bg) (bgVirtualDisplay.getSlotInfo(0)?.height ?: bgVirtualDisplay.height) else captureEngine.captureHeight)
            put("clients", wsClients.size)
            put("config", settings.config.toJson())
            put("dlna", dlnaReceiver.getStatusSnapshot().toJson())
        }.toString())

        // Dedicated multiplexed frame writer task (Primary/Slot0 raw JPEG + Secondary Slots 1..3 prefixed with 8-byte CLVD header)
        val writerFuture = clientExecutor?.submit {
            var lastPrimaryId = -1L
            val lastSlotIds = LongArray(BgVirtualDisplayBridge.MAX_SLOTS) { -1L }
            while (running.get() && client.isOpen) {
                var sentAny = false

                // 1. Primary mirror / Slot 0 frame (raw JPEG for 100% backward compatibility)
                val primary = captureEngine.latestFrame.get()
                if (primary != null && primary.id != lastPrimaryId) {
                    lastPrimaryId = primary.id
                    if (!client.sendBinary(primary.jpeg)) break
                    sentAny = true
                }

                // 2. Secondary VirtualDisplay slots 1..3 (8-byte header: "CLVD" + slotId + reserved3 + JPEG)
                for (slotId in 1 until BgVirtualDisplayBridge.MAX_SLOTS) {
                    val sp = bgVirtualDisplay.getLatestSlotFrame(slotId)
                    if (sp != null && sp.id != lastSlotIds[slotId]) {
                        lastSlotIds[slotId] = sp.id
                        val packet = ByteArray(8 + sp.jpeg.size)
                        packet[0] = 'C'.code.toByte()
                        packet[1] = 'L'.code.toByte()
                        packet[2] = 'V'.code.toByte()
                        packet[3] = 'D'.code.toByte()
                        packet[4] = (slotId and 0xFF).toByte()
                        packet[5] = 0
                        packet[6] = 0
                        packet[7] = 0
                        System.arraycopy(sp.jpeg, 0, packet, 8, sp.jpeg.size)
                        if (!client.sendBinary(packet)) {
                            client.closeQuietly()
                            break
                        }
                        sentAny = true
                    }
                }
                if (!client.isOpen) break

                if (!sentAny) {
                    var interrupted = false
                    synchronized(captureEngine.frameSignal) {
                        val pAfter = captureEngine.latestFrame.get()
                        var hasNew = (pAfter != null && pAfter.id != lastPrimaryId)
                        if (!hasNew) {
                            for (slotId in 1 until BgVirtualDisplayBridge.MAX_SLOTS) {
                                val spAfter = bgVirtualDisplay.getLatestSlotFrame(slotId)
                                if (spAfter != null && spAfter.id != lastSlotIds[slotId]) {
                                    hasNew = true
                                    break
                                }
                            }
                        }
                        if (!hasNew) {
                            try {
                                captureEngine.frameSignal.wait(350L)
                            } catch (_: InterruptedException) {
                                interrupted = true
                            }
                        }
                    }
                    if (interrupted) break
                }
            }
            client.closeQuietly()
        }

        // Reader loop handles incoming client pings, acks, and clean close frames
        try {
            val dis = DataInputStream(input)
            while (running.get() && client.isOpen) {
                val b0 = dis.readUnsignedByte()
                val b1 = dis.readUnsignedByte()
                val opcode = b0 and 0x0F
                val masked = (b1 and 0x80) != 0
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) {
                    len = dis.readUnsignedShort().toLong()
                } else if (len == 127L) {
                    len = dis.readLong()
                }
                if (len < 0 || len > 1_048_576L) break

                val maskKey = if (masked) ByteArray(4).also { dis.readFully(it) } else null
                val payload = ByteArray(len.toInt())
                dis.readFully(payload)
                if (maskKey != null) {
                    for (i in payload.indices) {
                        payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
                    }
                }

                when (opcode) {
                    0x01 -> handleWsTextMessage(client, String(payload, StandardCharsets.UTF_8))
                    0x08 -> break // Close frame
                    0x09 -> client.sendPong(payload)
                }
            }
        } catch (_: Exception) {
            // Disconnected
        } finally {
            client.closeQuietly()
            writerFuture?.cancel(true)
            wsClients.remove(client)
            onClientCountChanged(wsClients.size)
        }
    }

    private fun handleWsTextMessage(client: WsClient, raw: String) {
        try {
            val obj = JSONObject(raw)
            when (obj.optString("type")) {
                "ping" -> {
                    val pong = JSONObject()
                        .put("type", "pong")
                        .put("ts", obj.optLong("ts", 0L))
                    client.sendText(pong.toString())
                }

                "viewport_size" -> {
                    val slotId = obj.optInt("slotId", 0).coerceIn(0, BgVirtualDisplayBridge.MAX_SLOTS - 1)
                    val vw = obj.optInt("width", 0)
                    val vh = obj.optInt("height", 0)
                    val isFs = obj.optBoolean("fullscreen", false)
                    if (vw >= 180 && vh >= 180) {
                        if (bgVirtualDisplay.isSlotRunning(slotId)) {
                            bgVirtualDisplay.updateSlotViewportHint(slotId, vw, vh, isFs)
                        } else if (slotId == 0) {
                            captureEngine.updateViewportHint(vw, vh)
                        }
                    }
                }

                "dlna_state" -> {
                    val st = obj.optString("state", "")
                    val pos = if (obj.has("positionSec")) obj.optInt("positionSec", -1) else null
                    val dur = if (obj.has("durationSec")) obj.optInt("durationSec", -1) else null
                    val vol = if (obj.has("volume")) obj.optInt("volume", -1) else null
                    val muted = if (obj.has("muted")) obj.optBoolean("muted", false) else null
                    dlnaReceiver.updatePlaybackFromBrowser(
                        newState = st.takeIf { it.isNotBlank() },
                        posSec = pos?.takeIf { it >= 0 },
                        durSec = dur?.takeIf { it >= 0 },
                        vol = vol?.takeIf { it >= 0 },
                        isMuted = muted
                    )
                }

                "phone_media" -> {
                    val action = obj.optString("action", "")
                    if (action.isNotEmpty()) {
                        PhoneMediaController.dispatchAction(appContext, action)
                    }
                }

                "touch_tap" -> {
                    val slotId = obj.optInt("slotId", 0).coerceIn(0, BgVirtualDisplayBridge.MAX_SLOTS - 1)
                    val x = obj.optDouble("x", -1.0).toFloat()
                    val y = obj.optDouble("y", -1.0).toFloat()
                    val dur = obj.optLong("duration", 55L)
                    if (x in 0f..1f && y in 0f..1f) {
                        if (bgVirtualDisplay.isSlotRunning(slotId)) {
                            bgVirtualDisplay.injectTap(x, y, dur, slotId)
                        } else if (slotId == 0) {
                            val svc = CarTouchAccessibilityService.instance
                            if (svc != null) {
                                svc.performTap(x, y, dur)
                            } else {
                                client.sendText(
                                    JSONObject()
                                        .put("type", "touch_notice")
                                        .put("message", "请先在手机 App 开启「车机反向触控（无障碍）」或使用「后台虚拟屏流转」")
                                        .toString()
                                )
                            }
                        }
                    }
                }

                "touch_swipe" -> {
                    val slotId = obj.optInt("slotId", 0).coerceIn(0, BgVirtualDisplayBridge.MAX_SLOTS - 1)
                    val ptsArr = obj.optJSONArray("points")
                    if (ptsArr != null && ptsArr.length() >= 2) {
                        val pts = mutableListOf<Pair<Float, Float>>()
                        for (i in 0 until ptsArr.length()) {
                            val p = ptsArr.optJSONObject(i) ?: continue
                            val px = p.optDouble("x", -1.0).toFloat()
                            val py = p.optDouble("y", -1.0).toFloat()
                            if (px in 0f..1f && py in 0f..1f) {
                                pts.add(Pair(px, py))
                            }
                        }
                        if (pts.size >= 2) {
                            val dur = obj.optLong("duration", 220L)
                            if (bgVirtualDisplay.isSlotRunning(slotId)) {
                                bgVirtualDisplay.injectSwipe(pts, dur, slotId)
                            } else if (slotId == 0) {
                                val svc = CarTouchAccessibilityService.instance
                                if (svc != null) {
                                    svc.performSwipe(pts, dur)
                                } else {
                                    client.sendText(
                                        JSONObject()
                                            .put("type", "touch_notice")
                                            .put("message", "请先在手机 App 开启「车机反向触控（无障碍）」或使用「后台虚拟屏流转」")
                                            .toString()
                                    )
                                }
                            }
                        }
                    }
                }

                "nav_key" -> {
                    val slotId = obj.optInt("slotId", 0).coerceIn(0, BgVirtualDisplayBridge.MAX_SLOTS - 1)
                    val key = obj.optString("key", "")
                    if (key.isNotEmpty()) {
                        if (bgVirtualDisplay.isSlotRunning(slotId)) {
                            bgVirtualDisplay.injectNavKey(key, slotId)
                        } else if (slotId == 0) {
                            val svc = CarTouchAccessibilityService.instance
                            if (svc != null) {
                                svc.performNavKey(key)
                            } else {
                                client.sendText(
                                    JSONObject()
                                        .put("type", "touch_notice")
                                        .put("message", "请先在手机 App 开启「车机反向触控（无障碍）」或使用「后台虚拟屏流转」")
                                        .toString()
                                )
                            }
                        }
                    }
                }

                "launch_app" -> {
                    val slotId = obj.optInt("slotId", 0).coerceIn(0, BgVirtualDisplayBridge.MAX_SLOTS - 1)
                    val pkg = obj.optString("packageName", "").trim()
                    val name = obj.optString("name", pkg).trim()
                    val inBg = obj.optBoolean("inBackground", bgVirtualDisplay.isSlotRunning(slotId))
                    val prefW = obj.optInt("width", 0)
                    val prefH = obj.optInt("height", 0)
                    if (pkg.isNotEmpty()) {
                        val (ok, msg) = if (inBg) {
                            CastRuntime.startBgVirtualDisplay(appContext, pkg, name, slotId, prefW, prefH)
                        } else {
                            CarLinkLauncher.launchApp(appContext, pkg)
                        }
                        client.sendText(
                            JSONObject()
                                .put("type", "launch_result")
                                .put("ok", ok)
                                .put("slotId", slotId)
                                .put("message", msg)
                                .toString()
                        )
                    }
                }
            }
        } catch (_: Exception) {}
    }

    private fun waitForNextFrame(lastSentId: Long, timeoutMs: Long): FramePacket? {
        val current = captureEngine.latestFrame.get()
        if (current != null && current.id != lastSentId) return current
        synchronized(captureEngine.frameSignal) {
            val afterLock = captureEngine.latestFrame.get()
            if (afterLock != null && afterLock.id != lastSentId) return afterLock
            try {
                captureEngine.frameSignal.wait(timeoutMs.coerceAtMost(450L))
            } catch (_: InterruptedException) {
                return null
            }
        }
        val next = captureEngine.latestFrame.get()
        return if (next != null && next.id != lastSentId) next else null
    }

    // ==================== UPnP GENA Subscription & DLNA Session Media Bridge ====================
    private fun handleDlnaEventSubscription(
        output: OutputStream,
        method: String,
        headers: Map<String, String>
    ) {
        val sid = headers["sid"]?.takeIf { it.isNotBlank() } ?: "uuid:${UUID.randomUUID()}"
        val resp = buildString {
            append("HTTP/1.1 200 OK\r\n")
            if (method == "SUBSCRIBE") {
                append("SID: $sid\r\n")
                append("TIMEOUT: Second-1800\r\n")
            }
            append("SERVER: Android/${Build.VERSION.RELEASE} UPnP/1.0 CarLiveCast/2.1\r\n")
            append("Content-Length: 0\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(resp.toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val out = mutableMapOf<String, String>()
        query.split('&').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                out[k] = v
            }
        }
        return out
    }

    private fun handleDlnaMediaRelay(
        socket: Socket,
        output: OutputStream,
        query: String,
        rangeHeader: String?,
        headOnly: Boolean
    ) {
        val params = parseQueryParams(query)
        val targetUrl = when {
            params.containsKey("sid") -> {
                val sid = params["sid"]?.toLongOrNull() ?: -1L
                dlnaReceiver.getActiveSessionUri(sid)
            }
            params.containsKey("seg") -> {
                val seg = params["seg"] ?: ""
                dlnaReceiver.resolveAllowedSegment(seg)
            }
            else -> null
        }

        val initialUrl = targetUrl?.takeIf { it.isNotBlank() && isSafeRelayTarget(it) } ?: run {
            sendSimpleResponse(output, 403, "Forbidden", "text/plain", "Blocked or unavailable media URL".toByteArray())
            return
        }

        var conn: HttpURLConnection? = null
        try {
            socket.soTimeout = 0
            var current: String = initialUrl
            var redirects = 0
            while (redirects < 6) {
                if (!isSafeRelayTarget(current)) {
                    sendSimpleResponse(output, 403, "Forbidden", "text/plain", "Blocked redirect target".toByteArray())
                    return
                }
                val c = (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = if (headOnly) "HEAD" else "GET"
                    connectTimeout = 10_000
                    readTimeout = 20_000
                    setRequestProperty("Accept", "*/*")
                    if (!rangeHeader.isNullOrBlank()) {
                        setRequestProperty("Range", rangeHeader)
                    }
                }
                val code = c.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc.isNullOrBlank()) {
                        sendSimpleResponse(output, 502, "Bad Gateway", "text/plain", ByteArray(0))
                        return
                    }
                    current = URI(current).resolve(loc).toString()
                    redirects++
                    continue
                }
                conn = c
                break
            }

            val upstream = conn ?: run {
                sendSimpleResponse(output, 502, "Bad Gateway", "text/plain", ByteArray(0))
                return
            }

            val statusCode = upstream.responseCode
            val contentType = upstream.contentType ?: "application/octet-stream"
            val looksLikeM3u8 = !headOnly && statusCode == 200 && (
                contentType.contains("mpegurl", ignoreCase = true) ||
                    current.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
            )

            if (looksLikeM3u8) {
                val rawText = upstream.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                if (rawText.trimStart().startsWith("#EXTM3U")) {
                    val rewritten = rewriteHlsPlaylistForLan(rawText, current)
                    sendSimpleResponse(
                        output,
                        200,
                        "OK",
                        "application/vnd.apple.mpegurl; charset=utf-8",
                        rewritten.toByteArray(StandardCharsets.UTF_8)
                    )
                    return
                }
                sendSimpleResponse(output, 200, "OK", contentType, rawText.toByteArray(StandardCharsets.UTF_8))
                return
            }

            val statusText = when (statusCode) {
                200 -> "OK"
                206 -> "Partial Content"
                416 -> "Range Not Satisfiable"
                else -> "Upstream Response"
            }
            val contentLength = upstream.contentLengthLong
            val contentRange = upstream.getHeaderField("Content-Range")
            val acceptRanges = upstream.getHeaderField("Accept-Ranges") ?: "bytes"

            val respHeaders = buildString {
                append("HTTP/1.1 $statusCode $statusText\r\n")
                append("Content-Type: $contentType\r\n")
                if (contentLength >= 0) {
                    append("Content-Length: $contentLength\r\n")
                }
                if (!contentRange.isNullOrBlank()) {
                    append("Content-Range: $contentRange\r\n")
                }
                append("Accept-Ranges: $acceptRanges\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Access-Control-Allow-Private-Network: true\r\n")
                append("Cache-Control: no-store\r\n")
                append("Connection: close\r\n\r\n")
            }
            output.write(respHeaders.toByteArray(StandardCharsets.US_ASCII))
            output.flush()

            if (headOnly) return

            val stream = if (statusCode in 200..299) upstream.inputStream else (upstream.errorStream ?: return)
            stream.use { ins ->
                val buf = ByteArray(65536)
                while (running.get() && !socket.isClosed) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                }
                output.flush()
            }
        } catch (_: Throwable) {
            try {
                sendSimpleResponse(output, 502, "Bad Gateway", "text/plain", ByteArray(0))
            } catch (_: Throwable) {}
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun rewriteHlsPlaylistForLan(playlistText: String, baseUrl: String): String {
        val baseUri = try { URI(baseUrl) } catch (_: Throwable) { null }
        fun registerUrl(rawRef: String): String {
            val resolved = try {
                if (baseUri != null) baseUri.resolve(rawRef.trim()).toString() else rawRef.trim()
            } catch (_: Throwable) {
                rawRef.trim()
            }
            val digest = MessageDigest.getInstance("SHA-1")
                .digest(resolved.toByteArray(StandardCharsets.UTF_8))
                .take(10)
                .joinToString("") { "%02x".format(it) }
            dlnaReceiver.registerAllowedSegment(digest, resolved)
            return "/api/dlna/media?seg=$digest"
        }

        val uriAttrRegex = Regex("""URI="([^"]+)"""")
        return playlistText.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> {
                    if (trimmed.contains("URI=\"")) {
                        uriAttrRegex.replace(line) { m ->
                            """URI="${registerUrl(m.groupValues[1])}""""
                        }
                    } else {
                        line
                    }
                }
                else -> registerUrl(trimmed)
            }
        }
    }

    // ==================== HTTP Helper Methods ====================
    private fun readAsciiLine(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream(128)
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buf.size() == 0) null else buf.toString("UTF-8")
            }
            if (b == '\n'.code) {
                val arr = buf.toByteArray()
                val end = if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size
                return String(arr, 0, end, StandardCharsets.UTF_8)
            }
            buf.write(b)
            prev = b
        }
    }

    private fun readBody(input: BufferedInputStream, headers: Map<String, String>): String {
        val te = headers["transfer-encoding"] ?: ""
        if (te.contains("chunked", ignoreCase = true)) {
            val out = ByteArrayOutputStream(2048)
            while (out.size() < 2_000_000) {
                val sizeLine = readAsciiLine(input)?.trim()?.substringBefore(';')?.trim() ?: break
                val chunkSize = sizeLine.toIntOrNull(16) ?: break
                if (chunkSize <= 0) {
                    // Consume trailing CRLF / trailers
                    while (true) {
                        val trailer = readAsciiLine(input) ?: break
                        if (trailer.isEmpty()) break
                    }
                    break
                }
                val buf = ByteArray(chunkSize.coerceAtMost(2_000_000 - out.size()))
                var offset = 0
                while (offset < buf.size) {
                    val n = input.read(buf, offset, buf.size - offset)
                    if (n <= 0) break
                    offset += n
                }
                out.write(buf, 0, offset)
                // Consume CRLF after chunk payload
                readAsciiLine(input)
            }
            return out.toString("UTF-8")
        }
        val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 2_000_000) ?: 0
        if (len <= 0) return ""
        val bytes = ByteArray(len)
        var offset = 0
        while (offset < len) {
            val n = input.read(bytes, offset, len - offset)
            if (n <= 0) break
            offset += n
        }
        return String(bytes, 0, offset, StandardCharsets.UTF_8)
    }

    private fun sendSoapXmlResponse(output: OutputStream, body: ByteArray) {
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/xml; charset=\"utf-8\"\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("EXT:\r\n")
            append("SERVER: Android/${Build.VERSION.RELEASE} UPnP/1.0 CarLiveCast/2.1\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun sendAuthSuccessJson(output: OutputStream, token: String) {
        val body = JSONObject().put("ok", true).put("token", token).toString().toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Set-Cookie: $SESSION_COOKIE_NAME=$token; Path=/; HttpOnly; SameSite=Strict; Max-Age=43200\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("X-Frame-Options: SAMEORIGIN\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Private-Network: true\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type, Range, X-Cast-Token\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    private fun sendJson(output: OutputStream, statusCode: Int, json: String) {
        val reason = when (statusCode) {
            200 -> "OK"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            429 -> "Too Many Requests"
            else -> "Error"
        }
        sendSimpleResponse(
            output,
            statusCode,
            reason,
            "application/json; charset=utf-8",
            json.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private fun sendSimpleResponse(
        output: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
        cacheSeconds: Int = 0
    ) {
        val cacheHeader = if (cacheSeconds > 0) "public, max-age=$cacheSeconds" else "no-store"
        val headers = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: $cacheHeader\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("X-Frame-Options: SAMEORIGIN\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Private-Network: true\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type, Range, X-Cast-Token\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        if (body.isNotEmpty()) {
            output.write(body)
        }
        output.flush()
    }

    private class WsClient(
        private val socket: Socket,
        private val output: OutputStream
    ) {
        private val writeLock = Any()
        private val open = AtomicBoolean(true)

        val isOpen: Boolean
            get() = open.get() && !socket.isClosed

        fun sendText(text: String): Boolean = sendFrame(0x01, text.toByteArray(StandardCharsets.UTF_8))
        fun sendBinary(data: ByteArray): Boolean = sendFrame(0x02, data)
        fun sendPong(data: ByteArray): Boolean = sendFrame(0x0A, data)

        private fun sendFrame(opcode: Int, payload: ByteArray): Boolean {
            if (!isOpen) return false
            synchronized(writeLock) {
                if (!isOpen) return false
                return try {
                    val len = payload.size
                    output.write(0x80 or (opcode and 0x0F))
                    when {
                        len < 126 -> output.write(len)
                        len <= 65535 -> {
                            output.write(126)
                            output.write((len ushr 8) and 0xFF)
                            output.write(len and 0xFF)
                        }
                        else -> {
                            output.write(127)
                            val longLen = len.toLong()
                            for (shift in 56 downTo 0 step 8) {
                                output.write(((longLen ushr shift) and 0xFFL).toInt())
                            }
                        }
                    }
                    output.write(payload)
                    output.flush()
                    true
                } catch (_: IOException) {
                    closeQuietly()
                    false
                }
            }
        }

        fun closeQuietly() {
            if (open.compareAndSet(true, false)) {
                try { socket.close() } catch (_: Exception) {}
            }
        }
    }

    companion object {
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private const val SESSION_COOKIE_NAME = "carlive_sid"
        private const val SESSION_TTL_MS = 12L * 3600L * 1000L
        private const val MAX_PIN_FAILS = 5
        private const val PIN_LOCKOUT_MS = 30_000L
    }
}
