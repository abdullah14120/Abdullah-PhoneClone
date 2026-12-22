package com.abdullah.phoneclone.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abdullah.phoneclone.core.protocol.TransferProgressState
import com.abdullah.phoneclone.ui.components.CategoryIconBadge
import com.abdullah.phoneclone.ui.components.CircularTransferGauge
import com.abdullah.phoneclone.ui.components.GlassCard
import com.abdullah.phoneclone.ui.theme.CloneColors
import com.abdullah.phoneclone.ui.theme.LocalExtendedColors
import com.abdullah.phoneclone.ui.util.FormatUtils
import com.abdullah.phoneclone.ui.viewmodel.AppRole

@Composable
fun TransferProgressScreen(
    role: AppRole,
    progress: TransferProgressState,
    onConfirmCancel: () -> Unit
) {
    val extended = LocalExtendedColors.current
    var showCancelDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = if (role == AppRole.SENDER) "جارٍ إرسال البيانات" else "جارٍ استنساخ البيانات",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = if (progress.peerDeviceName.isNotBlank()) {
                "متصل مباشرة مع ${progress.peerDeviceName}"
            } else {
                "اتصال واي فاي محلي مباشر عالي السرعة"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = extended.subtleText
        )

        Spacer(modifier = Modifier.height(26.dp))

        // عدّاد التقدم الدائري المتدرج
        CircularTransferGauge(
            progressFraction = progress.fraction,
            speedBytesPerSec = progress.speedBytesPerSec,
            etaSeconds = progress.etaSeconds
        )

        Spacer(modifier = Modifier.height(24.dp))

        // بطاقة العنصر النشط حالياً
        GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                progress.activeCategory?.let { cat ->
                    CategoryIconBadge(category = cat, size = 44.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = progress.activeCategory?.displayNameAr ?: "جارٍ التحضير...",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = progress.currentItemName.ifBlank { "يُرجى الانتظار..." },
                        style = MaterialTheme.typography.bodyMedium,
                        color = extended.subtleText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // إحصائيات البيانات المنقولة والعناصر
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            StatMiniCard(
                icon = Icons.Rounded.DataUsage,
                label = "البيانات المنقولة",
                value = "${FormatUtils.formatBytes(progress.transferredBytes)} / ${FormatUtils.formatBytes(progress.totalBytes)}",
                modifier = Modifier.weight(1f)
            )
            StatMiniCard(
                icon = Icons.Rounded.Inventory2,
                label = "العناصر المكتملة",
                value = "${progress.completedItems} / ${progress.totalItems}",
                modifier = Modifier.weight(1f)
            )
        }

        if (!progress.errorMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(14.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = CloneColors.RoseError.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, CloneColors.RoseError.copy(alpha = 0.5f))
            ) {
                Text(
                    text = progress.errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = CloneColors.RoseError,
                    modifier = Modifier.padding(12.dp),
                    textAlign = TextAlign.Center
                )
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        // تنبيه إبقاء الجهازين متقاربين
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, extended.cardBorder)
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = extended.warning,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "أبقِ الجهازين متقاربين ولا تُغلق الواي فاي حتى يكتمل النقل.",
                    style = MaterialTheme.typography.labelMedium,
                    color = extended.subtleText
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        OutlinedButton(
            onClick = { showCancelDialog = true },
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, CloneColors.RoseError.copy(alpha = 0.6f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = CloneColors.RoseError)
        ) {
            Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text("إلغاء عملية النقل", fontWeight = FontWeight.Bold)
        }
    }

    if (showCancelDialog) {
        AlertDialog(
            onDismissRequest = { showCancelDialog = false },
            title = { Text("إلغاء الاستنساخ؟") },
            text = { Text("سيتم إيقاف نقل الملفات المتبقية فوراً. الملفات التي اكتمل نقلها ستبقى محفوظة.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCancelDialog = false
                        onConfirmCancel()
                    }
                ) {
                    Text("نعم، إلغاء", color = CloneColors.RoseError, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCancelDialog = false }) {
                    Text("متابعة النقل")
                }
            }
        )
    }
}

@Composable
private fun StatMiniCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    GlassCard(modifier = modifier, cornerRadius = 18.dp) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = LocalExtendedColors.current.cyanAccent,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = LocalExtendedColors.current.subtleText
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
