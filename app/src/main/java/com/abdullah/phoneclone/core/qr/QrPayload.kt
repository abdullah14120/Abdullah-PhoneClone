package com.abdullah.phoneclone.core.qr

import android.os.Build
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom

@Serializable
data class QrPayload(
    @SerialName("v") val version: Int = 1,
    @SerialName("s") val ssid: String,
    @SerialName("p") val password: String,
    @SerialName("pt") val port: Int,
    @SerialName("ip") val hostIp: String,
    @SerialName("tk") val token: String,
    @SerialName("dn") val deviceName: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
) {
    fun encode(): String = "$SCHEME${json.encodeToString(this)}"

    companion object {
        private const val SCHEME = "pc://"
        private val json = Json { ignoreUnknownKeys = true }

        fun decode(raw: String): QrPayload? {
            if (!raw.startsWith(SCHEME)) return null
            return runCatching {
                json.decodeFromString<QrPayload>(raw.removePrefix(SCHEME))
            }.getOrNull()
        }

        fun generateToken(length: Int = 12): String {
            val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789abcdefghijkmnopqrstuvwxyz"
            val random = SecureRandom()
            return buildString(length) {
                repeat(length) { append(chars[random.nextInt(chars.length)]) }
            }
        }
    }
}
