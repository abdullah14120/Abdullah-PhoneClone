package com.abdullah.phoneclone.core.engine

import android.content.Context
import android.content.Intent
import com.abdullah.phoneclone.core.data.CallLogRepository
import com.abdullah.phoneclone.core.data.ContactsRepository
import com.abdullah.phoneclone.core.data.MediaRepository
import com.abdullah.phoneclone.core.data.SmsRepository
import com.abdullah.phoneclone.core.db.CompletedItemType
import com.abdullah.phoneclone.core.db.SessionStatus
import com.abdullah.phoneclone.core.installer.AppInstaller
import com.abdullah.phoneclone.core.installer.InstallOutcome
import com.abdullah.phoneclone.core.protocol.AppCatalogItem
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.protocol.MediaFileItem
import com.abdullah.phoneclone.core.resume.IncrementalComparator
import com.abdullah.phoneclone.core.resume.TransferCheckpoint
import com.abdullah.phoneclone.core.resume.TransferCheckpointStore
import com.abdullah.phoneclone.core.server.CloneTransferClient
import com.abdullah.phoneclone.core.server.DownloadedApkResult
import com.abdullah.phoneclone.core.server.TransferSpeedMeter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class CategoryReport(
    val category: DataCategory,
    val succeeded: Int,
    val failed: Int,
    val skipped: Int = 0
)

data class CloneFinalReport(
    val sessionId: String = "",
    val totalBytesTransferred: Long,
    val durationMillis: Long,
    val categoryReports: List<CategoryReport>,
    val pendingInstallApps: List<DownloadedApkResult>,
    val skippedDuplicatesCount: Int = 0,
    val skippedDuplicatesBytes: Long = 0L,
    val failedMediaItems: List<MediaFileItem> = emptyList(),
    val failedApps: List<AppCatalogItem> = emptyList()
) {
    val totalFailedCount: Int
        get() = failedMediaItems.size + failedApps.size
}

class CloneOrchestrator(
    private val context: Context,
    private val client: CloneTransferClient
) {
    private val contactsRepo = ContactsRepository(context)
    private val smsRepo = SmsRepository(context)
    private val callLogRepo = CallLogRepository(context)
    private val mediaRepo = MediaRepository(context)
    private val comparator = IncrementalComparator(context)
    private val checkpointStore = TransferCheckpointStore(context)
    val appInstaller = AppInstaller(context)

    private val workCacheDir: File
        get() = File(context.cacheDir, "phone_clone_tmp").apply { mkdirs() }

    /**
     * ينفذ خطة الاستنساخ مع قاعدة بيانات Room:
     * - إدراج دفعي للملفات المكتملة في SQLite كل 20 ملفاً لتفادي أي عبء I/O
     * - مقارنة تزايدية فورية + استئناف تلقائي + توثيق دائم في سجل النقل
     */
    suspend fun executeClonePlan(
        selectedCategories: Set<DataCategory>,
        selectedApps: List<AppCatalogItem>? = null,
        resumeCheckpoint: TransferCheckpoint? = null,
        skipExistingDuplicates: Boolean = true,
        connectionModeName: String = "WIFI"
    ): CloneFinalReport = withContext(Dispatchers.IO) {
        val summary = client.fetchDeviceSummary()
        val deviceKey = TransferCheckpointStore.deviceKey(summary)
        val sessionId = resumeCheckpoint?.sessionId ?: TransferCheckpointStore.newSessionId()
        val startedAt = System.currentTimeMillis()

        val completedCategories = resumeCheckpoint?.completedCategories?.toMutableSet() ?: mutableSetOf()
        val completedFileIds = ConcurrentHashMap.newKeySet<String>().apply {
            resumeCheckpoint?.completedFileIds?.let(::addAll)
        }
        val completedAppPackages = resumeCheckpoint?.completedAppPackages?.toMutableSet() ?: mutableSetOf()

        val reports = mutableListOf<CategoryReport>()
        val mediaQueues = linkedMapOf<DataCategory, List<MediaFileItem>>()
        val appsQueue = mutableListOf<AppCatalogItem>()

        var totalBytes = 0L
        var totalItems = 0
        var totalSkippedCount = 0
        var totalSkippedBytes = 0L

        // 1. البيانات المنظمة
        listOf(DataCategory.CONTACTS, DataCategory.SMS, DataCategory.CALL_LOGS).forEach { cat ->
            if (cat in selectedCategories && cat !in completedCategories) {
                val info = summary.categories.firstOrNull { it.category == cat }
                if (info != null && info.itemCount > 0) {
                    totalBytes += info.totalBytes.coerceAtLeast(1024L)
                    totalItems += info.itemCount
                }
            }
        }

        // 2. المقارنة التزايدية للوسائط والمستندات
        listOf(
            DataCategory.IMAGES,
            DataCategory.VIDEOS,
            DataCategory.AUDIO,
            DataCategory.DOCUMENTS
        ).forEach { cat ->
            if (cat in selectedCategories) {
                val rawCatalog = client.fetchMediaCatalog(cat)
                val diff = comparator.filterMedia(
                    items = rawCatalog,
                    completedFileIds = completedFileIds,
                    skipExistingOnDisk = skipExistingDuplicates
                )
                totalSkippedCount += diff.skippedCount
                totalSkippedBytes += diff.skippedBytes

                if (diff.toDownload.isNotEmpty()) {
                    mediaQueues[cat] = diff.toDownload
                    totalBytes += diff.toDownload.sumOf { it.sizeBytes }
                    totalItems += diff.toDownload.size
                } else if (rawCatalog.isNotEmpty()) {
                    completedCategories.add(cat)
                    reports.add(CategoryReport(cat, succeeded = 0, failed = 0, skipped = diff.skippedCount))
                }
            }
        }

        // 3. المقارنة التزايدية للتطبيقات
        val rawSelectedApps = if (DataCategory.APPS in selectedCategories) {
            selectedApps ?: client.fetchAppCatalog()
        } else {
            emptyList()
        }
        if (rawSelectedApps.isNotEmpty()) {
            val appDiff = comparator.filterApps(
                apps = rawSelectedApps,
                completedPackages = completedAppPackages,
                skipAlreadyInstalled = skipExistingDuplicates
            )
            totalSkippedCount += appDiff.skippedCount
            totalSkippedBytes += appDiff.skippedBytes

            if (appDiff.toDownload.isNotEmpty()) {
                appsQueue.addAll(appDiff.toDownload)
                totalBytes += appDiff.toDownload.sumOf { it.totalSizeBytes }
                totalItems += appDiff.toDownload.size
            } else {
                completedCategories.add(DataCategory.APPS)
                reports.add(CategoryReport(DataCategory.APPS, succeeded = 0, failed = 0, skipped = appDiff.skippedCount))
            }
        }

        val failedMedia = mutableListOf<MediaFileItem>()
        val failedApps = mutableListOf<AppCatalogItem>()
        val meter = TransferSpeedMeter(totalBytes.coerceAtLeast(1L))
        val completedCounter = AtomicInteger(0)

        suspend fun persistSession(status: String, isResumable: Boolean) {
            checkpointStore.upsertSessionSnapshot(
                sessionId = sessionId,
                deviceKey = deviceKey,
                peerDeviceName = summary.deviceName,
                role = "RECEIVER",
                connectionMode = connectionModeName,
                status = status,
                isResumable = isResumable,
                selectedCategories = selectedCategories,
                selectedAppPackages = rawSelectedApps.map { it.packageName }.toSet(),
                completedCategories = completedCategories.toSet(),
                failedMediaItems = failedMedia.toList(),
                failedApps = failedApps.toList(),
                totalBytesTransferred = meter.currentTransferred(),
                totalItemsSucceeded = completedCounter.get(),
                totalItemsFailed = failedMedia.size + failedApps.size,
                skippedDuplicatesCount = totalSkippedCount,
                skippedDuplicatesBytes = totalSkippedBytes,
                durationMillis = meter.elapsedMillis(),
                startedAtMillis = startedAt
            )
        }

        client.notifyPlanStarted(selectedCategories.toList(), totalBytes, totalItems)
        persistSession(SessionStatus.IN_PROGRESS, isResumable = true)

        // 4. جهات الاتصال
        if (DataCategory.CONTACTS in selectedCategories && DataCategory.CONTACTS !in completedCategories) {
            val tmpFile = File(workCacheDir, "contacts.ndjson")
            runCatching {
                client.downloadExportJson(DataCategory.CONTACTS, tmpFile, meter)
                val (ok, fail) = contactsRepo.importFromFile(tmpFile)
                completedCounter.addAndGet(ok)
                if (fail == 0) completedCategories.add(DataCategory.CONTACTS)
                reports.add(CategoryReport(DataCategory.CONTACTS, ok, fail))
            }.onFailure {
                reports.add(CategoryReport(DataCategory.CONTACTS, 0, 1))
            }
            tmpFile.delete()
            persistSession(SessionStatus.IN_PROGRESS, isResumable = true)
        }

        // 5. الرسائل النصية
        if (DataCategory.SMS in selectedCategories && DataCategory.SMS !in completedCategories) {
            val tmpFile = File(workCacheDir, "sms.ndjson")
            runCatching {
                client.downloadExportJson(DataCategory.SMS, tmpFile, meter)
                val (ok, fail) = smsRepo.importFromFile(tmpFile)
                completedCounter.addAndGet(ok)
                if (fail == 0) completedCategories.add(DataCategory.SMS)
                reports.add(CategoryReport(DataCategory.SMS, ok, fail))
            }.onFailure {
                reports.add(CategoryReport(DataCategory.SMS, 0, 1))
            }
            tmpFile.delete()
            persistSession(SessionStatus.IN_PROGRESS, isResumable = true)
        }

        // 6. سجل المكالمات
        if (DataCategory.CALL_LOGS in selectedCategories && DataCategory.CALL_LOGS !in completedCategories) {
            val tmpFile = File(workCacheDir, "calllog.ndjson")
            runCatching {
                client.downloadExportJson(DataCategory.CALL_LOGS, tmpFile, meter)
                val (ok, fail) = callLogRepo.importFromFile(tmpFile)
                completedCounter.addAndGet(ok)
                if (fail == 0) completedCategories.add(DataCategory.CALL_LOGS)
                reports.add(CategoryReport(DataCategory.CALL_LOGS, ok, fail))
            }.onFailure {
                reports.add(CategoryReport(DataCategory.CALL_LOGS, 0, 1))
            }
            tmpFile.delete()
            persistSession(SessionStatus.IN_PROGRESS, isResumable = true)
        }

        // 7. الوسائط والملفات مع إدراج دفعي سريع في Room SQLite
        val batchMutex = Mutex()
        val pendingDbBatch = ArrayList<Pair<String, Long>>(DB_BATCH_FLUSH_SIZE)

        suspend fun flushMediaDbBatch(force: Boolean) {
            val toWrite: List<Pair<String, Long>> = batchMutex.withLock {
                if (pendingDbBatch.isEmpty() || (!force && pendingDbBatch.size < DB_BATCH_FLUSH_SIZE)) {
                    emptyList()
                } else {
                    pendingDbBatch.toList().also { pendingDbBatch.clear() }
                }
            }
            if (toWrite.isNotEmpty()) {
                checkpointStore.markItemsCompletedBatch(deviceKey, CompletedItemType.MEDIA, toWrite)
                persistSession(SessionStatus.IN_PROGRESS, isResumable = true)
            }
        }

        mediaQueues.forEach { (category, items) ->
            if (client.progressState.value.isCancelled) return@forEach
            val succeededInCategory = ConcurrentHashMap.newKeySet<String>()

            val (ok, fail) = client.downloadMediaBatch(
                category = category,
                items = items,
                destinationResolver = { mediaRepo.buildDestinationFile(it) },
                meter = meter,
                completedCounter = completedCounter,
                totalItems = totalItems,
                totalBytes = totalBytes,
                onFileDownloaded = { item, file ->
                    mediaRepo.notifyMediaScanner(file, item.mimeType)
                    succeededInCategory.add(item.id)
                    completedFileIds.add(item.id)
                    batchMutex.withLock {
                        pendingDbBatch.add(item.id to item.sizeBytes)
                    }
                    flushMediaDbBatch(force = false)
                }
            )
            flushMediaDbBatch(force = true)

            if (!client.progressState.value.isCancelled) {
                val categoryFailed = items.filter { it.id !in succeededInCategory }
                failedMedia.addAll(categoryFailed)
                if (categoryFailed.isEmpty()) {
                    completedCategories.add(category)
                }
            }
            reports.add(CategoryReport(category, ok, fail))
            persistSession(SessionStatus.IN_PROGRESS, isResumable = true)
        }

        // 8. تنزيل حزم التطبيقات (APK + Split ZIP)
        val downloadedApps = mutableListOf<DownloadedApkResult>()
        if (appsQueue.isNotEmpty() && !client.progressState.value.isCancelled) {
            val apkDir = File(workCacheDir, "apks").apply { mkdirs() }
            var okApps = 0
            var failApps = 0
            for (app in appsQueue) {
                if (client.progressState.value.isCancelled) break
                val downloaded = client.downloadAppBundle(
                    item = app,
                    cacheDir = apkDir,
                    meter = meter,
                    completedItems = completedCounter.get(),
                    totalItems = totalItems,
                    totalBytes = totalBytes
                )
                if (downloaded != null) {
                    downloadedApps.add(downloaded)
                    completedAppPackages.add(app.packageName)
                    checkpointStore.markItemsCompletedBatch(
                        deviceKey = deviceKey,
                        itemType = CompletedItemType.APP,
                        items = listOf(app.packageName to app.totalSizeBytes)
                    )
                    okApps++
                    completedCounter.incrementAndGet()
                } else {
                    failedApps.add(app)
                    failApps++
                }
                persistSession(SessionStatus.IN_PROGRESS, isResumable = true)
            }
            if (failApps == 0 && !client.progressState.value.isCancelled) {
                completedCategories.add(DataCategory.APPS)
            }
            reports.add(CategoryReport(DataCategory.APPS, okApps, failApps))
        }

        val totalSucceeded = reports.sumOf { it.succeeded }
        val totalFailed = reports.sumOf { it.failed }
        val duration = meter.elapsedMillis()
        val wasCancelled = client.progressState.value.isCancelled

        val finalStatus = when {
            wasCancelled -> SessionStatus.CANCELLED
            failedMedia.isEmpty() && failedApps.isEmpty() -> SessionStatus.COMPLETED
            else -> SessionStatus.PARTIAL
        }
        val keepResumable = finalStatus != SessionStatus.COMPLETED

        persistSession(finalStatus, isResumable = keepResumable)
        if (!keepResumable) {
            checkpointStore.clearResumableForDevice(deviceKey)
        }

        client.notifyCompleted(
            totalTransferredBytes = meter.currentTransferred(),
            durationMillis = duration,
            succeededItems = totalSucceeded,
            failedItems = totalFailed
        )

        CloneFinalReport(
            sessionId = sessionId,
            totalBytesTransferred = meter.currentTransferred(),
            durationMillis = duration,
            categoryReports = reports,
            pendingInstallApps = downloadedApps,
            skippedDuplicatesCount = totalSkippedCount,
            skippedDuplicatesBytes = totalSkippedBytes,
            failedMediaItems = failedMedia,
            failedApps = failedApps
        )
    }

    /**
     * إعادة محاولة نقل العناصر الفاشلة فقط وتحديث سجل الجلسة في Room.
     */
    suspend fun retryFailedOnly(
        previousReport: CloneFinalReport,
        connectionModeName: String = "WIFI"
    ): CloneFinalReport = withContext(Dispatchers.IO) {
        val summary = client.fetchDeviceSummary()
        val deviceKey = TransferCheckpointStore.deviceKey(summary)

        val retryMediaByCategory = previousReport.failedMediaItems.groupBy { it.category }
        val retryApps = previousReport.failedApps

        val totalBytes = previousReport.failedMediaItems.sumOf { it.sizeBytes } +
            retryApps.sumOf { it.totalSizeBytes }
        val totalItems = previousReport.failedMediaItems.size + retryApps.size

        val meter = TransferSpeedMeter(totalBytes.coerceAtLeast(1L))
        val completedCounter = AtomicInteger(0)
        client.notifyPlanStarted(retryMediaByCategory.keys.toList(), totalBytes, totalItems)

        val remainingFailedMedia = mutableListOf<MediaFileItem>()
        val remainingFailedApps = mutableListOf<AppCatalogItem>()
        val newlyDownloadedApps = mutableListOf<DownloadedApkResult>()
        val retrySuccessPerCat = mutableMapOf<DataCategory, Int>()

        retryMediaByCategory.forEach { (category, items) ->
            if (client.progressState.value.isCancelled) return@forEach
            val succeededItems = ConcurrentHashMap<String, Long>()
            val (ok, _) = client.downloadMediaBatch(
                category = category,
                items = items,
                destinationResolver = { mediaRepo.buildDestinationFile(it) },
                meter = meter,
                completedCounter = completedCounter,
                totalItems = totalItems,
                totalBytes = totalBytes,
                onFileDownloaded = { item, file ->
                    mediaRepo.notifyMediaScanner(file, item.mimeType)
                    succeededItems[item.id] = item.sizeBytes
                }
            )
            if (succeededItems.isNotEmpty()) {
                checkpointStore.markItemsCompletedBatch(
                    deviceKey,
                    CompletedItemType.MEDIA,
                    succeededItems.entries.map { it.key to it.value }
                )
            }
            retrySuccessPerCat[category] = ok
            remainingFailedMedia.addAll(items.filter { !succeededItems.containsKey(it.id) })
        }

        if (retryApps.isNotEmpty() && !client.progressState.value.isCancelled) {
            val apkDir = File(workCacheDir, "apks").apply { mkdirs() }
            var okApps = 0
            for (app in retryApps) {
                if (client.progressState.value.isCancelled) break
                val downloaded = client.downloadAppBundle(
                    item = app,
                    cacheDir = apkDir,
                    meter = meter,
                    completedItems = completedCounter.get(),
                    totalItems = totalItems,
                    totalBytes = totalBytes
                )
                if (downloaded != null) {
                    newlyDownloadedApps.add(downloaded)
                    checkpointStore.markItemsCompletedBatch(
                        deviceKey,
                        CompletedItemType.APP,
                        listOf(app.packageName to app.totalSizeBytes)
                    )
                    okApps++
                    completedCounter.incrementAndGet()
                } else {
                    remainingFailedApps.add(app)
                }
            }
            retrySuccessPerCat[DataCategory.APPS] = okApps
        }

        val mergedReports = previousReport.categoryReports.map { old ->
            val addedOk = retrySuccessPerCat[old.category] ?: 0
            val newFailed = when (old.category) {
                DataCategory.APPS -> remainingFailedApps.size
                else -> remainingFailedMedia.count { it.category == old.category }
            }
            old.copy(
                succeeded = old.succeeded + addedOk,
                failed = newFailed
            )
        }

        val totalTransferred = previousReport.totalBytesTransferred + meter.currentTransferred()
        val totalDuration = previousReport.durationMillis + meter.elapsedMillis()
        val allCleared = remainingFailedMedia.isEmpty() && remainingFailedApps.isEmpty()

        val sessionId = previousReport.sessionId.ifBlank { TransferCheckpointStore.newSessionId() }
        checkpointStore.upsertSessionSnapshot(
            sessionId = sessionId,
            deviceKey = deviceKey,
            peerDeviceName = summary.deviceName,
            role = "RECEIVER",
            connectionMode = connectionModeName,
            status = if (allCleared) SessionStatus.COMPLETED else SessionStatus.PARTIAL,
            isResumable = !allCleared,
            selectedCategories = mergedReports.map { it.category }.toSet(),
            selectedAppPackages = emptySet(),
            completedCategories = mergedReports.filter { it.failed == 0 }.map { it.category }.toSet(),
            failedMediaItems = remainingFailedMedia,
            failedApps = remainingFailedApps,
            totalBytesTransferred = totalTransferred,
            totalItemsSucceeded = mergedReports.sumOf { it.succeeded },
            totalItemsFailed = remainingFailedMedia.size + remainingFailedApps.size,
            skippedDuplicatesCount = previousReport.skippedDuplicatesCount,
            skippedDuplicatesBytes = previousReport.skippedDuplicatesBytes,
            durationMillis = totalDuration,
            startedAtMillis = System.currentTimeMillis() - totalDuration
        )
        if (allCleared) {
            checkpointStore.clearResumableForDevice(deviceKey)
        }

        client.notifyCompleted(
            totalTransferredBytes = totalTransferred,
            durationMillis = totalDuration,
            succeededItems = mergedReports.sumOf { it.succeeded },
            failedItems = remainingFailedMedia.size + remainingFailedApps.size
        )

        previousReport.copy(
            sessionId = sessionId,
            totalBytesTransferred = totalTransferred,
            durationMillis = totalDuration,
            categoryReports = mergedReports,
            pendingInstallApps = previousReport.pendingInstallApps + newlyDownloadedApps,
            failedMediaItems = remainingFailedMedia,
            failedApps = remainingFailedApps
        )
    }

    suspend fun installDownloadedApp(
        bundle: DownloadedApkResult,
        onConfirmIntent: (Intent) -> Unit
    ): InstallOutcome {
        val outcome = appInstaller.installApp(
            apkOrSplitZip = bundle.fileOrDir,
            isSplitZip = bundle.isSplitZip,
            onUserConfirmationRequired = onConfirmIntent
        )
        if (outcome is InstallOutcome.Installed) {
            runCatching { bundle.fileOrDir.delete() }
        }
        return outcome
    }

    fun cleanupTempFiles() {
        runCatching { workCacheDir.deleteRecursively() }
    }

    companion object {
        private const val DB_BATCH_FLUSH_SIZE = 20
    }
}
