package com.carlive.cast

import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface

data class LanAddress(
    val ip: String,
    val iface: String,
    val label: String,
    val priority: Int,
    val isHotspot: Boolean
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("ip", ip)
        put("iface", iface)
        put("label", label)
        put("isHotspot", isHotspot)
    }
}

object NetworkUtils {

    private val IGNORED_PREFIXES = listOf(
        "rmnet", "ccmni", "pdp", "tun", "ppp", "dummy", "lo", "clat", "v4-rmnet"
    )

    fun discoverLanAddresses(): List<LanAddress> {
        val result = mutableListOf<LanAddress>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = nif.name.lowercase()
                if (IGNORED_PREFIXES.any { name.startsWith(it) }) continue

                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        val classified = classifyInterface(name, ip)
                        result.add(classified)
                    }
                }
            }
        } catch (_: Exception) {
            // Best-effort discovery
        }
        return result
            .distinctBy { it.ip }
            .sortedBy { it.priority }
    }

    private fun classifyInterface(ifaceName: String, ip: String): LanAddress {
        val looksLikeHotspotName = ifaceName.startsWith("ap") ||
            ifaceName.startsWith("swlan") ||
            ifaceName.contains("softap") ||
            ifaceName == "wlan1" ||
            ifaceName == "wlan2"

        val looksLikeHotspotIp = ip.startsWith("192.168.43.") ||
            ip.startsWith("192.168.137.") ||
            ip.startsWith("172.20.10.") ||
            (ip.endsWith(".1") && ifaceName.startsWith("wlan") && ifaceName != "wlan0")

        return when {
            looksLikeHotspotName || looksLikeHotspotIp -> LanAddress(
                ip = ip,
                iface = ifaceName,
                label = "手机热点（车机连手机推荐）",
                priority = 1,
                isHotspot = true
            )
            ifaceName.startsWith("wlan") || ifaceName.startsWith("eth") -> LanAddress(
                ip = ip,
                iface = ifaceName,
                label = "Wi-Fi 局域网（手机连车机推荐）",
                priority = 2,
                isHotspot = false
            )
            ifaceName.startsWith("rndis") || ifaceName.startsWith("usb") -> LanAddress(
                ip = ip,
                iface = ifaceName,
                label = "USB 网络共享",
                priority = 3,
                isHotspot = false
            )
            else -> LanAddress(
                ip = ip,
                iface = ifaceName,
                label = "局域网 ($ifaceName)",
                priority = 4,
                isHotspot = false
            )
        }
    }

    fun toJsonArray(list: List<LanAddress>): JSONArray {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        return arr
    }
}
