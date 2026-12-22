package com.abdullah.phoneclone.core.installer

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipInputStream

object AppInstallerBus {
    private val _events = MutableSharedFlow<InstallEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<InstallEvent> = _events.asSharedFlow()

    fun emit(event: InstallEvent) {
        _events.tryEmit(event)
    }
}

sealed interface InstallOutcome {
    data object Installed : InstallOutcome
    data class Failed(val reason: String) : InstallOutcome
}

class AppInstaller(private val context: Context) {

    private val packageInstaller: PackageInstaller = context.packageManager.packageInstaller

    /**
     * يثبّت تطبيقاً مفرداً (.apk) أو حزمة تطبيق مقسّم (.apks / ZIP تحتوي base.apk + split_*.apk)
     * بالوضع القياسي عبر PackageInstaller، مع إطلاق نافذة التأكيد للواجهة النشطة بأمان.
     */
    suspend fun installApp(
        apkOrSplitZip: File,
        isSplitZip: Boolean,
        onUserConfirmationRequired: (Intent) -> Unit
    ): InstallOutcome = withContext(Dispatchers.IO) {
        if (!apkOrSplitZip.exists()) {
            return@withContext InstallOutcome.Failed("ملف التطبيق غير موجود")
        }

        var session: PackageInstaller.Session? = null
        var sessionId = -1

        try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }

            sessionId = packageInstaller.createSession(params)
            session = packageInstaller.openSession(sessionId)

            if (isSplitZip) {
                writeSplitZipToSession(apkOrSplitZip, session)
            } else {
                writeSingleApkToSession(apkOrSplitZip, session)
            }

            // Explicit Component Intent مع FLAG_MUTABLE لضمان التوافق التام مع أندرويد 12–16
            val callbackIntent = Intent(context, InstallResultReceiver::class.java)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pendingIntent = PendingIntent.getBroadcast(context, sessionId, callbackIntent, flags)

            session.commit(pendingIntent.intentSender)
            session.close()
            session = null

            // انتظار رد النظام (قد يتطلب تأكيد المستخدم ثم النتيجة النهائية)
            val outcome = awaitSessionOutcome(sessionId, onUserConfirmationRequired)
            outcome
        } catch (e: Exception) {
            Log.e(TAG, "Error installing ${apkOrSplitZip.name}", e)
            runCatching { session?.abandon() }
            runCatching { session?.close() }
            InstallOutcome.Failed(e.localizedMessage ?: "خطأ غير متوقع أثناء التثبيت")
        }
    }

    private suspend fun awaitSessionOutcome(
        sessionId: Int,
        onUserConfirmationRequired: (Intent) -> Unit
    ): InstallOutcome {
        val result = withTimeoutOrNull(INSTALL_TIMEOUT_MS) {
            while (true) {
                val event = AppInstallerBus.events.first {
                    when (it) {
                        is InstallEvent.PendingUserAction -> it.sessionId == sessionId
                        is InstallEvent.Success -> it.sessionId == sessionId
                        is InstallEvent.Failure -> it.sessionId == sessionId
                    }
                }
                when (event) {
                    is InstallEvent.PendingUserAction -> {
                        // نمرر Intent التأكيد للـ Activity النشطة في المقدمة (تجنباً لقيود الخلفية)
                        onUserConfirmationRequired(event.confirmIntent)
                    }
                    is InstallEvent.Success -> return@withTimeoutOrNull InstallOutcome.Installed
                    is InstallEvent.Failure -> return@withTimeoutOrNull InstallOutcome.Failed(event.message)
                }
            }
            @Suppress("UNREACHABLE_CODE")
            InstallOutcome.Failed("انتهت المهلة")
        }
        return result ?: InstallOutcome.Failed("انتهت مهلة انتظار تأكيد التثبيت")
    }

    private fun writeSingleApkToSession(apkFile: File, session: PackageInstaller.Session) {
        val buffer = ByteArray(BUFFER_SIZE)
        session.openWrite(apkFile.name, 0L, apkFile.length()).use { out ->
            BufferedInputStream(FileInputStream(apkFile), BUFFER_SIZE).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                }
            }
            session.fsync(out)
        }
    }

    private fun writeSplitZipToSession(zipFile: File, session: PackageInstaller.Session) {
        val buffer = ByteArray(BUFFER_SIZE)
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile), BUFFER_SIZE)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val entryName = File(entry.name).name // حماية ضد Path Traversal
                if (!entry.isDirectory && (entryName.endsWith(".apk") || entryName.endsWith(".dm"))) {
                    val size = if (entry.size > 0L) entry.size else -1L
                    session.openWrite(entryName, 0L, size).use { out ->
                        while (true) {
                            val read = zis.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                        }
                        session.fsync(out)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    companion object {
        private const val TAG = "AppInstaller"
        private const val BUFFER_SIZE = 64 * 1024 // 64KB
        private const val INSTALL_TIMEOUT_MS = 5 * 60 * 1000L // 5 دقائق كحد أقصى لكل تطبيق
    }
}
