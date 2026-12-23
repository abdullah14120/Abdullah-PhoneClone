package com.abdullah.phoneclone.core.usb

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.abdullah.phoneclone.MainActivity

/**
 * شاشة وسيطة خفيفة تلتقط حدث USB_ACCESSORY_ATTACHED من النظام
 * وتفتح التطبيق مباشرة في وضع الربط السلكي عبر USB-C.
 */
class UsbAccessoryAttachedActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_OPEN_USB_MODE
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(launchIntent)
        finish()
    }

    companion object {
        const val ACTION_OPEN_USB_MODE = "com.abdullah.phoneclone.action.OPEN_USB_MODE"
    }
}
