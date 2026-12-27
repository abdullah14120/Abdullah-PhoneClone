package com.abdullah.phoneclone.core.network

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

data class WifiDirectGroupResult(
    val ssid: String,
    val password: String,
    val hostIp: String
)

/**
 * ينشئ مجموعة Wi-Fi Direct (Group Owner) ببيانات SSID وكلمة مرور قياسية
 * مستوحى من استراتيجية WIFI_DIRECT في Smart Switch:
 * - يعمل على أندرويد 13+ باستخدام NEARBY_WIFI_DEVICES بدون إجبار المستخدم على تشغيل GPS!
 * - يتجنب تعارضات LocalOnlyHotspot على أجهزة شاومي (MIUI / HyperOS).
 * - يتصل به الهاتف الجديد عبر WifiNetworkSpecifier بنفس الكود تماماً على العنوان 192.168.49.1.
 */
class WifiDirectHostManager(context: Context) {

    private val appContext = context.applicationContext
    private val p2pManager = appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger(0)

    private var channel: WifiP2pManager.Channel? = null
    private var timeoutRunnable: Runnable? = null

    fun isSupported(): Boolean {
        return p2pManager != null &&
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
    }

    @SuppressLint("MissingPermission")
    fun startGroup(
        onStarted: (WifiDirectGroupResult) -> Unit,
        onFailed: (reasonCode: Int) -> Unit
    ) {
        val manager = p2pManager
        if (manager == null || !isSupported()) {
            onFailed(-1)
            return
        }

        val gen = generation.incrementAndGet()
        cancelTimeout()

        val ch = ensureChannel(manager)
        if (ch == null) {
            onFailed(-2)
            return
        }

        val watchdog = Runnable {
            if (generation.get() == gen) {
                Log.w(TAG, "Wi-Fi Direct createGroup timed out")
                stopGroup()
                onFailed(-3)
            }
        }
        timeoutRunnable = watchdog
        mainHandler.postDelayed(watchdog, CREATE_GROUP_TIMEOUT_MS)

        // تنظيف أي مجموعة P2P عالقة قبل إنشاء المجموعة الجديدة
        try {
            manager.removeGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (generation.get() != gen) return
                    mainHandler.postDelayed({ createFreshGroup(manager, ch, gen, onStarted, onFailed) }, 350L)
                }

                override fun onFailure(reason: Int) {
                    if (generation.get() != gen) return
                    createFreshGroup(manager, ch, gen, onStarted, onFailed)
                }
            })
        } catch (se: SecurityException) {
            cancelTimeout()
            Log.w(TAG, "SecurityException on removeGroup", se)
            onFailed(-4)
        } catch (e: Exception) {
            cancelTimeout()
            Log.w(TAG, "Exception on removeGroup", e)
            onFailed(-5)
        }
    }

    @SuppressLint("MissingPermission")
    private fun createFreshGroup(
        manager: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        gen: Int,
        onStarted: (WifiDirectGroupResult) -> Unit,
        onFailed: (Int) -> Unit
    ) {
        if (generation.get() != gen) return

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val ssid = "DIRECT-PC-${randomAlphaNum(6)}"
                val password = randomAlphaNum(10)

                val config = WifiP2pConfig.Builder()
                    .setNetworkName(ssid)
                    .setPassphrase(password)
                    .enablePersistentMode(false)
                    .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
                    .build()

                manager.createGroup(ch, config, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        if (generation.get() != gen) return
                        pollGroupReady(manager, ch, gen, ssid, password, attempt = 0, onStarted, onFailed)
                    }

                    override fun onFailure(reason: Int) {
                        if (generation.get() != gen) return
                        cancelTimeout()
                        Log.w(TAG, "createGroup(config) failed: reason=$reason")
                        onFailed(reason)
                    }
                })
            } else {
                manager.createGroup(ch, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        if (generation.get() != gen) return
                        pollGroupReady(manager, ch, gen, null, null, attempt = 0, onStarted, onFailed)
                    }

                    override fun onFailure(reason: Int) {
                        if (generation.get() != gen) return
                        cancelTimeout()
                        Log.w(TAG, "createGroup(legacy) failed: reason=$reason")
                        onFailed(reason)
                    }
                })
            }
        } catch (se: SecurityException) {
            cancelTimeout()
            Log.w(TAG, "SecurityException creating Wi-Fi Direct group", se)
            onFailed(-4)
        } catch (e: Exception) {
            cancelTimeout()
            Log.w(TAG, "Unexpected error creating Wi-Fi Direct group", e)
            onFailed(-5)
        }
    }

    @SuppressLint("MissingPermission")
    private fun pollGroupReady(
        manager: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        gen: Int,
        expectedSsid: String?,
        expectedPass: String?,
        attempt: Int,
        onStarted: (WifiDirectGroupResult) -> Unit,
        onFailed: (Int) -> Unit
    ) {
        if (generation.get() != gen) return

        mainHandler.postDelayed({
            if (generation.get() != gen) return@postDelayed
            try {
                manager.requestGroupInfo(ch) { group ->
                    if (generation.get() != gen) return@requestGroupInfo
                    val ssid = group?.networkName?.takeIf { it.isNotBlank() } ?: expectedSsid.orEmpty()
                    val pass = group?.passphrase?.takeIf { it.isNotBlank() } ?: expectedPass.orEmpty()

                    if (ssid.isNotBlank() && pass.isNotBlank() && (group != null || attempt >= 2)) {
                        manager.requestConnectionInfo(ch) { info ->
                            if (generation.get() != gen) return@requestConnectionInfo
                            cancelTimeout()
                            val goIp = info?.groupOwnerAddress?.hostAddress
                                ?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
                                ?: NetworkUtils.getP2pHostIp()
                            Log.i(TAG, "Wi-Fi Direct Group READY: ssid=$ssid ip=$goIp")
                            onStarted(WifiDirectGroupResult(ssid, pass, goIp))
                        }
                    } else if (attempt < 8) {
                        pollGroupReady(manager, ch, gen, expectedSsid, expectedPass, attempt + 1, onStarted, onFailed)
                    } else {
                        cancelTimeout()
                        onFailed(-6)
                    }
                }
            } catch (e: Exception) {
                cancelTimeout()
                Log.w(TAG, "pollGroupReady failed", e)
                onFailed(-7)
            }
        }, if (attempt == 0) 350L else 400L)
    }

    @SuppressLint("MissingPermission")
    fun stopGroup() {
        generation.incrementAndGet()
        cancelTimeout()
        val manager = p2pManager ?: return
        val ch = channel ?: return
        channel = null

        runCatching {
            manager.removeGroup(ch, null)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            runCatching { ch.close() }
        }
    }

    private fun ensureChannel(manager: WifiP2pManager): WifiP2pManager.Channel? {
        channel?.let { return it }
        return try {
            manager.initialize(appContext, Looper.getMainLooper()) {
                Log.w(TAG, "Wi-Fi Direct channel disconnected")
                channel = null
            }.also { channel = it }
        } catch (e: Exception) {
            Log.e(TAG, "Failed initializing WifiP2pManager channel", e)
            null
        }
    }

    private fun cancelTimeout() {
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        timeoutRunnable = null
    }

    private fun randomAlphaNum(len: Int): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val rnd = SecureRandom()
        return buildString(len) {
            repeat(len) { append(chars[rnd.nextInt(chars.length)]) }
        }
    }

    companion object {
        private const val TAG = "WifiDirectHostManager"
        private const val CREATE_GROUP_TIMEOUT_MS = 6500L
    }
}
