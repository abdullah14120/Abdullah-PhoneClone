package com.abdullah.phoneclone.core.network

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

sealed interface HotspotState {
    data object Idle : HotspotState
    data object Starting : HotspotState
    data class Running(
        val ssid: String,
        val password: String,
        val hostIp: String,
        val isWifiDirect: Boolean = true,
        val frequency: Int = -1,
        val lanIp: String = ""
    ) : HotspotState
    data class Error(
        val reasonCode: Int,
        val message: String,
        val needsLocation: Boolean = false
    ) : HotspotState
}

/**
 * مدير الشبكة اللاسلكية ثلاثي المستويات (مستوحى من Smart Switch):
 * 1. Wi-Fi Direct Group Owner (DIRECT-XX-PhoneClone_YY + التردد الفعلي MHz).
 * 2. LocalOnlyHotspot كخطة تراجع تلقائية.
 * 3. تضمين عنوان الراوتر المحلي (lanIp) تلقائياً للربط الفوري إذا كان الهاتفان على نفس الراوتر (Bridge AP).
 */
class HotspotManager(private val context: Context) {

    private val appContext = context.applicationContext
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val wifiDirectHost = WifiDirectHostManager(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow<HotspotState>(HotspotState.Idle)
    val state: StateFlow<HotspotState> = _state.asStateFlow()

    private val requestGeneration = AtomicInteger(0)
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var pendingStartRunnable: Runnable? = null
    private var timeoutRunnable: Runnable? = null

    @Synchronized
    fun startHotspot() {
        val gen = requestGeneration.incrementAndGet()
        cancelPendingCallbacks()

        val manager = wifiManager
        if (manager == null) {
            _state.value = HotspotState.Error(REASON_NO_WIFI, "الواي فاي غير متاح")
            return
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && !isLocationEnabled()) {
            _state.value = HotspotState.Error(
                reasonCode = REASON_LOCATION_OFF,
                message = "فعّل الموقع أولاً",
                needsLocation = true
            )
            return
        }

        _state.value = HotspotState.Starting
        closeReservationInternal()
        wifiDirectHost.stopGroup()

        val currentLanIp = NetworkUtils.getCurrentWifiLanIp(appContext)

        // المستوى 1: Wi-Fi Direct Group Owner
        if (wifiDirectHost.isSupported() && manager.isWifiEnabled) {
            Log.i(TAG, "Starting Level 1: Wi-Fi Direct Group Owner (lanIp=$currentLanIp)")
            wifiDirectHost.startGroup(
                onStarted = { result ->
                    if (requestGeneration.get() != gen) {
                        wifiDirectHost.stopGroup()
                        return@startGroup
                    }
                    _state.value = HotspotState.Running(
                        ssid = result.ssid,
                        password = result.password,
                        hostIp = result.hostIp,
                        isWifiDirect = true,
                        frequency = result.frequency,
                        lanIp = currentLanIp
                    )
                },
                onFailed = { p2pReason ->
                    if (requestGeneration.get() != gen) return@startGroup
                    Log.w(TAG, "Wi-Fi Direct failed ($p2pReason); falling back to Level 2: LocalOnlyHotspot")
                    startLocalOnlyHotspotFallback(manager, gen, currentLanIp)
                }
            )
        } else {
            startLocalOnlyHotspotFallback(manager, gen, currentLanIp)
        }
    }

    @Synchronized
    fun stopHotspot() {
        requestGeneration.incrementAndGet()
        cancelPendingCallbacks()
        wifiDirectHost.stopGroup()
        closeReservationInternal()
        _state.value = HotspotState.Idle
    }

    @SuppressLint("MissingPermission")
    private fun startLocalOnlyHotspotFallback(manager: WifiManager, gen: Int, currentLanIp: String) {
        if (requestGeneration.get() != gen) return

        // إذا كان الموقع مغلقاً لكن الهاتف متصل بالفعل براوتر واي فاي، استخدم وضع الشبكة المحلية (Bridge LAN) بدلاً من الفشل!
        if (!isLocationEnabled()) {
            if (currentLanIp.isNotBlank()) {
                Log.i(TAG, "Location off, using Level 3 Same-Router LAN mode: $currentLanIp")
                _state.value = HotspotState.Running(
                    ssid = "",
                    password = "",
                    hostIp = currentLanIp,
                    isWifiDirect = false,
                    frequency = -1,
                    lanIp = currentLanIp
                )
            } else {
                _state.value = HotspotState.Error(
                    reasonCode = REASON_LOCATION_OFF,
                    message = "فعّل الموقع أو اتصل بالواي فاي",
                    needsLocation = true
                )
            }
            return
        }

        val watchdog = Runnable {
            if (requestGeneration.get() == gen && _state.value is HotspotState.Starting) {
                Log.e(TAG, "LocalOnlyHotspot timed out")
                closeReservationInternal()
                if (currentLanIp.isNotBlank()) {
                    _state.value = HotspotState.Running(
                        ssid = "",
                        password = "",
                        hostIp = currentLanIp,
                        isWifiDirect = false,
                        frequency = -1,
                        lanIp = currentLanIp
                    )
                } else {
                    _state.value = HotspotState.Error(
                        reasonCode = REASON_TIMEOUT,
                        message = "شغّل الواي فاي وأغلق نقطة الاتصال"
                    )
                }
            }
        }
        timeoutRunnable = watchdog
        mainHandler.postDelayed(watchdog, START_TIMEOUT_MS)

        try {
            manager.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                    super.onStarted(res)
                    if (requestGeneration.get() != gen) {
                        runCatching { res.close() }
                        return
                    }
                    cancelTimeoutOnly()
                    reservation = res
                    val (ssid, password) = extractCredentials(res)
                    if (ssid.isBlank() || password.isBlank()) {
                        closeReservationInternal()
                        _state.value = HotspotState.Error(
                            reasonCode = REASON_EMPTY_CREDENTIALS,
                            message = "تعذّر قراءة بيانات الشبكة"
                        )
                        return
                    }
                    mainHandler.postDelayed({
                        if (requestGeneration.get() != gen) return@postDelayed
                        val ip = NetworkUtils.getHotspotHostIp()
                        Log.i(TAG, "Level 2 LocalOnlyHotspot READY: ssid=$ssid ip=$ip")
                        _state.value = HotspotState.Running(
                            ssid = ssid,
                            password = password,
                            hostIp = ip,
                            isWifiDirect = false,
                            frequency = -1,
                            lanIp = currentLanIp
                        )
                    }, 250L)
                }

                override fun onStopped() {
                    super.onStopped()
                    if (requestGeneration.get() != gen) return
                    cancelTimeoutOnly()
                    reservation = null
                    if (_state.value is HotspotState.Starting) {
                        _state.value = HotspotState.Error(
                            reasonCode = REASON_STOPPED_EARLY,
                            message = "توقفت الشبكة"
                        )
                    } else {
                        _state.value = HotspotState.Idle
                    }
                }

                override fun onFailed(reason: Int) {
                    super.onFailed(reason)
                    if (requestGeneration.get() != gen) return
                    cancelTimeoutOnly()
                    reservation = null
                    if (currentLanIp.isNotBlank()) {
                        Log.i(TAG, "LocalOnlyHotspot failed ($reason); falling back to Level 3 LAN: $currentLanIp")
                        _state.value = HotspotState.Running(
                            ssid = "",
                            password = "",
                            hostIp = currentLanIp,
                            isWifiDirect = false,
                            frequency = -1,
                            lanIp = currentLanIp
                        )
                    } else {
                        val locationOff = !isLocationEnabled()
                        _state.value = HotspotState.Error(
                            reasonCode = if (locationOff) REASON_LOCATION_OFF else reason,
                            message = if (locationOff) "فعّل الموقع أولاً" else mapReasonToArabicMessage(reason),
                            needsLocation = locationOff
                        )
                    }
                }
            }, mainHandler)
        } catch (se: SecurityException) {
            cancelTimeoutOnly()
            if (currentLanIp.isNotBlank()) {
                _state.value = HotspotState.Running("", "", currentLanIp, false, -1, currentLanIp)
            } else {
                val locationOff = !isLocationEnabled()
                _state.value = HotspotState.Error(
                    reasonCode = if (locationOff) REASON_LOCATION_OFF else REASON_SECURITY_EXCEPTION,
                    message = if (locationOff) "فعّل الموقع أولاً" else "يلزم منح الأذونات",
                    needsLocation = locationOff
                )
            }
        } catch (ise: IllegalStateException) {
            cancelTimeoutOnly()
            if (currentLanIp.isNotBlank()) {
                _state.value = HotspotState.Running("", "", currentLanIp, false, -1, currentLanIp)
            } else {
                _state.value = HotspotState.Error(reasonCode = 2, message = "أغلق نقطة الاتصال الشخصية")
            }
        } catch (e: Exception) {
            cancelTimeoutOnly()
            if (currentLanIp.isNotBlank()) {
                _state.value = HotspotState.Running("", "", currentLanIp, false, -1, currentLanIp)
            } else {
                _state.value = HotspotState.Error(reasonCode = REASON_UNKNOWN, message = "تعذّر تفعيل الشبكة")
            }
        }
    }

    private fun extractCredentials(res: WifiManager.LocalOnlyHotspotReservation): Pair<String, String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val config = res.softApConfiguration
            val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                config.wifiSsid?.bytes?.toString(Charsets.UTF_8)?.trim('"')
                    ?.takeIf { it.isNotBlank() }
                    ?: @Suppress("DEPRECATION") config.ssid.orEmpty().trim('"')
            } else {
                @Suppress("DEPRECATION")
                config.ssid.orEmpty().trim('"')
            }
            val password = config.passphrase.orEmpty()
            ssid to password
        } else {
            @Suppress("DEPRECATION")
            val config = res.wifiConfiguration
            val ssid = config?.SSID.orEmpty().trim('"')
            val password = config?.preSharedKey.orEmpty().trim('"')
            ssid to password
        }
    }

    private fun isLocationEnabled(): Boolean {
        val lm = locationManager ?: return true
        return LocationManagerCompat.isLocationEnabled(lm)
    }

    private fun closeReservationInternal() {
        try {
            reservation?.close()
        } catch (_: Exception) {
        } finally {
            reservation = null
        }
    }

    private fun cancelPendingCallbacks() {
        pendingStartRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingStartRunnable = null
        cancelTimeoutOnly()
    }

    private fun cancelTimeoutOnly() {
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        timeoutRunnable = null
    }

    private fun mapReasonToArabicMessage(code: Int): String = when (code) {
        WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL -> "شغّل الواي فاي"
        WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED -> "نقطة الاتصال غير مسموحة"
        WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE -> "أغلق نقطة الاتصال الشخصية"
        else -> "تعذّر تفعيل الشبكة"
    }

    companion object {
        private const val TAG = "HotspotManager"
        private const val START_TIMEOUT_MS = 10_000L

        const val REASON_NO_WIFI = -10
        const val REASON_EMPTY_CREDENTIALS = -11
        const val REASON_SECURITY_EXCEPTION = -12
        const val REASON_UNKNOWN = -13
        const val REASON_LOCATION_OFF = -14
        const val REASON_TIMEOUT = -15
        const val REASON_STOPPED_EARLY = -16
    }
}
