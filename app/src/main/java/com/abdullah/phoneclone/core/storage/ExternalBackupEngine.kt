package com.abdullah.phoneclone.core.storage

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.abdullah.phoneclone.core.data.CallLogRepository
import com.abdullah.phoneclone.core.data.ContactsRepository
import com.abdullah.phoneclone.core.data.LocalDataSourceProvider
import com.abdullah.phoneclone.core.data.MediaRepository
import com.abdullah.phoneclone.core.data.SmsRepository
import com.abdullah.phoneclone.core.db.SessionStatus
import com.abdullah.phoneclone.core.engine.CategoryReport
import com.abdullah.phoneclone.core.engine.CloneFinalReport
import com.abdullah.phoneclone.core.network.TransferForegroundService
import com.abdullah.phoneclone.core.protocol.AppCatalogItem
import com.abdullah.phoneclone.core.protocol.CategorySummary
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.protocol.MediaFileItem
import com.abdullah.phoneclone.core.protocol.TransferJson
import com.abdullah.phoneclone.core.protocol.TransferProgressState
import com.abdullah.phoneclone.core.resume.IncrementalComparator
import com.abdullah.phoneclone.core.resume.TransferCheckpointStore
import com.abdullah.phoneclone.core.server.DownloadedApkResult
import com.abdullah.phoneclone.core.server.TransferSpeedMeter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * محرك النسخ الاحتياطي والاستعادة على بطاقة SD وفلاشة USB OTG:
 * - يستخدم مخازن نسخ 512KB لتحقيق أقصى سرعة قراءة/كتابة على الفلاشة.
 * - يدعم كل أنواع البيانات (جهات الاتصال، الرسائل، المكالمات، الصور، الفيديوهات، الصوتيات، المستندات، والتطبيقات مع Split APKs).
 * - يدعم تخطي المكررات تلقائياً أثناء الاستعادة وتوثيق الجلسة في قاعدة بيانات Room.
 */
class ExternalBackupEngine(private val context: Context) {

    private val appContext = context.applicationContext
    private val localDataSource = LocalDataSourceProvider(appContext)
    private val contactsRepo = ContactsRepository(appContext)
    private val smsRepo = SmsRepository(appContext)
    private val callLogRepo = CallLogRepository(appContext)
    private val mediaRepo = MediaRepository(appContext)
    private val comparator = IncrementalComparator(appContext)
    private val checkpointStore = TransferCheckpointStore(appContext)

    private val restoreApkCacheDir: File
        get() = File(appContext.cacheDir, "phone_clone_tmp/apks").apply { mkdirs() }

    suspend fun backupToVolume(
        volume: ExternalVolumeInfo,
        selectedCategories: Set<DataCategory>,
        selectedApps: List<AppCatalogItem>,
        isCancelled: () -> Boolean,
        onProgress: (TransferProgressState) -> Unit
    ): CloneFinalReport = withContext(Dispatchers.IO) {
        val summary = localDataSource.getDeviceSummary()
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safeModel = Build.MODEL.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(24).ifBlank { "Android" }
        val backupId = "${safeModel}_$timestamp"

        val backupRoot = File(File(volume.rootDir, ExternalStorageManager.BACKUPS_ROOT_FOLDER), backupId)
        val dataDir = File(backupRoot, "data").apply { mkdirs() }
        val filesDir = File(backupRoot, "files").apply { mkdirs() }
        val apksDir = File(backupRoot, "apks").apply { mkdirs() }

        val mediaQueues = linkedMapOf<DataCategory, List<MediaFileItem>>()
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

        listOf(DataCategory.IMAGES, DataCategory.VIDEOS, DataCategory.AUDIO, DataCategory.DOCUMENTS).forEach { cat ->
            if (cat in selectedCategories) {
                val items = localDataSource.getMediaCatalog(cat)
                if (items.isNotEmpty()) {
                    mediaQueues[cat] = items
                    totalBytes += items.sumOf { it.sizeBytes }
                    totalItems += items.size
                }
            }
        }

        val appsToBackup = if (DataCategory.APPS in selectedCategories) selectedApps else emptyList()
        if (appsToBackup.isNotEmpty()) {
            totalBytes += appsToBackup.sumOf { it.totalSizeBytes }
            totalItems += appsToBackup.size
        }

        val meter = TransferSpeedMeter(totalBytes.coerceAtLeast(1L))
        var completedItems = 0
        var lastPublishMs = 0L
        val reports = mutableListOf<CategoryReport>()
        val manifestCategories = mutableListOf<CategorySummary>()
        val backedUpApps = mutableListOf<AppCatalogItem>()

        fun emitProgress(cat: DataCategory?, itemName: String, force: Boolean = false) {
            val now = SystemClock.elapsedRealtime()
            if (!force && now - lastPublishMs < PROGRESS_INTERVAL_MS) return
            lastPublishMs = now
            val (speed, eta) = meter.snapshot()
            val transferred = meter.currentTransferred()
            val state = TransferProgressState(
                isRunning = true,
                peerDeviceName = volume.label,
                activeCategory = cat,
                currentItemName = itemName,
                transferredBytes = transferred,
                totalBytes = totalBytes,
                completedItems = completedItems,
                totalItems = totalItems,
                speedBytesPerSec = speed,
                etaSeconds = eta
            )
            onProgress(state)
            TransferForegroundService.updateProgress(
                context = appContext,
                title = "نسخ احتياطي (${state.percent}%)",
                subtitle = itemName.ifBlank { volume.label },
                progress = state.percent
            )
        }

        emitProgress(null, volume.label, force = true)

        // 1. جهات الاتصال
        if (DataCategory.CONTACTS in selectedCategories && !isCancelled()) {
            emitProgress(DataCategory.CONTACTS, DataCategory.CONTACTS.displayNameAr, force = true)
            val outFile = File(dataDir, "contacts.ndjson")
            val count = summary.categories.firstOrNull { it.category == DataCategory.CONTACTS }?.itemCount ?: 0
            val ok = runCatching {
                BufferedOutputStream(FileOutputStream(outFile), COPY_BUFFER_SIZE).use { out ->
                    localDataSource.streamContactsJson(out)
                    out.flush()
                }
                meter.addBytes(outFile.length())
                true
            }.getOrDefault(false)
            if (ok && outFile.length() > 0L) {
                completedItems += count
                reports.add(CategoryReport(DataCategory.CONTACTS, count, 0))
                manifestCategories.add(CategorySummary(DataCategory.CONTACTS, count, outFile.length()))
            } else {
                outFile.delete()
                if (count > 0) reports.add(CategoryReport(DataCategory.CONTACTS, 0, count))
            }
        }

        // 2. الرسائل النصية
        if (DataCategory.SMS in selectedCategories && !isCancelled()) {
            emitProgress(DataCategory.SMS, DataCategory.SMS.displayNameAr, force = true)
            val outFile = File(dataDir, "sms.ndjson")
            val count = summary.categories.firstOrNull { it.category == DataCategory.SMS }?.itemCount ?: 0
            val ok = runCatching {
                BufferedOutputStream(FileOutputStream(outFile), COPY_BUFFER_SIZE).use { out ->
                    localDataSource.streamSmsJson(out)
                    out.flush()
                }
                meter.addBytes(outFile.length())
                true
            }.getOrDefault(false)
            if (ok && outFile.length() > 0L) {
                completedItems += count
                reports.add(CategoryReport(DataCategory.SMS, count, 0))
                manifestCategories.add(CategorySummary(DataCategory.SMS, count, outFile.length()))
            } else {
                outFile.delete()
                if (count > 0) reports.add(CategoryReport(DataCategory.SMS, 0, count))
            }
        }

        // 3. سجل المكالمات
        if (DataCategory.CALL_LOGS in selectedCategories && !isCancelled()) {
            emitProgress(DataCategory.CALL_LOGS, DataCategory.CALL_LOGS.displayNameAr, force = true)
            val outFile = File(dataDir, "calllog.ndjson")
            val count = summary.categories.firstOrNull { it.category == DataCategory.CALL_LOGS }?.itemCount ?: 0
            val ok = runCatching {
                BufferedOutputStream(FileOutputStream(outFile), COPY_BUFFER_SIZE).use { out ->
                    localDataSource.streamCallLogsJson(out)
                    out.flush()
                }
                meter.addBytes(outFile.length())
                true
            }.getOrDefault(false)
            if (ok && outFile.length() > 0L) {
                completedItems += count
                reports.add(CategoryReport(DataCategory.CALL_LOGS, count, 0))
                manifestCategories.add(CategorySummary(DataCategory.CALL_LOGS, count, outFile.length()))
            } else {
                outFile.delete()
                if (count > 0) reports.add(CategoryReport(DataCategory.CALL_LOGS, 0, count))
            }
        }

        // 4. الوسائط والملفات
        val copyBuf = ByteArray(COPY_BUFFER_SIZE)
        mediaQueues.forEach { (category, items) ->
            if (isCancelled()) return@forEach
            var okCount = 0
            var failCount = 0
            var catBytes = 0L
            val savedItems = ArrayList<MediaFileItem>(items.size)

            for (item in items) {
                if (isCancelled()) break
                val src = localDataSource.resolveMediaFile(item.id)
                if (src == null || !src.exists() || !src.canRead()) {
                    failCount++
                    continue
                }
                val relPath = sanitizeRelativePath(item.relativePath, category)
                val dest = File(File(File(filesDir, category.routeKey), relPath), item.displayName)
                dest.parentFile?.mkdirs()

                val copied = copyFileWithMeter(src, dest, copyBuf, meter, isCancelled) {
                    emitProgress(category, item.displayName)
                }
                if (copied) {
                    runCatching { dest.setLastModified(item.lastModifiedMillis) }
                    savedItems.add(item.copy(relativePath = relPath))
                    okCount++
                    completedItems++
                    catBytes += src.length()
                } else {
                    dest.delete()
                    failCount++
                }
            }

            if (savedItems.isNotEmpty() && !isCancelled()) {
                val indexFile = File(dataDir, "media_${category.routeKey}.json")
                indexFile.writeText(TransferJson.encodeToString(savedItems), Charsets.UTF_8)
                manifestCategories.add(CategorySummary(category, okCount, catBytes))
            }
            reports.add(CategoryReport(category, okCount, failCount))
        }

        // 5. التطبيقات (APK + Split APKs)
        if (appsToBackup.isNotEmpty() && !isCancelled()) {
            var okApps = 0
            var failApps = 0
            var appsBytes = 0L

            for (app in appsToBackup) {
                if (isCancelled()) break
                emitProgress(DataCategory.APPS, app.appName, force = true)
                val apkFiles = localDataSource.resolveApkFiles(app.packageName)
                if (apkFiles.isEmpty()) {
                    failApps++
                    continue
                }
                val isSplit = apkFiles.size > 1
                val dest = File(apksDir, "${app.packageName}.${if (isSplit) "apks" else "apk"}")
                val ok = if (!isSplit) {
                    copyFileWithMeter(apkFiles.first(), dest, copyBuf, meter, isCancelled) {
                        emitProgress(DataCategory.APPS, app.appName)
                    }
                } else {
                    writeSplitApksZip(apkFiles, dest, copyBuf, meter, isCancelled) {
                        emitProgress(DataCategory.APPS, app.appName)
                    }
                }
                if (ok) {
                    backedUpApps.add(app.copy(isSplitApk = isSplit))
                    okApps++
                    completedItems++
                    appsBytes += dest.length()
                } else {
                    dest.delete()
                    failApps++
                }
            }
            if (backedUpApps.isNotEmpty()) {
                manifestCategories.add(CategorySummary(DataCategory.APPS, okApps, appsBytes))
            }
            reports.add(CategoryReport(DataCategory.APPS, okApps, failApps))
        }

        TransferForegroundService.stop(appContext)
        val duration = meter.elapsedMillis()

        if (isCancelled()) {
            runCatching { backupRoot.deleteRecursively() }
            return@withContext CloneFinalReport(
                totalBytesTransferred = meter.currentTransferred(),
                durationMillis = duration,
                categoryReports = reports,
                pendingInstallApps = emptyList()
            )
        }

        // كتابة manifest.json بشكل ذرّي (Atomic)
        val manifest = ExternalBackupManifest(
            backupId = backupId,
            deviceName = summary.deviceName,
            manufacturer = summary.manufacturer,
            model = summary.model,
            androidVersion = summary.androidVersion,
            createdAtMillis = System.currentTimeMillis(),
            totalBytes = meter.currentTransferred(),
            totalItems = reports.sumOf { it.succeeded },
            categories = manifestCategories,
            apps = backedUpApps
        )
        val manifestFile = File(backupRoot, ExternalStorageManager.MANIFEST_FILE_NAME)
        val tmpManifest = File(backupRoot, "${ExternalStorageManager.MANIFEST_FILE_NAME}.tmp")
        tmpManifest.writeText(TransferJson.encodeToString(manifest), Charsets.UTF_8)
        if (!tmpManifest.renameTo(manifestFile)) {
            tmpManifest.copyTo(manifestFile, overwrite = true)
            tmpManifest.delete()
        }

        // تسجيل العملية في سجل Room
        checkpointStore.recordSenderHistory(
            peerDeviceName = volume.label,
            connectionMode = CONNECTION_MODE_EXTERNAL,
            totalBytesTransferred = meter.currentTransferred(),
            succeededItems = reports.sumOf { it.succeeded },
            durationMillis = duration,
            isCancelled = false
        )

        CloneFinalReport(
            totalBytesTransferred = meter.currentTransferred(),
            durationMillis = duration,
            categoryReports = reports,
            pendingInstallApps = emptyList()
        )
    }

    suspend fun restoreFromBackup(
        backup: ExternalBackupInfo,
        selectedCategories: Set<DataCategory>,
        selectedApps: List<AppCatalogItem>,
        skipExistingDuplicates: Boolean,
        isCancelled: () -> Boolean,
        onProgress: (TransferProgressState) -> Unit
    ): CloneFinalReport = withContext(Dispatchers.IO) {
        val backupRoot = backup.backupDir
        val dataDir = File(backupRoot, "data")
        val filesDir = File(backupRoot, "files")
        val apksDir = File(backupRoot, "apks")

        val mediaQueues = linkedMapOf<DataCategory, List<MediaFileItem>>()
        val reports = mutableListOf<CategoryReport>()
        var totalBytes = 0L
        var totalItems = 0
        var skippedCount = 0
        var skippedBytes = 0L

        listOf(DataCategory.CONTACTS, DataCategory.SMS, DataCategory.CALL_LOGS).forEach { cat ->
            if (cat in selectedCategories) {
                val info = backup.manifest.categories.firstOrNull { it.category == cat }
                if (info != null && info.itemCount > 0) {
                    totalBytes += info.totalBytes.coerceAtLeast(1024L)
                    totalItems += info.itemCount
                }
            }
        }

        listOf(DataCategory.IMAGES, DataCategory.VIDEOS, DataCategory.AUDIO, DataCategory.DOCUMENTS).forEach { cat ->
            if (cat in selectedCategories) {
                val indexFile = File(dataDir, "media_${cat.routeKey}.json")
                if (indexFile.exists()) {
                    val catalog = runCatching {
                        TransferJson.decodeFromString<List<MediaFileItem>>(indexFile.readText(Charsets.UTF_8))
                    }.getOrDefault(emptyList())
                    val diff = comparator.filterMedia(
                        items = catalog,
                        completedFileIds = emptySet(),
                        skipExistingOnDisk = skipExistingDuplicates
                    )
                    skippedCount += diff.skippedCount
                    skippedBytes += diff.skippedBytes
                    if (diff.toDownload.isNotEmpty()) {
                        mediaQueues[cat] = diff.toDownload
                        totalBytes += diff.toDownload.sumOf { it.sizeBytes }
                        totalItems += diff.toDownload.size
                    } else if (catalog.isNotEmpty()) {
                        reports.add(CategoryReport(cat, succeeded = 0, failed = 0, skipped = diff.skippedCount))
                    }
                }
            }
        }

        val appsToRestore = if (DataCategory.APPS in selectedCategories && selectedApps.isNotEmpty()) {
            val diff = comparator.filterApps(
                apps = selectedApps,
                completedPackages = emptySet(),
                skipAlreadyInstalled = skipExistingDuplicates
            )
            skippedCount += diff.skippedCount
            skippedBytes += diff.skippedBytes
            if (diff.toDownload.isEmpty()) {
                reports.add(CategoryReport(DataCategory.APPS, succeeded = 0, failed = 0, skipped = diff.skippedCount))
            }
            diff.toDownload
        } else {
            emptyList()
        }

        if (appsToRestore.isNotEmpty()) {
            totalBytes += appsToRestore.sumOf { it.totalSizeBytes }
            totalItems += appsToRestore.size
        }

        val meter = TransferSpeedMeter(totalBytes.coerceAtLeast(1L))
        var completedItems = 0
        var lastPublishMs = 0L

        fun emitProgress(cat: DataCategory?, itemName: String, force: Boolean = false) {
            val now = SystemClock.elapsedRealtime()
            if (!force && now - lastPublishMs < PROGRESS_INTERVAL_MS) return
            lastPublishMs = now
            val (speed, eta) = meter.snapshot()
            val transferred = meter.currentTransferred()
            val state = TransferProgressState(
                isRunning = true,
                peerDeviceName = backup.manifest.deviceName,
                activeCategory = cat,
                currentItemName = itemName,
                transferredBytes = transferred,
                totalBytes = totalBytes,
                completedItems = completedItems,
                totalItems = totalItems,
                speedBytesPerSec = speed,
                etaSeconds = eta
            )
            onProgress(state)
            TransferForegroundService.updateProgress(
                context = appContext,
                title = "استعادة (${state.percent}%)",
                subtitle = itemName.ifBlank { backup.manifest.deviceName },
                progress = state.percent
            )
        }

        emitProgress(null, backup.manifest.deviceName, force = true)

        // 1. استعادة جهات الاتصال
        if (DataCategory.CONTACTS in selectedCategories && !isCancelled()) {
            val src = File(dataDir, "contacts.ndjson")
            if (src.exists()) {
                emitProgress(DataCategory.CONTACTS, DataCategory.CONTACTS.displayNameAr, force = true)
                val (ok, fail) = runCatching { contactsRepo.importFromFile(src) }.getOrDefault(0 to 1)
                meter.addBytes(src.length())
                completedItems += ok
                reports.add(CategoryReport(DataCategory.CONTACTS, ok, fail))
            }
        }

        // 2. استعادة الرسائل النصية
        if (DataCategory.SMS in selectedCategories && !isCancelled()) {
            val src = File(dataDir, "sms.ndjson")
            if (src.exists()) {
                emitProgress(DataCategory.SMS, DataCategory.SMS.displayNameAr, force = true)
                val (ok, fail) = runCatching { smsRepo.importFromFile(src) }.getOrDefault(0 to 1)
                meter.addBytes(src.length())
                completedItems += ok
                reports.add(CategoryReport(DataCategory.SMS, ok, fail))
            }
        }

        // 3. استعادة سجل المكالمات
        if (DataCategory.CALL_LOGS in selectedCategories && !isCancelled()) {
            val src = File(dataDir, "calllog.ndjson")
            if (src.exists()) {
                emitProgress(DataCategory.CALL_LOGS, DataCategory.CALL_LOGS.displayNameAr, force = true)
                val (ok, fail) = runCatching { callLogRepo.importFromFile(src) }.getOrDefault(0 to 1)
                meter.addBytes(src.length())
                completedItems += ok
                reports.add(CategoryReport(DataCategory.CALL_LOGS, ok, fail))
            }
        }

        // 4. استعادة الوسائط والملفات
        val copyBuf = ByteArray(COPY_BUFFER_SIZE)
        mediaQueues.forEach { (category, items) ->
            if (isCancelled()) return@forEach
            var okCount = 0
            var failCount = 0
            for (item in items) {
                if (isCancelled()) break
                val src = File(File(File(filesDir, category.routeKey), item.relativePath), item.displayName)
                if (!src.exists() || !src.canRead()) {
                    failCount++
                    continue
                }
                val dest = mediaRepo.buildDestinationFile(item)
                dest.parentFile?.mkdirs()
                val copied = copyFileWithMeter(src, dest, copyBuf, meter, isCancelled) {
                    emitProgress(category, item.displayName)
                }
                if (copied) {
                    runCatching { dest.setLastModified(item.lastModifiedMillis) }
                    mediaRepo.notifyMediaScanner(dest, item.mimeType)
                    okCount++
                    completedItems++
                } else {
                    dest.delete()
                    failCount++
                }
            }
            reports.add(CategoryReport(category, okCount, failCount))
        }

        // 5. تجهيز حزم التطبيقات للتثبيت (نسخها للذاكرة المؤقتة حتى لا يتعطل التثبيت لو فُصلت الفلاشة)
        val pendingInstallApps = mutableListOf<DownloadedApkResult>()
        if (appsToRestore.isNotEmpty() && !isCancelled()) {
            var okApps = 0
            var failApps = 0
            for (app in appsToRestore) {
                if (isCancelled()) break
                emitProgress(DataCategory.APPS, app.appName, force = true)
                val ext = if (app.isSplitApk) "apks" else "apk"
                val src = File(apksDir, "${app.packageName}.$ext")
                if (!src.exists() || !src.canRead()) {
                    failApps++
                    continue
                }
                val cachedApk = File(restoreApkCacheDir, src.name)
                val copied = copyFileWithMeter(src, cachedApk, copyBuf, meter, isCancelled) {
                    emitProgress(DataCategory.APPS, app.appName)
                }
                if (copied) {
                    pendingInstallApps.add(DownloadedApkResult(app, cachedApk, app.isSplitApk))
                    okApps++
                    completedItems++
                } else {
                    cachedApk.delete()
                    failApps++
                }
            }
            reports.add(CategoryReport(DataCategory.APPS, okApps, failApps))
        }

        TransferForegroundService.stop(appContext)
        val duration = meter.elapsedMillis()
        val totalSucceeded = reports.sumOf { it.succeeded }
        val totalFailed = reports.sumOf { it.failed }

        checkpointStore.upsertSessionSnapshot(
            sessionId = TransferCheckpointStore.newSessionId(),
            deviceKey = "ext_${backup.manifest.backupId}",
            peerDeviceName = backup.manifest.deviceName,
            role = "RECEIVER",
            connectionMode = CONNECTION_MODE_EXTERNAL,
            status = when {
                isCancelled() -> SessionStatus.CANCELLED
                totalFailed == 0 -> SessionStatus.COMPLETED
                else -> SessionStatus.PARTIAL
            },
            isResumable = false,
            selectedCategories = selectedCategories,
            selectedAppPackages = selectedApps.map { it.packageName }.toSet(),
            completedCategories = selectedCategories,
            failedMediaItems = emptyList(),
            failedApps = emptyList(),
            totalBytesTransferred = meter.currentTransferred(),
            totalItemsSucceeded = totalSucceeded,
            totalItemsFailed = totalFailed,
            skippedDuplicatesCount = skippedCount,
            skippedDuplicatesBytes = skippedBytes,
            durationMillis = duration,
            startedAtMillis = (System.currentTimeMillis() - duration).coerceAtLeast(0L)
        )

        CloneFinalReport(
            totalBytesTransferred = meter.currentTransferred(),
            durationMillis = duration,
            categoryReports = reports,
            pendingInstallApps = pendingInstallApps,
            skippedDuplicatesCount = skippedCount,
            skippedDuplicatesBytes = skippedBytes
        )
    }

    private fun copyFileWithMeter(
        src: File,
        dest: File,
        buffer: ByteArray,
        meter: TransferSpeedMeter,
        isCancelled: () -> Boolean,
        onChunk: () -> Unit
    ): Boolean {
        return try {
            BufferedInputStream(FileInputStream(src), COPY_BUFFER_SIZE).use { input ->
                BufferedOutputStream(FileOutputStream(dest), COPY_BUFFER_SIZE).use { output ->
                    while (!isCancelled()) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        meter.addBytes(read.toLong())
                        onChunk()
                    }
                    output.flush()
                }
            }
            !isCancelled()
        } catch (e: Exception) {
            Log.w(TAG, "Copy failed ${src.name}: ${e.localizedMessage}")
            false
        }
    }

    private fun writeSplitApksZip(
        apkFiles: List<File>,
        destZip: File,
        buffer: ByteArray,
        meter: TransferSpeedMeter,
        isCancelled: () -> Boolean,
        onChunk: () -> Unit
    ): Boolean {
        return try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(destZip), COPY_BUFFER_SIZE)).use { zos ->
                zos.setLevel(Deflater.NO_COMPRESSION)
                for (apk in apkFiles) {
                    if (isCancelled()) return false
                    if (!apk.exists() || !apk.canRead()) continue
                    zos.putNextEntry(ZipEntry(apk.name))
                    BufferedInputStream(FileInputStream(apk), COPY_BUFFER_SIZE).use { input ->
                        while (!isCancelled()) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            zos.write(buffer, 0, read)
                            meter.addBytes(read.toLong())
                            onChunk()
                        }
                    }
                    zos.closeEntry()
                }
                zos.finish()
            }
            !isCancelled()
        } catch (e: Exception) {
            Log.w(TAG, "Split APK zip failed ${destZip.name}: ${e.localizedMessage}")
            false
        }
    }

    private fun sanitizeRelativePath(rawPath: String, category: DataCategory): String {
        val clean = rawPath.replace("..", "").trim('/', '\\')
        return clean.ifEmpty {
            when (category) {
                DataCategory.IMAGES -> "Pictures/PhoneClone"
                DataCategory.VIDEOS -> "Movies/PhoneClone"
                DataCategory.AUDIO -> "Music/PhoneClone"
                DataCategory.DOCUMENTS -> "Documents/PhoneClone"
                else -> "Download/PhoneClone"
            }
        }
    }

    companion object {
        private const val TAG = "ExternalBackupEngine"
        private const val COPY_BUFFER_SIZE = 512 * 1024
        private const val PROGRESS_INTERVAL_MS = 300L
        const val CONNECTION_MODE_EXTERNAL = "EXTERNAL"
    }
}
