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
    data class Running(val ssid: String, val password: String, val hostIp: String) : HotspotState
    data class Error(
        val reasonCode: Int,
        val message: String,
        val needsLocation: Boolean = false
    ) : HotspotState
}

/**
 * يدير نقطة الاتصال المحلية (LocalOnlyHotspot) مباشرة داخل العملية الرئيسية
 * لتفادي تعارض إنهاء العملية (:lohs) وقيود MIUI/HyperOS على الخدمات الخلفية،
 * مع فحص تفعيل الموقع ومؤقّت أمان يمنع التعليق اللانهائي.
 */
class HotspotManager(private val context: Context) {

    private val appContext = context.applicationContext
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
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

        // فحص تفعيل خدمة الموقع (GPS) — شرط إلزامي في أندرويد وMIUI لإنشاء LocalOnlyHotspot
        if (!isLocationEnabled()) {
            _state.value = HotspotState.Error(
                reasonCode = REASON_LOCATION_OFF,
                message = "فعّل خدمة الموقع (GPS) أولاً",
                needsLocation = true
            )
            return
        }

        _state.value = HotspotState.Starting

        val hadExistingReservation = reservation != null
        closeReservationInternal()

        val startTask = Runnable {
            if (requestGeneration.get() != gen) return@Runnable
            requestLocalOnlyHotspot(manager, gen)
        }
        pendingStartRunnable = startTask

        if (hadExistingReservation) {
            // فترة تهدئة قصيرة فقط عند وجود حجز سابق فعلي
            mainHandler.postDelayed(startTask, 1200L)
        } else {
            mainHandler.post(startTask)
        }
    }

    @Synchronized
    fun stopHotspot() {
        requestGeneration.incrementAndGet()
        cancelPendingCallbacks()
        closeReservationInternal()
        _state.value = HotspotState.Idle
    }

    @SuppressLint("MissingPermission")
    private fun requestLocalOnlyHotspot(manager: WifiManager, gen: Int) {
        // مؤقّت أمان 12 ثانية لمنع التعليق الدائم على "جارٍ التجهيز..."
        val watchdog = Runnable {
            if (requestGeneration.get() == gen && _state.value is HotspotState.Starting) {
                Log.e(TAG, "LocalOnlyHotspot timed out")
                closeReservationInternal()
                _state.value = HotspotState.Error(
                    reasonCode = REASON_TIMEOUT,
                    message = "انتهت مهلة التجهيز — أغلق نقطة الاتصال الشخصية وتأكد من تشغيل الواي فاي"
                )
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
                    // مهلة قصيرة 250ms لضمان تعيين IP واجهة swlan/ap في النظام قبل قراءته
                    mainHandler.postDelayed({
                        if (requestGeneration.get() != gen) return@postDelayed
                        val ip = NetworkUtils.getHotspotHostIp()
                        Log.i(TAG, "Hotspot started: ssid=$ssid ip=$ip")
                        _state.value = HotspotState.Running(ssid, password, ip)
                    }, 250L)
                }

                override fun onStopped() {
                    super.onStopped()
                    if (requestGeneration.get() != gen) return
                    cancelTimeoutOnly()
                    reservation = null
                    Log.i(TAG, "Hotspot stopped by system")
                    if (_state.value is HotspotState.Starting) {
                        _state.value = HotspotState.Error(
                            reasonCode = REASON_STOPPED_EARLY,
                            message = "توقفت الشبكة — أعد المحاولة"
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
                    Log.e(TAG, "Hotspot failed with reason=$reason")
                    val locationOff = !isLocationEnabled()
                    _state.value = HotspotState.Error(
                        reasonCode = if (locationOff) REASON_LOCATION_OFF else reason,
                        message = if (locationOff) "فعّل خدمة الموقع (GPS) أولاً" else mapReasonToArabicMessage(reason),
                        needsLocation = locationOff
                    )
                }
            }, mainHandler)
        } catch (se: SecurityException) {
            cancelTimeoutOnly()
            Log.e(TAG, "SecurityException starting LocalOnlyHotspot", se)
            val locationOff = !isLocationEnabled()
            _state.value = HotspotState.Error(
                reasonCode = if (locationOff) REASON_LOCATION_OFF else REASON_SECURITY_EXCEPTION,
                message = if (locationOff) "فعّل خدمة الموقع (GPS) أولاً" else "يلزم منح إذن الموقع والأجهزة القريبة",
                needsLocation = locationOff
            )
        } catch (ise: IllegalStateException) {
            cancelTimeoutOnly()
            Log.e(TAG, "IllegalStateException starting LocalOnlyHotspot", ise)
            _state.value = HotspotState.Error(
                reasonCode = 2,
                message = "أغلق نقطة الاتصال الشخصية (Hotspot) الحالية أولاً"
            )
        } catch (e: Exception) {
            cancelTimeoutOnly()
            Log.e(TAG, "Unexpected error starting LocalOnlyHotspot", e)
            _state.value = HotspotState.Error(
                reasonCode = REASON_UNKNOWN,
                message = "تعذّر تفعيل الشبكة"
            )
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
        } catch (e: Exception) {
            Log.w(TAG, "Error closing reservation", e)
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
        WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL -> "فعّل الواي فاي وحاول مجدداً"
        WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED -> "نقطة الاتصال غير مسموحة حالياً"
        WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE -> "أغلق نقطة الاتصال الشخصية الحالية أولاً"
        WifiManager.LocalOnlyHotspotCallback.ERROR_GENERIC -> "تعذّر تفعيل الشبكة — تأكد من تشغيل الواي فاي والموقع"
        else -> "تعذّر تفعيل الشبكة ($code)"
    }

    companion object {
        private const val TAG = "HotspotManager"
        private const val START_TIMEOUT_MS = 12_000L

        const val REASON_NO_WIFI = -10
        const val REASON_EMPTY_CREDENTIALS = -11
        const val REASON_SECURITY_EXCEPTION = -12
        const val REASON_UNKNOWN = -13
        const val REASON_LOCATION_OFF = -14
        const val REASON_TIMEOUT = -15
        const val REASON_STOPPED_EARLY = -16
    }
}
