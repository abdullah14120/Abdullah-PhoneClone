package com.abdullah.phoneclone.core.network

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface HotspotState {
    data object Idle : HotspotState
    data object Starting : HotspotState
    data class Running(val ssid: String, val password: String, val hostIp: String) : HotspotState
    data class Error(val reasonCode: Int, val message: String) : HotspotState
}

class HotspotManager(private val context: Context) {

    private val _state = MutableStateFlow<HotspotState>(HotspotState.Idle)
    val state: StateFlow<HotspotState> = _state.asStateFlow()

    private val incomingHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                HotspotService.MSG_STARTED -> {
                    val ssid = msg.data.getString(HotspotService.KEY_SSID).orEmpty()
                    val password = msg.data.getString(HotspotService.KEY_PASSWORD).orEmpty()
                    val ip = NetworkUtils.getHotspotHostIp()
                    _state.value = HotspotState.Running(ssid, password, ip)
                }
                HotspotService.MSG_STOPPED -> {
                    _state.value = HotspotState.Idle
                }
                HotspotService.MSG_FAILED -> {
                    _state.value = HotspotState.Error(
                        reasonCode = msg.arg1,
                        message = mapReasonToArabicMessage(msg.arg1)
                    )
                }
            }
        }
    }

    private val messenger = Messenger(incomingHandler)

    fun startHotspot() {
        _state.value = HotspotState.Starting
        HotspotService.start(context.applicationContext, messenger)
    }

    fun stopHotspot() {
        HotspotService.stop(context.applicationContext)
        _state.value = HotspotState.Idle
    }

    private fun mapReasonToArabicMessage(code: Int): String = when (code) {
        1 -> "لا يوجد اتصال متاح لفتح نقطة الاتصال"
        2 -> "تعذّر تفعيل نقطة الاتصال؛ أغلق نقطة الاتصال الشخصية (Hotspot) الحالية وجرّب مجدداً"
        3 -> "وضع نقطة الاتصال المحلية غير متوافق حالياً مع حالة الشبكة"
        HotspotService.REASON_SECURITY_EXCEPTION -> "صلاحيات الموقع أو الأجهزة القريبة غير ممنوحة"
        else -> "فشل إنشاء نقطة الاتصال المحلية (رمز الخطأ: $code)"
    }
}