package com.abdullah.phoneclone.core.engine

import android.content.Context
import android.content.Intent
import com.abdullah.phoneclone.core.data.CallLogRepository
import com.abdullah.phoneclone.core.data.ContactsRepository
import com.abdullah.phoneclone.core.data.MediaRepository
import com.abdullah.phoneclone.core.data.SmsRepository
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
     * ينفذ خطة الاستنساخ مع دعم:
     * 1. الاستئناف الذكي من نقطة الانقطاع (Resume Checkpoint).
     * 2. المقارنة التزايدية وتخطي المكررات (Incremental Sync).
     * 3. تسجيل العناصر الفاشلة لإعادة محاولتها منفردة دون إعادة النقل الكامل.
     */
    suspend fun executeClonePlan(
        selectedCategories: Set<DataCategory>,
        selectedApps: List<AppCatalogItem>? = null,
        resumeCheckpoint: TransferCheckpoint? = null,
        skipExistingDuplicates: Boolean = true
    ): CloneFinalReport = withContext(Dispatchers.IO) {
        val summary = client.fetchDeviceSummary()
        val deviceKey = TransferCheckpointStore.deviceKey(summary)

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

        // 1. فحص البيانات المنظمة
        listOf(DataCategory.CONTACTS, DataCategory.SMS, DataCategory.CALL_LOGS).forEach { cat ->
            if (cat in selectedCategories && cat !in completedCategories) {
                val info = summary.categories.firstOrNull { it.category == cat }
                if (info != null && info.itemCount > 0) {
                    totalBytes += info.totalBytes.coerceAtLeast(1024L)
                    totalItems += info.itemCount
                }
            }
        }

        // 2. فحص ومقارنة الوسائط والملفات تزايدياً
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

        // 3. فحص ومقارنة التطبيقات تزايدياً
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

        fun persistCheckpoint(transferredBytes: Long) {
            checkpointStore.save(
                TransferCheckpoint(
                    deviceKey = deviceKey,
                    deviceName = summary.deviceName,
                    selectedCategories = selectedCategories,
                    selectedAppPackages = rawSelectedApps.map { it.packageName }.toSet(),
                    completedCategories = completedCategories.toSet(),
                    completedFileIds = completedFileIds.toSet(),
                    completedAppPackages = completedAppPackages.toSet(),
                    failedMediaItems = failedMedia.toList(),
                    failedApps = failedApps.toList(),
                    transferredBytes = transferredBytes
                )
            )
        }

        val meter = TransferSpeedMeter(totalBytes.coerceAtLeast(1L))
        val completedCounter = AtomicInteger(0)
        client.notifyPlanStarted(selectedCategories.toList(), totalBytes, totalItems)
        persistCheckpoint(0L)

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
            persistCheckpoint(meter.currentTransferred())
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
            persistCheckpoint(meter.currentTransferred())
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
            persistCheckpoint(meter.currentTransferred())
        }

        // 7. الوسائط والملفات بالتوازي + حفظ نقطة الاستئناف كل 12 ملفاً
        mediaQueues.forEach { (category, items) ->
            if (client.progressState.value.isCancelled) return@forEach
            val succeededInCategory = ConcurrentHashMap.newKeySet<String>()
            val flushCounter = AtomicInteger(0)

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
                    if (flushCounter.incrementAndGet() % CHECKPOINT_FLUSH_INTERVAL == 0) {
                        persistCheckpoint(meter.currentTransferred())
                    }
                }
            )

            if (!client.progressState.value.isCancelled) {
                val categoryFailed = items.filter { it.id !in succeededInCategory }
                failedMedia.addAll(categoryFailed)
                if (categoryFailed.isEmpty()) {
                    completedCategories.add(category)
                }
            }
            reports.add(CategoryReport(category, ok, fail))
            persistCheckpoint(meter.currentTransferred())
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
                    okApps++
                    completedCounter.incrementAndGet()
                } else {
                    failedApps.add(app)
                    failApps++
                }
                persistCheckpoint(meter.currentTransferred())
            }
            if (failApps == 0 && !client.progressState.value.isCancelled) {
                completedCategories.add(DataCategory.APPS)
            }
            reports.add(CategoryReport(DataCategory.APPS, okApps, failApps))
        }

        val totalSucceeded = reports.sumOf { it.succeeded }
        val totalFailed = reports.sumOf { it.failed }
        val duration = meter.elapsedMillis()

        // إذا اكتملت كل العناصر دون فشل أو إلغاء ننظف نقطة الاستئناف تلقائياً
        if (!client.progressState.value.isCancelled && failedMedia.isEmpty() && failedApps.isEmpty()) {
            checkpointStore.clear(deviceKey)
        } else {
            persistCheckpoint(meter.currentTransferred())
        }

        client.notifyCompleted(
            totalTransferredBytes = meter.currentTransferred(),
            durationMillis = duration,
            succeededItems = totalSucceeded,
            failedItems = totalFailed
        )

        CloneFinalReport(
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
     * إعادة محاولة نقل العناصر الفاشلة فقط (مع استئناف أي ملفات .part عبر HTTP Range).
     */
    suspend fun retryFailedOnly(
        previousReport: CloneFinalReport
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
            val succeededIds = ConcurrentHashMap.newKeySet<String>()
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
                    succeededIds.add(item.id)
                }
            )
            retrySuccessPerCat[category] = ok
            remainingFailedMedia.addAll(items.filter { it.id !in succeededIds })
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

        if (remainingFailedMedia.isEmpty() && remainingFailedApps.isEmpty()) {
            checkpointStore.clear(deviceKey)
        }

        val totalTransferred = previousReport.totalBytesTransferred + meter.currentTransferred()
        val totalDuration = previousReport.durationMillis + meter.elapsedMillis()

        client.notifyCompleted(
            totalTransferredBytes = totalTransferred,
            durationMillis = totalDuration,
            succeededItems = mergedReports.sumOf { it.succeeded },
            failedItems = remainingFailedMedia.size + remainingFailedApps.size
        )

        previousReport.copy(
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
        private const val CHECKPOINT_FLUSH_INTERVAL = 12
    }
}
