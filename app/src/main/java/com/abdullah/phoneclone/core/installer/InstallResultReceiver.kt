package com.abdullah.phoneclone.core.installer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

sealed interface InstallEvent {
    data class PendingUserAction(val sessionId: Int, val confirmIntent: Intent) : InstallEvent
    data class Success(val sessionId: Int, val packageName: String) : InstallEvent
    data class Failure(val sessionId: Int, val status: Int, val message: String) : InstallEvent
}

class InstallResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val pkgName = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME).orEmpty()
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    AppInstallerBus.emit(InstallEvent.PendingUserAction(sessionId, confirmIntent))
                } else {
                    AppInstallerBus.emit(InstallEvent.Failure(sessionId, status, "تعذّر فتح نافذة تأكيد التثبيت"))
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                AppInstallerBus.emit(InstallEvent.Success(sessionId, pkgName))
            }
            else -> {
                val arabicReason = when (status) {
                    PackageInstaller.STATUS_FAILURE_ABORTED -> "تم إلغاء التثبيت من المستخدم"
                    PackageInstaller.STATUS_FAILURE_CONFLICT -> "التطبيق مثبت مسبقاً بتوقيع مختلف"
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "التطبيق غير متوافق مع معالج أو إصدار هذا الهاتف"
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "لا توجد مساحة تخزين كافية"
                    else -> message.ifBlank { "فشل التثبيت (رمز $status)" }
                }
                AppInstallerBus.emit(InstallEvent.Failure(sessionId, status, arabicReason))
            }
        }
    }
}
