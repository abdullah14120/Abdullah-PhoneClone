package com.abdullah.phoneclone.core.server

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.abdullah.phoneclone.core.network.TransferForegroundService
import com.abdullah.phoneclone.core.protocol.AppCatalogItem
import com.abdullah.phoneclone.core.protocol.BulkFilesRequest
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
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.ByteReadChannel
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
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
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

    suspend fun connectAndAuthenticate(peerName: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val session = client.webSocketSession(wsUrl)
            wsSession = session

            val myName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            val authMsg = WsEnvelope.Auth(token = token, receiverName = myName)
            session.send(Frame.Text(TransferJson.encodeToString<WsEnvelope>(authMsg)))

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
            _progressState.update { it.copy(errorMessage = "تعذّر الاتصال بالهاتف القديم") }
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
     * تنزيل ذكي ثنائي المسار (Adaptive Dual-Lane Downloader):
     * 1. الملفات الصغيرة والمتوسطة (<= 8MB): تُبث مجمّعة في دفعات عبر POST /api/files/bulk
     *    بسرعة فائقة (بدون Overhead لكل ملف) مع تراجع تلقائي لأي ملف متبقٍ عند الانقطاع.
     * 2. الملفات الكبيرة (> 8MB): تُنزّل بالتوازي (4 قنوات) عبر GET /api/file/{id}
     *    مع دعم HTTP Range + ETag لاستئناف آمن عند الانقطاع.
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
        val succeeded = AtomicInteger(0)
        val failed = AtomicInteger(0)

        val (smallFiles, largeFiles) = items.partition { it.sizeBytes <= BULK_SMALL_FILE_THRESHOLD_BYTES }
        val fallbackSingles = ConcurrentHashMap.newKeySet<MediaFileItem>()

        // المسار 1: البث المجمّع للملفات الصغيرة (فقط إذا كان العدد >= 3 للاستفادة من التجميع)
        val bulkBatches = if (smallFiles.size >= 3) {
            buildBulkBatches(smallFiles)
        } else {
            fallbackSingles.addAll(smallFiles)
            emptyList()
        }

        val bulkSemaphore = Semaphore(PARALLEL_BULK_STREAMS)
        val bulkJobs = bulkBatches.map { batch ->
            async(Dispatchers.IO) {
                bulkSemaphore.withPermit {
                    if (!isActive || _progressState.value.isCancelled) return@withPermit
                    val deliveredIds = downloadBulkFilesBatch(
                        category = category,
                        batch = batch,
                        destinationResolver = destinationResolver,
                        meter = meter,
                        completedCounter = completedCounter,
                        totalItems = totalItems,
                        totalBytes = totalBytes,
                        onFileDownloaded = { item, file ->
                            succeeded.incrementAndGet()
                            onFileDownloaded(item, file)
                        }
                    )
                    // أي ملف لم يكتمل داخل الدفعة المجمّعة يُمرّر تلقائياً للمسار الفردي مع إعادة المحاولة
                    if (!_progressState.value.isCancelled) {
                        batch.forEach { item ->
                            if (!deliveredIds.contains(item.id)) {
                                fallbackSingles.add(item)
                            }
                        }
                    }
                }
            }
        }

        // المسار 2: التنزيل الفردي المتوازي للملفات الكبيرة (مع HTTP Range + ETag)
        val singleSemaphore = Semaphore(PARALLEL_SINGLE_DOWNLOADS)
        val largeJobs = largeFiles.map { item ->
            async(Dispatchers.IO) {
                singleSemaphore.withPermit {
                    if (!isActive || _progressState.value.isCancelled) return@withPermit
                    val ok = downloadSingleMediaWithRetry(
                        category = category,
                        item = item,
                        destinationResolver = destinationResolver,
                        meter = meter,
                        completedCounter = completedCounter,
                        totalItems = totalItems,
                        totalBytes = totalBytes,
                        onFileDownloaded = onFileDownloaded
                    )
                    if (ok) succeeded.incrementAndGet() else failed.incrementAndGet()
                }
            }
        }

        bulkJobs.awaitAll()
        largeJobs.awaitAll()

        // معالجة أي ملفات صغيرة متبقية (تراجع تلقائي في حال تقطع دفعة مجمّعة)
        if (fallbackSingles.isNotEmpty() && !_progressState.value.isCancelled) {
            fallbackSingles.map { item ->
                async(Dispatchers.IO) {
                    singleSemaphore.withPermit {
                        if (!isActive || _progressState.value.isCancelled) return@withPermit
                        val ok = downloadSingleMediaWithRetry(
                            category = category,
                            item = item,
                            destinationResolver = destinationResolver,
                            meter = meter,
                            completedCounter = completedCounter,
                            totalItems = totalItems,
                            totalBytes = totalBytes,
                            onFileDownloaded = onFileDownloaded
                        )
                        if (ok) succeeded.incrementAndGet() else failed.incrementAndGet()
                    }
                }
            }.awaitAll()
        }

        val doneMsg = WsEnvelope.CategoryDone(category, succeeded.get(), failed.get())
        sendWsSafe(doneMsg)
        succeeded.get() to failed.get()
    }

    private fun buildBulkBatches(items: List<MediaFileItem>): List<List<MediaFileItem>> {
        val batches = mutableListOf<List<MediaFileItem>>()
        var current = ArrayList<MediaFileItem>(BULK_MAX_FILES_PER_BATCH)
        var currentBytes = 0L

        for (item in items) {
            if (current.isNotEmpty() &&
                (current.size >= BULK_MAX_FILES_PER_BATCH || currentBytes + item.sizeBytes > BULK_MAX_BYTES_PER_BATCH)
            ) {
                batches.add(current)
                current = ArrayList(BULK_MAX_FILES_PER_BATCH)
                currentBytes = 0L
            }
            current.add(item)
            currentBytes += item.sizeBytes
        }
        if (current.isNotEmpty()) {
            batches.add(current)
        }
        return batches
    }

    private suspend fun downloadBulkFilesBatch(
        category: DataCategory,
        batch: List<MediaFileItem>,
        destinationResolver: (MediaFileItem) -> File,
        meter: TransferSpeedMeter,
        completedCounter: AtomicInteger,
        totalItems: Int,
        totalBytes: Long,
        onFileDownloaded: suspend (MediaFileItem, File) -> Unit
    ): Set<String> {
        val byId = batch.associateBy { it.id }
        val delivered = HashSet<String>(batch.size)

        try {
            client.preparePost("$baseUrl/api/files/bulk") {
                header(CloneHttpServer.HEADER_AUTH_TOKEN, token)
                contentType(ContentType.Application.Json)
                setBody(BulkFilesRequest(batch.map { it.id }))
            }.execute { response ->
                if (response.status != HttpStatusCode.OK) {
                    error("Bulk HTTP ${response.status.value}")
                }
                val channel = response.bodyAsChannel()
                val magic = channel.readBigEndianInt()
                if (magic != CloneHttpServer.BULK_STREAM_MAGIC) {
                    error("Invalid bulk stream magic: 0x${magic.toString(16)}")
                }
                val count = channel.readBigEndianInt()
                val copyBuf = ByteArray(BULK_READ_BUFFER_BYTES)

                repeat(count) {
                    if (_progressState.value.isCancelled) return@execute
                    val idLen = channel.readBigEndianInt()
                    if (idLen <= 0 || idLen > 4096) error("Invalid idLen=$idLen")
                    val idBytes = ByteArray(idLen)
                    channel.readExactBytes(idBytes, idLen)
                    val fileId = String(idBytes, Charsets.UTF_8)
                    val fileSize = channel.readBigEndianLong()

                    val item = byId[fileId]
                    if (fileSize < 0L || item == null) {
                        if (fileSize > 0L) {
                            channel.discardExactBytes(fileSize, copyBuf)
                        }
                        return@repeat
                    }

                    val destination = destinationResolver(item)
                    destination.parentFile?.mkdirs()
                    val partFile = File(destination.parentFile, "${destination.name}.part")

                    var remaining = fileSize
                    BufferedOutputStream(FileOutputStream(partFile, false), DISK_WRITE_BUFFER_BYTES).use { out ->
                        while (remaining > 0L) {
                            val toRead = minOf(copyBuf.size.toLong(), remaining).toInt()
                            val n = channel.readAvailable(copyBuf, 0, toRead)
                            if (n < 0) throw EOFException("Bulk stream truncated at $fileId")
                            if (n == 0) continue
                            out.write(copyBuf, 0, n)
                            remaining -= n.toLong()
                            meter.addBytes(n.toLong())
                            maybePublishProgress(
                                category = category,
                                itemName = item.displayName,
                                meter = meter,
                                completedItems = completedCounter.get(),
                                totalItems = totalItems,
                                totalBytes = totalBytes
                            )
                        }
                        out.flush()
                    }

                    promotePartFile(partFile, destination)
                    runCatching { destination.setLastModified(item.lastModifiedMillis) }
                    delivered.add(item.id)
                    completedCounter.incrementAndGet()
                    onFileDownloaded(item, destination)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "Bulk batch stream interrupted (${delivered.size}/${batch.size}): ${e.localizedMessage}")
        }

        return delivered
    }

    private suspend fun downloadSingleMediaWithRetry(
        category: DataCategory,
        item: MediaFileItem,
        destinationResolver: (MediaFileItem) -> File,
        meter: TransferSpeedMeter,
        completedCounter: AtomicInteger,
        totalItems: Int,
        totalBytes: Long,
        onFileDownloaded: suspend (MediaFileItem, File) -> Unit
    ): Boolean {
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
            completedCounter.incrementAndGet()
            onFileDownloaded(item, finalFile)
        }
        return success
    }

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
        val etagFile = File(destination.parentFile, "${destination.name}.etag")

        val existingBytes = if (supportResume && partFile.exists()) partFile.length() else 0L
        val savedEtag = if (existingBytes > 0L && etagFile.exists()) {
            runCatching { etagFile.readText(Charsets.UTF_8).trim() }.getOrNull()
        } else {
            null
        }

        var restartFromZero = false

        client.prepareGet(url) {
            header(CloneHttpServer.HEADER_AUTH_TOKEN, token)
            if (existingBytes > 0L) {
                header(HttpHeaders.Range, "bytes=$existingBytes-")
                if (!savedEtag.isNullOrBlank()) {
                    header(CloneHttpServer.HEADER_EXPECTED_ETAG, savedEtag)
                }
            }
        }.execute { response ->
            if (response.status == HttpStatusCode.PreconditionFailed) {
                // الملف تغيّر على الهاتف القديم: احذف الجزء القديم وأعد التنزيل نظيفاً
                partFile.delete()
                etagFile.delete()
                restartFromZero = true
                return@execute
            }

            val isPartial = response.status == HttpStatusCode.PartialContent
            if (response.status != HttpStatusCode.OK && !isPartial) {
                error("HTTP ${response.status.value} for $url")
            }

            val serverEtag = response.headers[HttpHeaders.ETag]
            if (supportResume && !serverEtag.isNullOrBlank()) {
                runCatching { etagFile.writeText(serverEtag, Charsets.UTF_8) }
            }

            if (isPartial && existingBytes > 0L) {
                meter.addBytes(existingBytes)
            }

            val channel = response.bodyAsChannel()
            val copyBuf = ByteArray(SINGLE_READ_BUFFER_BYTES)
            BufferedOutputStream(FileOutputStream(partFile, isPartial), DISK_WRITE_BUFFER_BYTES).use { fos ->
                while (!channel.isClosedForRead) {
                    val n = channel.readAvailable(copyBuf, 0, copyBuf.size)
                    if (n < 0) break
                    if (n == 0) continue
                    fos.write(copyBuf, 0, n)
                    meter.addBytes(n.toLong())
                    maybePublishProgress(
                        category = category,
                        itemName = itemName,
                        meter = meter,
                        completedItems = completedItems,
                        totalItems = totalItems,
                        totalBytes = totalBytes
                    )
                }
                fos.flush()
            }
        }

        if (restartFromZero) {
            downloadStreamToFile(
                url = url,
                destination = destination,
                supportResume = false,
                meter = meter,
                category = category,
                itemName = itemName,
                completedItems = completedItems,
                totalItems = totalItems,
                totalBytes = totalBytes
            )
            return
        }

        etagFile.delete()
        promotePartFile(partFile, destination)
    }

    private fun promotePartFile(partFile: File, destination: File) {
        if (destination.exists()) destination.delete()
        if (!partFile.renameTo(destination)) {
            partFile.copyTo(destination, overwrite = true)
            partFile.delete()
        }
    }

    private suspend fun ByteReadChannel.readExactBytes(dst: ByteArray, length: Int) {
        var offset = 0
        while (offset < length) {
            val n = readAvailable(dst, offset, length - offset)
            if (n < 0) throw EOFException("Unexpected EOF while reading $length bytes (got $offset)")
            offset += n
        }
    }

    private suspend fun ByteReadChannel.readBigEndianInt(): Int {
        val buf = ByteArray(4)
        readExactBytes(buf, 4)
        return ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN).int
    }

    private suspend fun ByteReadChannel.readBigEndianLong(): Long {
        val buf = ByteArray(8)
        readExactBytes(buf, 8)
        return ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN).long
    }

    private suspend fun ByteReadChannel.discardExactBytes(count: Long, scratch: ByteArray) {
        var remaining = count
        while (remaining > 0L) {
            val toRead = minOf(scratch.size.toLong(), remaining).toInt()
            val n = readAvailable(scratch, 0, toRead)
            if (n < 0) throw EOFException("Unexpected EOF while skipping bytes")
            remaining -= n.toLong()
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

    suspend fun cancelTransfer(reason: String = "تم الإلغاء") {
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
        val speedMb = String.format(Locale.US, "%.1f MB/s", speed / (1024.0 * 1024.0))
        TransferForegroundService.updateProgress(
            context = context,
            title = "${category.displayNameAr} ($percent%)",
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
        private const val PARALLEL_SINGLE_DOWNLOADS = 4
        private const val PARALLEL_BULK_STREAMS = 2

        // تجميع الملفات <= 8MB في دفعات (حتى 64 ملفاً أو 48MB لكل دفعة)
        private const val BULK_SMALL_FILE_THRESHOLD_BYTES = 8L * 1024L * 1024L
        private const val BULK_MAX_FILES_PER_BATCH = 64
        private const val BULK_MAX_BYTES_PER_BATCH = 48L * 1024L * 1024L

        // أحجام مخازن القراءة والكتابة العالية (متوافقة مع 512KB في الخادم)
        private const val SINGLE_READ_BUFFER_BYTES = 256 * 1024
        private const val BULK_READ_BUFFER_BYTES = 256 * 1024
        private const val DISK_WRITE_BUFFER_BYTES = 256 * 1024

        private const val UI_SYNC_INTERVAL_MS = 350L
    }
}
