package com.easternkite.grrdrivelog.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wanted.android.wanted.design.theme.DarkWantedColorScheme
import com.wanted.android.wanted.design.theme.DesignSystemTheme
import com.wanted.android.wanted.design.theme.WantedColorScheme

/** Palette: near-black cabin, warm amber for the active state, cool grey for secondary text. */
public object GrrColors {
    public val Background: Color = Color(0xFF0B0C0E)
    public val Surface: Color = Color(0xFF15171B)
    public val SurfaceHigh: Color = Color(0xFF1E2127)
    public val Outline: Color = Color(0xFF2A2E36)
    public val Amber: Color = Color(0xFFFFC24B)
    public val AmberDim: Color = Color(0x33FFC24B)
    public val AmberInk: Color = Color(0xFF1A1206)
    public val Red: Color = Color(0xFFFF5A5A)
    public val Green: Color = Color(0xFF66E39A)
    public val TextPrimary: Color = Color(0xFFF2F3F5)
    public val TextSecondary: Color = Color(0xFF9AA1AC)
    public val Grid: Color = Color(0xFF232830)
}

/**
 * The cabin palette bound to Montage's semantic roles, so the Montage components this app uses
 * (buttons, dividers, cards) inherit the cabin colours instead of a second, parallel scheme.
 */
private val grrColorScheme: WantedColorScheme = DarkWantedColorScheme.copy(
    primaryNormal = GrrColors.Amber,
    primaryStrong = GrrColors.Amber,
    primaryHeavy = GrrColors.Amber,
    labelNormal = GrrColors.TextPrimary,
    labelStrong = GrrColors.TextPrimary,
    labelNeutral = GrrColors.TextPrimary,
    labelAlternative = GrrColors.TextSecondary,
    labelAssistive = GrrColors.TextSecondary,
    labelDisable = GrrColors.Outline,
    backgroundNormalNormal = GrrColors.Background,
    backgroundNormalAlternative = GrrColors.Surface,
    backgroundElevatedNormal = GrrColors.Surface,
    backgroundElevatedAlternative = GrrColors.SurfaceHigh,
    backgroundTransparentNormal = GrrColors.Background,
    backgroundTransparentAlternative = GrrColors.Surface,
    lineNormalNormal = GrrColors.Outline,
    lineNormalNeutral = GrrColors.Outline,
    lineNormalAlternative = GrrColors.Outline,
    lineSolidNormal = GrrColors.Outline,
    lineSolidNeutral = GrrColors.SurfaceHigh,
    lineSolidAlternative = GrrColors.Grid,
    fillNormal = GrrColors.Surface,
    fillStrong = GrrColors.SurfaceHigh,
    fillAlternative = GrrColors.Grid,
    statusPositive = GrrColors.Green,
    statusNegative = GrrColors.Red,
    statusCautionary = GrrColors.Amber,
)

/** The text styles the screens use, taken from Montage's type scale. */
public class GrrType internal constructor(
    public val speedReadout: TextStyle,
    public val screenTitle: TextStyle,
    public val sectionTitle: TextStyle,
    public val body: TextStyle,
    public val label: TextStyle,
)

/** Montage's type scale, with the cabin readout keeping its monospace face. */
@Composable
public fun grrType(): GrrType {
    val montage = DesignSystemTheme.typography
    return remember(montage) {
        GrrType(
            speedReadout = montage.display1Bold.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 64.sp,
                letterSpacing = (-2).sp,
            ),
            screenTitle = montage.heading2Bold,
            sectionTitle = montage.body1Bold,
            body = montage.body2Regular,
            label = montage.caption2Regular.copy(
                fontFamily = FontFamily.Monospace,
                letterSpacing = 1.sp,
            ),
        )
    }
}

/** Montage theme carrying the cabin palette. Every screen renders inside it. */
@Composable
public fun GrrTheme(content: @Composable () -> Unit) {
    DesignSystemTheme(
        isDarkTheme = true,
        appTheme = grrColorScheme,
        darkAppTheme = grrColorScheme,
        content = content,
    )
}

@Preview(name = "GrrTheme · 카빈 테마", showBackground = true, widthDp = 372)
@Composable
private fun GrrThemePreview() {
    GrrTheme {
        Column(Modifier.fillMaxWidth().background(GrrColors.Background).padding(20.dp)) {
            GrrText("GRR", fontFamily = FontFamily.Monospace, fontSize = 26.sp, color = GrrColors.Amber)
            GrrText("DRIVE LOG", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = GrrColors.TextSecondary)
        }
    }
}

@Preview(name = "grrType · 타입 스케일", showBackground = true, widthDp = 372)
@Composable
private fun GrrTypePreview() {
    GrrTheme {
        val type = grrType()
        Column(Modifier.fillMaxWidth().background(GrrColors.Background).padding(20.dp)) {
            GrrText("042", style = type.speedReadout, color = GrrColors.TextPrimary)
            GrrText("2026.12.02 (수)", style = type.screenTitle, color = GrrColors.TextPrimary)
            GrrText("최근 주행", style = type.sectionTitle, color = GrrColors.TextPrimary)
            GrrText(
                "그랜저에 시동이 걸려 블루투스가 붙으면 바로 시작합니다",
                style = type.body,
                color = GrrColors.TextSecondary,
            )
            GrrText("GPS 수신", style = type.label, color = GrrColors.Green)
        }
    }
}
