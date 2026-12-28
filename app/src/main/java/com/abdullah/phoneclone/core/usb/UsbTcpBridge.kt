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
 * جسر TCP-over-USB ثنائي الاتجاه (Multiplexer) مُحصّن ضد سباق الخيوط (Race-Free):
 * - يسجّل طابور الاستقبال للـ streamId لحظياً قبل فتح السوكت المحلي حتى لا تضيع أول حزمة HTTP/WebSocket.
 * - ينفّذ إغلاقاً رشيقاً (Graceful EOF) بتمرير POISON_PILL في نهاية الطابور بدلاً من مسحه،
 *   لضمان تسليم آخر بايتات الاستجابة قبل إغلاق السوكت.
 */
class UsbTcpBridge(
    private val transport: UsbTransport,
    private val isSenderRole: Boolean,
    private val senderServerPort: Int = 0,
    private val sessionToken: String = ""
) : Closeable {

    private val running = AtomicBoolean(false)
    private val nextStreamId = AtomicInteger(1)

    private val usbWriteQueue = ArrayBlockingQueue<ByteArray>(128)
    private val streams = ConcurrentHashMap<Int, StreamContext>()

    private var receiverProxySocket: ServerSocket? = null
    private val _state = MutableStateFlow<UsbBridgeState>(UsbBridgeState.Idle)
    val state: StateFlow<UsbBridgeState> = _state.asStateFlow()

    private class StreamContext(
        val streamId: Int,
        @Volatile var socket: Socket? = null,
        val writeQueue: ArrayBlockingQueue<ByteArray> = ArrayBlockingQueue(96),
        val closed: AtomicBoolean = AtomicBoolean(false),
        val remoteEof: AtomicBoolean = AtomicBoolean(false)
    ) {
        /** إغلاق رشيق عند استلام TYPE_CLOSE من الطرف البعيد: يترك البيانات الموجودة في الطابور تُكتب أولاً. */
        fun signalRemoteClose() {
            if (remoteEof.compareAndSet(false, true)) {
                if (!writeQueue.offer(POISON_PILL)) {
                    // إذا كان الطابور ممتلئاً بالكامل نغلق فوراً لتجنب التعليق
                    forceClose()
                }
            }
        }

        /** إغلاق فوري عند خطأ محلي أو إيقاف الجسر بالكامل. */
        fun forceClose() {
            if (closed.compareAndSet(false, true)) {
                remoteEof.set(true)
                writeQueue.clear()
                writeQueue.offer(POISON_PILL)
                runCatching { socket?.close() }
            }
        }
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        _state.value = UsbBridgeState.Handshaking

        Thread({ usbWriterLoop() }, "UsbBridge-Writer").apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
            start()
        }

        Thread({ usbReaderLoop() }, "UsbBridge-Reader").apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
            start()
        }

        Thread({
            val hello = UsbHelloPayload(
                role = if (isSenderRole) "sender" else "receiver",
                serverPort = senderServerPort,
                token = sessionToken
            )
            val bytes = TransferJson.encodeToString(hello).toByteArray(Charsets.UTF_8)
            var attempts = 0
            while (running.get() && _state.value is UsbBridgeState.Handshaking && attempts < 25) {
                enqueueFrame(UsbProtocolConstants.TYPE_HELLO, 0, bytes, bytes.size)
                attempts++
                try {
                    Thread.sleep(500L)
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
        var accumulator = ByteBuffer.allocate(UsbProtocolConstants.MAX_USB_PACKET_SIZE * 4).apply {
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

                // توسيع المخزن بأمان إذا امتلأ بدلاً من إفساده بـ compact() في وضع الكتابة
                if (accumulator.remaining() < n) {
                    val newCap = (accumulator.capacity() + n) * 2
                    val expanded = ByteBuffer.allocate(newCap).order(ByteOrder.BIG_ENDIAN)
                    accumulator.flip()
                    expanded.put(accumulator)
                    accumulator = expanded
                }

                accumulator.put(rawBuf, 0, n)
                accumulator.flip()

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
            UsbProtocolConstants.TYPE_OPEN_FAIL -> handleRemoteClose(streamId)
            UsbProtocolConstants.TYPE_PING -> enqueueFrame(UsbProtocolConstants.TYPE_PONG, 0, EMPTY_BYTES, 0)
            UsbProtocolConstants.TYPE_OPEN_OK,
            UsbProtocolConstants.TYPE_PONG -> Unit
        }
    }

    private fun handleHello(payload: ByteArray) {
        val peer = runCatching {
            TransferJson.decodeFromString<UsbHelloPayload>(String(payload, Charsets.UTF_8))
        }.getOrNull() ?: return

        if (isSenderRole && peer.role == "receiver") {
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
            failBridge("اختر (الهاتف القديم) على جهاز و(الهاتف الجديد) على الآخر")
        }
    }

    private fun startReceiverLocalProxy(token: String, peerName: String) {
        try {
            val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
            receiverProxySocket = server
            val localPort = server.localPort
            Log.i(TAG, "USB local TCP proxy listening on 127.0.0.1:$localPort")

            Thread({
                try {
                    while (running.get() && !server.isClosed) {
                        val clientSocket = server.accept()
                        clientSocket.tcpNoDelay = true
                        val streamId = nextStreamId.getAndIncrement()
                        val ctx = StreamContext(streamId, clientSocket)
                        streams[streamId] = ctx

                        enqueueFrame(UsbProtocolConstants.TYPE_OPEN, streamId, EMPTY_BYTES, 0)
                        launchStreamWorkers(ctx, clientSocket)
                    }
                } catch (_: Exception) {
                }
            }, "UsbBridge-ProxyAccept").apply {
                isDaemon = true
                start()
            }

            _state.value = UsbBridgeState.ReceiverProxyReady(
                localProxyPort = localPort,
                token = token,
                peerDeviceName = peerName
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed starting local TCP proxy", e)
            failBridge("تعذّر إنشاء الجسر المحلي عبر USB")
        }
    }

    /**
     * على الهاتف القديم (المرسِل):
     * نسجّل StreamContext فوراً داخل streams قبل إطلاق خيط الاتصال بالسوكت المحلي،
     * حتى تتجمع أي حزم TYPE_DATA فورية في writeQueue ولا تضيع أبداً!
     */
    private fun handleRemoteOpen(streamId: Int) {
        if (!isSenderRole || senderServerPort <= 0) {
            enqueueFrame(UsbProtocolConstants.TYPE_OPEN_FAIL, streamId, EMPTY_BYTES, 0)
            return
        }

        val ctx = StreamContext(streamId = streamId, socket = null)
        streams[streamId] = ctx

        Thread({
            try {
                val targetSocket = Socket("127.0.0.1", senderServerPort).apply {
                    tcpNoDelay = true
                }
                if (ctx.closed.get() || !running.get()) {
                    runCatching { targetSocket.close() }
                    streams.remove(streamId)
                    return@Thread
                }
                ctx.socket = targetSocket
                enqueueFrame(UsbProtocolConstants.TYPE_OPEN_OK, streamId, EMPTY_BYTES, 0)
                launchStreamWorkers(ctx, targetSocket)
            } catch (e: Exception) {
                Log.w(TAG, "Failed opening local server socket for stream=$streamId", e)
                streams.remove(streamId)
                ctx.forceClose()
                enqueueFrame(UsbProtocolConstants.TYPE_CLOSE, streamId, EMPTY_BYTES, 0)
            }
        }, "UsbBridge-Open-$streamId").apply {
            isDaemon = true
            start()
        }
    }

    private fun launchStreamWorkers(ctx: StreamContext, socket: Socket) {
        // 1. قراءة من السوكت المحلي وإرسالها عبر USB
        Thread({
            val buf = ByteArray(UsbProtocolConstants.MAX_FRAME_PAYLOAD_SIZE)
            try {
                val input = socket.getInputStream()
                while (running.get() && !ctx.closed.get()) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    enqueueFrame(UsbProtocolConstants.TYPE_DATA, ctx.streamId, buf, read)
                }
            } catch (_: Exception) {
            } finally {
                if (running.get()) {
                    enqueueFrame(UsbProtocolConstants.TYPE_CLOSE, ctx.streamId, EMPTY_BYTES, 0)
                }
                runCatching { socket.shutdownInput() }
                if (ctx.remoteEof.get()) {
                    streams.remove(ctx.streamId)
                    ctx.forceClose()
                }
            }
        }, "UsbBridge-SockIn-${ctx.streamId}").apply {
            isDaemon = true
            start()
        }

        // 2. تفريغ writeQueue (بما في ذلك البيانات التي وصلت قبل اكتمال Socket) إلى السوكت المحلي
        Thread({
            try {
                val out = socket.getOutputStream()
                while (running.get() && !ctx.closed.get()) {
                    val chunk = ctx.writeQueue.take()
                    if (chunk === POISON_PILL) {
                        runCatching { out.flush() }
                        runCatching { socket.shutdownOutput() }
                        break
                    }
                    out.write(chunk)
                    out.flush()
                }
            } catch (_: Exception) {
                streams.remove(ctx.streamId)
                ctx.forceClose()
            } finally {
                if (ctx.remoteEof.get() && socket.isInputShutdown) {
                    streams.remove(ctx.streamId)
                    ctx.forceClose()
                }
            }
        }, "UsbBridge-SockOut-${ctx.streamId}").apply {
            isDaemon = true
            start()
        }
    }

    private fun handleRemoteData(streamId: Int, payload: ByteArray) {
        val ctx = streams[streamId] ?: return
        if (!ctx.closed.get() && !ctx.remoteEof.get()) {
            runCatching { ctx.writeQueue.put(payload) }
        }
    }

    private fun handleRemoteClose(streamId: Int) {
        val ctx = streams[streamId] ?: return
        ctx.signalRemoteClose()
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
        streams.values.forEach { it.forceClose() }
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
