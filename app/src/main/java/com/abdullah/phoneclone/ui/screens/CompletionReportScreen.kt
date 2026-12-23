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
import androidx.compose.material.icons.rounded.Refresh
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
    onRetryFailedOnly: () -> Unit,
    onRestoreDefaultSmsApp: () -> Unit,
    onInstallAllApps: () -> Unit,
    onInstallSingleApp: (String) -> Unit,
    onFinish: () -> Unit
) {
    val extended = LocalExtendedColors.current
    val pendingAppsCount = appInstallQueue.count { it.status != AppInstallStatus.INSTALLED }
    val failedCount = report?.totalFailedCount ?: 0

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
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
                            modifier = Modifier.size(36.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "اكتمل النقل",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    val bytesText = FormatUtils.formatBytes(
                        report?.totalBytesTransferred ?: progress.transferredBytes
                    )
                    val durationText = report?.let { " • ${FormatUtils.formatDuration(it.durationMillis)}" }.orEmpty()
                    Text(
                        text = "$bytesText$durationText",
                        style = MaterialTheme.typography.bodyMedium,
                        color = extended.subtleText
                    )

                    if (report != null && report.skippedDuplicatesCount > 0) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = CloneColors.CyanAccent.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = "تخطي ${report.skippedDuplicatesCount} مكرر (${FormatUtils.formatBytes(report.skippedDuplicatesBytes)})",
                                style = MaterialTheme.typography.labelMedium,
                                color = extended.cyanAccent,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            // زر إعادة محاولة العناصر الفاشلة فقط
            if (role == AppRole.RECEIVER && failedCount > 0) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = CloneColors.RoseError.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, CloneColors.RoseError.copy(alpha = 0.45f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = CloneColors.RoseError,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "تعذّر نقل $failedCount",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            FilledTonalButton(
                                onClick = onRetryFailedOnly,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("إعادة", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // استعادة تطبيق الرسائل الافتراضي
            if (role == AppRole.RECEIVER && shouldPromptRestoreSmsApp) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = CloneColors.AmberWarning.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, CloneColors.AmberWarning.copy(alpha = 0.4f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Sms,
                                contentDescription = null,
                                tint = extended.warning,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "تطبيق الرسائل الافتراضي",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                            FilledTonalButton(
                                onClick = onRestoreDefaultSmsApp,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Text("استعادة")
                            }
                        }
                    }
                }
            }

            // قائمة تثبيت التطبيقات
            if (role == AppRole.RECEIVER && appInstallQueue.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "التطبيقات (${appInstallQueue.size})",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        if (pendingAppsCount > 0) {
                            FilledTonalButton(
                                onClick = onInstallAllApps,
                                enabled = !isBatchInstalling,
                                shape = RoundedCornerShape(12.dp)
                            ) {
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

            // ملخص الفئات المنقولة
            if (report != null && report.categoryReports.isNotEmpty()) {
                items(report.categoryReports, key = { it.category.name }) { catRep ->
                    GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp, contentPadding = 14.dp) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CategoryIconBadge(category = catRep.category, size = 38.dp)
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = catRep.category.displayNameAr,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                            val countSummary = buildString {
                                append(catRep.succeeded)
                                if (catRep.skipped > 0) append(" (+${catRep.skipped})")
                                if (catRep.failed > 0) append(" / ${catRep.failed}!")
                            }
                            Text(
                                text = countSummary,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (catRep.failed == 0) extended.success else extended.warning
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = if (catRep.failed == 0) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = if (catRep.failed == 0) extended.success else extended.warning,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }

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
                    text = "تم",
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
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(CloneColors.IndigoPrimary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Apps,
                    contentDescription = null,
                    tint = CloneColors.IndigoBright,
                    modifier = Modifier.size(20.dp)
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
                    AppInstallStatus.FAILED -> app.errorReason ?: "فشل"
                    AppInstallStatus.INSTALLED -> "مثبّت"
                    AppInstallStatus.INSTALLING -> "جارٍ التثبيت..."
                    AppInstallStatus.PENDING -> FormatUtils.formatBytes(app.sizeBytes)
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
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(10.dp))

            when (app.status) {
                AppInstallStatus.INSTALLED -> {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = extended.success,
                        modifier = Modifier.size(24.dp)
                    )
                }
                AppInstallStatus.INSTALLING -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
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
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)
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
