package com.abdullah.phoneclone.core.storage

import com.abdullah.phoneclone.core.protocol.AppCatalogItem
import com.abdullah.phoneclone.core.protocol.CategorySummary
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.protocol.DeviceSummary
import kotlinx.serialization.Serializable
import java.io.File

enum class ExternalVolumeType { SD_CARD, USB_OTG }

enum class ExternalOperationMode { NONE, BACKUP, RESTORE }

data class ExternalVolumeInfo(
    val id: String,
    val label: String,
    val type: ExternalVolumeType,
    val rootDir: File,
    val totalBytes: Long,
    val freeBytes: Long,
    val isWritable: Boolean
)

@Serializable
data class ExternalBackupManifest(
    val formatVersion: Int = 1,
    val backupId: String,
    val deviceName: String,
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val createdAtMillis: Long,
    val totalBytes: Long,
    val totalItems: Int,
    val categories: List<CategorySummary>,
    val apps: List<AppCatalogItem> = emptyList()
) {
    fun toDeviceSummary(volumeTotalBytes: Long, volumeFreeBytes: Long): DeviceSummary {
        return DeviceSummary(
            deviceName = deviceName,
            manufacturer = manufacturer,
            model = model,
            androidVersion = androidVersion,
            totalStorageBytes = volumeTotalBytes,
            freeStorageBytes = volumeFreeBytes,
            categories = categories
        )
    }
}

data class ExternalBackupInfo(
    val volume: ExternalVolumeInfo,
    val backupDir: File,
    val manifest: ExternalBackupManifest
)
