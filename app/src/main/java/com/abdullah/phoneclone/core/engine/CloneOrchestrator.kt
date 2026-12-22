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
import com.abdullah.phoneclone.core.server.CloneTransferClient
import com.abdullah.phoneclone.core.server.DownloadedApkResult
import com.abdullah.phoneclone.core.server.TransferSpeedMeter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

data class CategoryReport(
    val category: DataCategory,
    val succeeded: Int,
    val failed: Int
)

data class CloneFinalReport(
    val totalBytesTransferred: Long,
    val durationMillis: Long,
    val categoryReports: List<CategoryReport>,
    val pendingInstallApps: List<DownloadedApkResult>
)

class CloneOrchestrator(
    private val context: Context,
    private val client: CloneTransferClient
) {
    private val contactsRepo = ContactsRepository(context)
    private val smsRepo = SmsRepository(context)
    private val callLogRepo = CallLogRepository(context)
    private val mediaRepo = MediaRepository(context)
    val appInstaller = AppInstaller(context)

    private val workCacheDir: File
        get() = File(context.cacheDir, "phone_clone_tmp").apply { mkdirs() }

    /**
     * ينفذ خطة الاستنساخ المختارة بالكامل ويعيد التقرير التفصيلي + قائمة التطبيقات الجاهزة للتثبيت.
     */
    suspend fun executeClonePlan(
        selectedCategories: Set<DataCategory>,
        selectedApps: List<AppCatalogItem>? = null
    ): CloneFinalReport = withContext(Dispatchers.IO) {
        val reports = mutableListOf<CategoryReport>()
        val mediaQueues = linkedMapOf<DataCategory, List<MediaFileItem>>()
        val appsQueue = mutableListOf<AppCatalogItem>()

        // 1. جلب الفهارس الدقيقة للفئات المختارة لحساب الحجم الكلي والعدد بدقة
        val summary = client.fetchDeviceSummary()
        var totalBytes = 0L
        var totalItems = 0

        listOf(DataCategory.CONTACTS, DataCategory.SMS, DataCategory.CALL_LOGS).forEach { cat ->
            if (cat in selectedCategories) {
                val info = summary.categories.firstOrNull { it.category == cat }
                if (info != null && info.itemCount > 0) {
                    totalBytes += info.totalBytes.coerceAtLeast(1024L)
                    totalItems += info.itemCount
                }
            }
        }

        listOf(
            DataCategory.IMAGES,
            DataCategory.VIDEOS,
            DataCategory.AUDIO,
            DataCategory.DOCUMENTS
        ).forEach { cat ->
            if (cat in selectedCategories) {
                val catalog = client.fetchMediaCatalog(cat)
                if (catalog.isNotEmpty()) {
                    mediaQueues[cat] = catalog
                    totalBytes += catalog.sumOf { it.sizeBytes }
                    totalItems += catalog.size
                }
            }
        }

        if (DataCategory.APPS in selectedCategories) {
            val catalog = selectedApps ?: client.fetchAppCatalog()
            if (catalog.isNotEmpty()) {
                appsQueue.addAll(catalog)
                totalBytes += catalog.sumOf { it.totalSizeBytes }
                totalItems += catalog.size
            }
        }

        val meter = TransferSpeedMeter(totalBytes.coerceAtLeast(1L))
        val completedCounter = AtomicInteger(0)

        client.notifyPlanStarted(selectedCategories.toList(), totalBytes, totalItems)

        // 2. استعادة جهات الاتصال
        if (DataCategory.CONTACTS in selectedCategories) {
            val tmpFile = File(workCacheDir, "contacts.ndjson")
            runCatching {
                client.downloadExportJson(DataCategory.CONTACTS, tmpFile, meter)
                val (ok, fail) = contactsRepo.importFromFile(tmpFile)
                completedCounter.addAndGet(ok)
                reports.add(CategoryReport(DataCategory.CONTACTS, ok, fail))
            }.onFailure {
                reports.add(CategoryReport(DataCategory.CONTACTS, 0, 1))
            }
            tmpFile.delete()
        }

        // 3. استعادة الرسائل النصية
        if (DataCategory.SMS in selectedCategories) {
            val tmpFile = File(workCacheDir, "sms.ndjson")
            runCatching {
                client.downloadExportJson(DataCategory.SMS, tmpFile, meter)
                val (ok, fail) = smsRepo.importFromFile(tmpFile)
                completedCounter.addAndGet(ok)
                reports.add(CategoryReport(DataCategory.SMS, ok, fail))
            }.onFailure {
                reports.add(CategoryReport(DataCategory.SMS, 0, 1))
            }
            tmpFile.delete()
        }

        // 4. استعادة سجل المكالمات
        if (DataCategory.CALL_LOGS in selectedCategories) {
            val tmpFile = File(workCacheDir, "calllog.ndjson")
            runCatching {
                client.downloadExportJson(DataCategory.CALL_LOGS, tmpFile, meter)
                val (ok, fail) = callLogRepo.importFromFile(tmpFile)
                completedCounter.addAndGet(ok)
                reports.add(CategoryReport(DataCategory.CALL_LOGS, ok, fail))
            }.onFailure {
                reports.add(CategoryReport(DataCategory.CALL_LOGS, 0, 1))
            }
            tmpFile.delete()
        }

        // 5. تنزيل الوسائط والملفات بالتوازي مع تحديث MediaStore
        mediaQueues.forEach { (category, items) ->
            if (client.progressState.value.isCancelled) return@forEach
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
                }
            )
            reports.add(CategoryReport(category, ok, fail))
        }

        // 6. تنزيل حزم التطبيقات (APK + Split ZIP) وتجهيزها للتثبيت التفاعلي المنظّم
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
                    okApps++
                    completedCounter.incrementAndGet()
                } else {
                    failApps++
                }
            }
            reports.add(CategoryReport(DataCategory.APPS, okApps, failApps))
        }

        val totalSucceeded = reports.sumOf { it.succeeded }
        val totalFailed = reports.sumOf { it.failed }
        val duration = meter.elapsedMillis()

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
            pendingInstallApps = downloadedApps
        )
    }

    /**
     * تثبيت التطبيقات المحمّلة بالتسلسل (الوضع القياسي) مع تنظيف الملف المؤقت فور نجاح التثبيت.
     */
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
}
