package com.abdullah.phoneclone.core.usb

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.abdullah.phoneclone.MainActivity

/**
 * شاشة وسيطة شفافة تلتقط أحداث USB_ACCESSORY_ATTACHED وUSB_DEVICE_ATTACHED من النظام
 * (بنفس أسلوب CableLauncherActivity وAccessorySenderActivity في Smart Switch)
 * لتسريع الربط ومنح إذن USB تلقائياً عند التوصيل.
 */
class UsbAccessoryAttachedActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_OPEN_USB_MODE
            putExtra(EXTRA_USB_SOURCE_ACTION, intent?.action.orEmpty())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(launchIntent)
        finish()
    }

    companion object {
        const val ACTION_OPEN_USB_MODE = "com.abdullah.phoneclone.action.OPEN_USB_MODE"
        const val EXTRA_USB_SOURCE_ACTION = "extra_usb_source_action"
    }
}
