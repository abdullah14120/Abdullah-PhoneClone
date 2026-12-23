package com.abdullah.phoneclone.core.resume

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import com.abdullah.phoneclone.core.protocol.AppCatalogItem
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.protocol.MediaFileItem
import java.io.File

data class MediaDiffResult(
    val toDownload: List<MediaFileItem>,
    val skippedCount: Int,
    val skippedBytes: Long
)

data class AppDiffResult(
    val toDownload: List<AppCatalogItem>,
    val skippedCount: Int,
    val skippedBytes: Long
)

/**
 * محرك المقارنة التزايدية (Incremental Sync):
 * يفحص الملفات والتطبيقات الموجودة فعلياً على الهاتف الجديد + سجل نقطة الاستئناف
 * لتخطي المكررات وتوفير الوقت والبطارية ومساحة التخزين.
 */
class IncrementalComparator(private val context: Context) {

    fun filterMedia(
        items: List<MediaFileItem>,
        completedFileIds: Set<String>,
        skipExistingOnDisk: Boolean
    ): MediaDiffResult {
        if (items.isEmpty()) return MediaDiffResult(emptyList(), 0, 0L)

        val root = Environment.getExternalStorageDirectory()
        val toDownload = ArrayList<MediaFileItem>(items.size)
        var skippedCount = 0
        var skippedBytes = 0L

        for (item in items) {
            if (item.id in completedFileIds) {
                skippedCount++
                skippedBytes += item.sizeBytes
                continue
            }

            if (skipExistingOnDisk && existsIdenticallyOnDisk(root, item)) {
                skippedCount++
                skippedBytes += item.sizeBytes
                continue
            }

            toDownload.add(item)
        }

        return MediaDiffResult(
            toDownload = toDownload,
            skippedCount = skippedCount,
            skippedBytes = skippedBytes
        )
    }

    fun filterApps(
        apps: List<AppCatalogItem>,
        completedPackages: Set<String>,
        skipAlreadyInstalled: Boolean
    ): AppDiffResult {
        if (apps.isEmpty()) return AppDiffResult(emptyList(), 0, 0L)

        val installedVersions = if (skipAlreadyInstalled) loadInstalledAppVersions() else emptyMap()
        val toDownload = ArrayList<AppCatalogItem>(apps.size)
        var skippedCount = 0
        var skippedBytes = 0L

        for (app in apps) {
            if (app.packageName in completedPackages) {
                skippedCount++
                skippedBytes += app.totalSizeBytes
                continue
            }

            if (skipAlreadyInstalled) {
                val localVersion = installedVersions[app.packageName]
                if (localVersion != null && localVersion >= app.versionCode) {
                    skippedCount++
                    skippedBytes += app.totalSizeBytes
                    continue
                }
            }

            toDownload.add(app)
        }

        return AppDiffResult(
            toDownload = toDownload,
            skippedCount = skippedCount,
            skippedBytes = skippedBytes
        )
    }

    private fun existsIdenticallyOnDisk(root: File, item: MediaFileItem): Boolean {
        val sanitizedRel = item.relativePath
            .replace("..", "")
            .trim('/', '\\')
            .ifEmpty { defaultFolderFor(item.category) }

        val candidate = File(File(root, sanitizedRel), item.displayName)
        return candidate.exists() && candidate.isFile && candidate.length() == item.sizeBytes
    }

    private fun loadInstalledAppVersions(): Map<String, Long> {
        val pm = context.packageManager
        val packages = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(0)
            }
        }.getOrDefault(emptyList())

        return packages.associate { pkg ->
            val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkg.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkg.versionCode.toLong()
            }
            pkg.packageName to vCode
        }
    }

    private fun defaultFolderFor(category: DataCategory): String = when (category) {
        DataCategory.IMAGES -> "Pictures/PhoneClone"
        DataCategory.VIDEOS -> "Movies/PhoneClone"
        DataCategory.AUDIO -> "Music/PhoneClone"
        DataCategory.DOCUMENTS -> "Documents/PhoneClone"
        else -> "Download/PhoneClone"
    }
}
