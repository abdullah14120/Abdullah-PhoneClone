package com.abdullah.phoneclone.core.server

import com.abdullah.phoneclone.core.protocol.AppCatalogItem
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.protocol.DeviceSummary
import com.abdullah.phoneclone.core.protocol.MediaFileItem
import java.io.File
import java.io.OutputStream

interface DataSourceProvider {
    suspend fun getDeviceSummary(): DeviceSummary
    suspend fun getMediaCatalog(category: DataCategory): List<MediaFileItem>
    suspend fun getAppCatalog(): List<AppCatalogItem>

    /** يعيد ملفاً محلياً قابلاً للقراءة لدعم البث والاستئناف بـ HTTP Range. */
    suspend fun resolveMediaFile(fileId: String): File?

    /** يعيد قائمة ملفات الـ APK لحزمة معينة (base.apk + أي split_*.apk). */
    suspend fun resolveApkFiles(packageName: String): List<File>

    /** يعيد أيقونة التطبيق بصيغة PNG للعرض في شاشة الاختيار على الهاتف الجديد. */
    suspend fun resolveAppIconPng(packageName: String): ByteArray?

    /** بث مباشر (Streaming) للبيانات المنظمة دون تحميلها بالكامل في الذاكرة. */
    suspend fun streamContactsJson(output: OutputStream)
    suspend fun streamSmsJson(output: OutputStream)
    suspend fun streamCallLogsJson(output: OutputStream)
}