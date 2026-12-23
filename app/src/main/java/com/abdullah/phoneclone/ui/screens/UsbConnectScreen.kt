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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abdullah.phoneclone.core.usb.UsbBridgeState
import com.abdullah.phoneclone.core.usb.UsbLinkState
import com.abdullah.phoneclone.ui.components.AnimatedRadarPulse
import com.abdullah.phoneclone.ui.components.GlassCard
import com.abdullah.phoneclone.ui.components.GradientPrimaryButton
import com.abdullah.phoneclone.ui.theme.CloneColors
import com.abdullah.phoneclone.ui.theme.LocalExtendedColors
import com.abdullah.phoneclone.ui.viewmodel.AppRole

@Composable
fun UsbConnectScreen(
    role: AppRole,
    usbLinkState: UsbLinkState,
    usbBridgeState: UsbBridgeState,
    onRetry: () -> Unit,
    onBack: () -> Unit
) {
    val extended = LocalExtendedColors.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp)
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
                    text = "الربط السلكي عبر كابل USB-C",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = if (role == AppRole.SENDER) "الهاتف القديم (المرسِل)" else "الهاتف الجديد (المستقبِل)",
                    style = MaterialTheme.typography.labelMedium,
                    color = extended.cyanAccent
                )
            }
        }

        Spacer(modifier = Modifier.height(26.dp))

        // بطاقة حالة اتصال الكابل
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val errorText = when {
                    usbLinkState is UsbLinkState.Error -> usbLinkState.message
                    usbBridgeState is UsbBridgeState.Disconnected -> usbBridgeState.reason
                    else -> null
                }

                when {
                    errorText != null -> {
                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(CircleShape)
                                .background(CloneColors.RoseError.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = CloneColors.RoseError,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "تعذّر الربط عبر USB",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = errorText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = extended.subtleText,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        GradientPrimaryButton(
                            text = "إعادة فحص الكابل",
                            icon = Icons.Rounded.Refresh,
                            onClick = onRetry,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    usbBridgeState is UsbBridgeState.SenderReady -> {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(CloneColors.EmeraldSuccess.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = extended.success,
                                modifier = Modifier.size(40.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "متصل بالكابل مع ${usbBridgeState.peerDeviceName}",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "بانتظار اختيار البيانات وبدء النسخ من الهاتف الجديد...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = extended.subtleText,
                            textAlign = TextAlign.Center
                        )
                    }

                    else -> {
                        AnimatedRadarPulse(
                            accentColor = CloneColors.CyanAccent,
                            centerIcon = Icons.Rounded.Usb
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        val statusTitle = when {
                            usbBridgeState is UsbBridgeState.Handshaking -> "تم اكتشاف الكابل • جارٍ المصافحة..."
                            usbBridgeState is UsbBridgeState.ReceiverProxyReady -> "تم الربط! جارٍ قراءة بيانات الهاتف القديم..."
                            usbLinkState is UsbLinkState.NegotiatingAoa -> "جارٍ تفعيل قناة USB عالية السرعة (AOA)..."
                            usbLinkState is UsbLinkState.RequestingPermission -> "وافق على إذن USB الظاهر على الشاشة"
                            else -> "وصّل الهاتفين بكابل USB-C إلى USB-C"
                        }
                        Text(
                            text = statusTitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "أبقِ التطبيق مفتوحاً على كلا الهاتفين حتى يتم الربط تلقائياً",
                            style = MaterialTheme.typography.bodyMedium,
                            color = extended.subtleText,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        // بطاقة خطوات سريعة للمستخدم
        GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Cable,
                    contentDescription = null,
                    tint = extended.cyanAccent
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "إرشادات الربط السلكي الأسرع",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            StepBullet("1", "استخدم كابل USB-C إلى USB-C (أو محوّل OTG) يدعم نقل البيانات.")
            Spacer(modifier = Modifier.height(8.dp))
            StepBullet("2", "اختر (الهاتف القديم) على جهاز و(الهاتف الجديد) على الجهاز الآخر.")
            Spacer(modifier = Modifier.height(8.dp))
            StepBullet("3", "عند ظهور نافذة النظام لطلب إذن USB اضغط (موافق / OK) فوراً.")
        }
    }
}

@Composable
private fun StepBullet(number: String, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Surface(
            shape = CircleShape,
            color = CloneColors.IndigoPrimary.copy(alpha = 0.18f),
            modifier = Modifier.size(24.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = number,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = CloneColors.IndigoBright
                )
            }
        }
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = LocalExtendedColors.current.subtleText,
            modifier = Modifier.weight(1f)
        )
    }
}
