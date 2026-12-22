package com.abdullah.phoneclone.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

class WifiConnector(private val context: Context) {

    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private val _state = MutableStateFlow<WifiConnectState>(WifiConnectState.Idle)
    val state: StateFlow<WifiConnectState> = _state.asStateFlow()

    @Volatile
    private var activeCallback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun connect(ssid: String, password: String) {
        disconnect()
        _state.value = WifiConnectState.Connecting(ssid)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            connectAndroid10Plus(ssid, password)
        } else {
            connectLegacy(ssid, password)
        }
    }

    private fun connectAndroid10Plus(ssid: String, password: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return

        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .apply {
                if (password.isNotEmpty()) {
                    setWpa2Passphrase(password)
                }
            }
            .build()

        // السطر الحاسم: إزالة NET_CAPABILITY_INTERNET لأن LocalOnlyHotspot بدون إنترنت
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                Log.i(TAG, "Connected to $ssid -> binding process to network")
                connectivityManager.bindProcessToNetwork(network)
                val linkProps = connectivityManager.getLinkProperties(network)
                val serverIp = NetworkUtils.resolveServerIp(context, linkProps)
                _state.value = WifiConnectState.Connected(ssid, serverIp, network)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val current = _state.value
                if (current is WifiConnectState.Connected) {
                    val updatedIp = NetworkUtils.resolveServerIp(context, linkProperties)
                    if (updatedIp != current.serverIp) {
                        _state.value = current.copy(serverIp = updatedIp)
                    }
                }
            }

            override fun onUnavailable() {
                Log.w(TAG, "User rejected or network unavailable: $ssid")
                _state.value = WifiConnectState.Failed("تعذّر الاتصال بشبكة $ssid أو تم إلغاء الطلب")
                disconnect()
            }

            override fun onLost(network: Network) {
                Log.w(TAG, "Network lost: $ssid")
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
            _state.value = WifiConnectState.Failed("خطأ أثناء طلب الاتصال: ${e.localizedMessage}")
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
                _state.value = WifiConnectState.Failed("فشل إضافة شبكة الواي فاي على النظام القديم")
                return
            }
            wifiManager.disconnect()
            wifiManager.enableNetwork(netId, true)
            wifiManager.reconnect()

            val serverIp = NetworkUtils.resolveServerIp(context, null)
            _state.value = WifiConnectState.Connected(ssid, serverIp, null)
        } catch (e: Exception) {
            _state.value = WifiConnectState.Failed("فشل الاتصال: ${e.localizedMessage}")
        }
    }

    @Synchronized
    fun disconnect() {
        activeCallback?.let { cb ->
            try {
                connectivityManager.unregisterNetworkCallback(cb)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Callback already unregistered")
            }
            activeCallback = null
        }
        try {
            connectivityManager.bindProcessToNetwork(null)
        } catch (_: Exception) {
        }
        _state.value = WifiConnectState.Idle
    }

    companion object {
        private const val TAG = "WifiConnector"
    }
}