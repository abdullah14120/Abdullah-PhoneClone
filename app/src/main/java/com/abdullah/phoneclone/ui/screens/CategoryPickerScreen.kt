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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.abdullah.phoneclone.core.protocol.AppCatalogItem
import com.abdullah.phoneclone.core.protocol.CategorySummary
import com.abdullah.phoneclone.core.protocol.DataCategory
import com.abdullah.phoneclone.core.protocol.DeviceSummary
import com.abdullah.phoneclone.ui.components.CategoryIconBadge
import com.abdullah.phoneclone.ui.components.GlassCard
import com.abdullah.phoneclone.ui.components.GradientPrimaryButton
import com.abdullah.phoneclone.ui.components.categoryAccentColor
import com.abdullah.phoneclone.ui.theme.CloneColors
import com.abdullah.phoneclone.ui.theme.LocalExtendedColors
import com.abdullah.phoneclone.ui.util.FormatUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryPickerScreen(
    remoteSummary: DeviceSummary,
    remoteApps: List<AppCatalogItem>,
    selectedCategories: Set<DataCategory>,
    selectedAppPackages: Set<String>,
    selectedBytes: Long,
    receiverFreeBytes: Long,
    serverHostIp: String,
    serverPort: Int,
    sessionToken: String,
    onToggleCategory: (DataCategory) -> Unit,
    onToggleApp: (String) -> Unit,
    onSetAllAppsSelected: (Boolean) -> Unit,
    onStartTransfer: () -> Unit,
    onBack: () -> Unit
) {
    val extended = LocalExtendedColors.current
    var showAppsSheet by remember { mutableStateOf(false) }

    val hasEnoughSpace = receiverFreeBytes <= 0L || selectedBytes <= receiverFreeBytes
    val usageRatio = if (receiverFreeBytes > 0L) {
        (selectedBytes.toFloat() / receiverFreeBytes.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, extended.cardBorder)
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "رجوع")
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "اختر البيانات للاستنساخ",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "متصل مع ${remoteSummary.deviceName}",
                        style = MaterialTheme.typography.labelMedium,
                        color = extended.success
                    )
                }
            }
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, extended.cardBorder),
                shadowElevation = 12.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "الحجم المختار للنقل",
                            style = MaterialTheme.typography.bodyMedium,
                            color = extended.subtleText
                        )
                        Text(
                            text = FormatUtils.formatBytes(selectedBytes),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                            color = if (hasEnoughSpace) MaterialTheme.colorScheme.onSurface else CloneColors.RoseError
                        )
                    }
                    if (!hasEnoughSpace) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "المساحة المتاحة على هذا الهاتف (${FormatUtils.formatBytes(receiverFreeBytes)}) غير كافية",
                            style = MaterialTheme.typography.labelMedium,
                            color = CloneColors.RoseError
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    GradientPrimaryButton(
                        text = "ابدأ الاستنساخ الآن",
                        icon = Icons.Rounded.RocketLaunch,
                        enabled = selectedCategories.isNotEmpty() && hasEnoughSpace,
                        onClick = onStartTransfer,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // بطاقة معلومات الجهاز القديم وفحص المساحة المتاحة
            item {
                GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 22.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(CloneColors.IndigoPrimary.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PhoneAndroid,
                                contentDescription = null,
                                tint = CloneColors.IndigoBright
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = remoteSummary.deviceName,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Android ${remoteSummary.androidVersion}",
                                style = MaterialTheme.typography.labelMedium,
                                color = extended.subtleText
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Storage,
                                contentDescription = null,
                                tint = extended.cyanAccent,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "المساحة المتوفرة لديك",
                                style = MaterialTheme.typography.labelMedium,
                                color = extended.subtleText
                            )
                        }
                        Text(
                            text = FormatUtils.formatBytes(receiverFreeBytes),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { usageRatio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(50)),
                        color = if (hasEnoughSpace) CloneColors.CyanAccent else CloneColors.RoseError,
                        trackColor = extended.cardBorder
                    )
                }
            }

            // بطاقات الفئات القابلة للاختيار
            items(remoteSummary.categories, key = { it.category.name }) { catInfo ->
                val isSelected = catInfo.category in selectedCategories
                val isAppCategory = catInfo.category == DataCategory.APPS
                val effectiveCount = if (isAppCategory) selectedAppPackages.size else catInfo.itemCount
                val effectiveBytes = if (isAppCategory) {
                    remoteApps.filter { it.packageName in selectedAppPackages }.sumOf { it.totalSizeBytes }
                } else {
                    catInfo.totalBytes
                }

                CategorySelectionRow(
                    summary = catInfo,
                    effectiveCount = effectiveCount,
                    effectiveBytes = effectiveBytes,
                    isSelected = isSelected,
                    showCustomizeApps = isAppCategory && remoteApps.isNotEmpty(),
                    onToggle = { if (catInfo.itemCount > 0) onToggleCategory(catInfo.category) },
                    onCustomizeApps = { showAppsSheet = true }
                )
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    // نافذة تخصيص التطبيقات المختارة
    if (showAppsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var searchQuery by remember { mutableStateOf("") }
        val filteredApps = remember(remoteApps, searchQuery) {
            if (searchQuery.isBlank()) remoteApps
            else remoteApps.filter {
                it.appName.contains(searchQuery, ignoreCase = true) ||
                    it.packageName.contains(searchQuery, ignoreCase = true)
            }
        }

        ModalBottomSheet(
            onDismissRequest = { showAppsSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(540.dp)
                    .padding(horizontal = 18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "التطبيقات (${selectedAppPackages.size}/${remoteApps.size})",
                        style = MaterialTheme.typography.titleLarge
                    )
                    Row {
                        TextButton(onClick = { onSetAllAppsSelected(true) }) { Text("تحديد الكل") }
                        TextButton(onClick = { onSetAllAppsSelected(false) }) { Text("إلغاء الكل") }
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("ابحث عن تطبيق...") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(filteredApps, key = { it.packageName }) { app ->
                        val checked = app.packageName in selectedAppPackages
                        val iconUrl = "http://$serverHostIp:$serverPort/api/app-icon/${app.packageName}?token=$sessionToken"

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onToggleApp(app.packageName) }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(CloneColors.IndigoPrimary.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                AsyncImage(
                                    model = iconUrl,
                                    contentDescription = app.appName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = app.appName,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (app.isSplitApk) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = CloneColors.CyanAccent.copy(alpha = 0.15f)
                                        ) {
                                            Text(
                                                text = "Split (${app.apkCount})",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = extended.cyanAccent,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = "${FormatUtils.formatBytes(app.totalSizeBytes)} • v${app.versionName}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = extended.subtleText
                                )
                            }
                            Checkbox(checked = checked, onCheckedChange = { onToggleApp(app.packageName) })
                        }
                        HorizontalDivider(color = extended.cardBorder.copy(alpha = 0.4f))
                    }
                }
            }
        }
    }
}

@Composable
private fun CategorySelectionRow(
    summary: CategorySummary,
    effectiveCount: Int,
    effectiveBytes: Long,
    isSelected: Boolean,
    showCustomizeApps: Boolean,
    onToggle: () -> Unit,
    onCustomizeApps: () -> Unit
) {
    val extended = LocalExtendedColors.current
    val accent = categoryAccentColor(summary.category)
    val enabled = summary.itemCount > 0

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(enabled = enabled, onClick = onToggle),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (isSelected && enabled) 1.5.dp else 1.dp,
            color = if (isSelected && enabled) accent.copy(alpha = 0.7f) else extended.cardBorder
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CategoryIconBadge(category = summary.category)
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = summary.category.displayNameAr,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface else extended.subtleText
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (enabled) {
                        "$effectiveCount عنصر • ${FormatUtils.formatBytes(effectiveBytes)}"
                    } else {
                        "لا توجد عناصر"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = extended.subtleText
                )
            }

            if (showCustomizeApps) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = CloneColors.IndigoPrimary.copy(alpha = 0.14f),
                    onClick = onCustomizeApps
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null,
                            tint = CloneColors.IndigoBright,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "تخصيص",
                            style = MaterialTheme.typography.labelMedium,
                            color = CloneColors.IndigoBright
                        )
                    }
                }
                Spacer(modifier = Modifier.width(10.dp))
            }

            Icon(
                imageVector = if (isSelected && enabled) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (isSelected && enabled) accent else extended.subtleText.copy(alpha = 0.45f),
                modifier = Modifier.size(26.dp)
            )
        }
    }
}
