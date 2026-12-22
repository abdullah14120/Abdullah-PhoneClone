package com.abdullah.phoneclone.core.data

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import com.abdullah.phoneclone.core.protocol.AppCatalogItem
import com.abdullah.phoneclone.core.protocol.CategorySummary
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.protocol.DeviceSummary
import com.abdullah.phoneclone.core.protocol.MediaFileItem
import com.abdullah.phoneclone.core.server.DataSourceProvider
import java.io.File
import java.io.OutputStream

class LocalDataSourceProvider(context: Context) : DataSourceProvider {

    private val contactsRepo = ContactsRepository(context)
    private val smsRepo = SmsRepository(context)
    private val callLogRepo = CallLogRepository(context)
    private val mediaRepo = MediaRepository(context)
    private val appRepo = AppRepository(context)

    override suspend fun getDeviceSummary(): DeviceSummary {
        val stat = StatFs(Environment.getExternalStorageDirectory().path)
        val totalStorage = stat.blockCountLong * stat.blockSizeLong
        val freeStorage = stat.availableBlocksLong * stat.blockSizeLong

        val (contactsCount, contactsBytes) = contactsRepo.countContacts()
        val (smsCount, smsBytes) = smsRepo.countMessages()
        val (callsCount, callsBytes) = callLogRepo.countCalls()
        val apps = appRepo.scanUserApps()
        val images = mediaRepo.scanCategory(DataCategory.IMAGES)
        val videos = mediaRepo.scanCategory(DataCategory.VIDEOS)
        val audio = mediaRepo.scanCategory(DataCategory.AUDIO)
        val docs = mediaRepo.scanCategory(DataCategory.DOCUMENTS)

        val categories = listOf(
            CategorySummary(DataCategory.CONTACTS, contactsCount, contactsBytes),
            CategorySummary(DataCategory.SMS, smsCount, smsBytes),
            CategorySummary(DataCategory.CALL_LOGS, callsCount, callsBytes),
            CategorySummary(DataCategory.APPS, apps.size, apps.sumOf { it.totalSizeBytes }),
            CategorySummary(DataCategory.IMAGES, images.size, images.sumOf { it.sizeBytes }),
            CategorySummary(DataCategory.VIDEOS, videos.size, videos.sumOf { it.sizeBytes }),
            CategorySummary(DataCategory.AUDIO, audio.size, audio.sumOf { it.sizeBytes }),
            CategorySummary(DataCategory.DOCUMENTS, docs.size, docs.sumOf { it.sizeBytes })
        )

        return DeviceSummary(
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            androidVersion = Build.VERSION.RELEASE,
            totalStorageBytes = totalStorage,
            freeStorageBytes = freeStorage,
            categories = categories
        )
    }

    override suspend fun getMediaCatalog(category: DataCategory): List<MediaFileItem> =
        mediaRepo.scanCategory(category)

    override suspend fun getAppCatalog(): List<AppCatalogItem> =
        appRepo.scanUserApps()

    override suspend fun resolveMediaFile(fileId: String): File? =
        mediaRepo.resolveFile(fileId)

    override suspend fun resolveApkFiles(packageName: String): List<File> =
        appRepo.resolveApkFiles(packageName)

    override suspend fun resolveAppIconPng(packageName: String): ByteArray? =
        appRepo.resolveAppIconPng(packageName)

    override suspend fun streamContactsJson(output: OutputStream) =
        contactsRepo.streamExport(output)

    override suspend fun streamSmsJson(output: OutputStream) =
        smsRepo.streamExport(output)

    override suspend fun streamCallLogsJson(output: OutputStream) =
        callLogRepo.streamExport(output)
}
