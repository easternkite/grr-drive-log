package com.easternkite.grrdrivelog.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wanted.android.wanted.design.theme.DesignSystemTheme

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

/** Every screen renders on Montage's dark theme. */
@Composable
public fun GrrTheme(content: @Composable () -> Unit) {
    DesignSystemTheme(isDarkTheme = true, content = content)
}

@Preview(name = "GrrTheme · 카빈 테마", showBackground = true, widthDp = 372)
@Composable
private fun GrrThemePreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            GrrText("GRR", fontFamily = FontFamily.Monospace, fontSize = 26.sp, color = colors.primaryNormal)
            GrrText("DRIVE LOG", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = colors.labelAlternative)
        }
    }
}

@Preview(name = "grrType · 타입 스케일", showBackground = true, widthDp = 372)
@Composable
private fun GrrTypePreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        val type = grrType()
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            GrrText("042", style = type.speedReadout, color = colors.labelNormal)
            GrrText("2026.12.02 (수)", style = type.screenTitle, color = colors.labelNormal)
            GrrText("최근 주행", style = type.sectionTitle, color = colors.labelNormal)
            GrrText(
                "그랜저에 시동이 걸려 블루투스가 붙으면 바로 시작합니다",
                style = type.body,
                color = colors.labelAlternative,
            )
            GrrText("GPS 수신", style = type.label, color = colors.statusPositive)
        }
    }
}
