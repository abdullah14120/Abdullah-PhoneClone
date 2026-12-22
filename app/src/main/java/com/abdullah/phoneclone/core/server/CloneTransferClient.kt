package com.abdullah.phoneclone.core.server

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.abdullah.phoneclone.core.network.TransferForegroundService
import com.abdullah.phoneclone.core.protocol.AppCatalogItem
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.protocol.DeviceSummary
import com.abdullah.phoneclone.core.protocol.MediaFileItem
import com.abdullah.phoneclone.core.protocol.TransferJson
import com.abdullah.phoneclone.core.protocol.TransferProgressState
import com.abdullah.phoneclone.core.protocol.WsEnvelope
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.core.isEmpty
import io.ktor.utils.io.core.readBytes
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

data class DownloadedApkResult(
    val item: AppCatalogItem,
    val fileOrDir: File,
    val isSplitZip: Boolean
)

class CloneTransferClient(
    private val context: Context,
    private val hostIp: String,
    private val port: Int,
    private val token: String
) {
    private val baseUrl = "http://$hostIp:$port"
    private val wsUrl = "ws://$hostIp:$port/ws"

    private val client = HttpClient(CIO) {
        install(ContentNegotiation) {
            json(TransferJson)
        }
        install(WebSockets) {
            pingInterval = 15_000L
        }
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000L
            socketTimeoutMillis = 60_000L
            requestTimeoutMillis = HttpTimeout.INFINITE_TIMEOUT_MS
        }
        engine {
            maxConnectionsCount = 16
            endpoint.apply {
                maxConnectionsPerRoute = 8
                keepAliveTime = 30_000L
                connectAttempts = 3
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wsSession: DefaultClientWebSocketSession? = null
    private var wsListenerJob: Job? = null
    private var lastUiNotifyMs = 0L

    private val _progressState = MutableStateFlow(TransferProgressState())
    val progressState: StateFlow<TransferProgressState> = _progressState.asStateFlow()

    /**
     * فتح قناة WebSocket وإتمام المصادقة بتوكن الجلسة.
     */
    suspend fun connectAndAuthenticate(peerName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val session = client.webSocketSession(wsUrl)
            wsSession = session

            val myName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            val authMsg = WsEnvelope.Auth(token = token, receiverName = myName)
            session.send(Frame.Text(TransferJson.encodeToString<WsEnvelope>(authMsg)))

            // انتظار رد المصادقة الأول
            val firstFrame = session.incoming.receive()
            if (firstFrame is Frame.Text) {
                val ack = TransferJson.decodeFromString<WsEnvelope>(firstFrame.readText())
                if (ack is WsEnvelope.AuthAck && ack.accepted) {
                    _progressState.update { it.copy(peerDeviceName = peerName) }
                    startListeningRemoteEvents(session)
                    return@withContext true
                }
            }
            false
        } catch (e: Exception) {
            Log.e(TAG, "WebSocket auth failed", e)
            _progressState.update { it.copy(errorMessage = "تعذّر الاتصال بالهاتف القديم: ${e.localizedMessage}") }
            false
        }
    }

    private fun startListeningRemoteEvents(session: DefaultClientWebSocketSession) {
        wsListenerJob?.cancel()
        wsListenerJob = scope.launch {
            try {
                for (frame in session.incoming) {
                    if (frame !is Frame.Text) continue
                    val env = runCatching {
                        TransferJson.decodeFromString<WsEnvelope>(frame.readText())
                    }.getOrNull() ?: continue

                    if (env is WsEnvelope.Cancel) {
                        _progressState.update {
                            it.copy(isRunning = false, isCancelled = true, errorMessage = env.reason)
                        }
                        cancel("Cancelled by sender")
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    suspend fun fetchDeviceSummary(): DeviceSummary = withContext(Dispatchers.IO) {
        client.get("$baseUrl/api/info") {
            header(CloneHttpServer.HEADER_AUTH_TOKEN, token)
        }.body()
    }

    suspend fun fetchMediaCatalog(category: DataCategory): List<MediaFileItem> = withContext(Dispatchers.IO) {
        client.get("$baseUrl/api/catalog/${category.routeKey}") {
            header(CloneHttpServer.HEADER_AUTH_TOKEN, token)
        }.body()
    }

    suspend fun fetchAppCatalog(): List<AppCatalogItem> = withContext(Dispatchers.IO) {
        client.get("$baseUrl/api/catalog/apps") {
            header(CloneHttpServer.HEADER_AUTH_TOKEN, token)
        }.body()
    }

    /**
     * تنزيل البيانات المنظمة (جهات الاتصال، الرسائل، سجل المكالمات) كملف مؤقت أو Stream مباشر.
     */
    suspend fun downloadExportJson(
        category: DataCategory,
        targetFile: File,
        meter: TransferSpeedMeter
    ): File = withContext(Dispatchers.IO) {
        val endpoint = when (category) {
            DataCategory.CONTACTS -> "/api/export/contacts"
            DataCategory.SMS -> "/api/export/sms"
            DataCategory.CALL_LOGS -> "/api/export/calllog"
            else -> error("Unsupported export category: $category")
        }
        downloadStreamToFile(
            url = "$baseUrl$endpoint",
            destination = targetFile,
            supportResume = false,
            meter = meter,
            category = category,
            itemName = category.displayNameAr
        )
        targetFile
    }

    /**
     * تنزيل قائمة ملفات وسائط/مستندات بالتوازي (4 قنوات متزامنة) مع استئناف تلقائي HTTP Range.
     */
    suspend fun downloadMediaBatch(
        category: DataCategory,
        items: List<MediaFileItem>,
        destinationResolver: (MediaFileItem) -> File,
        meter: TransferSpeedMeter,
        completedCounter: AtomicInteger,
        totalItems: Int,
        totalBytes: Long,
        onFileDownloaded: suspend (MediaFileItem, File) -> Unit
    ): Pair<Int, Int> = coroutineScope {
        val semaphore = Semaphore(PARALLEL_DOWNLOADS)
        val succeeded = AtomicInteger(0)
        val failed = AtomicInteger(0)

        items.map { item ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    if (!isActive || _progressState.value.isCancelled) return@withPermit
                    val finalFile = destinationResolver(item)
                    val success = retryDownload {
                        downloadStreamToFile(
                            url = "$baseUrl/api/file/${item.id}",
                            destination = finalFile,
                            supportResume = true,
                            meter = meter,
                            category = category,
                            itemName = item.displayName,
                            completedItems = completedCounter.get(),
                            totalItems = totalItems,
                            totalBytes = totalBytes
                        )
                    }
                    if (success) {
                        runCatching { finalFile.setLastModified(item.lastModifiedMillis) }
                        succeeded.incrementAndGet()
                        completedCounter.incrementAndGet()
                        onFileDownloaded(item, finalFile)
                    } else {
                        failed.incrementAndGet()
                    }
                }
            }
        }.awaitAll()

        val doneMsg = WsEnvelope.CategoryDone(category, succeeded.get(), failed.get())
        sendWsSafe(doneMsg)
        succeeded.get() to failed.get()
    }

    /**
     * تنزيل تطبيق واحد (APK مفرد أو حزمة Split ZIP) إلى مجلد التثبيت المؤقت.
     */
    suspend fun downloadAppBundle(
        item: AppCatalogItem,
        cacheDir: File,
        meter: TransferSpeedMeter,
        completedItems: Int,
        totalItems: Int,
        totalBytes: Long
    ): DownloadedApkResult? = withContext(Dispatchers.IO) {
        val ext = if (item.isSplitApk) "apks" else "apk"
        val destFile = File(cacheDir, "${item.packageName}.$ext")
        val ok = retryDownload {
            downloadStreamToFile(
                url = "$baseUrl/api/apk/${item.packageName}",
                destination = destFile,
                supportResume = !item.isSplitApk,
                meter = meter,
                category = DataCategory.APPS,
                itemName = item.appName,
                completedItems = completedItems,
                totalItems = totalItems,
                totalBytes = totalBytes
            )
        }
        if (ok) DownloadedApkResult(item, destFile, item.isSplitApk) else null
    }

    private suspend fun downloadStreamToFile(
        url: String,
        destination: File,
        supportResume: Boolean,
        meter: TransferSpeedMeter,
        category: DataCategory,
        itemName: String,
        completedItems: Int = _progressState.value.completedItems,
        totalItems: Int = _progressState.value.totalItems,
        totalBytes: Long = _progressState.value.totalBytes
    ) {
        destination.parentFile?.mkdirs()
        val partFile = File(destination.parentFile, "${destination.name}.part")
        val existingBytes = if (supportResume && partFile.exists()) partFile.length() else 0L

        client.prepareGet(url) {
            header(CloneHttpServer.HEADER_AUTH_TOKEN, token)
            if (existingBytes > 0L) {
                header(HttpHeaders.Range, "bytes=$existingBytes-")
            }
        }.execute { response ->
            val isPartial = response.status == HttpStatusCode.PartialContent
            if (response.status != HttpStatusCode.OK && !isPartial) {
                error("HTTP ${response.status.value} for $url")
            }

            if (isPartial && existingBytes > 0L) {
                meter.addBytes(existingBytes)
            }

            val channel = response.bodyAsChannel()
            FileOutputStream(partFile, isPartial).use { fos ->
                while (!channel.isClosedForRead) {
                    val packet = channel.readRemaining(READ_CHUNK_BYTES.toLong())
                    while (!packet.isEmpty) {
                        val bytes = packet.readBytes()
                        fos.write(bytes)
                        meter.addBytes(bytes.size.toLong())
                        maybePublishProgress(
                            category = category,
                            itemName = itemName,
                            meter = meter,
                            completedItems = completedItems,
                            totalItems = totalItems,
                            totalBytes = totalBytes
                        )
                    }
                }
                fos.flush()
            }
        }

        if (destination.exists()) destination.delete()
        if (!partFile.renameTo(destination)) {
            partFile.copyTo(destination, overwrite = true)
            partFile.delete()
        }
    }

    private suspend fun retryDownload(maxRetries: Int = 3, block: suspend () -> Unit): Boolean {
        repeat(maxRetries) { attempt ->
            try {
                block()
                return true
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Download attempt ${attempt + 1} failed: ${e.localizedMessage}")
                if (attempt < maxRetries - 1) {
                    delay(500L * (attempt + 1))
                }
            }
        }
        return false
    }

    suspend fun notifyPlanStarted(
        categories: List<DataCategory>,
        totalBytes: Long,
        totalItems: Int
    ) {
        _progressState.update {
            it.copy(
                isRunning = true,
                isCompleted = false,
                isCancelled = false,
                errorMessage = null,
                totalBytes = totalBytes,
                totalItems = totalItems,
                completedItems = 0,
                transferredBytes = 0L
            )
        }
        sendWsSafe(WsEnvelope.PlanStarted(categories, totalBytes, totalItems))
    }

    suspend fun notifyCompleted(
        totalTransferredBytes: Long,
        durationMillis: Long,
        succeededItems: Int,
        failedItems: Int
    ) {
        _progressState.update {
            it.copy(
                isRunning = false,
                isCompleted = true,
                transferredBytes = it.totalBytes.coerceAtLeast(totalTransferredBytes),
                completedItems = succeededItems,
                speedBytesPerSec = 0L,
                etaSeconds = 0L
            )
        }
        sendWsSafe(
            WsEnvelope.Completed(
                totalTransferredBytes = totalTransferredBytes,
                durationMillis = durationMillis,
                succeededItems = succeededItems,
                failedItems = failedItems
            )
        )
        TransferForegroundService.stop(context)
    }

    suspend fun cancelTransfer(reason: String = "تم إلغاء النقل") {
        _progressState.update { it.copy(isRunning = false, isCancelled = true, errorMessage = reason) }
        sendWsSafe(WsEnvelope.Cancel(reason))
        TransferForegroundService.stop(context)
    }

    private suspend fun maybePublishProgress(
        category: DataCategory,
        itemName: String,
        meter: TransferSpeedMeter,
        completedItems: Int,
        totalItems: Int,
        totalBytes: Long
    ) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastUiNotifyMs < UI_SYNC_INTERVAL_MS) return
        lastUiNotifyMs = now

        val (speed, eta) = meter.snapshot()
        val transferred = meter.currentTransferred()

        _progressState.update {
            it.copy(
                isRunning = true,
                activeCategory = category,
                currentItemName = itemName,
                transferredBytes = transferred,
                totalBytes = totalBytes,
                completedItems = completedItems,
                totalItems = totalItems,
                speedBytesPerSec = speed,
                etaSeconds = eta
            )
        }

        val percent = if (totalBytes > 0L) ((transferred * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
        val speedMb = String.format("%.1f MB/s", speed / (1024.0 * 1024.0))
        TransferForegroundService.updateProgress(
            context = context,
            title = "جارٍ نقل ${category.displayNameAr} ($percent%)",
            subtitle = "$speedMb • $itemName",
            progress = percent
        )

        sendWsSafe(
            WsEnvelope.ProgressSync(
                activeCategory = category,
                currentItemName = itemName,
                transferredBytes = transferred,
                totalBytes = totalBytes,
                completedItems = completedItems,
                totalItems = totalItems,
                speedBytesPerSec = speed,
                etaSeconds = eta
            )
        )
    }

    private suspend fun sendWsSafe(envelope: WsEnvelope) {
        runCatching {
            val payload = TransferJson.encodeToString<WsEnvelope>(envelope)
            wsSession?.send(Frame.Text(payload))
        }
    }

    fun close() {
        wsListenerJob?.cancel()
        scope.launch {
            runCatching { wsSession?.close() }
        }
        client.close()
        scope.cancel()
        TransferForegroundService.stop(context)
    }

    companion object {
        private const val TAG = "CloneTransferClient"
        private const val PARALLEL_DOWNLOADS = 4
        private const val READ_CHUNK_BYTES = 64 * 1024 // 64KB
        private const val UI_SYNC_INTERVAL_MS = 350L
    }
}
