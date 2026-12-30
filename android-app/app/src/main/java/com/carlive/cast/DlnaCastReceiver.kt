package com.carlive.cast

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class DlnaStatusSnapshot(
    val running: Boolean,
    val deviceName: String,
    val transportState: String,
    val currentTitle: String,
    val currentUri: String,
    val positionSec: Int,
    val durationSec: Int,
    val volume: Int,
    val muted: Boolean,
    val sessionId: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("running", running)
        put("deviceName", deviceName)
        put("transportState", transportState)
        put("currentTitle", currentTitle)
        put("currentUri", currentUri)
        put("positionSec", positionSec)
        put("durationSec", durationSec)
        put("volume", volume)
        put("muted", muted)
        put("sessionId", sessionId)
    }
}

/**
 * Pure-Kotlin standard UPnP / DLNA MediaRenderer (DMR) receiver.
 * Enables "TV Cast / 投屏" buttons inside mainstream video apps on the phone or LAN
 * to cast video streams directly to the CarLive Cast car browser player.
 */
class DlnaCastReceiver(
    private val context: Context,
    private val settings: CastSettings,
    private val onPlayRequested: (sessionId: Long, title: String, rawUri: String, isHls: Boolean) -> Unit,
    private val onControlCommand: (action: String, positionSec: Int?, volume: Int?, muted: Boolean?) -> Unit,
    private val onStateChanged: () -> Unit
) {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private val sessionIdGen = AtomicLong(0L)

    val deviceUuid: String = settings.getOrCreateDlnaUuid()

    @Volatile
    private var httpPort: Int = 8080

    @Volatile
    private var transportState: String = "NO_MEDIA_PRESENT"

    @Volatile
    private var currentUri: String = ""

    @Volatile
    private var nextUri: String = ""

    @Volatile
    private var currentMetaData: String = ""

    @Volatile
    private var currentTitle: String = ""

    @Volatile
    private var positionSec: Int = 0

    @Volatile
    private var durationSec: Int = 0

    @Volatile
    private var volume: Int = 85

    @Volatile
    private var muted: Boolean = false

    @Volatile
    private var activeSessionId: Long = 0L

    @Volatile
    private var lastAutoPlayUri: String = ""

    @Volatile
    private var lastAutoPlayAtMs: Long = 0L

    @Volatile
    private var activeControllerIp: String = ""

    // Track allowed HLS segment URLs resolved from the active DLNA session manifest
    private val allowedSegmentUrls = ConcurrentHashMap<String, String>()

    private var multicastLock: WifiManager.MulticastLock? = null
    private var ssdpSocket: MulticastSocket? = null
    private var listenThread: Thread? = null
    private var announceScheduler: ScheduledExecutorService? = null
    private val joinedInterfaces = mutableSetOf<String>()

    val isRunning: Boolean
        get() = running.get()

    fun getStatusSnapshot(): DlnaStatusSnapshot {
        return DlnaStatusSnapshot(
            running = running.get(),
            deviceName = settings.dlnaDeviceName,
            transportState = transportState,
            currentTitle = currentTitle,
            currentUri = currentUri,
            positionSec = positionSec,
            durationSec = durationSec,
            volume = volume,
            muted = muted,
            sessionId = activeSessionId
        )
    }

    fun getActiveSessionUri(sessionId: Long): String? {
        if (sessionId <= 0L || sessionId != activeSessionId) return null
        return currentUri.takeIf { it.isNotBlank() }
    }

    fun registerAllowedSegment(token: String, url: String) {
        if (allowedSegmentUrls.size > 4000) {
            allowedSegmentUrls.clear()
        }
        allowedSegmentUrls[token] = url
    }

    fun resolveAllowedSegment(token: String): String? = allowedSegmentUrls[token]

    @Synchronized
    fun start(port: Int): Boolean {
        httpPort = port
        if (running.get()) {
            sendNotifyAll("ssdp:alive")
            return true
        }
        running.set(true)
        acquireMulticastLock()

        val group = InetAddress.getByName(SSDP_ADDR)
        val socket = try {
            MulticastSocket(null).apply {
                reuseAddress = true
                timeToLive = 4
                try {
                    @Suppress("DEPRECATION")
                    loopbackMode = false
                } catch (_: Throwable) {}
                bind(InetSocketAddress(SSDP_PORT))
            }
        } catch (_: Throwable) {
            // Fallback to ephemeral port for sending NOTIFY beacons if 1900 is exclusively held
            try {
                MulticastSocket().apply {
                    reuseAddress = true
                    timeToLive = 4
                }
            } catch (_: Throwable) {
                running.set(false)
                releaseMulticastLock()
                return false
            }
        }
        ssdpSocket = socket
        joinAllMulticastInterfaces(socket, group)

        listenThread = Thread({
            val buf = ByteArray(4096)
            while (running.get() && !socket.isClosed) {
                try {
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    val msg = String(packet.data, 0, packet.length, StandardCharsets.UTF_8)
                    if (msg.startsWith("M-SEARCH", ignoreCase = true)) {
                        handleMSearch(msg, packet.address, packet.port)
                    }
                } catch (_: Throwable) {
                    if (!running.get()) break
                }
            }
        }, "CarLiveDlnaSsdp").apply {
            isDaemon = true
            start()
        }

        announceScheduler = Executors.newSingleThreadScheduledExecutor().apply {
            scheduleAtFixedRate({
                if (!running.get()) return@scheduleAtFixedRate
                try {
                    ssdpSocket?.let { joinAllMulticastInterfaces(it, group) }
                    sendNotifyAll("ssdp:alive")
                } catch (_: Throwable) {}
            }, 0L, 7L, TimeUnit.SECONDS)
        }

        onStateChanged()
        return true
    }

    @Synchronized
    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try {
            sendNotifyAll("ssdp:byebye")
        } catch (_: Throwable) {}
        try { announceScheduler?.shutdownNow() } catch (_: Throwable) {}
        announceScheduler = null
        try { ssdpSocket?.close() } catch (_: Throwable) {}
        ssdpSocket = null
        joinedInterfaces.clear()
        listenThread = null
        releaseMulticastLock()
        onStateChanged()
    }

    fun updatePort(newPort: Int) {
        httpPort = newPort
        if (running.get()) {
            Thread { sendNotifyAll("ssdp:alive") }.start()
        }
    }

    fun updatePlaybackFromBrowser(
        newState: String?,
        posSec: Int?,
        durSec: Int?,
        vol: Int?,
        isMuted: Boolean?
    ) {
        if (!newState.isNullOrBlank()) {
            transportState = when (newState.uppercase(Locale.US)) {
                "PLAYING" -> "PLAYING"
                "PAUSED", "PAUSED_PLAYBACK" -> "PAUSED_PLAYBACK"
                "STOPPED" -> "STOPPED"
                "TRANSITIONING" -> "TRANSITIONING"
                else -> transportState
            }
        }
        if (posSec != null && posSec >= 0) positionSec = posSec
        if (durSec != null && durSec >= 0) durationSec = durSec
        if (vol != null) volume = vol.coerceIn(0, 100)
        if (isMuted != null) muted = isMuted
        onStateChanged()
    }

    // ==================== SSDP Discovery & Announcement ====================
    private fun acquireMulticastLock() {
        try {
            val wm = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (multicastLock == null) {
                multicastLock = wm.createMulticastLock("CarLiveCast::DlnaMulticastLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld != true) {
                multicastLock?.acquire()
            }
        } catch (_: Throwable) {}
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Throwable) {}
    }

    private fun getActiveMulticastInterfaces(): List<Pair<NetworkInterface, String>> {
        val out = mutableListOf<Pair<NetworkInterface, String>>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isVirtual) continue
                val name = nif.name.lowercase(Locale.US)
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("pdp") || name.startsWith("tun") || name.startsWith("dummy")) {
                    continue
                }
                val isHotspotOrLoop = name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("wlan") || name == "lo"
                if (!nif.supportsMulticast() && !isHotspotOrLoop) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address) {
                        val ip = addr.hostAddress ?: continue
                        out.add(Pair(nif, ip))
                        break
                    }
                }
            }
        } catch (_: Throwable) {}
        return out
    }

    private fun joinAllMulticastInterfaces(socket: MulticastSocket, group: InetAddress) {
        val groupSock = InetSocketAddress(group, SSDP_PORT)
        val activeKeys = mutableSetOf<String>()
        for ((nif, ip) in getActiveMulticastInterfaces()) {
            val key = "${nif.name}@$ip"
            activeKeys.add(key)
            if (joinedInterfaces.contains(key)) continue
            try {
                socket.joinGroup(groupSock, nif)
                joinedInterfaces.add(key)
            } catch (_: Throwable) {}
        }
        // Prune vanished interfaces so toggling Hotspot/Wi-Fi re-joins cleanly next cycle
        joinedInterfaces.retainAll(activeKeys)
    }

    private fun chooseBestAdvertiseIp(requester: InetAddress?): String {
        val lanList = NetworkUtils.discoverLanAddresses()
        val reqIp = requester?.hostAddress
        if (reqIp != null && reqIp != "127.0.0.1") {
            val reqPrefix = reqIp.substringBeforeLast('.')
            lanList.firstOrNull { it.ip.startsWith("$reqPrefix.") }?.let { return it.ip }
        }
        return lanList.firstOrNull()?.ip ?: "127.0.0.1"
    }

    private fun allAnnounceTargets(): List<String> = listOf(
        "upnp:rootdevice",
        "uuid:$deviceUuid",
        "urn:schemas-upnp-org:device:MediaRenderer:1",
        AVT_NS,
        RC_NS,
        CM_NS
    )

    private fun handleMSearch(raw: String, remoteAddr: InetAddress, remotePort: Int) {
        var st = ""
        raw.lineSequence().forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).trim().equals("ST", ignoreCase = true)) {
                st = line.substring(idx + 1).trim()
            }
        }
        if (st.isEmpty()) return

        val allTargets = allAnnounceTargets()
        val targets = when {
            st.equals("ssdp:all", ignoreCase = true) -> allTargets
            allTargets.any { it.equals(st, ignoreCase = true) } -> listOf(st)
            st.contains("MediaRenderer", ignoreCase = true) -> listOf("urn:schemas-upnp-org:device:MediaRenderer:1")
            st.contains("AVTransport", ignoreCase = true) -> listOf(AVT_NS)
            else -> return
        }

        val ip = chooseBestAdvertiseIp(remoteAddr)
        val location = "http://$ip:$httpPort/dlna/description.xml"

        try {
            DatagramSocket().use { replySock ->
                for (target in targets) {
                    val usn = if (target == "uuid:$deviceUuid") target else "uuid:$deviceUuid::$target"
                    val resp = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("CACHE-CONTROL: max-age=1800\r\n")
                        append("EXT:\r\n")
                        append("LOCATION: $location\r\n")
                        append("SERVER: Android/${Build.VERSION.RELEASE} UPnP/1.0 CarLiveCast/2.1\r\n")
                        append("ST: $target\r\n")
                        append("USN: $usn\r\n")
                        append("BOOTID.UPNP.ORG: 1\r\n")
                        append("CONFIGID.UPNP.ORG: 1\r\n")
                        append("\r\n")
                    }.toByteArray(StandardCharsets.UTF_8)
                    replySock.send(DatagramPacket(resp, resp.size, remoteAddr, remotePort))
                }
            }
        } catch (_: Throwable) {}
    }

    private fun sendNotifyAll(nts: String) {
        val group = InetAddress.getByName(SSDP_ADDR)
        val ifaces = getActiveMulticastInterfaces()
        val lanFallback = NetworkUtils.discoverLanAddresses().firstOrNull()?.ip

        for ((nif, ifaceIp) in ifaces) {
            val advertiseIp = if (ifaceIp == "127.0.0.1" && lanFallback != null) lanFallback else ifaceIp
            val location = "http://$advertiseIp:$httpPort/dlna/description.xml"
            try {
                MulticastSocket().use { sock ->
                    sock.timeToLive = 4
                    try {
                        @Suppress("DEPRECATION")
                        sock.loopbackMode = false
                    } catch (_: Throwable) {}
                    try {
                        sock.networkInterface = nif
                    } catch (_: Throwable) {}
                    for (nt in allAnnounceTargets()) {
                        val usn = if (nt == "uuid:$deviceUuid") nt else "uuid:$deviceUuid::$nt"
                        val payload = buildString {
                            append("NOTIFY * HTTP/1.1\r\n")
                            append("HOST: $SSDP_ADDR:$SSDP_PORT\r\n")
                            append("CACHE-CONTROL: max-age=1800\r\n")
                            append("LOCATION: $location\r\n")
                            append("NT: $nt\r\n")
                            append("NTS: $nts\r\n")
                            append("SERVER: Android/${Build.VERSION.RELEASE} UPnP/1.0 CarLiveCast/2.1\r\n")
                            append("USN: $usn\r\n")
                            append("BOOTID.UPNP.ORG: 1\r\n")
                            append("CONFIGID.UPNP.ORG: 1\r\n")
                            append("\r\n")
                        }.toByteArray(StandardCharsets.UTF_8)
                        sock.send(DatagramPacket(payload, payload.size, group, SSDP_PORT))
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    // ==================== UPnP Device Description & SCPD XMLs ====================
    fun buildDeviceDescriptionXml(): String {
        val friendlyName = escapeXml(settings.dlnaDeviceName)
        return """<?xml version="1.0" encoding="UTF-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0" xmlns:dlna="urn:schemas-dlna-org:device-1-0">
  <specVersion>
    <major>1</major>
    <minor>0</minor>
  </specVersion>
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
    <friendlyName>$friendlyName</friendlyName>
    <manufacturer>CarLive Cast Open Source</manufacturer>
    <manufacturerURL>https://github.com/a294503168/carlive-cast</manufacturerURL>
    <modelDescription>CarLive Cast LAN Car Cockpit DLNA MediaRenderer</modelDescription>
    <modelName>CarLive Cast</modelName>
    <modelNumber>2.1.0</modelNumber>
    <UDN>uuid:$deviceUuid</UDN>
    <dlna:X_DLNADOC xmlns:dlna="urn:schemas-dlna-org:device-1-0">DMR-1.50</dlna:X_DLNADOC>
    <serviceList>
      <service>
        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
        <SCPDURL>/dlna/scpd/avtransport.xml</SCPDURL>
        <controlURL>/dlna/control/avtransport</controlURL>
        <eventSubURL>/dlna/event/avtransport</eventSubURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>
        <SCPDURL>/dlna/scpd/renderingcontrol.xml</SCPDURL>
        <controlURL>/dlna/control/renderingcontrol</controlURL>
        <eventSubURL>/dlna/event/renderingcontrol</eventSubURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId>
        <SCPDURL>/dlna/scpd/connectionmanager.xml</SCPDURL>
        <controlURL>/dlna/control/connectionmanager</controlURL>
        <eventSubURL>/dlna/event/connectionmanager</eventSubURL>
      </service>
    </serviceList>
  </device>
</root>"""
    }

    fun buildAvTransportScpdXml(): String = """<?xml version="1.0" encoding="UTF-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>SetAVTransportURI</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>CurrentURI</name><direction>in</direction><relatedStateVariable>AVTransportURI</relatedStateVariable></argument>
      <argument><name>CurrentURIMetaData</name><direction>in</direction><relatedStateVariable>AVTransportURIMetaData</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>SetNextAVTransportURI</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>NextURI</name><direction>in</direction><relatedStateVariable>NextAVTransportURI</relatedStateVariable></argument>
      <argument><name>NextURIMetaData</name><direction>in</direction><relatedStateVariable>NextAVTransportURIMetaData</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Play</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Speed</name><direction>in</direction><relatedStateVariable>TransportPlaySpeed</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Pause</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Stop</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Seek</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Unit</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_SeekMode</relatedStateVariable></argument>
      <argument><name>Target</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_SeekTarget</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetTransportInfo</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>CurrentTransportState</name><direction>out</direction><relatedStateVariable>TransportState</relatedStateVariable></argument>
      <argument><name>CurrentTransportStatus</name><direction>out</direction><relatedStateVariable>TransportStatus</relatedStateVariable></argument>
      <argument><name>CurrentSpeed</name><direction>out</direction><relatedStateVariable>TransportPlaySpeed</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetPositionInfo</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Track</name><direction>out</direction><relatedStateVariable>CurrentTrack</relatedStateVariable></argument>
      <argument><name>TrackDuration</name><direction>out</direction><relatedStateVariable>CurrentTrackDuration</relatedStateVariable></argument>
      <argument><name>TrackMetaData</name><direction>out</direction><relatedStateVariable>CurrentTrackMetaData</relatedStateVariable></argument>
      <argument><name>TrackURI</name><direction>out</direction><relatedStateVariable>CurrentTrackURI</relatedStateVariable></argument>
      <argument><name>RelTime</name><direction>out</direction><relatedStateVariable>RelativeTimePosition</relatedStateVariable></argument>
      <argument><name>AbsTime</name><direction>out</direction><relatedStateVariable>AbsoluteTimePosition</relatedStateVariable></argument>
      <argument><name>RelCount</name><direction>out</direction><relatedStateVariable>RelativeCounterPosition</relatedStateVariable></argument>
      <argument><name>AbsCount</name><direction>out</direction><relatedStateVariable>AbsoluteCounterPosition</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetMediaInfo</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>NrTracks</name><direction>out</direction><relatedStateVariable>NumberOfTracks</relatedStateVariable></argument>
      <argument><name>MediaDuration</name><direction>out</direction><relatedStateVariable>CurrentMediaDuration</relatedStateVariable></argument>
      <argument><name>CurrentURI</name><direction>out</direction><relatedStateVariable>AVTransportURI</relatedStateVariable></argument>
      <argument><name>CurrentURIMetaData</name><direction>out</direction><relatedStateVariable>AVTransportURIMetaData</relatedStateVariable></argument>
      <argument><name>NextURI</name><direction>out</direction><relatedStateVariable>NextAVTransportURI</relatedStateVariable></argument>
      <argument><name>NextURIMetaData</name><direction>out</direction><relatedStateVariable>NextAVTransportURIMetaData</relatedStateVariable></argument>
      <argument><name>PlayMedium</name><direction>out</direction><relatedStateVariable>PlaybackStorageMedium</relatedStateVariable></argument>
      <argument><name>RecordMedium</name><direction>out</direction><relatedStateVariable>RecordStorageMedium</relatedStateVariable></argument>
      <argument><name>WriteStatus</name><direction>out</direction><relatedStateVariable>RecordMediumWriteStatus</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetCurrentTransportActions</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Actions</name><direction>out</direction><relatedStateVariable>CurrentTransportActions</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetDeviceCapabilities</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>PlayMedia</name><direction>out</direction><relatedStateVariable>PossiblePlaybackStorageMedia</relatedStateVariable></argument>
      <argument><name>RecMedia</name><direction>out</direction><relatedStateVariable>PossibleRecordStorageMedia</relatedStateVariable></argument>
      <argument><name>RecQualityModes</name><direction>out</direction><relatedStateVariable>PossibleRecordQualityModes</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetTransportSettings</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>PlayMode</name><direction>out</direction><relatedStateVariable>CurrentPlayMode</relatedStateVariable></argument>
      <argument><name>RecQualityMode</name><direction>out</direction><relatedStateVariable>CurrentRecordQualityMode</relatedStateVariable></argument>
    </argumentList></action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="yes"><name>LastChange</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportState</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportStatus</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportPlaySpeed</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AVTransportURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AVTransportURIMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>NextAVTransportURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>NextAVTransportURIMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>NumberOfTracks</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrack</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackDuration</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentMediaDuration</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RelativeTimePosition</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AbsoluteTimePosition</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RelativeCounterPosition</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AbsoluteCounterPosition</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTransportActions</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>PlaybackStorageMedium</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RecordStorageMedium</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RecordMediumWriteStatus</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>PossiblePlaybackStorageMedia</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>PossibleRecordStorageMedia</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>PossibleRecordQualityModes</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentPlayMode</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentRecordQualityMode</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_InstanceID</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_SeekMode</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_SeekTarget</name><dataType>string</dataType></stateVariable>
  </serviceStateTable>
</scpd>"""

    fun buildRenderingControlScpdXml(): String = """<?xml version="1.0" encoding="UTF-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>GetVolume</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>CurrentVolume</name><direction>out</direction><relatedStateVariable>Volume</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>SetVolume</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>DesiredVolume</name><direction>in</direction><relatedStateVariable>Volume</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetMute</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>CurrentMute</name><direction>out</direction><relatedStateVariable>Mute</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>SetMute</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>DesiredMute</name><direction>in</direction><relatedStateVariable>Mute</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>ListPresets</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>CurrentPresetNameList</name><direction>out</direction><relatedStateVariable>PresetNameList</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>SelectPreset</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>PresetName</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_PresetName</relatedStateVariable></argument>
    </argumentList></action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="yes"><name>LastChange</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>Volume</name><dataType>ui2</dataType><allowedValueRange><minimum>0</minimum><maximum>100</maximum><step>1</step></allowedValueRange></stateVariable>
    <stateVariable sendEvents="no"><name>Mute</name><dataType>boolean</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>PresetNameList</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_InstanceID</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_Channel</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_PresetName</name><dataType>string</dataType></stateVariable>
  </serviceStateTable>
</scpd>"""

    fun buildConnectionManagerScpdXml(): String = """<?xml version="1.0" encoding="UTF-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>GetProtocolInfo</name><argumentList>
      <argument><name>Source</name><direction>out</direction><relatedStateVariable>SourceProtocolInfo</relatedStateVariable></argument>
      <argument><name>Sink</name><direction>out</direction><relatedStateVariable>SinkProtocolInfo</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetCurrentConnectionIDs</name><argumentList>
      <argument><name>ConnectionIDs</name><direction>out</direction><relatedStateVariable>CurrentConnectionIDs</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetCurrentConnectionInfo</name><argumentList>
      <argument><name>ConnectionID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_ConnectionID</relatedStateVariable></argument>
      <argument><name>RcsID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_RcsID</relatedStateVariable></argument>
      <argument><name>AVTransportID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_AVTransportID</relatedStateVariable></argument>
      <argument><name>ProtocolInfo</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ProtocolInfo</relatedStateVariable></argument>
      <argument><name>PeerConnectionManager</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ConnectionManager</relatedStateVariable></argument>
      <argument><name>PeerConnectionID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ConnectionID</relatedStateVariable></argument>
      <argument><name>Direction</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_Direction</relatedStateVariable></argument>
      <argument><name>Status</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ConnectionStatus</relatedStateVariable></argument>
    </argumentList></action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="yes"><name>SourceProtocolInfo</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="yes"><name>SinkProtocolInfo</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="yes"><name>CurrentConnectionIDs</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_ConnectionStatus</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_ConnectionManager</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_Direction</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_ProtocolInfo</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_ConnectionID</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_AVTransportID</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_RcsID</name><dataType>i4</dataType></stateVariable>
  </serviceStateTable>
</scpd>"""

    // ==================== SOAP Control Dispatch ====================
    fun handleSoapAction(
        service: String,
        soapActionHeader: String?,
        body: String,
        remoteIp: String? = null
    ): String {
        val rawAction = soapActionHeader
            ?.trim()
            ?.trim('"')
            ?.substringAfter('#', "")
            ?.takeIf { it.isNotBlank() }
            ?: extractSoapActionFromBody(body)

        return when (service) {
            "avtransport" -> handleAvTransportSoap(rawAction, body, remoteIp.orEmpty())
            "renderingcontrol" -> handleRenderingControlSoap(rawAction, body)
            "connectionmanager" -> handleConnectionManagerSoap(rawAction)
            else -> wrapSoapResponse(AVT_NS, "${rawAction}Response", "")
        }
    }

    private fun isCurrentControllerOrAny(remoteIp: String): Boolean {
        val owner = activeControllerIp
        if (owner.isBlank() || remoteIp.isBlank()) return true
        return owner == remoteIp
    }

    private fun handleAvTransportSoap(action: String, body: String, remoteIp: String): String {
        return when (action) {
            "SetAVTransportURI" -> {
                val uri = unescapeXml(extractTagValue(body, "CurrentURI"))
                    .replace("\r", "")
                    .replace("\n", "")
                    .trim()
                val metaRaw = unescapeXml(extractTagValue(body, "CurrentURIMetaData").trim())
                val title = extractTitleFromMeta(metaRaw).ifBlank { deriveTitleFromUri(uri) }
                if (uri.isNotBlank()) {
                    allowedSegmentUrls.clear()
                    activeControllerIp = remoteIp
                    currentUri = uri
                    currentMetaData = metaRaw
                    currentTitle = title
                    positionSec = 0
                    durationSec = 0
                    transportState = "TRANSITIONING"
                    val sid = sessionIdGen.incrementAndGet()
                    activeSessionId = sid
                    lastAutoPlayUri = uri
                    lastAutoPlayAtMs = System.currentTimeMillis()
                    val isHls = uri.contains(".m3u8", ignoreCase = true) ||
                        metaRaw.contains("mpegurl", ignoreCase = true)
                    onPlayRequested(sid, title, uri, isHls)
                    onStateChanged()
                }
                wrapSoapResponse(AVT_NS, "SetAVTransportURIResponse", "")
            }

            "SetNextAVTransportURI" -> {
                nextUri = unescapeXml(extractTagValue(body, "NextURI").trim())
                wrapSoapResponse(AVT_NS, "SetNextAVTransportURIResponse", "")
            }

            "Play" -> {
                if (isCurrentControllerOrAny(remoteIp)) {
                    transportState = "PLAYING"
                    val now = System.currentTimeMillis()
                    // Avoid sending duplicate play command immediately after SetAVTransportURI auto-play
                    val justStarted = (currentUri == lastAutoPlayUri && now - lastAutoPlayAtMs < 1200L)
                    if (!justStarted) {
                        onControlCommand("play", null, null, null)
                    }
                    onStateChanged()
                }
                wrapSoapResponse(AVT_NS, "PlayResponse", "")
            }

            "Pause" -> {
                if (isCurrentControllerOrAny(remoteIp)) {
                    transportState = "PAUSED_PLAYBACK"
                    onControlCommand("pause", null, null, null)
                    onStateChanged()
                }
                wrapSoapResponse(AVT_NS, "PauseResponse", "")
            }

            "Stop" -> {
                // Only allow the active casting phone to stop; a previously disconnected phone closing its app won't stop a new phone's video!
                if (isCurrentControllerOrAny(remoteIp)) {
                    transportState = "STOPPED"
                    onControlCommand("stop", null, null, null)
                    onStateChanged()
                }
                wrapSoapResponse(AVT_NS, "StopResponse", "")
            }

            "Seek" -> {
                if (isCurrentControllerOrAny(remoteIp)) {
                    val target = extractTagValue(body, "Target").trim()
                    val sec = parseDurationToSeconds(target)
                    if (sec >= 0) {
                        positionSec = sec
                        onControlCommand("seek", sec, null, null)
                        onStateChanged()
                    }
                }
                wrapSoapResponse(AVT_NS, "SeekResponse", "")
            }

            "GetTransportInfo" -> {
                val inner = """
                    <CurrentTransportState>$transportState</CurrentTransportState>
                    <CurrentTransportStatus>OK</CurrentTransportStatus>
                    <CurrentSpeed>1</CurrentSpeed>
                """.trimIndent()
                wrapSoapResponse(AVT_NS, "GetTransportInfoResponse", inner)
            }

            "GetPositionInfo" -> {
                val relStr = formatSecondsHms(positionSec)
                val durStr = formatSecondsHms(durationSec)
                val inner = """
                    <Track>1</Track>
                    <TrackDuration>$durStr</TrackDuration>
                    <TrackMetaData>${escapeXml(currentMetaData)}</TrackMetaData>
                    <TrackURI>${escapeXml(currentUri)}</TrackURI>
                    <RelTime>$relStr</RelTime>
                    <AbsTime>$relStr</AbsTime>
                    <RelCount>2147483647</RelCount>
                    <AbsCount>2147483647</AbsCount>
                """.trimIndent()
                wrapSoapResponse(AVT_NS, "GetPositionInfoResponse", inner)
            }

            "GetMediaInfo" -> {
                val durStr = formatSecondsHms(durationSec)
                val inner = """
                    <NrTracks>${if (currentUri.isBlank()) 0 else 1}</NrTracks>
                    <MediaDuration>$durStr</MediaDuration>
                    <CurrentURI>${escapeXml(currentUri)}</CurrentURI>
                    <CurrentURIMetaData>${escapeXml(currentMetaData)}</CurrentURIMetaData>
                    <NextURI>${escapeXml(nextUri)}</NextURI>
                    <NextURIMetaData></NextURIMetaData>
                    <PlayMedium>NETWORK</PlayMedium>
                    <RecordMedium>NOT_IMPLEMENTED</RecordMedium>
                    <WriteStatus>NOT_IMPLEMENTED</WriteStatus>
                """.trimIndent()
                wrapSoapResponse(AVT_NS, "GetMediaInfoResponse", inner)
            }

            "GetCurrentTransportActions" -> {
                wrapSoapResponse(AVT_NS, "GetCurrentTransportActionsResponse", "<Actions>Play,Pause,Stop,Seek</Actions>")
            }

            "GetDeviceCapabilities" -> {
                val inner = """
                    <PlayMedia>NETWORK</PlayMedia>
                    <RecMedia>NOT_IMPLEMENTED</RecMedia>
                    <RecQualityModes>NOT_IMPLEMENTED</RecQualityModes>
                """.trimIndent()
                wrapSoapResponse(AVT_NS, "GetDeviceCapabilitiesResponse", inner)
            }

            "GetTransportSettings" -> {
                val inner = """
                    <PlayMode>NORMAL</PlayMode>
                    <RecQualityMode>NOT_IMPLEMENTED</RecQualityMode>
                """.trimIndent()
                wrapSoapResponse(AVT_NS, "GetTransportSettingsResponse", inner)
            }

            else -> wrapSoapResponse(AVT_NS, "${action}Response", "")
        }
    }

    private fun handleRenderingControlSoap(action: String, body: String): String {
        return when (action) {
            "GetVolume" -> wrapSoapResponse(RC_NS, "GetVolumeResponse", "<CurrentVolume>$volume</CurrentVolume>")
            "SetVolume" -> {
                val desired = extractTagValue(body, "DesiredVolume").trim().toIntOrNull()
                if (desired != null) {
                    volume = desired.coerceIn(0, 100)
                    onControlCommand("volume", null, volume, null)
                    onStateChanged()
                }
                wrapSoapResponse(RC_NS, "SetVolumeResponse", "")
            }
            "GetMute" -> wrapSoapResponse(RC_NS, "GetMuteResponse", "<CurrentMute>${if (muted) 1 else 0}</CurrentMute>")
            "SetMute" -> {
                val desired = extractTagValue(body, "DesiredMute").trim()
                val nextMute = desired == "1" || desired.equals("true", ignoreCase = true)
                muted = nextMute
                onControlCommand("mute", null, null, nextMute)
                onStateChanged()
                wrapSoapResponse(RC_NS, "SetMuteResponse", "")
            }
            "ListPresets" -> wrapSoapResponse(RC_NS, "ListPresetsResponse", "<CurrentPresetNameList>FactoryDefaults</CurrentPresetNameList>")
            "SelectPreset" -> wrapSoapResponse(RC_NS, "SelectPresetResponse", "")
            else -> wrapSoapResponse(RC_NS, "${action}Response", "")
        }
    }

    private fun handleConnectionManagerSoap(action: String): String {
        return when (action) {
            "GetProtocolInfo" -> {
                val sink = listOf(
                    "http-get:*:video/mp4:*",
                    "http-get:*:video/x-m4v:*",
                    "http-get:*:video/webm:*",
                    "http-get:*:video/mp2t:*",
                    "http-get:*:video/x-flv:*",
                    "http-get:*:video/x-matroska:*",
                    "http-get:*:application/vnd.apple.mpegurl:*",
                    "http-get:*:application/x-mpegURL:*",
                    "http-get:*:audio/mpeg:*",
                    "http-get:*:audio/mp4:*",
                    "http-get:*:audio/aac:*",
                    "http-get:*:*:*"
                ).joinToString(",")
                wrapSoapResponse(CM_NS, "GetProtocolInfoResponse", "<Source></Source><Sink>$sink</Sink>")
            }
            "GetCurrentConnectionIDs" -> wrapSoapResponse(CM_NS, "GetCurrentConnectionIDsResponse", "<ConnectionIDs>0</ConnectionIDs>")
            "GetCurrentConnectionInfo" -> {
                val inner = """
                    <RcsID>0</RcsID>
                    <AVTransportID>0</AVTransportID>
                    <ProtocolInfo>http-get:*:*:*</ProtocolInfo>
                    <PeerConnectionManager></PeerConnectionManager>
                    <PeerConnectionID>-1</PeerConnectionID>
                    <Direction>Input</Direction>
                    <Status>OK</Status>
                """.trimIndent()
                wrapSoapResponse(CM_NS, "GetCurrentConnectionInfoResponse", inner)
            }
            else -> wrapSoapResponse(CM_NS, "${action}Response", "")
        }
    }

    // ==================== XML & Formatting Utilities ====================
    private fun wrapSoapResponse(ns: String, responseTag: String, innerXml: String): String {
        return """<?xml version="1.0" encoding="UTF-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:$responseTag xmlns:u="$ns">$innerXml</u:$responseTag>
  </s:Body>
</s:Envelope>"""
    }

    private fun extractSoapActionFromBody(body: String): String {
        val m = Regex("""<\s*(?:[a-zA-Z0-9_-]+:)?(SetAVTransportURI|SetNextAVTransportURI|Play|Pause|Stop|Seek|GetTransportInfo|GetPositionInfo|GetMediaInfo|GetCurrentTransportActions|GetDeviceCapabilities|GetTransportSettings|GetVolume|SetVolume|GetMute|SetMute|ListPresets|SelectPreset|GetProtocolInfo|GetCurrentConnectionIDs|GetCurrentConnectionInfo)\b""").find(body)
        return m?.groupValues?.getOrNull(1) ?: ""
    }

    private fun extractTagValue(xml: String, tagName: String): String {
        val regex = Regex(
            """<\s*(?:[a-zA-Z0-9_-]+:)?$tagName(?:\s[^>]*)?>([\s\S]*?)</\s*(?:[a-zA-Z0-9_-]+:)?$tagName\s*>""",
            RegexOption.IGNORE_CASE
        )
        return regex.find(xml)?.groupValues?.getOrNull(1) ?: ""
    }

    private fun extractTitleFromMeta(metaXml: String): String {
        if (metaXml.isBlank()) return ""
        val firstPass = extractTagValue(metaXml, "title").trim()
        if (firstPass.isNotBlank()) return unescapeXml(firstPass)
        val unescaped = unescapeXml(metaXml)
        return unescapeXml(extractTagValue(unescaped, "title").trim())
    }

    private fun deriveTitleFromUri(uri: String): String {
        val seg = uri.substringBefore('?').substringAfterLast('/')
        return seg.takeIf { it.isNotBlank() && it.length <= 48 } ?: "视频软件投屏"
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun unescapeXml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")

    private fun formatSecondsHms(totalSec: Int): String {
        val safe = totalSec.coerceAtLeast(0)
        val h = safe / 3600
        val m = (safe % 3600) / 60
        val s = safe % 60
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    private fun parseDurationToSeconds(text: String): Int {
        if (text.isBlank()) return -1
        val clean = text.substringBefore('.').trim()
        val parts = clean.split(':')
        return when (parts.size) {
            3 -> {
                val h = parts[0].toIntOrNull() ?: return -1
                val m = parts[1].toIntOrNull() ?: return -1
                val s = parts[2].toIntOrNull() ?: return -1
                (h * 3600 + m * 60 + s).coerceAtLeast(0)
            }
            2 -> {
                val m = parts[0].toIntOrNull() ?: return -1
                val s = parts[1].toIntOrNull() ?: return -1
                (m * 60 + s).coerceAtLeast(0)
            }
            1 -> clean.toIntOrNull()?.coerceAtLeast(0) ?: -1
            else -> -1
        }
    }

    companion object {
        private const val SSDP_ADDR = "239.255.255.250"
        private const val SSDP_PORT = 1900
        private const val AVT_NS = "urn:schemas-upnp-org:service:AVTransport:1"
        private const val RC_NS = "urn:schemas-upnp-org:service:RenderingControl:1"
        private const val CM_NS = "urn:schemas-upnp-org:service:ConnectionManager:1"

        private val SEARCH_TARGETS = listOf(
            "upnp:rootdevice",
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            AVT_NS,
            RC_NS,
            CM_NS
        )
    }
}
