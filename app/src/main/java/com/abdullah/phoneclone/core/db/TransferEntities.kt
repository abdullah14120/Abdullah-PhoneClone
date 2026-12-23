package com.abdullah.phoneclone.core.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object SessionStatus {
    const val IN_PROGRESS = "IN_PROGRESS"
    const val COMPLETED = "COMPLETED"
    const val PARTIAL = "PARTIAL"
    const val CANCELLED = "CANCELLED"
    const val FAILED = "FAILED"
}

object CompletedItemType {
    const val MEDIA = "MEDIA"
    const val APP = "APP"
}

@Entity(
    tableName = "transfer_sessions",
    indices = [
        Index(value = ["deviceKey", "updatedAtMillis"]),
        Index(value = ["updatedAtMillis"])
    ]
)
data class TransferSessionEntity(
    @PrimaryKey
    val sessionId: String,
    val deviceKey: String,
    val peerDeviceName: String,
    val role: String,
    val connectionMode: String,
    val status: String,
    val isResumable: Boolean,
    val selectedCategoriesJson: String,
    val selectedAppPackagesJson: String,
    val completedCategoriesJson: String,
    val failedMediaJson: String,
    val failedAppsJson: String,
    val totalBytesTransferred: Long,
    val totalItemsSucceeded: Int,
    val totalItemsFailed: Int,
    val skippedDuplicatesCount: Int,
    val skippedDuplicatesBytes: Long,
    val durationMillis: Long,
    val startedAtMillis: Long,
    val updatedAtMillis: Long
)

/**
 * جدول مفهرس عالي السرعة يحفظ معرّفات الملفات والتطبيقات المكتملة لكل جهاز
 * بآلية INSERT OR IGNORE لتسريع الاستئناف والمقارنة حتى مع 50,000+ عنصر.
 */
@Entity(
    tableName = "completed_transfer_items",
    primaryKeys = ["deviceKey", "itemKey"],
    indices = [Index(value = ["deviceKey", "itemType"])]
)
data class CompletedTransferItemEntity(
    val deviceKey: String,
    val itemKey: String,
    val itemType: String,
    val sizeBytes: Long,
    val completedAtMillis: Long
)
