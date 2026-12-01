package com.easternkite.grrdrivelog.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Palette: near-black cabin, warm amber for the active state, cool grey for secondary text. */
public object GrrColors {
    public val Background: Color = Color(0xFF0B0C0E)
    public val Surface: Color = Color(0xFF15171B)
    public val SurfaceHigh: Color = Color(0xFF1E2127)
    public val Outline: Color = Color(0xFF2A2E36)
    public val Amber: Color = Color(0xFFFFC24B)
    public val AmberDim: Color = Color(0x33FFC24B)
    public val Red: Color = Color(0xFFFF5A5A)
    public val Green: Color = Color(0xFF66E39A)
    public val TextPrimary: Color = Color(0xFFF2F3F5)
    public val TextSecondary: Color = Color(0xFF9AA1AC)
    public val Grid: Color = Color(0xFF232830)
}

private val scheme = darkColorScheme(
    primary = GrrColors.Amber,
    onPrimary = Color(0xFF1A1206),
    background = GrrColors.Background,
    onBackground = GrrColors.TextPrimary,
    surface = GrrColors.Surface,
    onSurface = GrrColors.TextPrimary,
    surfaceVariant = GrrColors.SurfaceHigh,
    onSurfaceVariant = GrrColors.TextSecondary,
    outline = GrrColors.Outline,
    error = GrrColors.Red,
)

private val typography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 64.sp,
        letterSpacing = (-2).sp,
    ),
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        letterSpacing = 1.sp,
    ),
)

@Composable
public fun GrrTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, content = content)
}
