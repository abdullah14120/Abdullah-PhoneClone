package com.abdullah.phoneclone.core.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import com.abdullah.phoneclone.core.protocol.AppCatalogItem
import java.io.ByteArrayOutputStream
import java.io.File

class AppRepository(private val context: Context) {

    private val pm: PackageManager = context.packageManager

    fun scanUserApps(): List<AppCatalogItem> {
        val packages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(0)
        }

        val myPkg = context.packageName
        val result = mutableListOf<AppCatalogItem>()

        for (pkgInfo in packages) {
            val appInfo = pkgInfo.applicationInfo ?: continue
            if (pkgInfo.packageName == myPkg) continue

            // استثناء تطبيقات النظام الأساسية والإبقاء على تطبيقات المستخدم
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (isSystem) continue

            val apkFiles = collectApkFiles(appInfo)
            if (apkFiles.isEmpty()) continue

            val totalSize = apkFiles.sumOf { it.length() }
            val label = runCatching { appInfo.loadLabel(pm).toString() }
                .getOrDefault(pkgInfo.packageName)

            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkgInfo.versionCode.toLong()
            }

            result.add(
                AppCatalogItem(
                    packageName = pkgInfo.packageName,
                    appName = label,
                    versionName = pkgInfo.versionName.orEmpty(),
                    versionCode = versionCode,
                    totalSizeBytes = totalSize,
                    isSplitApk = apkFiles.size > 1,
                    apkCount = apkFiles.size
                )
            )
        }

        return result.sortedBy { it.appName.lowercase() }
    }

    fun resolveApkFiles(packageName: String): List<File> {
        val appInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
        } catch (_: Exception) {
            return emptyList()
        }
        return collectApkFiles(appInfo)
    }

    fun resolveAppIconPng(packageName: String): ByteArray? {
        return try {
            val drawable = pm.getApplicationIcon(packageName)
            val bitmap = drawableToBitmap(drawable, 96)
            ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun collectApkFiles(appInfo: ApplicationInfo): List<File> {
        val files = mutableListOf<File>()
        val basePath = appInfo.publicSourceDir ?: appInfo.sourceDir
        if (!basePath.isNullOrBlank()) {
            val baseFile = File(basePath)
            if (baseFile.exists() && baseFile.canRead()) {
                files.add(baseFile)
            }
        }
        val splits = appInfo.splitPublicSourceDirs ?: appInfo.splitSourceDirs
        splits?.forEach { splitPath ->
            val f = File(splitPath)
            if (f.exists() && f.canRead()) {
                files.add(f)
            }
        }
        return files
    }

    private fun drawableToBitmap(drawable: Drawable, targetPx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return Bitmap.createScaledBitmap(drawable.bitmap, targetPx, targetPx, true)
        }
        val bitmap = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, targetPx, targetPx)
        drawable.draw(canvas)
        return bitmap
    }
}
