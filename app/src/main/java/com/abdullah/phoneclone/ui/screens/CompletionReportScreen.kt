package com.abdullah.phoneclone.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abdullah.phoneclone.core.engine.CloneFinalReport
import com.abdullah.phoneclone.core.protocol.TransferProgressState
import com.abdullah.phoneclone.ui.components.CategoryIconBadge
import com.abdullah.phoneclone.ui.components.GlassCard
import com.abdullah.phoneclone.ui.components.GradientPrimaryButton
import com.abdullah.phoneclone.ui.theme.CloneColors
import com.abdullah.phoneclone.ui.theme.LocalExtendedColors
import com.abdullah.phoneclone.ui.util.FormatUtils
import com.abdullah.phoneclone.ui.viewmodel.AppInstallStatus
import com.abdullah.phoneclone.ui.viewmodel.AppInstallUiItem
import com.abdullah.phoneclone.ui.viewmodel.AppRole

@Composable
fun CompletionReportScreen(
    role: AppRole,
    progress: TransferProgressState,
    report: CloneFinalReport?,
    appInstallQueue: List<AppInstallUiItem>,
    isBatchInstalling: Boolean,
    shouldPromptRestoreSmsApp: Boolean,
    onRestoreDefaultSmsApp: () -> Unit,
    onInstallAllApps: () -> Unit,
    onInstallSingleApp: (String) -> Unit,
    onFinish: () -> Unit
) {
    val extended = LocalExtendedColors.current
    val pendingAppsCount = appInstallQueue.count { it.status != AppInstallStatus.INSTALLED }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // رأس التهنئة بإتمام النقل
            item {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.linearGradient(
                                        listOf(CloneColors.EmeraldSuccess, CloneColors.CyanAccent)
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DoneAll,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(40.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = if (role == AppRole.SENDER) "اكتمل إرسال البيانات بنجاح!" else "اكتمل الاستنساخ بنجاح!",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        val bytesText = FormatUtils.formatBytes(
                            report?.totalBytesTransferred ?: progress.transferredBytes
                        )
                        val durationText = report?.let { " • المدة: ${FormatUtils.formatDuration(it.durationMillis)}" }.orEmpty()
                        Text(
                            text = "إجمالي البيانات: $bytesText$durationText",
                            style = MaterialTheme.typography.bodyMedium,
                            color = extended.subtleText
                        )
                    }
                }
            }

            // تنبيه إعادة تطبيق الرسائل الافتراضي الأصلي (في حال تم نقل SMS)
            if (role == AppRole.RECEIVER && shouldPromptRestoreSmsApp) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = CloneColors.AmberWarning.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, CloneColors.AmberWarning.copy(alpha = 0.5f))
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.Sms,
                                    contentDescription = null,
                                    tint = extended.warning
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "إعادة تطبيق الرسائل الافتراضي",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "اكتملت استعادة رسائلك النصية. اضغط أدناه لإرجاع تطبيق الرسائل الأصلي لجهازك.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = extended.subtleText
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            FilledTonalButton(
                                onClick = onRestoreDefaultSmsApp,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("استعادة تطبيق الرسائل الأصلي")
                            }
                        }
                    }
                }
            }

            // قائمة تثبيت التطبيقات المحمّلة (الوضع القياسي الداعم لـ Split APKs)
            if (role == AppRole.RECEIVER && appInstallQueue.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "تثبيت التطبيقات (${appInstallQueue.size})",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = "تم تنزيل جميع ملفات APK وحزم Split بنجاح",
                                style = MaterialTheme.typography.labelMedium,
                                color = extended.subtleText
                            )
                        }
                        if (pendingAppsCount > 0) {
                            FilledTonalButton(
                                onClick = onInstallAllApps,
                                enabled = !isBatchInstalling,
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.InstallMobile,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (isBatchInstalling) "جارٍ التثبيت..." else "تثبيت الكل")
                            }
                        }
                    }
                }

                items(appInstallQueue, key = { it.packageName }) { app ->
                    AppInstallRowCard(
                        app = app,
                        isBatchInstalling = isBatchInstalling,
                        onInstallClick = { onInstallSingleApp(app.packageName) }
                    )
                }
            }

            // ملخص النتائج لكل فئة
            if (report != null && report.categoryReports.isNotEmpty()) {
                item {
                    Text(
                        text = "ملخص الفئات المنقولة",
                        style = MaterialTheme.typography.titleMedium,
                        color = extended.subtleText
                    )
                }
                items(report.categoryReports, key = { it.category.name }) { catRep ->
                    GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CategoryIconBadge(category = catRep.category, size = 40.dp)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = catRep.category.displayNameAr,
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = if (catRep.failed == 0) {
                                        "نجح نقل ${catRep.succeeded} عنصر"
                                    } else {
                                        "نجح ${catRep.succeeded} • تعذّر ${catRep.failed}"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (catRep.failed == 0) extended.success else extended.warning
                                )
                            }
                            Icon(
                                imageVector = if (catRep.failed == 0) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = if (catRep.failed == 0) extended.success else extended.warning
                            )
                        }
                    }
                }
            }
        }

        // زر الإنهاء والتنظيف
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, extended.cardBorder)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                GradientPrimaryButton(
                    text = "إنهاء والعودة للرئيسية",
                    onClick = onFinish,
                    gradientColors = listOf(CloneColors.EmeraldSuccess, CloneColors.CyanAccent),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun AppInstallRowCard(
    app: AppInstallUiItem,
    isBatchInstalling: Boolean,
    onInstallClick: () -> Unit
) {
    val extended = LocalExtendedColors.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, extended.cardBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(CloneColors.IndigoPrimary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Apps,
                    contentDescription = null,
                    tint = CloneColors.IndigoBright
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.appName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = when (app.status) {
                    AppInstallStatus.FAILED -> app.errorReason ?: "فشل التثبيت"
                    AppInstallStatus.INSTALLED -> "تم التثبيت بنجاح"
                    AppInstallStatus.INSTALLING -> "بانتظار تأكيد التثبيت..."
                    AppInstallStatus.PENDING -> "${FormatUtils.formatBytes(app.sizeBytes)}${if (app.isSplitApk) " • Split APK" else ""}"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = when (app.status) {
                        AppInstallStatus.INSTALLED -> extended.success
                        AppInstallStatus.FAILED -> CloneColors.RoseError
                        AppInstallStatus.INSTALLING -> extended.cyanAccent
                        AppInstallStatus.PENDING -> extended.subtleText
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(10.dp))

            when (app.status) {
                AppInstallStatus.INSTALLED -> {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "مثبّت",
                        tint = extended.success,
                        modifier = Modifier.size(26.dp)
                    )
                }
                AppInstallStatus.INSTALLING -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.5.dp,
                        color = CloneColors.CyanAccent
                    )
                }
                AppInstallStatus.PENDING,
                AppInstallStatus.FAILED -> {
                    OutlinedButton(
                        onClick = onInstallClick,
                        enabled = !isBatchInstalling,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (app.status == AppInstallStatus.FAILED) "إعادة" else "تثبيت",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }
}
