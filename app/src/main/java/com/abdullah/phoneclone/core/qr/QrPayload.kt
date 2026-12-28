package com.abdullah.phoneclone.core.qr

import android.net.Uri
import android.os.Build
import com.abdullah.phoneclone.core.protocol.TransferJson
import com.abdullah.phoneclone.core.server.CloneHttpServer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.security.SecureRandom

@Serializable
data class QrPayload(
    val ssid: String,
    val password: String,
    val port: Int = CloneHttpServer.DEFAULT_PORT,
    val hostIp: String = "192.168.49.1",
    val token: String,
    val deviceName: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
    val frequency: Int = -1,
    val lanIp: String = "",
    val isWifiDirect: Boolean = false
) {
    fun encode(): String = TransferJson.encodeToString(this)

    companion object {
        fun generateToken(length: Int = 16): String {
            val chars = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
            val rnd = SecureRandom()
            return buildString(length) {
                repeat(length) { append(chars[rnd.nextInt(chars.length)]) }
            }
        }

        fun decode(raw: String): QrPayload? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null

            // 1. صيغة JSON القياسية (الأساسية)
            if (trimmed.startsWith("{")) {
                return runCatching {
                    TransferJson.decodeFromString<QrPayload>(trimmed)
                }.getOrNull()?.takeIf { it.token.isNotBlank() && (it.ssid.isNotBlank() || it.lanIp.isNotBlank()) }
            }

            // 2. توافق خلفي مع صيغة URI (phoneclone://connect?...)
            if (trimmed.startsWith("phoneclone://", ignoreCase = true)) {
                return runCatching {
                    val uri = Uri.parse(trimmed)
                    val ssid = uri.getQueryParameter("ssid").orEmpty()
                    val pass = uri.getQueryParameter("pass") ?: uri.getQueryParameter("password").orEmpty()
                    val ip = uri.getQueryParameter("ip") ?: uri.getQueryParameter("hostIp") ?: "192.168.43.1"
                    val port = uri.getQueryParameter("port")?.toIntOrNull() ?: CloneHttpServer.DEFAULT_PORT
                    val token = uri.getQueryParameter("token").orEmpty()
                    val name = uri.getQueryParameter("name") ?: uri.getQueryParameter("deviceName") ?: ssid
                    val freq = uri.getQueryParameter("freq")?.toIntOrNull() ?: -1
                    val lanIp = uri.getQueryParameter("lanIp").orEmpty()
                    val p2p = uri.getQueryParameter("p2p")?.toBooleanStrictOrNull() ?: ssid.startsWith("DIRECT-")
                    if (token.isBlank()) null else QrPayload(ssid, pass, port, ip, token, name, freq, lanIp, p2p)
                }.getOrNull()
            }

            return null
        }
    }
}
