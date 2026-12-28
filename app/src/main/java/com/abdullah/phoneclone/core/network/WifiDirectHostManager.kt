package com.abdullah.phoneclone.core.network

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class WifiDirectGroupResult(
    val ssid: String,
    val password: String,
    val hostIp: String,
    val frequency: Int
)

/**
 * محرك إنشاء مجموعة Wi-Fi Direct Group Owner مُحسّن من Smart Switch (WifiDirectManager):
 * - يراقب WIFI_P2P_STATE_CHANGED_ACTION للتأكد من جاهزية P2P قبل إنشاء المجموعة.
 * - يستخدم صيغة WFA P2P القياسية الدقيقة: DIRECT-XX-PhoneClone_YY.
 * - يعيد المحاولة تلقائياً عند خطأ BUSY (2) ثم يجرب createGroup القياسي قبل التراجع.
 * - يستخرج تردد القناة الفعلي (group.frequency) لتسريع انضمام الهاتف الجديد إلى ثانية واحدة.
 */
class WifiDirectHostManager(context: Context) {

    private val appContext = context.applicationContext
    private val p2pManager = appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger(0)

    private var channel: WifiP2pManager.Channel? = null
    private var timeoutRunnable: Runnable? = null
    private var p2pReceiver: BroadcastReceiver? = null
    @Volatile
    private var isP2pEnabled = false

    fun isSupported(): Boolean {
        return p2pManager != null &&
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
    }

    @SuppressLint("MissingPermission")
    fun startGroup(
        onStarted: (WifiDirectGroupResult) -> Unit,
        onFailed: (reasonCode: Int) -> Unit
    ) {
        val manager = p2pManager
        if (manager == null || !isSupported()) {
            onFailed(-1)
            return
        }

        val gen = generation.incrementAndGet()
        cancelTimeout()
        unregisterP2pReceiver()

        val ch = ensureChannel(manager)
        if (ch == null) {
            onFailed(-2)
            return
        }

        val completed = AtomicBoolean(false)
        val startTriggered = AtomicBoolean(false)

        fun deliverSuccess(result: WifiDirectGroupResult) {
            if (generation.get() == gen && completed.compareAndSet(false, true)) {
                cancelTimeout()
                unregisterP2pReceiver()
                onStarted(result)
            }
        }

        fun deliverFailure(code: Int) {
            if (generation.get() == gen && completed.compareAndSet(false, true)) {
                cancelTimeout()
                unregisterP2pReceiver()
                stopGroupInternal()
                onFailed(code)
            }
        }

        fun triggerCreateSequence() {
            if (generation.get() != gen || completed.get()) return
            if (!startTriggered.compareAndSet(false, true)) return

            try {
                // تنظيف أي مجموعة سابقة عالقة كما يفعل Smart Switch (b() -> P())
                manager.removeGroup(ch, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        if (generation.get() != gen || completed.get()) return
                        mainHandler.postDelayed({
                            createGroupWithRetry(manager, ch, gen, completed, busyAttempt = 0, ::deliverSuccess, ::deliverFailure)
                        }, 400L)
                    }

                    override fun onFailure(reason: Int) {
                        if (generation.get() != gen || completed.get()) return
                        createGroupWithRetry(manager, ch, gen, completed, busyAttempt = 0, ::deliverSuccess, ::deliverFailure)
                    }
                })
            } catch (se: SecurityException) {
                Log.w(TAG, "SecurityException on removeGroup", se)
                deliverFailure(-4)
            } catch (e: Exception) {
                Log.w(TAG, "Exception on removeGroup", e)
                deliverFailure(-5)
            }
        }

        val watchdog = Runnable {
            if (generation.get() == gen && !completed.get()) {
                Log.w(TAG, "Wi-Fi Direct createGroup timed out")
                deliverFailure(-3)
            }
        }
        timeoutRunnable = watchdog
        mainHandler.postDelayed(watchdog, CREATE_GROUP_TIMEOUT_MS)

        // تسجيل مستقبل حالة P2P وتغيير الاتصال قبل البدء (كما في q2.p())
        registerP2pReceiver(
            onP2pStateChanged = { enabled ->
                isP2pEnabled = enabled
                if (enabled && generation.get() == gen && !completed.get()) {
                    triggerCreateSequence()
                }
            },
            onConnectionChanged = {
                if (generation.get() == gen && !completed.get()) {
                    queryVerifiedGroup(manager, ch, gen, ::deliverSuccess) {}
                }
            }
        )

        // إذا لم يصل البث اللاصق لـ STATE_CHANGED خلال 450ms، نبدأ التسلسل مباشرةً
        mainHandler.postDelayed({
            if (generation.get() == gen && !completed.get()) {
                triggerCreateSequence()
            }
        }, 450L)
    }

    @SuppressLint("MissingPermission")
    private fun createGroupWithRetry(
        manager: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        gen: Int,
        completed: AtomicBoolean,
        busyAttempt: Int,
        onStarted: (WifiDirectGroupResult) -> Unit,
        onFailed: (Int) -> Unit
    ) {
        if (generation.get() != gen || completed.get()) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // نفس صيغة Smart Switch الدقيقة: DIRECT-XX-PhoneClone_YY
            val ssid = "DIRECT-${randomAlphaNum(2)}-PhoneClone_${randomAlphaNum(2)}"
            val password = randomAlphaNum(10)

            val config = WifiP2pConfig.Builder()
                .setNetworkName(ssid)
                .setPassphrase(password)
                .enablePersistentMode(false)
                .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
                .build()

            try {
                manager.createGroup(ch, config, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        if (generation.get() != gen || completed.get()) return
                        pollVerifiedGroup(manager, ch, gen, completed, attempt = 0, onStarted) {
                            Log.w(TAG, "Custom config group not confirmed; retrying standard createGroup")
                            createStandardGroup(manager, ch, gen, completed, busyAttempt = 0, onStarted, onFailed)
                        }
                    }

                    override fun onFailure(reason: Int) {
                        if (generation.get() != gen || completed.get()) return
                        Log.w(TAG, "createGroup(config) failed: reason=$reason (busyAttempt=$busyAttempt)")
                        if (reason == WifiP2pManager.BUSY && busyAttempt < 2) {
                            mainHandler.postDelayed({
                                createGroupWithRetry(manager, ch, gen, completed, busyAttempt + 1, onStarted, onFailed)
                            }, 650L)
                        } else {
                            createStandardGroup(manager, ch, gen, completed, busyAttempt = 0, onStarted, onFailed)
                        }
                    }
                })
            } catch (se: SecurityException) {
                Log.w(TAG, "SecurityException createGroup(config)", se)
                onFailed(-4)
            } catch (e: Exception) {
                Log.w(TAG, "Exception createGroup(config)", e)
                createStandardGroup(manager, ch, gen, completed, busyAttempt = 0, onStarted, onFailed)
            }
        } else {
            createStandardGroup(manager, ch, gen, completed, busyAttempt = 0, onStarted, onFailed)
        }
    }

    @SuppressLint("MissingPermission")
    private fun createStandardGroup(
        manager: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        gen: Int,
        completed: AtomicBoolean,
        busyAttempt: Int,
        onStarted: (WifiDirectGroupResult) -> Unit,
        onFailed: (Int) -> Unit
    ) {
        if (generation.get() != gen || completed.get()) return
        try {
            manager.createGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (generation.get() != gen || completed.get()) return
                    pollVerifiedGroup(manager, ch, gen, completed, attempt = 0, onStarted) {
                        onFailed(-6)
                    }
                }

                override fun onFailure(reason: Int) {
                    if (generation.get() != gen || completed.get()) return
                    Log.w(TAG, "createGroup(standard) failed: reason=$reason (busyAttempt=$busyAttempt)")
                    if (reason == WifiP2pManager.BUSY && busyAttempt < 2) {
                        mainHandler.postDelayed({
                            createStandardGroup(manager, ch, gen, completed, busyAttempt + 1, onStarted, onFailed)
                        }, 650L)
                    } else {
                        onFailed(reason)
                    }
                }
            })
        } catch (se: SecurityException) {
            Log.w(TAG, "SecurityException createGroup(standard)", se)
            onFailed(-4)
        } catch (e: Exception) {
            Log.w(TAG, "Exception createGroup(standard)", e)
            onFailed(-5)
        }
    }

    @SuppressLint("MissingPermission")
    private fun pollVerifiedGroup(
        manager: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        gen: Int,
        completed: AtomicBoolean,
        attempt: Int,
        onStarted: (WifiDirectGroupResult) -> Unit,
        onNotFormed: () -> Unit
    ) {
        if (generation.get() != gen || completed.get()) return
        mainHandler.postDelayed({
            if (generation.get() != gen || completed.get()) return@postDelayed
            queryVerifiedGroup(
                manager = manager,
                ch = ch,
                gen = gen,
                onReady = onStarted,
                onNotReady = {
                    if (attempt < 7 && !completed.get()) {
                        pollVerifiedGroup(manager, ch, gen, completed, attempt + 1, onStarted, onNotFormed)
                    } else if (!completed.get()) {
                        onNotFormed()
                    }
                }
            )
        }, if (attempt == 0) 350L else 450L)
    }

    @SuppressLint("MissingPermission")
    private fun queryVerifiedGroup(
        manager: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        gen: Int,
        onReady: (WifiDirectGroupResult) -> Unit,
        onNotReady: () -> Unit
    ) {
        try {
            manager.requestGroupInfo(ch) { group ->
                if (generation.get() != gen) return@requestGroupInfo
                val rawSsid = group?.networkName.orEmpty()
                val ssid = NetworkUtils.normalizeP2pSsid(rawSsid)
                val pass = group?.passphrase?.trim().orEmpty()
                val freq = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    group?.frequency ?: -1
                } else {
                    -1
                }

                if (group != null && group.isGroupOwner && ssid.isNotBlank() && pass.isNotBlank()) {
                    manager.requestConnectionInfo(ch) { info ->
                        if (generation.get() != gen) return@requestConnectionInfo
                        val goIp = info?.groupOwnerAddress?.hostAddress
                            ?.takeIf { it.isNotBlank() && it != "0.0.0.0" }
                            ?: NetworkUtils.getP2pHostIp()
                        Log.i(TAG, "Verified Wi-Fi Direct Group READY: ssid=$ssid ip=$goIp freq=$freq")
                        onReady(WifiDirectGroupResult(ssid, pass, goIp, freq))
                    }
                } else {
                    onNotReady()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "requestGroupInfo failed", e)
            onNotReady()
        }
    }

    @SuppressLint("MissingPermission")
    fun stopGroup() {
        generation.incrementAndGet()
        cancelTimeout()
        unregisterP2pReceiver()
        stopGroupInternal()
    }

    @SuppressLint("MissingPermission")
    private fun stopGroupInternal() {
        val manager = p2pManager ?: return
        val ch = channel ?: return
        channel = null

        runCatching { manager.removeGroup(ch, null) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            runCatching { ch.close() }
        }
    }

    private fun ensureChannel(manager: WifiP2pManager): WifiP2pManager.Channel? {
        channel?.let { return it }
        return try {
            manager.initialize(appContext, Looper.getMainLooper()) {
                Log.w(TAG, "Wi-Fi Direct channel disconnected")
                channel = null
            }.also { channel = it }
        } catch (e: Exception) {
            Log.e(TAG, "Failed initializing WifiP2pManager channel", e)
            null
        }
    }

    private fun registerP2pReceiver(
        onP2pStateChanged: (Boolean) -> Unit,
        onConnectionChanged: () -> Unit
    ) {
        unregisterP2pReceiver()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                        val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                        onP2pStateChanged(state == WifiP2pManager.WIFI_P2P_STATE_ENABLED)
                    }
                    WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                        onConnectionChanged()
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
        runCatching {
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            p2pReceiver = receiver
        }
    }

    private fun unregisterP2pReceiver() {
        p2pReceiver?.let { r -> runCatching { appContext.unregisterReceiver(r) } }
        p2pReceiver = null
    }

    private fun cancelTimeout() {
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        timeoutRunnable = null
    }

    private fun randomAlphaNum(len: Int): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val rnd = SecureRandom()
        return buildString(len) {
            repeat(len) { append(chars[rnd.nextInt(chars.length)]) }
        }
    }

    companion object {
        private const val TAG = "WifiDirectHostManager"
        private const val CREATE_GROUP_TIMEOUT_MS = 9000L
    }
}
