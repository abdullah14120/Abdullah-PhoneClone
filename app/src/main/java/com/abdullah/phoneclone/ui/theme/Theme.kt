package com.abdullah.phoneclone.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object CloneColors {
    val IndigoPrimary = Color(0xFF5B5CE6)
    val IndigoBright = Color(0xFF818CF8)
    val VioletAccent = Color(0xFF7C3AED)
    val CyanAccent = Color(0xFF06B6D4)
    val CyanBright = Color(0xFF22D3EE)
    val EmeraldSuccess = Color(0xFF10B981)
    val AmberWarning = Color(0xFFF59E0B)
    val RoseError = Color(0xFFF43F5E)

    val DarkBg = Color(0xFF070B14)
    val DarkSurface = Color(0xFF101624)
    val DarkSurfaceElevated = Color(0xFF172033)
    val DarkBorder = Color(0xFF1E293B)
    val DarkTextPrimary = Color(0xFFF8FAFC)
    val DarkTextSecondary = Color(0xFF94A3B8)

    val LightBg = Color(0xFFF6F8FC)
    val LightSurface = Color(0xFFFFFFFF)
    val LightSurfaceElevated = Color(0xFFF1F5F9)
    val LightBorder = Color(0xFFE2E8F0)
    val LightTextPrimary = Color(0xFF0F172A)
    val LightTextSecondary = Color(0xFF64748B)
}

data class ExtendedCloneColors(
    val cardBorder: Color,
    val glassSurface: Color,
    val subtleText: Color,
    val success: Color,
    val warning: Color,
    val cyanAccent: Color,
    val violetAccent: Color
)

val LocalExtendedColors = staticCompositionLocalOf {
    ExtendedCloneColors(
        cardBorder = CloneColors.DarkBorder,
        glassSurface = CloneColors.DarkSurfaceElevated,
        subtleText = CloneColors.DarkTextSecondary,
        success = CloneColors.EmeraldSuccess,
        warning = CloneColors.AmberWarning,
        cyanAccent = CloneColors.CyanBright,
        violetAccent = CloneColors.VioletAccent
    )
}

private val DarkColorScheme = darkColorScheme(
    primary = CloneColors.IndigoBright,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1E1B4B),
    onPrimaryContainer = Color(0xFFE0E7FF),
    secondary = CloneColors.CyanBright,
    onSecondary = Color(0xFF042F2E),
    secondaryContainer = Color(0xFF164E63),
    onSecondaryContainer = Color(0xFFCFFAFE),
    tertiary = CloneColors.VioletAccent,
    background = CloneColors.DarkBg,
    onBackground = CloneColors.DarkTextPrimary,
    surface = CloneColors.DarkSurface,
    onSurface = CloneColors.DarkTextPrimary,
    surfaceVariant = CloneColors.DarkSurfaceElevated,
    onSurfaceVariant = CloneColors.DarkTextSecondary,
    outline = CloneColors.DarkBorder,
    error = CloneColors.RoseError,
    onError = Color.White
)

private val LightColorScheme = lightColorScheme(
    primary = CloneColors.IndigoPrimary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E7FF),
    onPrimaryContainer = Color(0xFF1E1B4B),
    secondary = CloneColors.CyanAccent,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFFAFE),
    onSecondaryContainer = Color(0xFF083344),
    tertiary = CloneColors.VioletAccent,
    background = CloneColors.LightBg,
    onBackground = CloneColors.LightTextPrimary,
    surface = CloneColors.LightSurface,
    onSurface = CloneColors.LightTextPrimary,
    surfaceVariant = CloneColors.LightSurfaceElevated,
    onSurfaceVariant = CloneColors.LightTextSecondary,
    outline = CloneColors.LightBorder,
    error = CloneColors.RoseError,
    onError = Color.White
)

private val CloneTypography = Typography(
    displaySmall = TextStyle(
        fontWeight = FontWeight.ExtraBold,
        fontSize = 30.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 32.sp
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 28.sp
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 18.sp,
        lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.5.sp,
        lineHeight = 21.sp
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 19.sp
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    )
)

private val CloneShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun PhoneCloneTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val extended = if (darkTheme) {
        ExtendedCloneColors(
            cardBorder = CloneColors.DarkBorder,
            glassSurface = CloneColors.DarkSurfaceElevated,
            subtleText = CloneColors.DarkTextSecondary,
            success = CloneColors.EmeraldSuccess,
            warning = CloneColors.AmberWarning,
            cyanAccent = CloneColors.CyanBright,
            violetAccent = CloneColors.VioletAccent
        )
    } else {
        ExtendedCloneColors(
            cardBorder = CloneColors.LightBorder,
            glassSurface = CloneColors.LightSurfaceElevated,
            subtleText = CloneColors.LightTextSecondary,
            success = Color(0xFF059669),
            warning = Color(0xFFD97706),
            cyanAccent = Color(0xFF0891B2),
            violetAccent = Color(0xFF7C3AED)
        )
    }

    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Rtl,
        LocalExtendedColors provides extended
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = CloneTypography,
            shapes = CloneShapes,
            content = content
        )
    }
}
