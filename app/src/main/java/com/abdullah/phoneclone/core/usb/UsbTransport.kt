package com.abdullah.phoneclone.core.usb

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.Closeable
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * تجريد موحّد لقناة USB سواء كان هذا الهاتف مضيفاً (Host) أو ملحقاً (Accessory).
 */
interface UsbTransport : Closeable {
    val isHost: Boolean
    val isOpen: Boolean

    /** يقرأ حزمة واحدة من قناة USB (بحد أقصى 16KB). يعيد 0 عند انتهاء المهلة المؤقتة، أو -1 عند انقطاع الكابل. */
    @Throws(IOException::class)
    fun readChunk(buffer: ByteArray): Int

    /** يكتب حزمة كاملة إلى قناة USB (يجب ألا تتجاوز 16KB). */
    @Throws(IOException::class)
    fun writeChunk(data: ByteArray, length: Int)
}

/**
 * طبقة النقل في وضع المضيف (USB Host) عبر Bulk IN / Bulk OUT بدعم Full-Duplex.
 */
class UsbHostTransport(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val endpointIn: UsbEndpoint,
    private val endpointOut: UsbEndpoint
) : UsbTransport {

    private val closed = AtomicBoolean(false)
    private var consecutiveReadErrors = 0

    override val isHost: Boolean = true
    override val isOpen: Boolean get() = !closed.get()

    override fun readChunk(buffer: ByteArray): Int {
        if (closed.get()) return -1
        val maxLen = minOf(buffer.size, UsbProtocolConstants.MAX_USB_PACKET_SIZE)
        val n = connection.bulkTransfer(
            endpointIn,
            buffer,
            0,
            maxLen,
            UsbProtocolConstants.BULK_READ_TIMEOUT_MS
        )
        if (n > 0) {
            consecutiveReadErrors = 0
            return n
        }
        // في Android usbfs قد يعيد bulkTransfer القيمة -1 عند انتهاء المهلة أو عند فصل الكابل
        // نميّز بينهما عبر فحص حالة الإغلاق وعدّاد الأخطاء المتتالية مع حماية Ping/Pong في الجسر
        if (closed.get()) return -1
        consecutiveReadErrors++
        return 0
    }

    override fun writeChunk(data: ByteArray, length: Int) {
        if (closed.get()) throw IOException("USB Host transport is closed")
        var offset = 0
        while (offset < length) {
            if (closed.get()) throw IOException("USB Host transport closed during write")
            val toWrite = minOf(length - offset, UsbProtocolConstants.MAX_USB_PACKET_SIZE)
            val written = connection.bulkTransfer(
                endpointOut,
                data,
                offset,
                toWrite,
                UsbProtocolConstants.BULK_WRITE_TIMEOUT_MS
            )
            if (written < 0) {
                throw IOException("USB Host bulkTransfer write failed (result=$written)")
            }
            offset += written
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { connection.releaseInterface(usbInterface) }
            runCatching { connection.close() }
            Log.i(TAG, "UsbHostTransport closed")
        }
    }

    companion object {
        private const val TAG = "UsbHostTransport"
    }
}

/**
 * طبقة النقل في وضع الملحق (USB Accessory) عبر ParcelFileDescriptor بحد أقصى 16KB لكل عملية.
 */
class UsbAccessoryTransport(
    private val pfd: ParcelFileDescriptor
) : UsbTransport {

    private val closed = AtomicBoolean(false)
    private val inputStream = FileInputStream(pfd.fileDescriptor)
    private val outputStream = FileOutputStream(pfd.fileDescriptor)

    override val isHost: Boolean = false
    override val isOpen: Boolean get() = !closed.get()

    override fun readChunk(buffer: ByteArray): Int {
        if (closed.get()) return -1
        val maxLen = minOf(buffer.size, UsbProtocolConstants.MAX_USB_PACKET_SIZE)
        return try {
            inputStream.read(buffer, 0, maxLen)
        } catch (e: IOException) {
            if (closed.get()) -1 else throw e
        }
    }

    override fun writeChunk(data: ByteArray, length: Int) {
        if (closed.get()) throw IOException("USB Accessory transport is closed")
        var offset = 0
        while (offset < length) {
            if (closed.get()) throw IOException("USB Accessory transport closed during write")
            val toWrite = minOf(length - offset, UsbProtocolConstants.MAX_USB_PACKET_SIZE)
            outputStream.write(data, offset, toWrite)
            offset += toWrite
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { outputStream.close() }
            runCatching { inputStream.close() }
            runCatching { pfd.close() }
            Log.i(TAG, "UsbAccessoryTransport closed")
        }
    }

    companion object {
        private const val TAG = "UsbAccessoryTransport"
    }
}
