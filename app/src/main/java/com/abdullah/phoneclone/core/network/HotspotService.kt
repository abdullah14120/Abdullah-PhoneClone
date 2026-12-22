package com.abdullah.phoneclone.core.network

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.util.Log

class HotspotService : Service() {

    private var wifiManager: WifiManager? = null
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var clientMessenger: Messenger? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val op = intent?.getIntExtra(EXTRA_OPERATION, -1) ?: -1
        when (op) {
            OP_START -> {
                clientMessenger = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent?.getParcelableExtra(EXTRA_MESSENGER, Messenger::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent?.getParcelableExtra(EXTRA_MESSENGER)
                }
                startHotspot()
            }
            OP_STOP -> stopHotspotAndKillProcess()
            else -> stopHotspotAndKillProcess()
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startHotspot() {
        val manager = wifiManager
        if (manager == null) {
            sendFailed(REASON_NO_WIFI_MANAGER)
            stopHotspotAndKillProcess()
            return
        }

        // إذا كان هناك حجز قديم نغلقه أولاً وننتظر 1.5 ثانية لتفادي تعليق شريحة الواي فاي
        if (reservation != null) {
            try {
                reservation?.close()
            } catch (e: Exception) {
                Log.w(TAG, "Error closing previous reservation", e)
            }
            reservation = null
            mainHandler.postDelayed({ requestLocalOnlyHotspot(manager) }, 1500L)
        } else {
            requestLocalOnlyHotspot(manager)
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestLocalOnlyHotspot(manager: WifiManager) {
        try {
            manager.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                    super.onStarted(res)
                    reservation = res
                    val (ssid, password) = extractCredentials(res)
                    if (ssid.isNotEmpty() && password.isNotEmpty()) {
                        Log.i(TAG, "Hotspot started: $ssid")
                        sendStarted(ssid, password)
                    } else {
                        sendFailed(REASON_EMPTY_CREDENTIALS)
                        stopHotspotAndKillProcess()
                    }
                }

                override fun onStopped() {
                    super.onStopped()
                    Log.i(TAG, "Hotspot stopped by system")
                    reservation = null
                    sendStopped()
                    terminateProcess()
                }

                override fun onFailed(reason: Int) {
                    super.onFailed(reason)
                    Log.e(TAG, "Hotspot failed with reason: $reason")
                    reservation = null
                    sendFailed(reason)
                    terminateProcess()
                }
            }, mainHandler)
        } catch (se: SecurityException) {
            Log.e(TAG, "Missing permission for LocalOnlyHotspot", se)
            sendFailed(REASON_SECURITY_EXCEPTION)
            terminateProcess()
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error starting hotspot", e)
            sendFailed(REASON_UNKNOWN)
            terminateProcess()
        }
    }

    private fun extractCredentials(res: WifiManager.LocalOnlyHotspotReservation): Pair<String, String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val config = res.softApConfiguration
            val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                config.wifiSsid?.bytes?.toString(Charsets.UTF_8)?.trim('"').orEmpty()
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

    private fun stopHotspotAndKillProcess() {
        try {
            reservation?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to close reservation", e)
        } finally {
            reservation = null
        }
        sendStopped()
        terminateProcess()
    }

    private fun terminateProcess() {
        stopSelf()
        // مهلة قصيرة جداً لضمان وصول رسالة Messenger للعملية الرئيسية قبل إنهاء :lohs
        mainHandler.postDelayed({
            Process.killProcess(Process.myPid())
        }, 250L)
    }

    private fun sendStarted(ssid: String, password: String) {
        val msg = Message.obtain(null, MSG_STARTED).apply {
            data = Bundle().apply {
                putString(KEY_SSID, ssid)
                putString(KEY_PASSWORD, password)
            }
        }
        sendMessageSafe(msg)
    }

    private fun sendStopped() {
        sendMessageSafe(Message.obtain(null, MSG_STOPPED))
    }

    private fun sendFailed(reason: Int) {
        val msg = Message.obtain(null, MSG_FAILED).apply {
            arg1 = reason
        }
        sendMessageSafe(msg)
    }

    private fun sendMessageSafe(message: Message) {
        try {
            clientMessenger?.send(message)
        } catch (e: Exception) {
            Log.w(TAG, "Could not send message to client", e)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        try {
            reservation?.close()
        } catch (_: Exception) {
        }
        reservation = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "HotspotService"

        const val EXTRA_OPERATION = "extra_operation"
        const val EXTRA_MESSENGER = "extra_messenger"

        const val OP_START = 0
        const val OP_STOP = 1

        const val MSG_STARTED = 100
        const val MSG_STOPPED = 101
        const val MSG_FAILED = 102

        const val KEY_SSID = "key_ssid"
        const val KEY_PASSWORD = "key_password"

        const val REASON_NO_WIFI_MANAGER = -10
        const val REASON_EMPTY_CREDENTIALS = -11
        const val REASON_SECURITY_EXCEPTION = -12
        const val REASON_UNKNOWN = -13

        fun start(context: Context, messenger: Messenger) {
            val intent = Intent(context, HotspotService::class.java).apply {
                putExtra(EXTRA_OPERATION, OP_START)
                putExtra(EXTRA_MESSENGER, messenger)
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, HotspotService::class.java).apply {
                putExtra(EXTRA_OPERATION, OP_STOP)
            }
            context.startService(intent)
        }
    }
}