package com.abdullah.phoneclone.core.network

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {

    private val ESCAPED_HEX_REGEX = Regex("\\\\x([0-9a-fA-F]{2})")
    private val STRIP_QUOTES_REGEX = Regex("[\\\\\"]")

    /**
     * يستخرج عنوان IPv4 الصحيح لواجهة Wi-Fi Direct Group Owner (غالباً 192.168.49.1).
     */
    fun getP2pHostIp(): String {
        val p2pTokens = listOf("p2p-wlan", "p2p0", "p2p")
        findIpv4ByInterfaceTokens(p2pTokens)?.let { return it }
        return "192.168.49.1"
    }

    /**
     * يستخرج عنوان IPv4 الصحيح للهاتف المضيف (الذي أنشأ LocalOnlyHotspot).
     */
    fun getHotspotHostIp(): String {
        val priorityTokens = listOf("swlan", "ap0", "ap1", "wlan2", "softap", "ap")
        findIpv4ByInterfaceTokens(priorityTokens)?.let { return it }

        val fallbackTokens = listOf("wlan1", "wlan0", "p2p")
        findIpv4ByInterfaceTokens(fallbackTokens)?.let { return it }

        return "192.168.43.1"
    }

    /**
     * يستخرج عنوان IPv4 الحالي للهاتف على راوتر الواي فاي المنزلي/المكتبي (مستوحى من BridgeApManager).
     * يُستخدم كاختصار فوري (Same-Router LAN) إذا كان الهاتفان على نفس الراوتر بالفعل.
     */
    fun getCurrentWifiLanIp(context: Context): String {
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val wifiNetwork = cm?.allNetworks?.firstOrNull { net ->
                val caps = cm.getNetworkCapabilities(net)
                caps != null &&
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            }
            val linkProps = wifiNetwork?.let { cm.getLinkProperties(it) }
            val fromLink = linkProps?.linkAddresses
                ?.mapNotNull { it.address as? Inet4Address }
                ?.firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                ?.hostAddress
            if (!fromLink.isNullOrBlank() && fromLink != "0.0.0.0") {
                return fromLink
            }

            // Fallback عبر واجهة wlan0 المباشرة
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (iface in interfaces) {
                val name = iface.name?.lowercase() ?: continue
                if (!iface.isUp || iface.isLoopback) continue
                if (name == "wlan0") {
                    val addr = iface.inetAddresses.toList()
                        .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress && it is Inet4Address }
                    if (addr != null) return addr.hostAddress.orEmpty()
                }
            }
            ""
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * يطبّع اسم شبكة Wi-Fi Direct ويعالج ترميزات \xNN أو Hex-encoded SSID
     * (مستخلص من WirelessUtil.c و WirelessUtil.o في Smart Switch).
     */
    fun normalizeP2pSsid(raw: String): String {
        if (raw.isBlank()) return ""
        return try {
            val decoded = decodeP2pNetworkName(raw)
            STRIP_QUOTES_REGEX.replace(decoded, "").trim()
        } catch (_: Exception) {
            raw.trim().trim('"')
        }
    }

    private fun decodeP2pNetworkName(input: String): String {
        // حالة 1: سلاسل مهربة بصيغة \xNN (تظهر على بعض أنوية wpa_supplicant)
        if (input.contains("\\x", ignoreCase = true)) {
            val matches = ESCAPED_HEX_REGEX.findAll(input).toList()
            if (matches.isNotEmpty()) {
                val sb = StringBuilder()
                var idx = 0
                var mIdx = 0
                while (idx < input.length) {
                    if (mIdx < matches.size && matches[mIdx].range.first == idx) {
                        val hexBuf = StringBuilder()
                        var end = matches[mIdx].range.last + 1
                        hexBuf.append(matches[mIdx].groupValues[1])
                        mIdx++
                        while (mIdx < matches.size && matches[mIdx].range.first == end) {
                            hexBuf.append(matches[mIdx].groupValues[1])
                            end = matches[mIdx].range.last + 1
                            mIdx++
                        }
                        sb.append(String(hexStringToBytes(hexBuf.toString()), Charsets.UTF_8))
                        idx = end
                    } else {
                        val nextStart = if (mIdx < matches.size) matches[mIdx].range.first else input.length
                        sb.append(input.substring(idx, nextStart))
                        idx = nextStart
                    }
                }
                return sb.toString()
            }
        }

        // حالة 2: اسم شبكة مشفّر بالكامل كـ Hex (مثلاً 4449524543542d...)
        if (!input.startsWith("DIRECT-") &&
            input.length in 14..64 &&
            input.length % 2 == 0 &&
            input.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        ) {
            val candidate = String(hexStringToBytes(input), Charsets.UTF_8)
            if (candidate.startsWith("DIRECT-") && !candidate.contains('\uFFFD')) {
                return candidate
            }
        }

        return input
    }

    private fun hexStringToBytes(hex: String): ByteArray {
        val len = hex.length / 2
        val out = ByteArray(len)
        for (i in 0 until len) {
            out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun findIpv4ByInterfaceTokens(tokens: List<String>): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (token in tokens) {
                for (iface in interfaces) {
                    val name = iface.name?.lowercase() ?: continue
                    if (!iface.isUp || iface.isLoopback) continue
                    if (name.contains(token)) {
                        val addr = iface.inetAddresses.toList()
                            .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
                        if (addr != null) return addr.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun resolveServerIp(context: Context, linkProperties: LinkProperties?): String {
        linkProperties?.routes?.forEach { route ->
            val gw = route.gateway
            if (gw is Inet4Address && !gw.isLoopbackAddress && !gw.isAnyLocalAddress) {
                gw.hostAddress?.let { if (it != "0.0.0.0") return it }
            }
        }

        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        @Suppress("DEPRECATION")
        val dhcp = wifiManager?.dhcpInfo
        if (dhcp != null) {
            val ipInt = if (dhcp.serverAddress != 0) dhcp.serverAddress else dhcp.gateway
            if (ipInt != 0) {
                return intToIpv4(ipInt)
            }
        }

        return "192.168.49.1"
    }

    fun intToIpv4(ip: Int): String {
        return "${ip and 0xFF}.${(ip shr 8) and 0xFF}.${(ip shr 16) and 0xFF}.${(ip shr 24) and 0xFF}"
    }

    fun isVpnActive(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    fun openWifiPanel(context: Context) {
        val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Settings.Panel.ACTION_WIFI
        } else {
            Settings.ACTION_WIFI_SETTINGS
        }
        val intent = Intent(action).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
