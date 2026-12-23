package com.abdullah.phoneclone.core.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val TransferJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = true
}

@Serializable
enum class DataCategory(val routeKey: String, val displayNameAr: String) {
    CONTACTS("contacts", "جهات الاتصال"),
    SMS("sms", "الرسائل النصية"),
    CALL_LOGS("calllog", "سجل المكالمات"),
    APPS("apps", "التطبيقات"),
    IMAGES("images", "الصور"),
    VIDEOS("videos", "الفيديوهات"),
    AUDIO("audio", "الصوتيات"),
    DOCUMENTS("documents", "المستندات والملفات");

    companion object {
        fun fromRouteKey(key: String): DataCategory? =
            entries.firstOrNull { it.routeKey.equals(key, ignoreCase = true) }
    }
}

@Serializable
data class CategorySummary(
    val category: DataCategory,
    val itemCount: Int,
    val totalBytes: Long
)

@Serializable
data class DeviceSummary(
    val deviceName: String,
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val totalStorageBytes: Long,
    val freeStorageBytes: Long,
    val categories: List<CategorySummary>
)

@Serializable
data class MediaFileItem(
    val id: String,
    val displayName: String,
    val relativePath: String,
    val sizeBytes: Long,
    val mimeType: String,
    val lastModifiedMillis: Long,
    val category: DataCategory
)

@Serializable
data class AppCatalogItem(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val versionCode: Long,
    val totalSizeBytes: Long,
    val isSplitApk: Boolean,
    val apkCount: Int
)

/**
 * طلب البث المجمّع (Bulk Streaming) لنقل عشرات الملفات الصغيرة في تدفق HTTP واحد
 * بدون زمن انتظار الطلبات المتكررة (HTTP Overhead).
 */
@Serializable
data class BulkFilesRequest(
    val fileIds: List<String>
)

/**
 * رسائل قناة التحكم الفورية عبر WebSocket (ثنائية الاتجاه بين الهاتفين).
 */
@Serializable
sealed interface WsEnvelope {
    @Serializable
    @SerialName("auth")
    data class Auth(val token: String, val receiverName: String) : WsEnvelope

    @Serializable
    @SerialName("auth_ack")
    data class AuthAck(val accepted: Boolean, val reason: String = "") : WsEnvelope

    @Serializable
    @SerialName("plan_started")
    data class PlanStarted(
        val selectedCategories: List<DataCategory>,
        val totalBytes: Long,
        val totalItems: Int
    ) : WsEnvelope

    @Serializable
    @SerialName("progress")
    data class ProgressSync(
        val activeCategory: DataCategory?,
        val currentItemName: String,
        val transferredBytes: Long,
        val totalBytes: Long,
        val completedItems: Int,
        val totalItems: Int,
        val speedBytesPerSec: Long,
        val etaSeconds: Long
    ) : WsEnvelope

    @Serializable
    @SerialName("category_done")
    data class CategoryDone(
        val category: DataCategory,
        val succeededCount: Int,
        val failedCount: Int
    ) : WsEnvelope

    @Serializable
    @SerialName("completed")
    data class Completed(
        val totalTransferredBytes: Long,
        val durationMillis: Long,
        val succeededItems: Int,
        val failedItems: Int
    ) : WsEnvelope

    @Serializable
    @SerialName("cancel")
    data class Cancel(val reason: String = "تم الإلغاء") : WsEnvelope
}

/**
 * حالة التقدم المحلية لربطها مباشرة بواجهات Jetpack Compose في الهاتفين.
 */
data class TransferProgressState(
    val isRunning: Boolean = false,
    val isCompleted: Boolean = false,
    val isCancelled: Boolean = false,
    val errorMessage: String? = null,
    val peerDeviceName: String = "",
    val activeCategory: DataCategory? = null,
    val currentItemName: String = "",
    val transferredBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val completedItems: Int = 0,
    val totalItems: Int = 0,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = 0L
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (transferredBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

    val percent: Int
        get() = (fraction * 100f).toInt()
}
