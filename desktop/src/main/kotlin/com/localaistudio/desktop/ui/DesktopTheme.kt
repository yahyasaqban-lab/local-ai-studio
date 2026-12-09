package com.localaistudio.desktop.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val StudioBackground = Color(0xFF0D1117)
val StudioSurface = Color(0xFF151B23)
val StudioSurfaceElevated = Color(0xFF1C2430)
val StudioOutline = Color(0xFF2D3748)
val StudioBlue = Color(0xFF8AB4F8)
val StudioBlueContainer = Color(0xFF1B3459)
val StudioTeal = Color(0xFF34D399)
val StudioAmber = Color(0xFFFBBF24)
val StudioCoral = Color(0xFFF87171)
val StudioTextPrimary = Color(0xFFE6EDF3)
val StudioTextSecondary = Color(0xFF919EAB)

private val DesktopDarkColors = darkColorScheme(
    primary = StudioBlue,
    onPrimary = Color(0xFF0A192F),
    primaryContainer = StudioBlueContainer,
    onPrimaryContainer = Color(0xFFD2E3FC),
    secondary = StudioTeal,
    onSecondary = Color(0xFF052E16),
    background = StudioBackground,
    onBackground = StudioTextPrimary,
    surface = StudioSurface,
    onSurface = StudioTextPrimary,
    surfaceVariant = StudioSurfaceElevated,
    onSurfaceVariant = StudioTextSecondary,
    outline = StudioOutline,
    outlineVariant = Color(0xFF212936),
    error = StudioCoral,
    onError = Color(0xFF3B0A0A)
)

private val DesktopTypography = Typography(
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 15.sp),
    titleSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 13.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 21.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 13.sp, lineHeight = 19.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium, fontSize = 11.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 10.sp)
)

@Composable
fun DesktopStudioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DesktopDarkColors,
        typography = DesktopTypography,
        content = content
    )
}
