package com.abdullah.phoneclone.core.resume

import android.content.Context
import android.util.Log
import com.abdullah.phoneclone.core.protocol.AppCatalogItem
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.protocol.DeviceSummary
import com.abdullah.phoneclone.core.protocol.MediaFileItem
import com.abdullah.phoneclone.core.protocol.TransferJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.security.MessageDigest

@Serializable
data class TransferCheckpoint(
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

/**
 * مخزن نقاط الاستئناف المقاوم للانقطاع (Crash-Safe Atomic JSON Store).
 * يحفظ التقدم لكل هاتف قديم على حدة ليتمكن المستخدم من استئناف الجلسة بعد الانقطاع
 * أو إعادة محاولة العناصر الفاشلة فقط دون إعادة نقل الملفات المكتملة.
 */
class TransferCheckpointStore(context: Context) {

    private val storeDir = File(context.applicationContext.filesDir, "transfer_checkpoints").apply {
        mkdirs()
    }

    private val lock = Any()

    fun load(deviceKey: String): TransferCheckpoint? = synchronized(lock) {
        val file = checkpointFile(deviceKey)
        if (!file.exists()) return null

        val checkpoint = runCatching {
            TransferJson.decodeFromString<TransferCheckpoint>(file.readText(Charsets.UTF_8))
        }.getOrNull() ?: return null

        // انتهاء صلاحية نقاط الاستئناف القديمة بعد 7 أيام تلقائياً
        val ageMs = System.currentTimeMillis() - checkpoint.updatedAtMillis
        if (ageMs > MAX_CHECKPOINT_AGE_MS) {
            file.delete()
            return null
        }
        return if (checkpoint.hasPendingResume()) checkpoint else null
    }

    fun save(checkpoint: TransferCheckpoint) = synchronized(lock) {
        try {
            val target = checkpointFile(checkpoint.deviceKey)
            val tmp = File(storeDir, "${target.name}.tmp")
            val payload = TransferJson.encodeToString(
                checkpoint.copy(updatedAtMillis = System.currentTimeMillis())
            )
            tmp.writeText(payload, Charsets.UTF_8)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed saving checkpoint for ${checkpoint.deviceKey}", e)
        }
    }

    fun clear(deviceKey: String) = synchronized(lock) {
        runCatching { checkpointFile(deviceKey).delete() }
        runCatching { File(storeDir, "${checkpointFile(deviceKey).name}.tmp").delete() }
    }

    private fun checkpointFile(deviceKey: String): File = File(storeDir, "cp_$deviceKey.json")

    companion object {
        private const val TAG = "TransferCheckpointStore"
        private const val MAX_CHECKPOINT_AGE_MS = 7L * 24L * 60L * 60L * 1000L // 7 أيام

        /**
         * يولّد بصمة مستقرة وفريدة للهاتف القديم لربط جلسة الاستئناف به بدقة.
         */
        fun deviceKey(summary: DeviceSummary): String {
            val raw = "${summary.manufacturer}|${summary.model}|${summary.totalStorageBytes}"
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return digest.take(10).joinToString("") { "%02x".format(it) }
        }
    }
}
