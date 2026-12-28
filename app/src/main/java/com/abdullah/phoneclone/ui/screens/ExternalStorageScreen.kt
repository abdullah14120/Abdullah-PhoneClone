package com.abdullah.phoneclone.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.abdullah.phoneclone.core.storage.ExternalBackupInfo
import com.abdullah.phoneclone.core.storage.ExternalVolumeInfo
import com.abdullah.phoneclone.core.storage.ExternalVolumeType
import com.abdullah.phoneclone.ui.components.AnimatedRadarPulse
import com.abdullah.phoneclone.ui.components.GlassCard
import com.abdullah.phoneclone.ui.components.GradientPrimaryButton
import com.abdullah.phoneclone.ui.theme.CloneColors
import com.abdullah.phoneclone.ui.theme.LocalExtendedColors
import com.abdullah.phoneclone.ui.util.FormatUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ExternalStorageScreen(
    volumes: List<ExternalVolumeInfo>,
    selectedVolume: ExternalVolumeInfo?,
    backups: List<ExternalBackupInfo>,
    isScanning: Boolean,
    onSelectVolume: (ExternalVolumeInfo) -> Unit,
    onRefresh: () -> Unit,
    onStartBackup: () -> Unit,
    onSelectRestoreBackup: (ExternalBackupInfo) -> Unit,
    onDeleteBackup: (ExternalBackupInfo) -> Unit,
    onBack: () -> Unit
) {
    val extended = LocalExtendedColors.current
    var pendingDeleteBackup by remember { mutableStateOf<ExternalBackupInfo?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // الشريط العلوي
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, extended.cardBorder)
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(42.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                }
            }

            Text(
                text = "التخزين الخارجي",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground
            )

            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, extended.cardBorder)
            ) {
                IconButton(onClick = onRefresh, modifier = Modifier.size(42.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = extended.cyanAccent
                    )
                }
            }
        }

        when {
            isScanning && volumes.isEmpty() -> {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = CloneColors.CyanAccent)
                }
            }

            volumes.isEmpty() || selectedVolume == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        AnimatedRadarPulse(
                            accentColor = CloneColors.CyanAccent,
                            centerIcon = Icons.Rounded.SdStorage
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        Text(
                            text = "وصّل بطاقة SD أو فلاشة USB",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // شريط اختيار الوحدة (في حال وجود SD + USB OTG معاً)
                    if (volumes.size > 1) {
                        item {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(volumes, key = { it.id }) { vol ->
                                    val selected = vol.id == selectedVolume.id
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = if (selected) {
                                            CloneColors.IndigoPrimary.copy(alpha = 0.18f)
                                        } else {
                                            MaterialTheme.colorScheme.surface
                                        },
                                        border = BorderStroke(
                                            1.dp,
                                            if (selected) CloneColors.IndigoBright else extended.cardBorder
                                        ),
                                        onClick = { onSelectVolume(vol) }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = if (vol.type == ExternalVolumeType.USB_OTG) {
                                                    Icons.Rounded.Usb
                                                } else {
                                                    Icons.Rounded.SdStorage
                                                },
                                                contentDescription = null,
                                                tint = if (selected) CloneColors.IndigoBright else extended.subtleText,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(7.dp))
                                            Text(
                                                text = vol.label,
                                                style = MaterialTheme.typography.labelLarge,
                                                color = if (selected) MaterialTheme.colorScheme.onSurface else extended.subtleText
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // بطاقة الوحدة المتصلة + زر النسخ الاحتياطي
                    item {
                        val usedBytes = (selectedVolume.totalBytes - selectedVolume.freeBytes).coerceAtLeast(0L)
                        val ratio = if (selectedVolume.totalBytes > 0L) {
                            (usedBytes.toFloat() / selectedVolume.totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else 0f

                        GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 24.dp) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(15.dp))
                                        .background(CloneColors.CyanAccent.copy(alpha = 0.15f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (selectedVolume.type == ExternalVolumeType.USB_OTG) {
                                            Icons.Rounded.Usb
                                        } else {
                                            Icons.Rounded.SdStorage
                                        },
                                        contentDescription = null,
                                        tint = extended.cyanAccent,
                                        modifier = Modifier.size(26.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = selectedVolume.label,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "المتاح ${FormatUtils.formatBytes(selectedVolume.freeBytes)} / ${FormatUtils.formatBytes(selectedVolume.totalBytes)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = extended.subtleText
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))
                            LinearProgressIndicator(
                                progress = { ratio },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(50)),
                                color = CloneColors.CyanAccent,
                                trackColor = extended.cardBorder
                            )

                            Spacer(modifier = Modifier.height(16.dp))
                            GradientPrimaryButton(
                                text = "نسخ احتياطي",
                                icon = Icons.Rounded.Backup,
                                enabled = selectedVolume.isWritable && !isScanning,
                                onClick = onStartBackup,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    // عنوان النسخ المحفوظة
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "النسخ المحفوظة (${backups.size})",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            if (isScanning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = CloneColors.CyanAccent
                                )
                            }
                        }
                    }

                    if (backups.isEmpty() && !isScanning) {
                        item {
                            GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                                Text(
                                    text = "لا توجد نسخ محفوظة",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = extended.subtleText,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 12.dp)
                                )
                            }
                        }
                    } else {
                        items(backups, key = { it.manifest.backupId }) { backup ->
                            ExternalBackupCard(
                                backup = backup,
                                onRestore = { onSelectRestoreBackup(backup) },
                                onDelete = { pendingDeleteBackup = backup }
                            )
                        }
                    }

                    item { Spacer(modifier = Modifier.height(16.dp)) }
                }
            }
        }
    }

    pendingDeleteBackup?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteBackup = null },
            title = { Text("حذف النسخة؟") },
            text = { Text(target.manifest.deviceName) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteBackup = null
                        onDeleteBackup(target)
                    }
                ) {
                    Text("حذف", color = CloneColors.RoseError, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteBackup = null }) {
                    Text("إلغاء")
                }
            }
        )
    }
}

@Composable
private fun ExternalBackupCard(
    backup: ExternalBackupInfo,
    onRestore: () -> Unit,
    onDelete: () -> Unit
) {
    val extended = LocalExtendedColors.current
    val dateFormatter = remember { SimpleDateFormat("dd/MM/yyyy • HH:mm", Locale.US) }
    val dateLabel = remember(backup.manifest.createdAtMillis) {
        dateFormatter.format(Date(backup.manifest.createdAtMillis))
    }

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        contentPadding = 14.dp,
        onClick = onRestore
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(CloneColors.IndigoPrimary.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.FolderZip,
                    contentDescription = null,
                    tint = CloneColors.IndigoBright,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = backup.manifest.deviceName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${FormatUtils.formatBytes(backup.manifest.totalBytes)} • ${backup.manifest.totalItems}",
                    style = MaterialTheme.typography.labelMedium,
                    color = extended.cyanAccent
                )
                Text(
                    text = dateLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = extended.subtleText
                )
            }
            FilledTonalButton(
                onClick = onRestore,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Restore,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text("استعادة", fontWeight = FontWeight.Bold)
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    tint = extended.subtleText.copy(alpha = 0.75f),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
