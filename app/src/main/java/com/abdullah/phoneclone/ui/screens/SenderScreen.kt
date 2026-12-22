package com.abdullah.phoneclone.ui.screens

import android.graphics.Bitmap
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
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
    isPasswordVisible: Boolean,
    peerDeviceName: String,
    onTogglePasswordVisibility: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit
) {
    val extended = LocalExtendedColors.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var showManualDetails by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        // شريط العنوان
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, extended.cardBorder)
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "رجوع",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column {
                Text(
                    text = "الهاتف القديم (المرسِل)",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "افتح التطبيق على الهاتف الجديد وامسح الرمز",
                    style = MaterialTheme.typography.bodyMedium,
                    color = extended.subtleText
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        when (hotspotState) {
            is HotspotState.Idle,
            is HotspotState.Starting -> {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        AnimatedRadarPulse(
                            accentColor = CloneColors.IndigoBright,
                            centerIcon = Icons.Rounded.WifiTethering
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        Text(
                            text = "جارٍ تجهيز نقطة الاتصال المباشر...",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "يتم الآن إنشاء شبكة محلية آمنة وتشغيل خادم النقل",
                            style = MaterialTheme.typography.bodyMedium,
                            color = extended.subtleText,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            is HotspotState.Error -> {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = CloneColors.RoseError.copy(alpha = 0.5f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(CloneColors.RoseError.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = CloneColors.RoseError,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "تعذّر إنشاء نقطة الاتصال",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = hotspotState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = extended.subtleText,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(20.dp))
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
                            Text("فتح إعدادات الواي فاي")
                        }
                    }
                }
            }

            is HotspotState.Running -> {
                // بطاقة رمز QR الأنيقة
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // شارة الحالة
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (peerDeviceName.isNotEmpty()) {
                                CloneColors.EmeraldSuccess.copy(alpha = 0.16f)
                            } else {
                                CloneColors.CyanAccent.copy(alpha = 0.15f)
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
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
                                    text = if (peerDeviceName.isNotEmpty()) {
                                        "متصل مع $peerDeviceName • بانتظار اختيار البيانات"
                                    } else {
                                        "جاهز • بانتظار مسح الهاتف الجديد"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (peerDeviceName.isNotEmpty()) extended.success else extended.cyanAccent
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(22.dp))

                        // إطار رمز الـ QR بخلفية بيضاء ناصعة لأعلى دقة مسح
                        if (qrBitmap != null) {
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = Color.White,
                                shadowElevation = 10.dp
                            ) {
                                Image(
                                    bitmap = qrBitmap.asImageBitmap(),
                                    contentDescription = "رمز QR للربط",
                                    modifier = Modifier
                                        .size(250.dp)
                                        .padding(14.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(18.dp))

                        Text(
                            text = qrPayload?.deviceName.orEmpty(),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "وجّه كاميرا الهاتف الجديد نحو الرمز للربط التلقائي",
                            style = MaterialTheme.typography.bodyMedium,
                            color = extended.subtleText,
                            textAlign = TextAlign.Center
                        )

                        Spacer(modifier = Modifier.height(12.dp))
                        TextButton(onClick = { showManualDetails = !showManualDetails }) {
                            Text(
                                text = if (showManualDetails) "إخفاء بيانات الاتصال اليدوي" else "مشاكل في الكاميرا؟ عرض بيانات الاتصال اليدوي"
                            )
                        }
                    }
                }

                // الخطة البديلة للاتصال اليدوي (مستوحاة من تجربة EasyShare)
                AnimatedVisibility(visible = showManualDetails && qrPayload != null) {
                    qrPayload?.let { payload ->
                        Spacer(modifier = Modifier.height(14.dp))
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "بيانات الربط اليدوي",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(12.dp))

                            CredentialRow(
                                label = "اسم الشبكة (SSID)",
                                value = payload.ssid,
                                onCopy = {
                                    clipboard.setText(AnnotatedString(payload.ssid))
                                    Toast.makeText(context, "تم نسخ اسم الشبكة", Toast.LENGTH_SHORT).show()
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
                                        text = "كلمة المرور",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = extended.subtleText
                                    )
                                    Text(
                                        text = if (isPasswordVisible) payload.password else "••••••••••••",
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
                                            contentDescription = "إظهار/إخفاء"
                                        )
                                    }
                                    IconButton(onClick = {
                                        clipboard.setText(AnnotatedString(payload.password))
                                        Toast.makeText(context, "تم نسخ كلمة المرور", Toast.LENGTH_SHORT).show()
                                    }) {
                                        Icon(Icons.Rounded.ContentCopy, contentDescription = "نسخ")
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            CredentialRow(
                                label = "العنوان والمنفذ",
                                value = "${payload.hostIp}:${payload.port}",
                                onCopy = {
                                    clipboard.setText(AnnotatedString("${payload.hostIp}:${payload.port}"))
                                    Toast.makeText(context, "تم نسخ العنوان", Toast.LENGTH_SHORT).show()
                                }
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            CredentialRow(
                                label = "رمز المصادقة (Token)",
                                value = payload.token,
                                onCopy = {
                                    clipboard.setText(AnnotatedString(payload.token))
                                    Toast.makeText(context, "تم نسخ التوكن", Toast.LENGTH_SHORT).show()
                                }
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun CredentialRow(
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
                contentDescription = "نسخ",
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
