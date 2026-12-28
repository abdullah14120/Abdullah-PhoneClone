package com.abdullah.phoneclone.core.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface UsbLinkState {
    data object WaitingForCable : UsbLinkState
    data object RequestingPermission : UsbLinkState
    data object NegotiatingAoa : UsbLinkState
    data class Connected(val transport: UsbTransport) : UsbLinkState
    data class Error(val message: String) : UsbLinkState
}

/**
 * يدير اكتشاف كابل USB-C والمصافحة القياسية لـ Android Open Accessory (AOA)
 * مع فلترة ذكية لهواتف أندرويد (مقتبسة من قائمة VID في Smart Switch) لتجنب
 * التداخل مع الفلاشات والمحولات الصوتية، وحماية كاملة ضد استثناءات UsbManager.
 */
class UsbAoaManager(private val context: Context) {

    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as? UsbManager

    private val _state = MutableStateFlow<UsbLinkState>(UsbLinkState.WaitingForCable)
    val state: StateFlow<UsbLinkState> = _state.asStateFlow()

    private var scope: CoroutineScope? = null
    private var permissionCollectorJob: Job? = null
    private var pollingJob: Job? = null
    private var activeTransport: UsbTransport? = null
    private var isReceiverRegistered = false
    private var requestedDeviceKey: String? = null
    private var requestedAtElapsedMs: Long = 0L

    private val usbSystemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_ACCESSORY_ATTACHED -> {
                    Log.i(TAG, "USB attached broadcast: ${intent.action}")
                    resetPermissionRequestState()
                    scope?.launch { scanAndConnect() }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED,
                UsbManager.ACTION_USB_ACCESSORY_DETACHED -> {
                    Log.i(TAG, "USB detached broadcast: ${intent.action}")
                    closeActiveTransport()
                    resetPermissionRequestState()
                    _state.value = UsbLinkState.WaitingForCable
                }
            }
        }
    }

    fun startMonitoring() {
        stopMonitoring()
        if (usbManager == null) {
            _state.value = UsbLinkState.Error("منفذ USB غير متاح على هذا الجهاز")
            return
        }

        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope
        _state.value = UsbLinkState.WaitingForCable

        registerSystemReceiver()

        permissionCollectorJob = newScope.launch {
            UsbPermissionBus.events.collect { event ->
                resetPermissionRequestState()
                if (!event.granted) {
                    _state.value = UsbLinkState.Error("تم رفض إذن USB — أعد المحاولة ووافق على الإذن")
                    return@collect
                }
                event.accessory?.let { openAccessoryTransport(it) }
                event.device?.let { handleAuthorizedHostDevice(it) }
            }
        }

        pollingJob = newScope.launch {
            while (true) {
                if (activeTransport?.isOpen != true) {
                    scanAndConnect()
                }
                delay(1200L)
            }
        }
    }

    fun stopMonitoring() {
        pollingJob?.cancel()
        pollingJob = null
        permissionCollectorJob?.cancel()
        permissionCollectorJob = null
        unregisterSystemReceiver()
        closeActiveTransport()
        scope?.cancel()
        scope = null
        resetPermissionRequestState()
        _state.value = UsbLinkState.WaitingForCable
    }

    private fun scanAndConnect() {
        val manager = usbManager ?: return
        if (activeTransport?.isOpen == true) return

        // 1. فحص وضع الملحق (Accessory) بأمان كما في AccessoryDeviceService
        val accessory = runCatching { manager.accessoryList?.firstOrNull() }.getOrNull()
        if (accessory != null) {
            if (runCatching { manager.hasPermission(accessory) }.getOrDefault(false)) {
                openAccessoryTransport(accessory)
            } else {
                val key = "acc:${accessory.manufacturer}:${accessory.model}"
                if (canRequestPermissionFor(key)) {
                    markPermissionRequested(key)
                    _state.value = UsbLinkState.RequestingPermission
                    runCatching {
                        manager.requestPermission(accessory, createExplicitPermissionIntent(1001))
                    }
                }
            }
            return
        }

        // 2. فحص وضع المضيف (Host) واختيار أفضل هاتف أندرويد متصل (استبعاد الفلاشات/الماوس/الصوتيات)
        val devices = runCatching { manager.deviceList?.values.orEmpty() }.getOrDefault(emptyList())
        val targetDevice = selectBestAndroidSmartphone(devices)
        if (targetDevice == null) {
            if (_state.value !is UsbLinkState.NegotiatingAoa) {
                _state.value = UsbLinkState.WaitingForCable
            }
            return
        }

        if (runCatching { manager.hasPermission(targetDevice) }.getOrDefault(false)) {
            handleAuthorizedHostDevice(targetDevice)
        } else {
            val key = "dev:${targetDevice.deviceName}:${targetDevice.vendorId}:${targetDevice.productId}"
            if (canRequestPermissionFor(key)) {
                markPermissionRequested(key)
                _state.value = UsbLinkState.RequestingPermission
                runCatching {
                    manager.requestPermission(targetDevice, createExplicitPermissionIntent(1002))
                }
            }
        }
    }

    /**
     * يختار الجهاز الأنسب للربط عبر AOA حسب الأولوية:
     * 1) هاتف تحوّل بالفعل إلى وضع Google AOA (0x18D1:0x2D00..0x2D05).
     * 2) هاتف أندرويد معروف (VID ضمن قائمة الشركات المعتمدة) مع استبعاد أجهزة Apple وMass Storage/Audio/HID/Hub.
     * 3) أي جهاز آخر يمتلك واجهة PTP/MTP أو Vendor-Specific (للمصنّعين غير المدرجين).
     */
    private fun selectBestAndroidSmartphone(devices: Collection<UsbDevice>): UsbDevice? {
        if (devices.isEmpty()) return null

        // أولوية 1: جهاز جاهز في وضع AOA
        devices.firstOrNull { isAoaDevice(it) }?.let { return it }

        // استبعاد الأجهزة الطرفية غير الهواتف (فلاشات، سماعات، لوحات مفاتيح، موزعات USB، وآيفون)
        val phoneCandidates = devices.filter { dev ->
            dev.vendorId != APPLE_VID && !isNonPhonePeripheral(dev)
        }
        if (phoneCandidates.isEmpty()) return null

        // أولوية 2: هاتف من مصنّع أندرويد معروف
        phoneCandidates.firstOrNull { it.vendorId in KNOWN_ANDROID_VIDS }?.let { return it }

        // أولوية 3: أي جهاز بواجهة Vendor-Specific أو Still Image (MTP/PTP)
        return phoneCandidates.firstOrNull { hasPhoneLikeInterface(it) }
    }

    private fun isNonPhonePeripheral(device: UsbDevice): Boolean {
        if (device.deviceClass == UsbConstants.USB_CLASS_HUB ||
            device.deviceClass == UsbConstants.USB_CLASS_MASS_STORAGE ||
            device.deviceClass == UsbConstants.USB_CLASS_HID ||
            device.deviceClass == UsbConstants.USB_CLASS_AUDIO ||
            device.deviceClass == UsbConstants.USB_CLASS_PRINTER
        ) {
            return true
        }
        if (device.interfaceCount == 0) return false
        var allPeripheral = true
        for (i in 0 until device.interfaceCount) {
            val cls = device.getInterface(i).interfaceClass
            val isPeripheralClass = cls == UsbConstants.USB_CLASS_HUB ||
                cls == UsbConstants.USB_CLASS_MASS_STORAGE ||
                cls == UsbConstants.USB_CLASS_HID ||
                cls == UsbConstants.USB_CLASS_AUDIO ||
                cls == UsbConstants.USB_CLASS_PRINTER
            if (!isPeripheralClass) {
                allPeripheral = false
                break
            }
        }
        return allPeripheral
    }

    private fun hasPhoneLikeInterface(device: UsbDevice): Boolean {
        for (i in 0 until device.interfaceCount) {
            val cls = device.getInterface(i).interfaceClass
            if (cls == UsbConstants.USB_CLASS_VENDOR_SPEC || cls == UsbConstants.USB_CLASS_STILL_IMAGE) {
                return true
            }
        }
        return false
    }

    private fun handleAuthorizedHostDevice(device: UsbDevice) {
        if (activeTransport?.isOpen == true) return

        if (isAoaDevice(device)) {
            openHostTransport(device)
        } else {
            _state.value = UsbLinkState.NegotiatingAoa
            val switched = switchDeviceToAoaMode(device)
            if (switched) {
                Log.i(TAG, "AOA start command sent; waiting for peer re-enumeration...")
                resetPermissionRequestState()
            } else {
                _state.value = UsbLinkState.Error("افتح شاشة الهاتف الآخر وتأكد من أن الكابل يدعم البيانات")
            }
        }
    }

    private fun switchDeviceToAoaMode(device: UsbDevice): Boolean {
        val manager = usbManager ?: return false
        val conn = runCatching { manager.openDevice(device) }.getOrNull() ?: return false
        return try {
            val protoBuf = ByteArray(2)
            val protoRes = conn.controlTransfer(
                UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_VENDOR,
                UsbProtocolConstants.AOA_REQ_GET_PROTOCOL,
                0,
                0,
                protoBuf,
                protoBuf.size,
                2000
            )
            val protocolVersion = if (protoRes >= 2) {
                (protoBuf[0].toInt() and 0xFF) or ((protoBuf[1].toInt() and 0xFF) shl 8)
            } else {
                0
            }
            Log.i(TAG, "AOA protocol version on peer (${device.vendorId}:${device.productId}): $protocolVersion")
            if (protocolVersion < 1) return false

            val strings = listOf(
                UsbProtocolConstants.AOA_MANUFACTURER,
                UsbProtocolConstants.AOA_MODEL,
                UsbProtocolConstants.AOA_DESCRIPTION,
                UsbProtocolConstants.AOA_VERSION,
                UsbProtocolConstants.AOA_URI,
                UsbProtocolConstants.AOA_SERIAL
            )
            strings.forEachIndexed { index, value ->
                val bytes = (value + "\u0000").toByteArray(Charsets.UTF_8)
                val res = conn.controlTransfer(
                    UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_VENDOR,
                    UsbProtocolConstants.AOA_REQ_SEND_STRING,
                    0,
                    index,
                    bytes,
                    bytes.size,
                    2000
                )
                if (res < 0) {
                    Log.e(TAG, "AOA_SEND_STRING failed at index=$index res=$res")
                    return false
                }
            }

            val startRes = conn.controlTransfer(
                UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_VENDOR,
                UsbProtocolConstants.AOA_REQ_START,
                0,
                0,
                null,
                0,
                2000
            )
            Log.i(TAG, "AOA_START result: $startRes")
            startRes >= 0
        } catch (e: Exception) {
            Log.e(TAG, "Exception switching device to AOA", e)
            false
        } finally {
            runCatching { conn.close() }
        }
    }

    private fun openHostTransport(device: UsbDevice) {
        val manager = usbManager ?: return
        val (iface, epIn, epOut) = findBulkEndpoints(device) ?: run {
            _state.value = UsbLinkState.Error("تعذّر العثور على قنوات USB Bulk")
            return
        }

        val conn: UsbDeviceConnection = runCatching { manager.openDevice(device) }.getOrNull() ?: run {
            _state.value = UsbLinkState.Error("تعذّر فتح اتصال USB Host")
            return
        }

        if (!conn.claimInterface(iface, true)) {
            runCatching { conn.close() }
            _state.value = UsbLinkState.Error("منفذ USB قيد الاستخدام — أعد توصيل الكابل")
            return
        }

        val transport = UsbHostTransport(conn, iface, epIn, epOut)
        activeTransport = transport
        Log.i(TAG, "USB Host transport READY!")
        _state.value = UsbLinkState.Connected(transport)
    }

    private fun openAccessoryTransport(accessory: UsbAccessory) {
        val manager = usbManager ?: return
        if (activeTransport?.isOpen == true) return
        val pfd = runCatching { manager.openAccessory(accessory) }.getOrNull()
        if (pfd == null) {
            _state.value = UsbLinkState.Error("تعذّر فتح قناة USB Accessory")
            return
        }
        val transport = UsbAccessoryTransport(pfd)
        activeTransport = transport
        Log.i(TAG, "USB Accessory transport READY!")
        _state.value = UsbLinkState.Connected(transport)
    }

    private fun findBulkEndpoints(device: UsbDevice): Triple<UsbInterface, UsbEndpoint, UsbEndpoint>? {
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            var epIn: UsbEndpoint? = null
            var epOut: UsbEndpoint? = null
            for (e in 0 until iface.endpointCount) {
                val ep = iface.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep
                    else if (ep.direction == UsbConstants.USB_DIR_OUT) epOut = ep
                }
            }
            if (epIn != null && epOut != null) {
                return Triple(iface, epIn, epOut)
            }
        }
        return null
    }

    private fun isAoaDevice(device: UsbDevice): Boolean {
        return device.vendorId == UsbProtocolConstants.GOOGLE_VID &&
            device.productId in UsbProtocolConstants.AOA_PIDS
    }

    private fun canRequestPermissionFor(key: String): Boolean {
        if (requestedDeviceKey != key) return true
        return SystemClock.elapsedRealtime() - requestedAtElapsedMs >= PERMISSION_RETRY_COOLDOWN_MS
    }

    private fun markPermissionRequested(key: String) {
        requestedDeviceKey = key
        requestedAtElapsedMs = SystemClock.elapsedRealtime()
    }

    private fun resetPermissionRequestState() {
        requestedDeviceKey = null
        requestedAtElapsedMs = 0L
    }

    private fun createExplicitPermissionIntent(requestCode: Int): PendingIntent {
        val intent = Intent(appContext, UsbPermissionReceiver::class.java)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(appContext, requestCode, intent, flags)
    }

    private fun registerSystemReceiver() {
        if (isReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(UsbManager.ACTION_USB_ACCESSORY_ATTACHED)
            addAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
        }
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                usbSystemReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            isReceiverRegistered = true
        }
    }

    private fun unregisterSystemReceiver() {
        if (!isReceiverRegistered) return
        runCatching { appContext.unregisterReceiver(usbSystemReceiver) }
        isReceiverRegistered = false
    }

    private fun closeActiveTransport() {
        runCatching { activeTransport?.close() }
        activeTransport = null
    }

    companion object {
        private const val TAG = "UsbAoaManager"
        private const val APPLE_VID = 0x05AC // 1452
        private const val PERMISSION_RETRY_COOLDOWN_MS = 6_000L

        // قائمة معرّفات مصنّعي هواتف أندرويد المعتمدة (مقتبسة من device_filter.xml)
        private val KNOWN_ANDROID_VIDS = setOf(
            0x04E8, // Samsung (1256)
            0x2717, // Xiaomi / Redmi / POCO (10007)
            0x18D1, // Google (6353)
            0x22D9, // OPPO / Realme (8921)
            0x2D95, // Vivo (11669)
            0x9BB5, // Vivo (39861)
            0x12D1, // Huawei (4817)
            0x339B, // Honor (13211)
            0x2A70, // OnePlus (10864)
            0x22B8, // Motorola (8888)
            0x0E8D, // MediaTek / Tecno / Infinix (3725)
            0x05C6, // Qualcomm (1478)
            0x1782, // Spreadtrum / Unisoc (6018)
            0x0FCE, // Sony (4046)
            0x1004, // LG (4100)
            0x17EF, // Lenovo (6127)
            0x2B4C, // Lenovo ZUK (11084)
            0x0B05, // ASUS (2821)
            0x19D2, // ZTE (6610)
            0x2A45, // Meizu (10821)
            0x0BB4, // HTC (2996)
            0x0489, // Foxconn / Nokia (1161)
            0x1BBB  // TCL / Alcatel (7099)
        )
    }
}
