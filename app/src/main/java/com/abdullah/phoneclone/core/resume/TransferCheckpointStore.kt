package com.abdullah.phoneclone.core.resume

import android.content.Context
import com.abdullah.phoneclone.core.db.CompletedItemType
import com.abdullah.phoneclone.core.db.CompletedTransferItemEntity
import com.abdullah.phoneclone.core.db.PhoneCloneDatabase
import com.abdullah.phoneclone.core.db.SessionStatus
import com.abdullah.phoneclone.core.db.TransferSessionEntity
import com.abdullah.phoneclone.core.protocol.AppCatalogItem
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.protocol.DeviceSummary
import com.abdullah.phoneclone.core.protocol.MediaFileItem
import com.abdullah.phoneclone.core.protocol.TransferJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import java.security.MessageDigest
import java.util.UUID

data class TransferCheckpoint(
    val sessionId: String,
    val deviceKey: String,
    val deviceName: String,
    val selectedCategories: Set<DataCategory> = emptySet(),
    val selectedAppPackages: Set<String> = emptySet(),
    val completedCategories: Set<DataCategory> = emptySet(),
    val completedFileIds: Set<String> = emptySet(),
    val completedAppPackages: Set<String> = emptySet(),
    val failedMediaItems: List<MediaFileItem> = emptyList(),
    val failedApps: List<AppCatalogItem> = emptyList(),
    val transferredBytes: Long = 0L,
    val updatedAtMillis: Long = System.currentTimeMillis()
) {
    val completedCount: Int
        get() = completedFileIds.size + completedAppPackages.size + completedCategories.size

    fun hasPendingResume(): Boolean {
        if (selectedCategories.isEmpty()) return false
        val unfinishedCategories = selectedCategories - completedCategories
        return unfinishedCategories.isNotEmpty() || failedMediaItems.isNotEmpty() || failedApps.isNotEmpty()
    }
}

data class TransferHistoryRecord(
    val sessionId: String,
    val peerDeviceName: String,
    val isSender: Boolean,
    val isUsb: Boolean,
    val connectionMode: String = if (isUsb) "USB" else "WIFI",
    val status: String,
    val totalBytesTransferred: Long,
    val succeededCount: Int,
    val failedCount: Int,
    val skippedDuplicatesCount: Int,
    val durationMillis: Long,
    val timestampMillis: Long
)

/**
 * مخزن الاستئناف وسجل العمليات المبني على Room SQLite.
 * يفصل جدول الجلسات عن جدول العناصر المكتملة لدعم عشرات الآلاف من الملفات بسرعة O(1)
 * دون إعادة كتابة ملفات JSON ضخمة.
 */
class TransferCheckpointStore(context: Context) {

    private val dao = PhoneCloneDatabase.getInstance(context).transferDao()

    fun observeHistory(): Flow<List<TransferHistoryRecord>> {
        return dao.observeHistory().map { list ->
            list.map { entity ->
                TransferHistoryRecord(
                    sessionId = entity.sessionId,
                    peerDeviceName = entity.peerDeviceName.ifBlank { "Android" },
                    isSender = entity.role == "SENDER",
                    isUsb = entity.connectionMode == "USB",
                    connectionMode = entity.connectionMode,
                    status = entity.status,
                    totalBytesTransferred = entity.totalBytesTransferred,
                    succeededCount = entity.totalItemsSucceeded,
                    failedCount = entity.totalItemsFailed,
                    skippedDuplicatesCount = entity.skippedDuplicatesCount,
                    durationMillis = entity.durationMillis,
                    timestampMillis = entity.updatedAtMillis
                )
            }
        }
    }

    suspend fun load(deviceKey: String): TransferCheckpoint? {
        val minTime = System.currentTimeMillis() - MAX_CHECKPOINT_AGE_MS
        val session = dao.getLatestResumableSession(deviceKey, minTime) ?: return null

        val completedMedia = dao.getCompletedItemKeys(deviceKey, CompletedItemType.MEDIA).toSet()
        val completedApps = dao.getCompletedItemKeys(deviceKey, CompletedItemType.APP).toSet()

        val checkpoint = TransferCheckpoint(
            sessionId = session.sessionId,
            deviceKey = session.deviceKey,
            deviceName = session.peerDeviceName,
            selectedCategories = decodeJsonOrDefault(session.selectedCategoriesJson, emptySet()),
            selectedAppPackages = decodeJsonOrDefault(session.selectedAppPackagesJson, emptySet()),
            completedCategories = decodeJsonOrDefault(session.completedCategoriesJson, emptySet()),
            completedFileIds = completedMedia,
            completedAppPackages = completedApps,
            failedMediaItems = decodeJsonOrDefault(session.failedMediaJson, emptyList()),
            failedApps = decodeJsonOrDefault(session.failedAppsJson, emptyList()),
            transferredBytes = session.totalBytesTransferred,
            updatedAtMillis = session.updatedAtMillis
        )
        return if (checkpoint.hasPendingResume()) checkpoint else null
    }

    suspend fun upsertSessionSnapshot(
        sessionId: String,
        deviceKey: String,
        peerDeviceName: String,
        role: String,
        connectionMode: String,
        status: String,
        isResumable: Boolean,
        selectedCategories: Set<DataCategory>,
        selectedAppPackages: Set<String>,
        completedCategories: Set<DataCategory>,
        failedMediaItems: List<MediaFileItem>,
        failedApps: List<AppCatalogItem>,
        totalBytesTransferred: Long,
        totalItemsSucceeded: Int,
        totalItemsFailed: Int,
        skippedDuplicatesCount: Int,
        skippedDuplicatesBytes: Long,
        durationMillis: Long,
        startedAtMillis: Long
    ) {
        val now = System.currentTimeMillis()
        dao.upsertSession(
            TransferSessionEntity(
                sessionId = sessionId,
                deviceKey = deviceKey,
                peerDeviceName = peerDeviceName,
                role = role,
                connectionMode = connectionMode,
                status = status,
                isResumable = isResumable,
                selectedCategoriesJson = TransferJson.encodeToString(selectedCategories),
                selectedAppPackagesJson = TransferJson.encodeToString(selectedAppPackages),
                completedCategoriesJson = TransferJson.encodeToString(completedCategories),
                failedMediaJson = TransferJson.encodeToString(failedMediaItems),
                failedAppsJson = TransferJson.encodeToString(failedApps),
                totalBytesTransferred = totalBytesTransferred,
                totalItemsSucceeded = totalItemsSucceeded,
                totalItemsFailed = totalItemsFailed,
                skippedDuplicatesCount = skippedDuplicatesCount,
                skippedDuplicatesBytes = skippedDuplicatesBytes,
                durationMillis = durationMillis,
                startedAtMillis = startedAtMillis,
                updatedAtMillis = now
            )
        )
    }

    suspend fun recordSenderHistory(
        peerDeviceName: String,
        connectionMode: String,
        totalBytesTransferred: Long,
        succeededItems: Int,
        durationMillis: Long,
        isCancelled: Boolean
    ) {
        val now = System.currentTimeMillis()
        dao.upsertSession(
            TransferSessionEntity(
                sessionId = UUID.randomUUID().toString(),
                deviceKey = "sender_${peerDeviceName.hashCode()}",
                peerDeviceName = peerDeviceName.ifBlank { "Android" },
                role = "SENDER",
                connectionMode = connectionMode,
                status = if (isCancelled) SessionStatus.CANCELLED else SessionStatus.COMPLETED,
                isResumable = false,
                selectedCategoriesJson = "[]",
                selectedAppPackagesJson = "[]",
                completedCategoriesJson = "[]",
                failedMediaJson = "[]",
                failedAppsJson = "[]",
                totalBytesTransferred = totalBytesTransferred,
                totalItemsSucceeded = succeededItems,
                totalItemsFailed = 0,
                skippedDuplicatesCount = 0,
                skippedDuplicatesBytes = 0L,
                durationMillis = durationMillis,
                startedAtMillis = (now - durationMillis).coerceAtLeast(0L),
                updatedAtMillis = now
            )
        )
    }

    suspend fun markItemsCompletedBatch(
        deviceKey: String,
        itemType: String,
        items: List<Pair<String, Long>>
    ) {
        if (items.isEmpty()) return
        val now = System.currentTimeMillis()
        val entities = items.map { (key, size) ->
            CompletedTransferItemEntity(
                deviceKey = deviceKey,
                itemKey = key,
                itemType = itemType,
                sizeBytes = size,
                completedAtMillis = now
            )
        }
        dao.insertCompletedItems(entities)
    }

    suspend fun clearResumableForDevice(deviceKey: String) {
        dao.markDeviceSessionsNonResumable(deviceKey)
        dao.clearCompletedItemsForDevice(deviceKey)
    }

    suspend fun deleteHistoryItem(sessionId: String) {
        dao.deleteSessionById(sessionId)
    }

    suspend fun clearAllHistory() {
        dao.clearAllSessions()
    }

    suspend fun pruneExpired() {
        val minTime = System.currentTimeMillis() - MAX_CHECKPOINT_AGE_MS
        dao.pruneOldCompletedItems(minTime)
    }

    private inline fun <reified T> decodeJsonOrDefault(raw: String, fallback: T): T {
        if (raw.isBlank()) return fallback
        return runCatching { TransferJson.decodeFromString<T>(raw) }.getOrDefault(fallback)
    }

    companion object {
        private const val MAX_CHECKPOINT_AGE_MS = 7L * 24L * 60L * 60L * 1000L

        fun newSessionId(): String = UUID.randomUUID().toString()

        fun deviceKey(summary: DeviceSummary): String {
            val raw = "${summary.manufacturer}|${summary.model}|${summary.totalStorageBytes}"
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return digest.take(10).joinToString("") { "%02x".format(it) }
        }
    }
}
