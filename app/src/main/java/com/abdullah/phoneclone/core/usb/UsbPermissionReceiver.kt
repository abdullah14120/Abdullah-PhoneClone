package com.abdullah.phoneclone.core.usb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class UsbPermissionEvent(
    val granted: Boolean,
    val device: UsbDevice? = null,
    val accessory: UsbAccessory? = null
)

object UsbPermissionBus {
    private val _events = MutableSharedFlow<UsbPermissionEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<UsbPermissionEvent> = _events.asSharedFlow()

    fun emit(event: UsbPermissionEvent) {
        _events.tryEmit(event)
    }
}

/**
 * مستقبل صريح (Explicit Receiver) لصلاحيات USB حتى يعمل PendingIntent.FLAG_MUTABLE
 * بأمان تام على Android 14 / 15 / 16 دون أي SecurityException.
 */
class UsbPermissionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
        val accessory = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
        }
        UsbPermissionBus.emit(UsbPermissionEvent(granted, device, accessory))
    }
}
