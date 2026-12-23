package com.abdullah.phoneclone.core.usb

import android.os.Build
import android.util.Log
import com.abdullah.phoneclone.core.protocol.TransferJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@Serializable
data class UsbHelloPayload(
    val role: String, // "sender" or "receiver"
    val serverPort: Int = 0,
    val token: String = "",
    val deviceName: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
)

sealed interface UsbBridgeState {
    data object Idle : UsbBridgeState
    data object Handshaking : UsbBridgeState
    data class SenderReady(val peerDeviceName: String) : UsbBridgeState
    data class ReceiverProxyReady(
        val localProxyPort: Int,
        val token: String,
        val peerDeviceName: String
    ) : UsbBridgeState
    data class Disconnected(val reason: String) : UsbBridgeState
}

/**
 * جسر TCP-over-USB ثنائي الاتجاه (Multiplexer):
 * يسمح بتشغيل خادم وعميل Ktor (WebSocket + 4 تنزيلات HTTP متوازية مع Range Resume)
 * مباشرة فوق كابل USB-C دون تغيير أي سطر في محرك النقل، وبغض النظر أيهما Host وأيهما Accessory.
 */
class UsbTcpBridge(
    private val transport: UsbTransport,
    private val isSenderRole: Boolean,
    private val senderServerPort: Int = 0,
    private val sessionToken: String = ""
) : Closeable {

    private val running = AtomicBoolean(false)
    private val nextStreamId = AtomicInteger(1)

    // طابور كتابة محدود لمنع استهلاك الذاكرة (Backpressure طبيعي)
    private val usbWriteQueue = ArrayBlockingQueue<ByteArray>(96)
    private val streams = ConcurrentHashMap<Int, StreamContext>()

    private var receiverProxySocket: ServerSocket? = null
    private val _state = MutableStateFlow<UsbBridgeState>(UsbBridgeState.Idle)
    val state: StateFlow<UsbBridgeState> = _state.asStateFlow()

    private class StreamContext(
        val streamId: Int,
        val socket: Socket,
        val writeQueue: ArrayBlockingQueue<ByteArray> = ArrayBlockingQueue(64),
        val closed: AtomicBoolean = AtomicBoolean(false)
    ) {
        fun closeQuietly() {
            if (closed.compareAndSet(false, true)) {
                writeQueue.clear()
                writeQueue.offer(POISON_PILL)
                runCatching { socket.close() }
            }
        }
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        _state.value = UsbBridgeState.Handshaking

        // 1. خيط الكتابة إلى USB بأعلى أولوية (كما في EasyShare)
        Thread({ usbWriterLoop() }, "UsbBridge-Writer").apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
            start()
        }

        // 2. خيط القراءة من USB وتوزيع الحزم على التدفقات بأعلى أولوية
        Thread({ usbReaderLoop() }, "UsbBridge-Reader").apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
            start()
        }

        // 3. إرسال رسالة التعارف HELLO بانتظام حتى يستجيب الطرف الآخر
        Thread({
            val hello = UsbHelloPayload(
                role = if (isSenderRole) "sender" else "receiver",
                serverPort = senderServerPort,
                token = sessionToken
            )
            val bytes = TransferJson.encodeToString(hello).toByteArray(Charsets.UTF_8)
            var attempts = 0
            while (running.get() && _state.value is UsbBridgeState.Handshaking && attempts < 20) {
                enqueueFrame(UsbProtocolConstants.TYPE_HELLO, 0, bytes, bytes.size)
                attempts++
                try {
                    Thread.sleep(600L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "UsbBridge-Handshake").apply {
            isDaemon = true
            start()
        }
    }

    private fun usbWriterLoop() {
        try {
            while (running.get() && transport.isOpen) {
                val packet = usbWriteQueue.poll(500L, TimeUnit.MILLISECONDS) ?: continue
                if (packet === POISON_PILL) break
                transport.writeChunk(packet, packet.size)
            }
        } catch (e: Exception) {
            if (running.get()) {
                Log.e(TAG, "USB writer error", e)
                failBridge("انقطع الاتصال بكابل USB أثناء الإرسال")
            }
        }
    }

    private fun usbReaderLoop() {
        val rawBuf = ByteArray(UsbProtocolConstants.MAX_USB_PACKET_SIZE)
        val accumulator = ByteBuffer.allocate(UsbProtocolConstants.MAX_USB_PACKET_SIZE * 4).apply {
            order(ByteOrder.BIG_ENDIAN)
        }

        try {
            while (running.get() && transport.isOpen) {
                val n = transport.readChunk(rawBuf)
                if (n < 0) {
                    failBridge("تم فصل كابل USB")
                    break
                }
                if (n == 0) continue

                if (accumulator.remaining() < n) {
                    accumulator.compact()
                    if (accumulator.remaining() < n) {
                        throw IOException("USB framing buffer overflow")
                    }
                }
                accumulator.put(rawBuf, 0, n)
                accumulator.flip()

                // استخراج جميع الإطارات المكتملة من الذاكرة المؤقتة
                while (accumulator.remaining() >= UsbProtocolConstants.FRAME_HEADER_SIZE) {
                    accumulator.mark()
                    val magic = accumulator.short
                    if (magic != UsbProtocolConstants.FRAME_MAGIC) {
                        throw IOException("Invalid USB frame magic: 0x${magic.toInt().toString(16)}")
                    }
                    val type = accumulator.get()
                    accumulator.get() // flags
                    val streamId = accumulator.int
                    val payloadLen = accumulator.int

                    if (payloadLen < 0 || payloadLen > UsbProtocolConstants.MAX_FRAME_PAYLOAD_SIZE) {
                        throw IOException("Invalid USB frame payload length: $payloadLen")
                    }
                    if (accumulator.remaining() < payloadLen) {
                        accumulator.reset()
                        break
                    }

                    val payload = if (payloadLen > 0) {
                        ByteArray(payloadLen).also { accumulator.get(it) }
                    } else {
                        EMPTY_BYTES
                    }

                    dispatchIncomingFrame(type, streamId, payload)
                }
                accumulator.compact()
            }
        } catch (e: Exception) {
            if (running.get()) {
                Log.e(TAG, "USB reader error", e)
                failBridge("انقطع الاتصال بكابل USB")
            }
        }
    }

    private fun dispatchIncomingFrame(type: Byte, streamId: Int, payload: ByteArray) {
        when (type) {
            UsbProtocolConstants.TYPE_HELLO -> handleHello(payload)
            UsbProtocolConstants.TYPE_OPEN -> handleRemoteOpen(streamId)
            UsbProtocolConstants.TYPE_DATA -> handleRemoteData(streamId, payload)
            UsbProtocolConstants.TYPE_CLOSE -> handleRemoteClose(streamId)
            UsbProtocolConstants.TYPE_PING -> enqueueFrame(UsbProtocolConstants.TYPE_PONG, 0, EMPTY_BYTES, 0)
            UsbProtocolConstants.TYPE_OPEN_OK,
            UsbProtocolConstants.TYPE_OPEN_FAIL,
            UsbProtocolConstants.TYPE_PONG -> Unit
        }
    }

    private fun handleHello(payload: ByteArray) {
        val peer = runCatching {
            TransferJson.decodeFromString<UsbHelloPayload>(String(payload, Charsets.UTF_8))
        }.getOrNull() ?: return

        if (isSenderRole && peer.role == "receiver") {
            // إرسال رد HELLO تأكيدي للهاتف الجديد
            val reply = UsbHelloPayload(
                role = "sender",
                serverPort = senderServerPort,
                token = sessionToken
            )
            val bytes = TransferJson.encodeToString(reply).toByteArray(Charsets.UTF_8)
            enqueueFrame(UsbProtocolConstants.TYPE_HELLO, 0, bytes, bytes.size)
            _state.value = UsbBridgeState.SenderReady(peer.deviceName)
        } else if (!isSenderRole && peer.role == "sender") {
            if (receiverProxySocket == null) {
                startReceiverLocalProxy(peer.token, peer.deviceName)
            }
        } else if (isSenderRole == (peer.role == "sender")) {
            failBridge("تم اختيار نفس الدور على الهاتفين! اختر (الهاتف القديم) على أحدهما و(الهاتف الجديد) على الآخر.")
        }
    }

    /**
     * على الهاتف الجديد: يفتح ServerSocket محلياً على 127.0.0.1 ليتصل به CloneTransferClient كأنه واي فاي.
     */
    private fun startReceiverLocalProxy(token: String, peerName: String) {
        try {
            val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
            receiverProxySocket = server
            val localPort = server.localPort
            Log.i(TAG, "USB local TCP proxy listening on 127.0.0.1:$localPort")

            _state.value = UsbBridgeState.ReceiverProxyReady(
                localProxyPort = localPort,
                token = token,
                peerDeviceName = peerName
            )

            Thread({
                try {
                    while (running.get() && !server.isClosed) {
                        val clientSocket = server.accept()
                        clientSocket.tcpNoDelay = true
                        val streamId = nextStreamId.getAndIncrement()
                        val ctx = StreamContext(streamId, clientSocket)
                        streams[streamId] = ctx

                        enqueueFrame(UsbProtocolConstants.TYPE_OPEN, streamId, EMPTY_BYTES, 0)
                        launchStreamWorkers(ctx)
                    }
                } catch (_: Exception) {
                }
            }, "UsbBridge-ProxyAccept").apply {
                isDaemon = true
                start()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed starting local TCP proxy", e)
            failBridge("تعذّر إنشاء الجسر المحلي عبر USB")
        }
    }

    /**
     * على الهاتف القديم (المرسِل): يفتح اتصالاً محلياً نحو CloneHttpServer عند وصول طلب OPEN من الهاتف الجديد.
     */
    private fun handleRemoteOpen(streamId: Int) {
        if (!isSenderRole || senderServerPort <= 0) {
            enqueueFrame(UsbProtocolConstants.TYPE_OPEN_FAIL, streamId, EMPTY_BYTES, 0)
            return
        }
        Thread({
            try {
                val targetSocket = Socket("127.0.0.1", senderServerPort).apply {
                    tcpNoDelay = true
                }
                val ctx = StreamContext(streamId, targetSocket)
                streams[streamId] = ctx
                enqueueFrame(UsbProtocolConstants.TYPE_OPEN_OK, streamId, EMPTY_BYTES, 0)
                launchStreamWorkers(ctx)
            } catch (e: Exception) {
                Log.w(TAG, "Failed opening local server socket for stream=$streamId", e)
                enqueueFrame(UsbProtocolConstants.TYPE_CLOSE, streamId, EMPTY_BYTES, 0)
            }
        }, "UsbBridge-Open-$streamId").apply {
            isDaemon = true
            start()
        }
    }

    private fun launchStreamWorkers(ctx: StreamContext) {
        // 1. قراءة من السوكت المحلي وإرسالها عبر USB
        Thread({
            val buf = ByteArray(UsbProtocolConstants.MAX_FRAME_PAYLOAD_SIZE)
            try {
                val input = ctx.socket.getInputStream()
                while (running.get() && !ctx.closed.get()) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    enqueueFrame(UsbProtocolConstants.TYPE_DATA, ctx.streamId, buf, read)
                }
            } catch (_: Exception) {
            } finally {
                streams.remove(ctx.streamId)
                ctx.closeQuietly()
                if (running.get()) {
                    enqueueFrame(UsbProtocolConstants.TYPE_CLOSE, ctx.streamId, EMPTY_BYTES, 0)
                }
            }
        }, "UsbBridge-SockIn-${ctx.streamId}").apply {
            isDaemon = true
            start()
        }

        // 2. كتابة البيانات القادمة من USB إلى السوكت المحلي (غير حاجب لخيط قراءة USB)
        Thread({
            try {
                val out = ctx.socket.getOutputStream()
                while (running.get() && !ctx.closed.get()) {
                    val chunk = ctx.writeQueue.take()
                    if (chunk === POISON_PILL) break
                    out.write(chunk)
                    out.flush()
                }
            } catch (_: Exception) {
            } finally {
                streams.remove(ctx.streamId)
                ctx.closeQuietly()
            }
        }, "UsbBridge-SockOut-${ctx.streamId}").apply {
            isDaemon = true
            start()
        }
    }

    private fun handleRemoteData(streamId: Int, payload: ByteArray) {
        val ctx = streams[streamId] ?: return
        if (!ctx.closed.get()) {
            runCatching { ctx.writeQueue.put(payload) }
        }
    }

    private fun handleRemoteClose(streamId: Int) {
        streams.remove(streamId)?.closeQuietly()
    }

    private fun enqueueFrame(type: Byte, streamId: Int, payload: ByteArray, length: Int) {
        if (!running.get()) return
        val packet = ByteArray(UsbProtocolConstants.FRAME_HEADER_SIZE + length)
        val bb = ByteBuffer.wrap(packet).order(ByteOrder.BIG_ENDIAN)
        bb.putShort(UsbProtocolConstants.FRAME_MAGIC)
        bb.put(type)
        bb.put(0) // flags
        bb.putInt(streamId)
        bb.putInt(length)
        if (length > 0) {
            System.arraycopy(payload, 0, packet, UsbProtocolConstants.FRAME_HEADER_SIZE, length)
        }
        runCatching { usbWriteQueue.put(packet) }
    }

    private fun failBridge(reason: String) {
        if (running.compareAndSet(true, false)) {
            _state.value = UsbBridgeState.Disconnected(reason)
            releaseInternal()
        }
    }

    override fun close() {
        if (running.compareAndSet(true, false)) {
            _state.value = UsbBridgeState.Idle
            releaseInternal()
        }
    }

    private fun releaseInternal() {
        runCatching { receiverProxySocket?.close() }
        receiverProxySocket = null
        streams.values.forEach { it.closeQuietly() }
        streams.clear()
        usbWriteQueue.clear()
        usbWriteQueue.offer(POISON_PILL)
        runCatching { transport.close() }
    }

    companion object {
        private const val TAG = "UsbTcpBridge"
        private val EMPTY_BYTES = ByteArray(0)
        private val POISON_PILL = ByteArray(0)
    }
}
