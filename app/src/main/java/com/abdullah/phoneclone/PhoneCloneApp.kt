package com.abdullah.phoneclone

import android.app.Application

class PhoneCloneApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // ضمان استخدام IPv4 في جميع اتصالات السوكت ونقطة الاتصال المحلية
        System.setProperty("java.net.preferIPv4Stack", "true")
    }
}
