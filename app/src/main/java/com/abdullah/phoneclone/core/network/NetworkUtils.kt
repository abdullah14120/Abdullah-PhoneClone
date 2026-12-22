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
     * يستخرج عنوان IPv4 الصحيح للهاتف المضيف (الذي أنشأ نقطة الاتصال)
     * بالبحث بالترتيب في واجهات swlan/ap/wlan2 ثم wlan0/wlan1.
     */
    fun getHotspotHostIp(): String {
        val priorityTokens = listOf("swlan", "ap0", "ap1", "wlan2", "softap", "ap")
        findIpv4ByInterfaceTokens(priorityTokens)?.let { return it }

        val fallbackTokens = listOf("wlan1", "wlan0", "p2p")
        findIpv4ByInterfaceTokens(fallbackTokens)?.let { return it }

        return "192.168.43.1" // العنوان الافتراضي القياسي لأغلب نقاط اتصال أندرويد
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
     * يستخرج عنوان IP الخادم (الهاتف المضيف) من جهة الهاتف الضيف (المستقبِل)
     * بالاعتماد على LinkProperties الحديثة (Android 10+) ثم التراجع إلى DhcpInfo.
     */
    fun resolveServerIp(context: Context, linkProperties: LinkProperties?): String {
        // 1. الطريقة الحديثة والأدق عبر بوابة الشبكة في LinkProperties
        linkProperties?.routes?.forEach { route ->
            val gw = route.gateway
            if (gw is Inet4Address && !gw.isLoopbackAddress && !gw.isAnyLocalAddress) {
                gw.hostAddress?.let { if (it != "0.0.0.0") return it }
            }
        }

        // 2. التراجع عبر DhcpInfo (serverAddress ثم gateway)
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        @Suppress("DEPRECATION")
        val dhcp = wifiManager?.dhcpInfo
        if (dhcp != null) {
            val ipInt = if (dhcp.serverAddress != 0) dhcp.serverAddress else dhcp.gateway
            if (ipInt != 0) {
                return intToIpv4(ipInt)
            }
        }

        return "192.168.43.1"
    }

    fun intToIpv4(ip: Int): String {
        return "${ip and 0xFF}.${(ip shr 8) and 0xFF}.${(ip shr 16) and 0xFF}.${(ip shr 24) and 0xFF}"
    }

    /**
     * فحص وجود VPN نشط قد يعيق الوصول للشبكة المحلية.
     */
    fun isVpnActive(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    /**
     * فتح لوحة الواي فاي السريعة (Android 10+) أو إعدادات الواي فاي.
     */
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