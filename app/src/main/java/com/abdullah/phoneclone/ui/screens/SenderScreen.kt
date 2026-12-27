package com.abdullah.phoneclone.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abdullah.phoneclone.core.network.HotspotState
import com.abdullah.phoneclone.core.network.NetworkUtils
import com.abdullah.phoneclone.core.qr.QrPayload
import com.abdullah.phoneclone.ui.components.AnimatedRadarPulse
import com.abdullah.phoneclone.ui.components.GlassCard
import com.abdullah.phoneclone.ui.components.GradientPrimaryButton
import com.abdullah.phoneclone.ui.theme.CloneColors
import com.abdullah.phoneclone.ui.theme.LocalExtendedColors

@Composable
fun SenderScreen(
    hotspotState: HotspotState,
    qrPayload: QrPayload?,
    qrBitmap: Bitmap?,
    isBleAdvertising: Boolean,
    isPasswordVisible: Boolean,
    peerDeviceName: String,
    onTogglePasswordVisibility: () -> Unit,
    onSwitchToUsb: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit
) {
    val extended = LocalExtendedColors.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var showManualDetails by remember { mutableStateOf(false) }

    // رفع سطوع الشاشة تلقائياً (>= 78%) أثناء عرض رمز الـ QR وإعادته للوضع الطبيعي عند المغادرة (مستوحى من Smart Switch)
    val shouldBoostBrightness = hotspotState is HotspotState.Running && qrBitmap != null
    DisposableEffect(shouldBoostBrightness) {
        val activity = context.findActivity()
        val window = activity?.window
        if (shouldBoostBrightness && window != null) {
            val currentSys = runCatching {
                Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
            }.getOrDefault(0.5f)
            val lp = window.attributes
            lp.screenBrightness = maxOf(0.78f, currentSys.coerceIn(0.1f, 1.0f))
            window.attributes = lp
        }
        onDispose {
            if (window != null) {
                val lp = window.attributes
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = lp
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // شريط علوي نظيف
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, extended.cardBorder)
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(42.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Text(
                text = "الهاتف القديم",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground
            )

            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, extended.cardBorder)
            ) {
                IconButton(onClick = onSwitchToUsb, modifier = Modifier.size(42.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Usb,
                        contentDescription = "USB-C",
                        tint = extended.cyanAccent
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(34.dp))

        when (hotspotState) {
            is HotspotState.Idle,
            is HotspotState.Starting -> {
                Spacer(modifier = Modifier.height(60.dp))
                AnimatedRadarPulse(
                    accentColor = CloneColors.IndigoBright,
                    centerIcon = Icons.Rounded.WifiTethering
                )
                Spacer(modifier = Modifier.height(22.dp))
                Text(
                    text = "جارٍ التجهيز...",
                    style = MaterialTheme.typography.titleMedium,
                    color = extended.subtleText
                )
            }

            is HotspotState.Error -> {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = CloneColors.RoseError.copy(alpha = 0.45f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(60.dp)
                                .clip(CircleShape)
                                .background(
                                    if (hotspotState.needsLocation) {
                                        CloneColors.AmberWarning.copy(alpha = 0.16f)
                                    } else {
                                        CloneColors.RoseError.copy(alpha = 0.14f)
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (hotspotState.needsLocation) {
                                    Icons.Rounded.LocationOn
                                } else {
                                    Icons.Rounded.ErrorOutline
                                },
                                contentDescription = null,
                                tint = if (hotspotState.needsLocation) {
                                    extended.warning
                                } else {
                                    CloneColors.RoseError
                                },
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = hotspotState.message.ifBlank { "تعذّر تفعيل الشبكة" },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(20.dp))

                        if (hotspotState.needsLocation) {
                            GradientPrimaryButton(
                                text = "تشغيل الموقع",
                                icon = Icons.Rounded.LocationOn,
                                onClick = onOpenLocationSettings,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = onRetry,
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text("إعادة المحاولة")
                            }
                        } else {
                            GradientPrimaryButton(
                                text = "إعادة المحاولة",
                                icon = Icons.Rounded.Refresh,
                                onClick = onRetry,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = { NetworkUtils.openWifiPanel(context) },
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text("إعدادات الواي فاي")
                            }
                        }
                    }
                }
            }

            is HotspotState.Running -> {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (peerDeviceName.isNotEmpty()) {
                            CloneColors.EmeraldSuccess.copy(alpha = 0.15f)
                        } else {
                            CloneColors.CyanAccent.copy(alpha = 0.14f)
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (peerDeviceName.isNotEmpty()) extended.success else extended.cyanAccent
                                    )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = when {
                                    peerDeviceName.isNotEmpty() -> peerDeviceName
                                    hotspotState.isWifiDirect -> "Wi-Fi Direct"
                                    else -> "امسح الرمز"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = if (peerDeviceName.isNotEmpty()) extended.success else extended.cyanAccent
                            )
                        }
                    }

                    if (isBleAdvertising) {
                        Surface(
                            shape = CircleShape,
                            color = CloneColors.IndigoPrimary.copy(alpha = 0.16f)
                        ) {
                            Box(
                                modifier = Modifier.padding(7.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Bluetooth,
                                    contentDescription = "BLE",
                                    tint = CloneColors.IndigoBright,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(26.dp))

                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = Color.White,
                    shadowElevation = 14.dp
                ) {
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier
                                .size(268.dp)
                                .padding(16.dp)
                        )
                    } else {
                        Box(
                            modifier = Modifier.size(268.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                color = CloneColors.IndigoPrimary,
                                strokeWidth = 3.dp
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Text(
                    text = qrPayload?.deviceName.orEmpty(),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(24.dp))

                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, extended.cardBorder),
                    onClick = { showManualDetails = !showManualDetails }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Keyboard,
                            contentDescription = null,
                            tint = extended.subtleText,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (showManualDetails) "إخفاء البيانات" else "اتصال يدوي",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                AnimatedVisibility(visible = showManualDetails && qrPayload != null) {
                    qrPayload?.let { payload ->
                        Column {
                            Spacer(modifier = Modifier.height(16.dp))
                            GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 22.dp) {
                                CompactCopyRow(
                                    label = "SSID",
                                    value = payload.ssid,
                                    onCopy = {
                                        clipboard.setText(AnnotatedString(payload.ssid))
                                        Toast.makeText(context, "تم النسخ", Toast.LENGTH_SHORT).show()
                                    }
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Password",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = extended.subtleText
                                        )
                                        Text(
                                            text = if (isPasswordVisible) payload.password else "••••••••",
                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    Row {
                                        IconButton(onClick = onTogglePasswordVisibility) {
                                            Icon(
                                                imageVector = if (isPasswordVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                        IconButton(onClick = {
                                            clipboard.setText(AnnotatedString(payload.password))
                                            Toast.makeText(context, "تم النسخ", Toast.LENGTH_SHORT).show()
                                        }) {
                                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                CompactCopyRow(
                                    label = "IP : Port",
                                    value = "${payload.hostIp}:${payload.port}",
                                    onCopy = {
                                        clipboard.setText(AnnotatedString("${payload.hostIp}:${payload.port}"))
                                        Toast.makeText(context, "تم النسخ", Toast.LENGTH_SHORT).show()
                                    }
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                CompactCopyRow(
                                    label = "Token",
                                    value = payload.token,
                                    onCopy = {
                                        clipboard.setText(AnnotatedString(payload.token))
                                        Toast.makeText(context, "تم النسخ", Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun CompactCopyRow(
    label: String,
    value: String,
    onCopy: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = LocalExtendedColors.current.subtleText
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                ),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        IconButton(onClick = onCopy) {
            Icon(
                imageVector = Icons.Rounded.ContentCopy,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
