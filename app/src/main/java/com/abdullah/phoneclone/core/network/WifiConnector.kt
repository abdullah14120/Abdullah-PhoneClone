package com.abdullah.phoneclone.core.network

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.abdullah.phoneclone.core.qr.QrPayload
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

sealed interface WifiConnectState {
    data object Idle : WifiConnectState
    data class Connecting(val ssid: String) : WifiConnectState
    data class Connected(
        val ssid: String,
        val serverIp: String,
        val network: Network?
    ) : WifiConnectState
    data class Failed(val message: String) : WifiConnectState
}

/**
 * محرك الاتصال الذكي في الهاتف الجديد (مستوحى من Smart Switch: BridgeAP + WifiDirectManager.z()):
 * 1. المسار الأسرع (Same-Router LAN): إذا كان الهاتفان على نفس الراوتر وكان lanIp قابلاً للوصول،
 *    يتصل فوراً خلال أجزاء من الثانية دون قطع الواي فاي أو إظهار أي نافذة نظام!
 * 2. مسار Wi-Fi Direct الصامت (Android 10+): للشبكات التي تبدأ بـ DIRECT- يستخدم
 *    WifiP2pManager.connect(channel, WifiP2pConfig + frequency) للانضمام المباشر بدون نافذة تأكيد.
 * 3. مسار WifiNetworkSpecifier: لشبكات LocalOnlyHotspot أو كخطة تراجع تلقائية إذا تعذّر P2P.
 */
class WifiConnector(private val context: Context) {

    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager =
        appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val p2pManager =
        appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow<WifiConnectState>(WifiConnectState.Idle)
    val state: StateFlow<WifiConnectState> = _state.asStateFlow()

    private val connectGen = AtomicInteger(0)

    @Volatile
    private var activeCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var p2pChannel: WifiP2pManager.Channel? = null
    @Volatile
    private var p2pReceiver: BroadcastReceiver? = null
    private var p2pTimeoutRunnable: Runnable? = null

    fun connect(ssid: String, password: String) {
        connect(
            QrPayload(
                ssid = ssid,
                password = password,
                token = "",
                isWifiDirect = ssid.startsWith("DIRECT-")
            )
        )
    }

    @Synchronized
    fun connect(payload: QrPayload) {
        val gen = connectGen.incrementAndGet()
        releaseAllInternal()

        val label = payload.ssid.ifBlank { payload.lanIp.ifBlank { payload.hostIp } }
        _state.value = WifiConnectState.Connecting(label)

        // المسار 1: فحص سريع (650ms) للاتصال المباشر عبر نفس راوتر الواي فاي (Bridge AP / LAN)
        val lanIp = payload.lanIp.trim()
        if (lanIp.isNotBlank() && payload.port > 0) {
            Thread({
                val reachable = probeTcpPort(lanIp, payload.port, timeoutMs = 650)
                mainHandler.post {
                    if (connectGen.get() != gen) return@post
                    if (reachable) {
                        Log.i(TAG, "Instant Same-Router LAN connected: $lanIp:${payload.port}")
                        _state.value = WifiConnectState.Connected(
                            ssid = payload.ssid.ifBlank { "Wi-Fi LAN" },
                            serverIp = lanIp,
                            network = null
                        )
                    } else {
                        proceedToDirectOrSpecifier(payload, gen)
                    }
                }
            }, "LanProbe-$gen").start()
        } else {
            proceedToDirectOrSpecifier(payload, gen)
        }
    }

    private fun proceedToDirectOrSpecifier(payload: QrPayload, gen: Int) {
        if (connectGen.get() != gen) return

        val ssid = NetworkUtils.normalizeP2pSsid(payload.ssid)
        val password = payload.password

        if (ssid.isBlank()) {
            _state.value = WifiConnectState.Failed("اتصل بنفس شبكة الواي فاي")
            return
        }

        val isDirectGroup = payload.isWifiDirect || ssid.startsWith("DIRECT-")
        if (isDirectGroup && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && p2pManager != null) {
            connectViaWifiDirectSilent(
                ssid = ssid,
                password = password,
                frequency = payload.frequency,
                fallbackHostIp = payload.hostIp,
                gen = gen
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            connectAndroid10PlusSpecifier(ssid, password, gen)
        } else {
            connectLegacy(ssid, password)
        }
    }

    /**
     * انضمام صامت وفوري إلى مجموعة Wi-Fi Direct عبر WifiP2pManager.connect()
     * (نفس آلية Smart Switch في WifiDirectManager.z() بدقة تامة).
     */
    @SuppressLint("MissingPermission")
    private fun connectViaWifiDirectSilent(
        ssid: String,
        password: String,
        frequency: Int,
        fallbackHostIp: String,
        gen: Int
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val manager = p2pManager ?: run {
            connectAndroid10PlusSpecifier(ssid, password, gen)
            return
        }

        // تأكد من عدم وجود ربط عملية قديم يعيق توجيه 192.168.49.1 عبر p2p-wlan0
        runCatching { connectivityManager.bindProcessToNetwork(null) }

        val ch = try {
            manager.initialize(appContext, Looper.getMainLooper()) {
                Log.w(TAG, "Receiver P2P channel disconnected")
            }
        } catch (e: Exception) {
            Log.w(TAG, "P2P initialize failed; falling back to WifiNetworkSpecifier", e)
            connectAndroid10PlusSpecifier(ssid, password, gen)
            return
        }
        p2pChannel = ch

        val finished = AtomicBoolean(false)

        fun fallbackToSpecifier(reason: String) {
            if (connectGen.get() == gen && finished.compareAndSet(false, true)) {
                Log.w(TAG, "Silent P2P join fallback ($reason) -> WifiNetworkSpecifier")
                releaseP2pInternal()
                connectAndroid10PlusSpecifier(ssid, password, gen)
            }
        }

        fun checkConnectionReady() {
            if (connectGen.get() != gen || finished.get()) return
            try {
                manager.requestConnectionInfo(ch) { info ->
                    if (connectGen.get() != gen || finished.get()) return@requestConnectionInfo
                    if (info != null && info.groupFormed) {
                        val goIp = info.groupOwnerAddress?.hostAddress
                            ?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
                            ?: fallbackHostIp.ifBlank { "192.168.49.1" }
                        if (finished.compareAndSet(false, true)) {
                            cancelP2pTimeout()
                            unregisterP2pReceiver()
                            Log.i(TAG, "Silent Wi-Fi Direct JOINED: ssid=$ssid goIp=$goIp")
                            _state.value = WifiConnectState.Connected(ssid, goIp, network = null)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "requestConnectionInfo failed", e)
            }
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION) {
                    checkConnectionReady()
                }
            }
        }
        val filter = IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        runCatching {
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            p2pReceiver = receiver
        }

        // مؤقّت أمان 7.5 ثوانٍ للتحول التلقائي إلى WifiNetworkSpecifier لو لم ينضم P2P
        val timeout = Runnable {
            fallbackToSpecifier("timeout")
        }
        p2pTimeoutRunnable = timeout
        mainHandler.postDelayed(timeout, P2P_JOIN_TIMEOUT_MS)

        // تنظيف أي مجموعة P2P سابقة ثم الاتصال الصامت بالـ GO
        val startConnect = {
            if (connectGen.get() == gen && !finished.get()) {
                try {
                    val builder = WifiP2pConfig.Builder()
                        .setNetworkName(ssid)
                        .setPassphrase(password)
                    if (frequency > 0) {
                        builder.setGroupOperatingFrequency(frequency)
                    }
                    val config = builder.build().apply {
                        groupOwnerIntent = 0 // العميل (ليس Group Owner)
                    }

                    Log.i(TAG, "Joining Wi-Fi Direct silently: ssid=$ssid freq=$frequency")
                    manager.connect(ch, config, object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            if (connectGen.get() != gen || finished.get()) return
                            // استطلاع دوري خفيف بجانب البث لضمان السرعة القصوى
                            scheduleP2pInfoPoll(gen, finished, attempt = 0, ::checkConnectionReady)
                        }

                        override fun onFailure(reason: Int) {
                            fallbackToSpecifier("connect failure=$reason")
                        }
                    })
                } catch (e: Exception) {
                    fallbackToSpecifier("exception=${e.localizedMessage}")
                }
            }
        }

        try {
            manager.removeGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    mainHandler.postDelayed({ startConnect() }, 250L)
                }

                override fun onFailure(reason: Int) {
                    startConnect()
                }
            })
        } catch (_: Exception) {
            startConnect()
        }
    }

    private fun scheduleP2pInfoPoll(
        gen: Int,
        finished: AtomicBoolean,
        attempt: Int,
        check: () -> Unit
    ) {
        if (connectGen.get() != gen || finished.get() || attempt >= 14) return
        mainHandler.postDelayed({
            if (connectGen.get() != gen || finished.get()) return@postDelayed
            check()
            scheduleP2pInfoPoll(gen, finished, attempt + 1, check)
        }, 450L)
    }

    private fun connectAndroid10PlusSpecifier(ssid: String, password: String, gen: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (connectGen.get() != gen) return

        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .apply {
                if (password.isNotEmpty()) {
                    setWpa2Passphrase(password)
                }
            }
            .build()

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (connectGen.get() != gen) return
                Log.i(TAG, "WifiNetworkSpecifier connected to $ssid")
                connectivityManager.bindProcessToNetwork(network)
                val linkProps = connectivityManager.getLinkProperties(network)
                val serverIp = NetworkUtils.resolveServerIp(appContext, linkProps)
                _state.value = WifiConnectState.Connected(ssid, serverIp, network)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (connectGen.get() != gen) return
                val current = _state.value
                if (current is WifiConnectState.Connected) {
                    val updatedIp = NetworkUtils.resolveServerIp(appContext, linkProperties)
                    if (updatedIp.isNotBlank() && updatedIp != current.serverIp) {
                        _state.value = current.copy(serverIp = updatedIp)
                    }
                }
            }

            override fun onUnavailable() {
                if (connectGen.get() != gen) return
                Log.w(TAG, "WifiNetworkSpecifier unavailable: $ssid")
                releaseSpecifierInternal()
                _state.value = WifiConnectState.Failed("تعذّر الاتصال بشبكة $ssid")
            }

            override fun onLost(network: Network) {
                if (connectGen.get() != gen) return
                Log.w(TAG, "WifiNetworkSpecifier lost: $ssid")
                connectivityManager.bindProcessToNetwork(null)
                _state.value = WifiConnectState.Failed("انقطع الاتصال بالهاتف الآخر")
            }
        }

        activeCallback = callback
        try {
            connectivityManager.requestNetwork(request, callback)
        } catch (e: Exception) {
            Log.e(TAG, "requestNetwork error", e)
            activeCallback = null
            _state.value = WifiConnectState.Failed("تعذّر طلب الاتصال بالشبكة")
        }
    }

    @Suppress("DEPRECATION")
    private fun connectLegacy(ssid: String, password: String) {
        try {
            if (!wifiManager.isWifiEnabled) {
                wifiManager.isWifiEnabled = true
            }
            val config = WifiConfiguration().apply {
                SSID = "\"$ssid\""
                preSharedKey = "\"$password\""
                allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
            }
            val netId = wifiManager.addNetwork(config)
            if (netId == -1) {
                _state.value = WifiConnectState.Failed("فشل إضافة الشبكة")
                return
            }
            wifiManager.disconnect()
            wifiManager.enableNetwork(netId, true)
            wifiManager.reconnect()

            val serverIp = NetworkUtils.resolveServerIp(appContext, null)
            _state.value = WifiConnectState.Connected(ssid, serverIp, null)
        } catch (_: Exception) {
            _state.value = WifiConnectState.Failed("فشل الاتصال")
        }
    }

    private fun probeTcpPort(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    fun disconnect() {
        connectGen.incrementAndGet()
        releaseAllInternal()
        _state.value = WifiConnectState.Idle
    }

    @Synchronized
    private fun releaseAllInternal() {
        releaseSpecifierInternal()
        releaseP2pInternal()
    }

    private fun releaseSpecifierInternal() {
        activeCallback?.let { cb ->
            try {
                connectivityManager.unregisterNetworkCallback(cb)
            } catch (_: IllegalArgumentException) {
            }
            activeCallback = null
        }
        try {
            connectivityManager.bindProcessToNetwork(null)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun releaseP2pInternal() {
        cancelP2pTimeout()
        unregisterP2pReceiver()
        val ch = p2pChannel ?: return
        p2pChannel = null
        val manager = p2pManager ?: return
        runCatching { manager.cancelConnect(ch, null) }
        runCatching { manager.removeGroup(ch, null) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            runCatching { ch.close() }
        }
    }

    private fun unregisterP2pReceiver() {
        p2pReceiver?.let { r -> runCatching { appContext.unregisterReceiver(r) } }
        p2pReceiver = null
    }

    private fun cancelP2pTimeout() {
        p2pTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        p2pTimeoutRunnable = null
    }

    companion object {
        private const val TAG = "WifiConnector"
        private const val P2P_JOIN_TIMEOUT_MS = 7500L
    }
}
