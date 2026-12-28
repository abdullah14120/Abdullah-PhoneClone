package com.abdullah.phoneclone.core.storage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.util.Log
import androidx.core.content.ContextCompat
import com.abdullah.phoneclone.core.protocol.TransferJson
import java.io.File

/**
 * يكتشف وحدات التخزين الخارجية القابلة للإزالة (بطاقة SD وفلاشة USB OTG)
 * ويفحص النسخ الاحتياطية المحفوظة بداخل مجلد PhoneCloneBackups.
 */
class ExternalStorageManager(context: Context) {

    private val appContext = context.applicationContext
    private val storageManager = appContext.getSystemService(Context.STORAGE_SERVICE) as? StorageManager

    private var dynamicReceiver: BroadcastReceiver? = null

    fun registerVolumeMonitor(onChanged: () -> Unit) {
        unregisterVolumeMonitor()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                onChanged()
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_VOLUME_STATE_CHANGED)
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        val sysFilter = IntentFilter(ACTION_VOLUME_STATE_CHANGED)

        runCatching {
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            ContextCompat.registerReceiver(appContext, receiver, sysFilter, ContextCompat.RECEIVER_EXPORTED)
            dynamicReceiver = receiver
        }
    }

    fun unregisterVolumeMonitor() {
        dynamicReceiver?.let { r -> runCatching { appContext.unregisterReceiver(r) } }
        dynamicReceiver = null
    }

    fun listRemovableVolumes(): List<ExternalVolumeInfo> {
        val manager = storageManager ?: return emptyList()
        val results = mutableListOf<ExternalVolumeInfo>()
        val seenPaths = HashSet<String>()

        val volumes = runCatching { manager.storageVolumes }.getOrDefault(emptyList())
        for (vol in volumes) {
            if (!vol.isRemovable || vol.state != Environment.MEDIA_MOUNTED) continue
            val dir = resolveVolumeDirectory(vol) ?: continue
            val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            if (!seenPaths.add(canonical)) continue

            val (total, free) = readStatFs(dir)
            val label = vol.getDescription(appContext).orEmpty().ifBlank { dir.name }
            val type = classifyVolumeType(label, canonical)
            val writable = dir.exists() && dir.canWrite()

            results.add(
                ExternalVolumeInfo(
                    id = vol.uuid ?: canonical,
                    label = label,
                    type = type,
                    rootDir = dir,
                    totalBytes = total,
                    freeBytes = free,
                    isWritable = writable
                )
            )
        }

        // مسار احتياطي للأجهزة التي لا تُرجع مجلد OTG عبر StorageVolume.directory
        if (results.isEmpty()) {
            scanExternalFilesDirFallback(seenPaths, results)
        }

        return results.sortedBy { it.type.ordinal }
    }

    fun scanBackups(volume: ExternalVolumeInfo): List<ExternalBackupInfo> {
        val backupsRoot = File(volume.rootDir, BACKUPS_ROOT_FOLDER)
        if (!backupsRoot.exists() || !backupsRoot.isDirectory) return emptyList()

        val found = mutableListOf<ExternalBackupInfo>()
        val children = backupsRoot.listFiles()?.filter { it.isDirectory }.orEmpty()
        for (dir in children) {
            val manifestFile = File(dir, MANIFEST_FILE_NAME)
            if (!manifestFile.exists() || !manifestFile.isFile) continue

            val manifest = runCatching {
                TransferJson.decodeFromString<ExternalBackupManifest>(manifestFile.readText(Charsets.UTF_8))
            }.getOrNull() ?: continue

            found.add(
                ExternalBackupInfo(
                    volume = volume,
                    backupDir = dir,
                    manifest = manifest
                )
            )
        }
        return found.sortedByDescending { it.manifest.createdAtMillis }
    }

    fun deleteBackup(backup: ExternalBackupInfo): Boolean {
        return runCatching { backup.backupDir.deleteRecursively() }.getOrDefault(false)
    }

    private fun resolveVolumeDirectory(vol: StorageVolume): File? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            vol.directory?.takeIf { it.exists() }?.let { return it }
        }
        // محاولة استخراج المسار عبر UUID على أندرويد 8–10
        val uuid = vol.uuid
        if (!uuid.isNullOrBlank()) {
            val direct = File("/storage/$uuid")
            if (direct.exists() && direct.isDirectory) return direct
        }
        return runCatching {
            val method = vol.javaClass.getMethod("getPath")
            val path = method.invoke(vol) as? String
            path?.let { File(it) }?.takeIf { it.exists() && it.isDirectory }
        }.getOrNull()
    }

    private fun scanExternalFilesDirFallback(
        seenPaths: MutableSet<String>,
        out: MutableList<ExternalVolumeInfo>
    ) {
        val primaryRoot = runCatching { Environment.getExternalStorageDirectory().canonicalPath }.getOrDefault("")
        val dirs = runCatching { appContext.getExternalFilesDirs(null) }.getOrDefault(emptyArray())
        for (appDir in dirs) {
            if (appDir == null) continue
            val root = extractVolumeRootFromAppDir(appDir) ?: continue
            val canonical = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)
            if (canonical == primaryRoot || !seenPaths.add(canonical)) continue
            if (!root.exists() || !root.isDirectory) continue

            val (total, free) = readStatFs(root)
            if (total <= 0L) continue

            val type = classifyVolumeType(root.name, canonical)
            val label = if (type == ExternalVolumeType.USB_OTG) "USB OTG" else "SD Card"
            out.add(
                ExternalVolumeInfo(
                    id = canonical,
                    label = label,
                    type = type,
                    rootDir = root,
                    totalBytes = total,
                    freeBytes = free,
                    isWritable = root.canWrite()
                )
            )
        }
    }

    private fun extractVolumeRootFromAppDir(appDir: File): File? {
        val path = appDir.absolutePath
        val marker = "/Android/data/"
        val idx = path.indexOf(marker)
        if (idx <= 0) return null
        return File(path.substring(0, idx))
    }

    private fun classifyVolumeType(label: String, path: String): ExternalVolumeType {
        val combined = "$label $path".lowercase()
        val isUsb = combined.contains("usb") ||
            combined.contains("otg") ||
            combined.contains("udisk") ||
            combined.contains("mass") ||
            combined.contains("flash") ||
            combined.contains("sda")
        return if (isUsb) ExternalVolumeType.USB_OTG else ExternalVolumeType.SD_CARD
    }

    private fun readStatFs(dir: File): Pair<Long, Long> {
        return try {
            val stat = StatFs(dir.path)
            val total = stat.blockCountLong * stat.blockSizeLong
            val free = stat.availableBlocksLong * stat.blockSizeLong
            total to free
        } catch (e: Exception) {
            Log.w(TAG, "StatFs failed for ${dir.path}", e)
            0L to 0L
        }
    }

    companion object {
        private const val TAG = "ExternalStorageManager"
        const val ACTION_VOLUME_STATE_CHANGED = "android.os.storage.action.VOLUME_STATE_CHANGED"
        const val BACKUPS_ROOT_FOLDER = "PhoneCloneBackups"
        const val MANIFEST_FILE_NAME = "manifest.json"
    }
}
