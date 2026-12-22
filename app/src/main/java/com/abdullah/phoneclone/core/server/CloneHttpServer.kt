package com.abdullah.phoneclone.core.server

import android.util.Log
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.protocol.TransferJson
import com.abdullah.phoneclone.core.protocol.TransferProgressState
import com.abdullah.phoneclone.core.protocol.WsEnvelope
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.autohead.AutoHeadResponse
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondOutputStream
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArraySet
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CloneHttpServer(
    private val dataSource: DataSourceProvider,
    private val sessionToken: String
) {
    private var engine: ApplicationEngine? = null
    private val wsSessions = CopyOnWriteArraySet<DefaultWebSocketServerSession>()

    private val _progressState = MutableStateFlow(TransferProgressState())
    val progressState: StateFlow<TransferProgressState> = _progressState.asStateFlow()

    var boundPort: Int = -1
        private set

    fun start(preferredPort: Int = DEFAULT_PORT): Int {
        stop()
        val port = findAvailablePort(preferredPort)
        boundPort = port

        engine = embeddedServer(
            factory = CIO,
            port = port,
            host = "0.0.0.0",
            configure = {
                connectionIdleTimeoutSeconds = 60
                reuseAddress = true
            }
        ) {
            install(ContentNegotiation) {
                json(TransferJson)
            }
            install(PartialContent) {
                maxRangeCount = 10
            }
            install(AutoHeadResponse)
            install(WebSockets) {
                pingPeriod = Duration.ofSeconds(15)
                timeout = Duration.ofSeconds(30)
                maxFrameSize = Long.MAX_VALUE
                masking = false
            }

            routing {
                // قناة التحكم الفورية ومزامنة التقدم
                webSocket("/ws") {
                    handleWebSocketSession(this)
                }

                // ملخص الجهاز والفئات المتاحة
                get("/api/info") {
                    if (!verifyAuth(call)) return@get
                    val summary = withContext(Dispatchers.IO) { dataSource.getDeviceSummary() }
                    call.respond(summary)
                }

                // فهرس التطبيقات
                get("/api/catalog/apps") {
                    if (!verifyAuth(call)) return@get
                    val apps = withContext(Dispatchers.IO) { dataSource.getAppCatalog() }
                    call.respond(apps)
                }

                // فهرس الوسائط والملفات حسب الفئة
                get("/api/catalog/{category}") {
                    if (!verifyAuth(call)) return@get
                    val key = call.parameters["category"].orEmpty()
                    val category = DataCategory.fromRouteKey(key)
                    if (category == null) {
                        call.respond(HttpStatusCode.BadRequest, "Unknown category")
                        return@get
                    }
                    val items = withContext(Dispatchers.IO) { dataSource.getMediaCatalog(category) }
                    call.respond(items)
                }

                // أيقونة التطبيق
                get("/api/app-icon/{pkg}") {
                    if (!verifyAuth(call)) return@get
                    val pkg = call.parameters["pkg"].orEmpty()
                    val png = withContext(Dispatchers.IO) { dataSource.resolveAppIconPng(pkg) }
                    if (png == null) {
                        call.respond(HttpStatusCode.NotFound)
                    } else {
                        call.respondBytes(png, ContentType.Image.PNG)
                    }
                }

                // بث مباشر لجهات الاتصال
                get("/api/export/contacts") {
                    if (!verifyAuth(call)) return@get
                    call.respondOutputStream(ContentType.Application.Json) {
                        withContext(Dispatchers.IO) {
                            dataSource.streamContactsJson(this@respondOutputStream)
                        }
                    }
                }

                // بث مباشر لرسائل SMS
                get("/api/export/sms") {
                    if (!verifyAuth(call)) return@get
                    call.respondOutputStream(ContentType.Application.Json) {
                        withContext(Dispatchers.IO) {
                            dataSource.streamSmsJson(this@respondOutputStream)
                        }
                    }
                }

                // بث مباشر لسجل المكالمات
                get("/api/export/calllog") {
                    if (!verifyAuth(call)) return@get
                    call.respondOutputStream(ContentType.Application.Json) {
                        withContext(Dispatchers.IO) {
                            dataSource.streamCallLogsJson(this@respondOutputStream)
                        }
                    }
                }

                // تنزيل ملف وسائط/مستند مع دعم تلقائي كامل لـ HTTP Range (الاستئناف)
                get("/api/file/{id}") {
                    if (!verifyAuth(call)) return@get
                    val id = call.parameters["id"].orEmpty()
                    val file = withContext(Dispatchers.IO) { dataSource.resolveMediaFile(id) }
                    if (file == null || !file.exists() || !file.canRead()) {
                        call.respond(HttpStatusCode.NotFound, "File not found")
                        return@get
                    }
                    call.response.header(
                        HttpHeaders.ContentDisposition,
                        ContentDisposition.Attachment.withParameter(
                            ContentDisposition.Parameters.FileName,
                            file.name
                        ).toString()
                    )
                    call.respondFile(file)
                }

                // تنزيل التطبيق (ملف APK مفرد مع Range، أو حزمة Split APKs ببث مباشر دون ضغط)
                get("/api/apk/{pkg}") {
                    if (!verifyAuth(call)) return@get
                    val pkg = call.parameters["pkg"].orEmpty()
                    val files = withContext(Dispatchers.IO) { dataSource.resolveApkFiles(pkg) }
                    if (files.isEmpty()) {
                        call.respond(HttpStatusCode.NotFound, "Package not found")
                        return@get
                    }

                    if (files.size == 1) {
                        call.response.header(HEADER_APK_BUNDLE_TYPE, "single")
                        call.respondFile(files.first())
                    } else {
                        call.response.header(HEADER_APK_BUNDLE_TYPE, "split_zip")
                        call.respondOutputStream(ContentType.Application.Zip) {
                            withContext(Dispatchers.IO) {
                                ZipOutputStream(this@respondOutputStream).use { zos ->
                                    // مستوى ضغط 0 لأن ملفات APK مضغوطة مسبقاً (أقصى سرعة بث)
                                    zos.setLevel(Deflater.NO_COMPRESSION)
                                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                                    for (apk in files) {
                                        if (!apk.exists() || !apk.canRead()) continue
                                        zos.putNextEntry(ZipEntry(apk.name))
                                        BufferedInputStream(FileInputStream(apk), STREAM_BUFFER_SIZE).use { input ->
                                            while (true) {
                                                val read = input.read(buffer)
                                                if (read <= 0) break
                                                zos.write(buffer, 0, read)
                                            }
                                        }
                                        zos.closeEntry()
                                    }
                                    zos.finish()
                                }
                            }
                        }
                    }
                }
            }
        }.also { it.start(wait = false) }

        Log.i(TAG, "CloneHttpServer started on port $port")
        return port
    }

    private suspend fun verifyAuth(call: ApplicationCall): Boolean {
        val headerToken = call.request.headers[HEADER_AUTH_TOKEN]
        val queryToken = call.request.queryParameters["token"]
        val ok = headerToken == sessionToken || queryToken == sessionToken
        if (!ok) {
            call.respond(HttpStatusCode.Unauthorized, "Invalid session token")
        }
        return ok
    }

    private suspend fun handleWebSocketSession(session: DefaultWebSocketServerSession) {
        var authenticated = false
        wsSessions.add(session)
        try {
            for (frame in session.incoming) {
                if (frame !is Frame.Text) continue
                val envelope = runCatching {
                    TransferJson.decodeFromString<WsEnvelope>(frame.readText())
                }.getOrNull() ?: continue

                when (envelope) {
                    is WsEnvelope.Auth -> {
                        if (envelope.token == sessionToken) {
                            authenticated = true
                            _progressState.update { it.copy(peerDeviceName = envelope.receiverName) }
                            val ack = WsEnvelope.AuthAck(accepted = true)
                            session.send(Frame.Text(TransferJson.encodeToString<WsEnvelope>(ack)))
                        } else {
                            val reject = WsEnvelope.AuthAck(accepted = false, reason = "توكن جلسة غير صالح")
                            session.send(Frame.Text(TransferJson.encodeToString<WsEnvelope>(reject)))
                            session.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Invalid token"))
                            return
                        }
                    }

                    is WsEnvelope.PlanStarted -> if (authenticated) {
                        _progressState.update {
                            it.copy(
                                isRunning = true,
                                isCompleted = false,
                                isCancelled = false,
                                errorMessage = null,
                                totalBytes = envelope.totalBytes,
                                totalItems = envelope.totalItems
                            )
                        }
                    }

                    is WsEnvelope.ProgressSync -> if (authenticated) {
                        _progressState.update {
                            it.copy(
                                isRunning = true,
                                activeCategory = envelope.activeCategory,
                                currentItemName = envelope.currentItemName,
                                transferredBytes = envelope.transferredBytes,
                                totalBytes = envelope.totalBytes,
                                completedItems = envelope.completedItems,
                                totalItems = envelope.totalItems,
                                speedBytesPerSec = envelope.speedBytesPerSec,
                                etaSeconds = envelope.etaSeconds
                            )
                        }
                    }

                    is WsEnvelope.Completed -> if (authenticated) {
                        _progressState.update {
                            it.copy(
                                isRunning = false,
                                isCompleted = true,
                                transferredBytes = it.totalBytes.coerceAtLeast(envelope.totalTransferredBytes),
                                speedBytesPerSec = 0L,
                                etaSeconds = 0L
                            )
                        }
                    }

                    is WsEnvelope.Cancel -> if (authenticated) {
                        _progressState.update {
                            it.copy(
                                isRunning = false,
                                isCancelled = true,
                                errorMessage = envelope.reason
                            )
                        }
                    }

                    else -> Unit
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "WebSocket closed: ${e.localizedMessage}")
        } finally {
            wsSessions.remove(session)
        }
    }

    suspend fun broadcastCancel(reason: String = "أوقف الهاتف القديم عملية النقل") {
        val text = TransferJson.encodeToString<WsEnvelope>(WsEnvelope.Cancel(reason))
        wsSessions.forEach { session ->
            runCatching { session.send(Frame.Text(text)) }
        }
        _progressState.update {
            it.copy(isRunning = false, isCancelled = true, errorMessage = reason)
        }
    }

    fun stop() {
        runCatching {
            engine?.stop(gracePeriodMillis = 300L, timeoutMillis = 1500L)
        }
        engine = null
        wsSessions.clear()
        boundPort = -1
    }

    private fun findAvailablePort(preferred: Int): Int {
        return try {
            ServerSocket(preferred).use { preferred }
        } catch (_: Exception) {
            ServerSocket(0).use { it.localPort }
        }
    }

    companion object {
        private const val TAG = "CloneHttpServer"
        const val DEFAULT_PORT = 10178
        const val HEADER_AUTH_TOKEN = "X-Auth-Token"
        const val HEADER_APK_BUNDLE_TYPE = "X-Apk-Bundle"
        private const val STREAM_BUFFER_SIZE = 128 * 1024 // 128KB
    }
}