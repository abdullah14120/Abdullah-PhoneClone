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
 * على جميع أجهزة أندرويد دون أي صلاحيات نظامية أو Reflection.
 */
class UsbAoaManager(private val context: Context) {

    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager

    private val _state = MutableStateFlow<UsbLinkState>(UsbLinkState.WaitingForCable)
    val state: StateFlow<UsbLinkState> = _state.asStateFlow()

    private var scope: CoroutineScope? = null
    private var permissionCollectorJob: Job? = null
    private var pollingJob: Job? = null
    private var activeTransport: UsbTransport? = null
    private var isReceiverRegistered = false
    private var requestedDeviceKey: String? = null

    private val usbSystemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_ACCESSORY_ATTACHED -> {
                    Log.i(TAG, "USB attached broadcast: ${intent.action}")
                    requestedDeviceKey = null
                    scope?.launch { scanAndConnect() }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED,
                UsbManager.ACTION_USB_ACCESSORY_DETACHED -> {
                    Log.i(TAG, "USB detached broadcast: ${intent.action}")
                    closeActiveTransport()
                    requestedDeviceKey = null
                    _state.value = UsbLinkState.WaitingForCable
                }
            }
        }
    }

    fun startMonitoring() {
        stopMonitoring()
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope
        _state.value = UsbLinkState.WaitingForCable

        registerSystemReceiver()

        // الاستماع لرد المستخدم على نافذة إذن USB
        permissionCollectorJob = newScope.launch {
            UsbPermissionBus.events.collect { event ->
                if (!event.granted) {
                    _state.value = UsbLinkState.Error("تم رفض إذن الوصول إلى كابل USB. أعد التوصيل ووافق على الإذن.")
                    return@collect
                }
                event.accessory?.let { openAccessoryTransport(it) }
                event.device?.let { handleAuthorizedHostDevice(it) }
            }
        }

        // فحص دوري خفيف كل 1.5 ثانية لأن بعض الأجهزة لا ترسل بث ATTACHED بعد إعادة التعداد AOA
        pollingJob = newScope.launch {
            while (true) {
                if (activeTransport?.isOpen != true) {
                    scanAndConnect()
                }
                delay(1500L)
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
        requestedDeviceKey = null
        _state.value = UsbLinkState.WaitingForCable
    }

    private fun scanAndConnect() {
        if (activeTransport?.isOpen == true) return

        // 1. أولاً: فحص هل هذا الهاتف يعمل كـ Accessory (ملحق)
        val accessory = usbManager.accessoryList?.firstOrNull()
        if (accessory != null) {
            if (usbManager.hasPermission(accessory)) {
                openAccessoryTransport(accessory)
            } else {
                val key = "acc:${accessory.manufacturer}:${accessory.model}"
                if (requestedDeviceKey != key) {
                    requestedDeviceKey = key
                    _state.value = UsbLinkState.RequestingPermission
                    usbManager.requestPermission(accessory, createExplicitPermissionIntent(1001))
                }
            }
            return
        }

        // 2. ثانياً: فحص هل هذا الهاتف يعمل كـ Host (مضيف) وهناك هاتف آخر متصل به
        val devices = usbManager.deviceList?.values.orEmpty()
        if (devices.isEmpty()) {
            if (_state.value !is UsbLinkState.NegotiatingAoa) {
                _state.value = UsbLinkState.WaitingForCable
            }
            return
        }

        // تفضيل الجهاز الذي تحوّل فعلاً لوضع AOA، وإلا اختيار أول جهاز مناسب
        val targetDevice = devices.firstOrNull { isAoaDevice(it) } ?: devices.first()
        if (usbManager.hasPermission(targetDevice)) {
            handleAuthorizedHostDevice(targetDevice)
        } else {
            val key = "dev:${targetDevice.deviceName}:${targetDevice.vendorId}:${targetDevice.productId}"
            if (requestedDeviceKey != key) {
                requestedDeviceKey = key
                _state.value = UsbLinkState.RequestingPermission
                usbManager.requestPermission(targetDevice, createExplicitPermissionIntent(1002))
            }
        }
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
                requestedDeviceKey = null
            } else {
                _state.value = UsbLinkState.Error(
                    "لم يستجب الهاتف الآخر لبروتوكول AOA. تأكد من فتح شاشة الهاتف الآخر وتفعيل نقل الملفات أو استخدام كابل USB-C يدعم البيانات."
                )
            }
        }
    }

    /**
     * يرسل تسلسل أوامر AOA القياسي (0x33 -> 0x34 -> 0x35) لتحويل الهاتف المتصل إلى وضع الملحق.
     */
    private fun switchDeviceToAoaMode(device: UsbDevice): Boolean {
        val conn = usbManager.openDevice(device) ?: return false
        return try {
            // 1. التحقق من دعم بروتوكول AOA (الأمر 0x33)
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
            Log.i(TAG, "AOA protocol version on peer: $protocolVersion (res=$protoRes)")
            if (protocolVersion < 1) return false

            // 2. إرسال السلاسل التعريفية 0..5 (الأمر 0x34)
            val strings = listOf(
                UsbProtocolConstants.AOA_MANUFACTURER,
                UsbProtocolConstants.AOA_MODEL,
                UsbProtocolConstants.AOA_DESCRIPTION,
                UsbProtocolConstants.AOA_VERSION,
                UsbProtocolConstants.AOA_URI,
                UsbProtocolConstants.AOA_SERIAL
            )
            strings.forEachIndexed { index, value ->
                val bytes = (value + " ").toByteArray(Charsets.UTF_8)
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

            // 3. تشغيل وضع الملحق (الأمر 0x35)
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
        val (iface, epIn, epOut) = findBulkEndpoints(device) ?: run {
            _state.value = UsbLinkState.Error("لم يتم العثور على قنوات Bulk IN/OUT في جهاز USB")
            return
        }

        val conn: UsbDeviceConnection = usbManager.openDevice(device) ?: run {
            _state.value = UsbLinkState.Error("تعذّر فتح اتصال USB Host")
            return
        }

        if (!conn.claimInterface(iface, true)) {
            conn.close()
            _state.value = UsbLinkState.Error("تعذّر حجز واجهة USB (قد يستخدمها تطبيق آخر)")
            return
        }

        val transport = UsbHostTransport(conn, iface, epIn, epOut)
        activeTransport = transport
        Log.i(TAG, "USB Host transport READY!")
        _state.value = UsbLinkState.Connected(transport)
    }

    private fun openAccessoryTransport(accessory: UsbAccessory) {
        if (activeTransport?.isOpen == true) return
        val pfd = try {
            usbManager.openAccessory(accessory)
        } catch (e: Exception) {
            Log.e(TAG, "openAccessory exception", e)
            null
        }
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
        ContextCompat.registerReceiver(
            appContext,
            usbSystemReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        isReceiverRegistered = true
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
    }
}
