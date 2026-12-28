package com.abdullah.phoneclone.core.storage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

object ExternalStorageBus {
    private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val changes: SharedFlow<String> = _changes.asSharedFlow()

    fun notifyChanged(action: String) {
        _changes.tryEmit(action)
    }
}

/**
 * مستقبل أحداث تركيب وإزالة الذاكرة الخارجية (SD Card / USB OTG)
 * مستوحى من ExternalStorageBroadcastReceiver في Smart Switch.
 */
class ExternalStorageReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        ExternalStorageBus.notifyChanged(action)
    }
}
