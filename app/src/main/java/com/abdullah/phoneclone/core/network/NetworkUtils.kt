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

    /**
     * يستخرج عنوان IP الخادم (الهاتف المضيف) من جهة الهاتف الضيف (المستقبِل).
     */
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
