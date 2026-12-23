package com.abdullah.phoneclone.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = if (role == AppRole.SENDER) "جارٍ الإرسال" else "جارٍ الاستقبال",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground
        )
        if (progress.peerDeviceName.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = progress.peerDeviceName,
                style = MaterialTheme.typography.labelMedium,
                color = extended.subtleText
            )
        }

        Spacer(modifier = Modifier.weight(0.6f))

        CircularTransferGauge(
            progressFraction = progress.fraction,
            speedBytesPerSec = progress.speedBytesPerSec,
            etaSeconds = progress.etaSeconds
        )

        Spacer(modifier = Modifier.height(32.dp))

        // صف العنصر الجاري نقله
        GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp, contentPadding = 14.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                progress.activeCategory?.let { cat ->
                    CategoryIconBadge(category = cat, size = 40.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = progress.activeCategory?.displayNameAr ?: "...",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (progress.currentItemName.isNotBlank()) {
                        Text(
                            text = progress.currentItemName,
                            style = MaterialTheme.typography.labelMedium,
                            color = extended.subtleText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // مؤشران مضغوطان للحجم والعدد
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CompactMetricCard(
                label = "الحجم",
                value = "${FormatUtils.formatBytes(progress.transferredBytes)} / ${FormatUtils.formatBytes(progress.totalBytes)}",
                modifier = Modifier.weight(1f)
            )
            CompactMetricCard(
                label = "العناصر",
                value = "${progress.completedItems} / ${progress.totalItems}",
                modifier = Modifier.weight(1f)
            )
        }

        if (!progress.errorMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(14.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = CloneColors.RoseError.copy(alpha = 0.14f)
            ) {
                Text(
                    text = progress.errorMessage,
                    style = MaterialTheme.typography.labelLarge,
                    color = CloneColors.RoseError,
                    modifier = Modifier.padding(12.dp),
                    textAlign = TextAlign.Center
                )
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        OutlinedButton(
            onClick = { showCancelDialog = true },
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, CloneColors.RoseError.copy(alpha = 0.5f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = CloneColors.RoseError)
        ) {
            Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("إلغاء", fontWeight = FontWeight.Bold)
        }
    }

    if (showCancelDialog) {
        AlertDialog(
            onDismissRequest = { showCancelDialog = false },
            title = { Text("إلغاء النقل؟") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCancelDialog = false
                        onConfirmCancel()
                    }
                ) {
                    Text("إلغاء النقل", color = CloneColors.RoseError, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCancelDialog = false }) {
                    Text("متابعة")
                }
            }
        )
    }
}

@Composable
private fun CompactMetricCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    GlassCard(modifier = modifier, cornerRadius = 18.dp, contentPadding = 14.dp) {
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
