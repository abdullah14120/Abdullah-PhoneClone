package com.abdullah.phoneclone.core.network

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * أُبقي هذا الكلاس فارغاً حفاظاً على التوافق مع AndroidManifest.xml
 * بعد نقل إدارة LocalOnlyHotspot مباشرة إلى HotspotManager لتفادي تعارض قتل العملية (:lohs).
 */
class HotspotService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
