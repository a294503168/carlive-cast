package com.carlive.cast.vdisplay

import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Process
import com.carlive.cast.CastConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * App-side Controller & IPC Bridge for BgCastDaemon (EasyControl-inspired Background App Streaming).
 *
 * Security model:
 * - Creates a random one-time abstract LocalServerSocket.
 * - Accepts EXACTLY ONE peer connection and enforces kernel SO_PEERCRED UID == Process.SHELL_UID (2000).
 * - Immediately closes LocalServerSocket so no second client can attach.
 * - Streams frames directly into ScreenCaptureEngine external pipeline & routes browser touches strictly to vdId.
 */
class BgVirtualDisplayBridge(
    private val context: Context,
    private val onFrameReceived: (jpeg: ByteArray, width: Int, height: Int) -> Unit,
    private val onStateChanged: () -> Unit,
    private val onToastEvent: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val adbController by lazy { LocalAdbController(appContext) }

    private val running = AtomicBoolean(false)
    private val writeLock = Any()

    private var daemonSocket: LocalSocket? = null
    private var outStream: DataOutputStream? = null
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

    fun pairWirelessDebugging(pairingPort: Int, pairingCode: String): Pair<Boolean, String> {
        return adbController.pairLoopback(pairingPort, pairingCode)
    }

    fun discoverPairingPort(): Int = adbController.discoverLocalServicePort("_adb-tls-pairing._tcp.", 2500L)
    fun discoverConnectPort(): Int = adbController.discoverLocalServicePort("_adb-tls-connect._tcp.", 2500L)

    fun regenerateKeys() {
        adbController.regenerateIdentity()
    }

    fun start(
        connectPort: Int,
        config: CastConfig,
        initialPackage: String? = null,
        initialAppName: String? = null,
        preferredWidth: Int = 720,
        preferredHeight: Int = 1280
    ): Pair<Boolean, String> {
        if (running.get()) {
            if (!initialPackage.isNullOrBlank()) {
                launchApp(initialPackage, initialAppName ?: initialPackage)
            }
            return Pair(true, "后台虚拟屏已在运行")
        }

        lastError = ""
        val randBytes = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val socketName = "carlive_vd_" + randBytes.joinToString("") { "%02x".format(it) }

        var serverSock: LocalServerSocket? = null
        val acceptedLatch = CountDownLatch(1)
        val readyLatch = CountDownLatch(1)
        var acceptedPeer: LocalSocket? = null
        var acceptErr: String? = null

        try {
            serverSock = LocalServerSocket(socketName)
            val ss = serverSock
            val acceptThread = Thread({
                try {
                    val peer = ss.accept()
                    val peerUid = peer.peerCredentials?.uid ?: -1
                    // Kernel-enforced UID check: ONLY Android shell (uid=2000) may connect!
                    if (peerUid != Process.SHELL_UID) {
                        try { peer.close() } catch (_: Exception) {}
                        acceptErr = "安全校验失败：非法进程尝试连接 (uid=$peerUid)"
                    } else {
                        acceptedPeer = peer
                    }
                } catch (t: Throwable) {
                    acceptErr = t.message
                } finally {
                    try { ss.close() } catch (_: Exception) {}
                    acceptedLatch.countDown()
                }
            }, "CarLiveVdAccept")
            acceptThread.start()

            val apkPath = appContext.applicationInfo.sourceDir
            val (bootOk, bootMsg) = adbController.bootstrapDaemon(connectPort, apkPath, socketName)
            if (!bootOk) {
                try { serverSock.close() } catch (_: Exception) {}
                lastError = bootMsg
                onStateChanged()
                return Pair(false, bootMsg)
            }

            if (!acceptedLatch.await(4500L, TimeUnit.MILLISECONDS) || acceptedPeer == null) {
                try { serverSock.close() } catch (_: Exception) {}
                val reason = acceptErr ?: "后台虚拟屏进程握手超时，请确认无线调试已开启且已配对"
                lastError = reason
                onStateChanged()
                return Pair(false, reason)
            }

            val peer = acceptedPeer!!
            daemonSocket = peer
            outStream = DataOutputStream(peer.outputStream)
            running.set(true)

            val dis = DataInputStream(peer.inputStream)
            readerThread = Thread({
                readLoop(dis, readyLatch)
            }, "CarLiveVdReader").apply { start() }

            val targetW = (preferredWidth.coerceIn(480, 1440) and 0x7FFFFFFE)
            val targetH = (preferredHeight.coerceIn(480, 1920) and 0x7FFFFFFE)
            width = targetW
            height = targetH

            sendCommand(JSONObject().apply {
                put("cmd", "init")
                put("width", targetW)
                put("height", targetH)
                put("dpi", 280)
                put("fps", config.fps)
                put("quality", config.quality)
            })

            if (!readyLatch.await(4000L, TimeUnit.MILLISECONDS) || virtualDisplayId <= 0) {
                val reason = lastError.ifBlank { "创建后台虚拟屏失败，请检查系统兼容性" }
                stop()
                return Pair(false, reason)
            }

            onStateChanged()
            if (!initialPackage.isNullOrBlank()) {
                launchApp(initialPackage, initialAppName ?: initialPackage)
            }
            return Pair(true, "后台虚拟屏 #$virtualDisplayId 已就绪（独立运行，不随切后台冻结）")
        } catch (t: Throwable) {
            try { serverSock?.close() } catch (_: Exception) {}
            stop()
            val msg = "启动后台虚拟屏异常: ${t.message ?: t.javaClass.simpleName}"
            lastError = msg
            return Pair(false, msg)
        }
    }

    fun launchApp(packageName: String, displayName: String = packageName): Boolean {
        if (!running.get()) return false
        if (!PKG_REGEX.matches(packageName)) return false
        activePackage = packageName
        activeAppName = displayName
        sendCommand(JSONObject().apply {
            put("cmd", "launch")
            put("package", packageName)
        })
        onStateChanged()
        return true
    }

    fun injectTap(normX: Float, normY: Float, durationMs: Long) {
        if (!running.get()) return
        sendCommand(JSONObject().apply {
            put("cmd", "touch_tap")
            put("x", normX.coerceIn(0f, 1f).toDouble())
            put("y", normY.coerceIn(0f, 1f).toDouble())
            put("duration", durationMs.coerceIn(30L, 1200L))
        })
    }

    fun injectSwipe(points: List<Pair<Float, Float>>, durationMs: Long) {
        if (!running.get() || points.size < 2) return
        val arr = JSONArray()
        points.take(36).forEach { (x, y) ->
            arr.put(JSONObject().put("x", x.coerceIn(0f, 1f).toDouble()).put("y", y.coerceIn(0f, 1f).toDouble()))
        }
        sendCommand(JSONObject().apply {
            put("cmd", "touch_swipe")
            put("points", arr)
            put("duration", durationMs.coerceIn(60L, 1500L))
        })
    }

    fun injectNavKey(key: String) {
        if (!running.get()) return
        sendCommand(JSONObject().apply {
            put("cmd", "nav_key")
            put("key", key)
        })
    }

    fun updateConfig(config: CastConfig) {
        if (!running.get()) return
        sendCommand(JSONObject().apply {
            put("cmd", "config")
            put("fps", config.fps)
            put("quality", config.quality)
        })
    }

    fun updateViewportHint(vpW: Int, vpH: Int) {
        if (!running.get()) return
        // Clamp to crisp automotive resolution while matching exact car browser aspect ratio!
        val scale = minOf(1280f / maxOf(vpW, vpH).coerceAtLeast(1), 1f)
        val targetW = ((vpW * scale).toInt().coerceIn(480, 1280) and 0x7FFFFFFE)
        val targetH = ((vpH * scale).toInt().coerceIn(480, 1600) and 0x7FFFFFFE)
        if (abs(targetW - width) < 40 && abs(targetH - height) < 40) return
        width = targetW
        height = targetH
        sendCommand(JSONObject().apply {
            put("cmd", "resize")
            put("width", targetW)
            put("height", targetH)
            put("dpi", if (targetW > targetH) 240 else 280)
        })
    }

    fun stop() {
        val wasRunning = running.getAndSet(false)
        try {
            if (wasRunning) {
                sendCommand(JSONObject().put("cmd", "stop"))
            }
        } catch (_: Exception) {}
        try { daemonSocket?.close() } catch (_: Exception) {}
        daemonSocket = null
        outStream = null
        readerThread = null
        virtualDisplayId = -1
        activePackage = ""
        activeAppName = ""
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
        put("lastError", lastError)
    }

    private fun readLoop(dis: DataInputStream, readyLatch: CountDownLatch) {
        try {
            while (running.get()) {
                val magic = dis.readInt()
                val len = dis.readInt()
                if (len <= 0 || len > 8_388_608) break

                when (magic) {
                    MAGIC_FRM -> {
                        if (len <= 8) break
                        val w = dis.readInt()
                        val h = dis.readInt()
                        val jpeg = ByteArray(len - 8)
                        dis.readFully(jpeg)
                        width = w
                        height = h
                        onFrameReceived(jpeg, w, h)
                    }

                    MAGIC_EVT -> {
                        val raw = ByteArray(len)
                        dis.readFully(raw)
                        val evt = JSONObject(String(raw, StandardCharsets.UTF_8))
                        when (evt.optString("type")) {
                            "ready" -> {
                                virtualDisplayId = evt.optInt("displayId", -1)
                                width = evt.optInt("width", width)
                                height = evt.optInt("height", height)
                                readyLatch.countDown()
                            }
                            "resized" -> {
                                width = evt.optInt("width", width)
                                height = evt.optInt("height", height)
                                onStateChanged()
                            }
                            "launched" -> {
                                val msg = evt.optString("message", "")
                                if (msg.isNotBlank()) onToastEvent(msg)
                            }
                            "error" -> {
                                lastError = evt.optString("message", "虚拟屏异常")
                                onToastEvent(lastError)
                                readyLatch.countDown()
                            }
                        }
                    }

                    else -> break
                }
            }
        } catch (_: Throwable) {
            // Daemon exited
        } finally {
            readyLatch.countDown()
            stop()
        }
    }

    private fun sendCommand(json: JSONObject) {
        val bytes = json.toString().toByteArray(StandardCharsets.UTF_8)
        synchronized(writeLock) {
            val out = outStream ?: return
            try {
                out.writeInt(MAGIC_CMD)
                out.writeInt(bytes.size)
                out.write(bytes)
                out.flush()
            } catch (_: Throwable) {
                stop()
            }
        }
    }

    companion object {
        private const val MAGIC_CMD = 0x434D4430
        private const val MAGIC_EVT = 0x45565430
        private const val MAGIC_FRM = 0x46524D45
        private val PKG_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
    }
}
