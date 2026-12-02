package com.easternkite.grrdrivelog.home

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wanted.android.wanted.design.theme.DesignSystemTheme

/**
 * Text for the Montage-based screens.
 *
 * montage-kmp 0.0.12 publishes no public text composable and exposes no Compose API on its Android
 * compile classpath, so the app renders text through the Compose foundation primitive while taking
 * its styles from Montage's type scale ([grrType]).
 */
@Composable
public fun GrrText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = TextStyle.Default,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontFamily: FontFamily? = null,
    fontWeight: FontWeight? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val merged = style.merge(
        TextStyle(
            color = color,
            fontSize = fontSize,
            fontFamily = fontFamily,
            fontWeight = fontWeight,
            letterSpacing = letterSpacing,
        ),
    )
    BasicText(
        text = text,
        modifier = modifier,
        style = if (textAlign != null) merged.copy(textAlign = textAlign) else merged,
        maxLines = maxLines,
        overflow = overflow,
    )
}

/** The cabin toggle. Montage keeps its own switch internal, so the app draws it from the same tokens. */
@Composable
public fun GrrSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DesignSystemTheme.colors
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 23.dp else 3.dp,
        animationSpec = tween(durationMillis = 180),
    )
    Box(
        modifier = modifier
            .size(width = 48.dp, height = 28.dp)
            .background(
                color = if (checked) colors.primaryNormal else colors.fillStrong,
                shape = RoundedCornerShape(50),
            )
            .clickable { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .padding(start = thumbOffset)
                .size(22.dp)
                .background(
                    color = if (checked) colors.labelNormal else colors.labelAlternative,
                    shape = CircleShape,
                ),
        )
    }
}

/** One-pixel rule on the cabin outline token; Material's divider is not part of this UI stack. */
@Composable
public fun GrrDivider(modifier: Modifier = Modifier) {
    val colors = DesignSystemTheme.colors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(colors.lineNormalNormal),
    )
}

@Preview(name = "GrrText · 본문/라벨", showBackground = true, widthDp = 372)
@Composable
private fun GrrTextPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalNormal).padding(20.dp)) {
            GrrText(
                "GRR",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 26.sp,
                color = colors.primaryNormal,
            )
            GrrText("아직 기록이 없습니다", fontSize = 14.sp, color = colors.labelNormal)
            GrrText(
                "시동을 걸고 블루투스가 연결되면 자동으로 시작합니다",
                fontSize = 11.sp,
                color = colors.labelAlternative,
            )
            GrrText("GPS 수신", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = colors.statusPositive)
        }
    }
}

@Preview(name = "GrrSwitch · 켜짐/꺼짐", showBackground = true, widthDp = 372)
@Composable
private fun GrrSwitchPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalAlternative).padding(20.dp)) {
            Row {
                GrrSwitch(checked = true, onCheckedChange = {})
                Spacer(Modifier.width(16.dp))
                GrrSwitch(checked = false, onCheckedChange = {})
            }
        }
    }
}

@Preview(name = "GrrDivider · 구분선", showBackground = true, widthDp = 372)
@Composable
private fun GrrDividerPreview() {
    GrrTheme {
        val colors = DesignSystemTheme.colors
        Column(Modifier.fillMaxWidth().background(colors.backgroundNormalAlternative).padding(20.dp)) {
            GrrText("차량 블루투스 연결 시 자동 기록", fontSize = 14.sp, color = colors.labelNormal)
            Spacer(Modifier.height(12.dp))
            GrrDivider()
            Spacer(Modifier.height(12.dp))
            GrrText("연결이 끊기면 자동 종료", fontSize = 14.sp, color = colors.labelNormal)
        }
    }
}
