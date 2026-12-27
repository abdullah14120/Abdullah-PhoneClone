package com.abdullah.phoneclone.core.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.abdullah.phoneclone.core.qr.QrPayload
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

data class NearbyBlePeer(
    val address: String,
    val deviceName: String,
    val rssi: Int,
    val bluetoothDevice: BluetoothDevice,
    val lastSeenElapsedMs: Long
)

/**
 * محرك الاكتشاف والربط القريب عبر BLE (مستوحى من QuickSetupService في Smart Switch):
 * - المرسِل (الهاتف القديم): يعلن عن نفسه عبر BLE ويفتح خادم GATT خفيفاً يقدّم بيانات الاتصال (QrPayload).
 * - المستقبِل (الهاتف الجديد): يلتقط الأجهزة القريبة تلقائياً بدون كاميرا وبدون GPS على أندرويد 12+،
 *   وبنقرة واحدة يسحب بيانات الشبكة عبر GATT ويتصل فوراً.
 */
class BleQuickSetupManager(context: Context) {

    private val appContext = context.applicationContext
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isAdvertising = MutableStateFlow(false)
    val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

    private val _nearbyPeers = MutableStateFlow<List<NearbyBlePeer>>(emptyList())
    val nearbyPeers: StateFlow<List<NearbyBlePeer>> = _nearbyPeers.asStateFlow()

    private val discoveredMap = ConcurrentHashMap<String, NearbyBlePeer>()
    private var pruneJob: Job? = null

    // Sender resources
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var gattServer: BluetoothGattServer? = null
    @Volatile
    private var servedPayloadBytes: ByteArray = ByteArray(0)

    // Receiver resources
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null

    // ==================== Sender: BLE Advertise + GATT Server ====================

    @SuppressLint("MissingPermission")
    fun startSenderBeacon(payload: QrPayload) {
        stopSenderBeacon()
        val bt = adapter
        if (bt == null || !bt.isEnabled || !hasAdvertisePermissions()) {
            Log.i(TAG, "BLE sender skipped (adapter off or missing permission)")
            return
        }

        servedPayloadBytes = payload.encode().toByteArray(Charsets.UTF_8)

        // 1. فتح خادم GATT لتقديم QrPayload عند نقر المستقبِل
        val server = try {
            bluetoothManager?.openGattServer(appContext, object : BluetoothGattServerCallback() {
                override fun onCharacteristicReadRequest(
                    device: BluetoothDevice,
                    requestId: Int,
                    offset: Int,
                    characteristic: BluetoothGattCharacteristic
                ) {
                    if (characteristic.uuid == CHAR_PAYLOAD_UUID) {
                        val data = servedPayloadBytes
                        val slice = if (offset >= data.size) {
                            ByteArray(0)
                        } else {
                            data.copyOfRange(offset, data.size)
                        }
                        runCatching {
                            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
                        }
                    } else {
                        runCatching {
                            gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, 0, null)
                        }
                    }
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Failed opening GATT server", e)
            null
        } ?: return

        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val characteristic = BluetoothGattCharacteristic(
            CHAR_PAYLOAD_UUID,
            BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        service.addCharacteristic(characteristic)
        runCatching { server.addService(service) }
        gattServer = server

        // 2. بدء بث إعلان BLE قصير (16-bit Service Data + اسم الجهاز في ScanResponse)
        val adv = bt.bluetoothLeAdvertiser ?: run {
            stopSenderBeacon()
            return
        }
        advertiser = adv

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(true)
            .setTimeout(0)
            .build()

        val advData = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .build()

        val shortNameBytes = truncateUtf8(payload.deviceName, 20)
        val scanResponse = AdvertiseData.Builder()
            .addServiceData(ParcelUuid(NAME_DATA_UUID), shortNameBytes)
            .build()

        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                Log.i(TAG, "BLE QuickSetup advertising started")
                _isAdvertising.value = true
            }

            override fun onStartFailure(errorCode: Int) {
                Log.w(TAG, "BLE advertising failed: errorCode=$errorCode")
                _isAdvertising.value = false
            }
        }
        advertiseCallback = cb

        runCatching {
            adv.startAdvertising(settings, advData, scanResponse, cb)
        }.onFailure {
            Log.w(TAG, "startAdvertising exception", it)
            stopSenderBeacon()
        }
    }

    @SuppressLint("MissingPermission")
    fun stopSenderBeacon() {
        advertiseCallback?.let { cb ->
            runCatching { advertiser?.stopAdvertising(cb) }
        }
        advertiseCallback = null
        advertiser = null

        runCatching { gattServer?.clearServices() }
        runCatching { gattServer?.close() }
        gattServer = null
        servedPayloadBytes = ByteArray(0)
        _isAdvertising.value = false
    }

    // ==================== Receiver: BLE Scanner + GATT Fetch ====================

    @SuppressLint("MissingPermission")
    fun startReceiverScan() {
        stopReceiverScan()
        val bt = adapter
        if (bt == null || !bt.isEnabled || !hasScanPermissions()) {
            Log.i(TAG, "BLE scan skipped (adapter off or missing permission)")
            return
        }

        val leScanner = bt.bluetoothLeScanner ?: return
        scanner = leScanner
        discoveredMap.clear()
        _nearbyPeers.value = emptyList()

        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handleScanResult(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach(::handleScanResult)
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "BLE scan failed: $errorCode")
            }
        }
        scanCallback = cb

        runCatching {
            leScanner.startScan(listOf(filter), settings, cb)
            Log.i(TAG, "BLE QuickSetup scanning started")
        }.onFailure {
            Log.w(TAG, "startScan exception", it)
            stopReceiverScan()
            return
        }

        pruneJob = scope.launch {
            while (true) {
                delay(3000L)
                val cutoff = SystemClock.elapsedRealtime() - PEER_STALE_MS
                val removed = discoveredMap.entries.removeIf { it.value.lastSeenElapsedMs < cutoff }
                if (removed) publishSortedPeers()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleScanResult(result: ScanResult) {
        val device = result.device ?: return
        val address = device.address ?: return
        val nameBytes = result.scanRecord?.getServiceData(ParcelUuid(NAME_DATA_UUID))
        val advertisedName = nameBytes?.toString(Charsets.UTF_8)?.trim().orEmpty()
        val displayName = advertisedName.ifBlank {
            runCatching { device.name }.getOrNull().orEmpty().ifBlank { "Android" }
        }

        discoveredMap[address] = NearbyBlePeer(
            address = address,
            deviceName = displayName,
            rssi = result.rssi,
            bluetoothDevice = device,
            lastSeenElapsedMs = SystemClock.elapsedRealtime()
        )
        publishSortedPeers()
    }

    private fun publishSortedPeers() {
        _nearbyPeers.value = discoveredMap.values.sortedByDescending { it.rssi }
    }

    @SuppressLint("MissingPermission")
    fun stopReceiverScan() {
        pruneJob?.cancel()
        pruneJob = null
        scanCallback?.let { cb ->
            runCatching { scanner?.stopScan(cb) }
        }
        scanCallback = null
        scanner = null
        discoveredMap.clear()
        _nearbyPeers.value = emptyList()
    }

    /**
     * يتصل بهاتف المرسِل القريب عبر BLE GATT ويسحب بيانات الاتصال (QrPayload) خلال ثانية واحدة.
     */
    @SuppressLint("MissingPermission")
    suspend fun fetchPayloadFromPeer(peer: NearbyBlePeer): QrPayload? {
        if (!hasConnectPermission()) return null

        return withTimeoutOrNull(GATT_FETCH_TIMEOUT_MS) {
            suspendCancellableCoroutine<QrPayload?> { cont ->
                var gattRef: BluetoothGatt? = null

                fun finishWith(payload: QrPayload?) {
                    runCatching { gattRef?.disconnect() }
                    runCatching { gattRef?.close() }
                    gattRef = null
                    if (cont.isActive) cont.resume(payload)
                }

                val callback = object : BluetoothGattCallback() {
                    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            finishWith(null)
                            return
                        }
                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                            // طلب MTU كبير لقراءة الحمولة الكاملة في حزمة واحدة سريعة
                            if (!gatt.requestMtu(512)) {
                                gatt.discoverServices()
                            }
                        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                            finishWith(null)
                        }
                    }

                    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                        gatt.discoverServices()
                    }

                    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            finishWith(null)
                            return
                        }
                        val ch = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHAR_PAYLOAD_UUID)
                        if (ch == null || !gatt.readCharacteristic(ch)) {
                            finishWith(null)
                        }
                    }

                    // Android 13+ (API 33+)
                    override fun onCharacteristicRead(
                        gatt: BluetoothGatt,
                        characteristic: BluetoothGattCharacteristic,
                        value: ByteArray,
                        status: Int
                    ) {
                        handlePayloadBytes(value, status, ::finishWith)
                    }

                    // Android 8–12 (API 26–32)
                    @Deprecated("Deprecated in API 33")
                    override fun onCharacteristicRead(
                        gatt: BluetoothGatt,
                        characteristic: BluetoothGattCharacteristic,
                        status: Int
                    ) {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                            @Suppress("DEPRECATION")
                            val bytes = characteristic.value ?: ByteArray(0)
                            handlePayloadBytes(bytes, status, ::finishWith)
                        }
                    }
                }

                gattRef = try {
                    peer.bluetoothDevice.connectGatt(
                        appContext,
                        false,
                        callback,
                        BluetoothDevice.TRANSPORT_LE
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "connectGatt failed", e)
                    null
                }

                if (gattRef == null && cont.isActive) {
                    cont.resume(null)
                }

                cont.invokeOnCancellation {
                    runCatching { gattRef?.disconnect() }
                    runCatching { gattRef?.close() }
                }
            }
        }
    }

    private fun handlePayloadBytes(
        bytes: ByteArray,
        status: Int,
        finish: (QrPayload?) -> Unit
    ) {
        if (status != BluetoothGatt.GATT_SUCCESS || bytes.isEmpty()) {
            finish(null)
            return
        }
        val raw = bytes.toString(Charsets.UTF_8)
        finish(QrPayload.decode(raw))
    }

    fun stopAll() {
        stopSenderBeacon()
        stopReceiverScan()
    }

    private fun hasAdvertisePermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isGranted(Manifest.permission.BLUETOOTH_ADVERTISE) &&
                isGranted(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            true
        }
    }

    private fun hasScanPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isGranted(Manifest.permission.BLUETOOTH_SCAN) &&
                isGranted(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            isGranted(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    private fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isGranted(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            true
        }
    }

    private fun truncateUtf8(text: String, maxBytes: Int): ByteArray {
        val sb = StringBuilder()
        var used = 0
        for (ch in text) {
            val bytesLen = ch.toString().toByteArray(Charsets.UTF_8).size
            if (used + bytesLen > maxBytes) break
            sb.append(ch)
            used += bytesLen
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun isGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val TAG = "BleQuickSetupManager"
        private const val PEER_STALE_MS = 12_000L
        private const val GATT_FETCH_TIMEOUT_MS = 8_000L

        val SERVICE_UUID: UUID = UUID.fromString("7a4c0001-9f3e-4b2a-8d1c-6e5f0a1b2c3d")
        val CHAR_PAYLOAD_UUID: UUID = UUID.fromString("7a4c0002-9f3e-4b2a-8d1c-6e5f0a1b2c3d")
        // 16-bit UUID (0xFC10) لتوفير المساحة داخل حزمة ScanResponse (حد 31 بايت)
        val NAME_DATA_UUID: UUID = UUID.fromString("0000fc10-0000-1000-8000-00805f9b34fb")
    }
}
