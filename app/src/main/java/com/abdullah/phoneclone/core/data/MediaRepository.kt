package com.abdullah.phoneclone.core.data

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.protocol.MediaFileItem
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class MediaRepository(private val context: Context) {

    // ذاكرة مؤقتة سريعة لربط معرّف الملف بمساره الحقيقي عند طلب التحميل من الخادم
    private val fileIdCache = ConcurrentHashMap<String, File>()

    fun scanCategory(category: DataCategory): List<MediaFileItem> {
        val uri: Uri = when (category) {
            DataCategory.IMAGES -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            DataCategory.VIDEOS -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            DataCategory.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            DataCategory.DOCUMENTS -> MediaStore.Files.getContentUri("external")
            else -> return emptyList()
        }

        val projection = buildList {
            add(MediaStore.MediaColumns._ID)
            add(MediaStore.MediaColumns.DISPLAY_NAME)
            add(MediaStore.MediaColumns.SIZE)
            add(MediaStore.MediaColumns.MIME_TYPE)
            add(MediaStore.MediaColumns.DATE_MODIFIED)
            @Suppress("DEPRECATION")
            add(MediaStore.MediaColumns.DATA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.MediaColumns.RELATIVE_PATH)
            }
        }.toTypedArray()

        val selection = if (category == DataCategory.DOCUMENTS) {
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (${MediaStore.Files.FileColumns.MEDIA_TYPE_DOCUMENT}, ${MediaStore.Files.FileColumns.MEDIA_TYPE_NONE}) AND ${MediaStore.MediaColumns.SIZE} > 0"
        } else {
            "${MediaStore.MediaColumns.SIZE} > 0"
        }

        val items = mutableListOf<MediaFileItem>()
        val rootPath = Environment.getExternalStorageDirectory().absolutePath.trimEnd('/') + "/"

        try {
            context.contentResolver.query(
                uri,
                projection,
                selection,
                null,
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val modIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                @Suppress("DEPRECATION")
                val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                val relIdx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                } else -1

                while (cursor.moveToNext()) {
                    val path = if (dataIdx >= 0) cursor.getString(dataIdx) else null
                    if (path.isNullOrBlank()) continue
                    val file = File(path)
                    if (!file.exists() || !file.isFile || !file.canRead()) continue

                    val name = (if (nameIdx >= 0) cursor.getString(nameIdx) else null)
                        ?.takeIf { it.isNotBlank() } ?: file.name

                    // تصفية المستندات لإبعاد ملفات الكاش المخفية غير المهمة
                    if (category == DataCategory.DOCUMENTS && !isSupportedDocument(file, name)) {
                        continue
                    }

                    val size = (if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L)
                        .takeIf { it > 0L } ?: file.length()
                    if (size <= 0L) continue

                    val relativePath = extractRelativePath(
                        relFromCursor = if (relIdx >= 0) cursor.getString(relIdx) else null,
                        fullPath = path,
                        rootPath = rootPath,
                        defaultDir = defaultFolderFor(category)
                    )

                    val id = "${category.routeKey}_${cursor.getLong(idIdx)}"
                    fileIdCache[id] = file

                    val modifiedSec = if (modIdx >= 0) cursor.getLong(modIdx) else (file.lastModified() / 1000L)
                    items.add(
                        MediaFileItem(
                            id = id,
                            displayName = name,
                            relativePath = relativePath,
                            sizeBytes = size,
                            mimeType = (if (mimeIdx >= 0) cursor.getString(mimeIdx) else null)
                                ?: "application/octet-stream",
                            lastModifiedMillis = modifiedSec * 1000L,
                            category = category
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error scanning $category", e)
        }

        return items
    }

    fun resolveFile(fileId: String): File? = fileIdCache[fileId]

    /**
     * يُنشئ مسار الوجهة على الهاتف الجديد مع الحفاظ على المجلد الأصلي وتجنّب الكتابة فوق ملف مختلف.
     */
    fun buildDestinationFile(item: MediaFileItem): File {
        val root = Environment.getExternalStorageDirectory()
        val sanitizedRel = item.relativePath
            .replace("..", "")
            .trim('/', '\\')
            .ifEmpty { defaultFolderFor(item.category) }

        val targetDir = File(root, sanitizedRel).apply { mkdirs() }
        var candidate = File(targetDir, item.displayName)

        // إذا كان الملف موجوداً مسبقاً بنفس الاسم والحجم نعيده كما هو (توفير وقت)
        if (candidate.exists() && candidate.length() == item.sizeBytes) {
            return candidate
        }

        // إذا اختلف الحجم نضيف لاحقة رقمية حتى لا نفقد ملفاً موجوداً
        if (candidate.exists()) {
            val base = item.displayName.substringBeforeLast('.', item.displayName)
            val ext = item.displayName.substringAfterLast('.', "")
            var index = 1
            while (candidate.exists()) {
                val newName = if (ext.isNotEmpty()) "${base}_$index.$ext" else "${base}_$index"
                candidate = File(targetDir, newName)
                index++
            }
        }
        return candidate
    }

    fun notifyMediaScanner(file: File, mimeType: String?) {
        runCatching {
            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(file.absolutePath),
                if (mimeType != null) arrayOf(mimeType) else null,
                null
            )
        }
    }

    private fun extractRelativePath(
        relFromCursor: String?,
        fullPath: String,
        rootPath: String,
        defaultDir: String
    ): String {
        if (!relFromCursor.isNullOrBlank()) {
            return relFromCursor.trimEnd('/')
        }
        if (fullPath.startsWith(rootPath)) {
            val parentRel = fullPath.removePrefix(rootPath).substringBeforeLast('/', "")
            if (parentRel.isNotBlank()) return parentRel
        }
        return defaultDir
    }

    private fun defaultFolderFor(category: DataCategory): String = when (category) {
        DataCategory.IMAGES -> "Pictures/PhoneClone"
        DataCategory.VIDEOS -> "Movies/PhoneClone"
        DataCategory.AUDIO -> "Music/PhoneClone"
        DataCategory.DOCUMENTS -> "Documents/PhoneClone"
        else -> "Download/PhoneClone"
    }

    private fun isSupportedDocument(file: File, name: String): Boolean {
        if (name.startsWith(".")) return false
        if (file.absolutePath.contains("/Android/data/") || file.absolutePath.contains("/Android/obb/")) {
            return false
        }
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in DOCUMENT_EXTENSIONS
    }

    companion object {
        private const val TAG = "MediaRepository"
        private val DOCUMENT_EXTENSIONS = setOf(
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
            "txt", "csv", "rtf", "epub", "zip", "rar", "7z", "tar", "gz"
        )
    }
}
