package com.easternkite.grrdrivelog.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp

/**
 * Dual vertical pedal-position bars (`ACC` and `BRK`) on rounded `tube` tracks.
 *
 * When [accelPercent] is `null`, the accelerator bar gracefully falls back to
 * [throttleFallbackPercent]; when both are `null`, the bar stays empty and renders `"–"`.
 */
@Composable
public fun PedalBarsGauge(
    accelPercent: Double?,
    brakePercent: Double?,
    modifier: Modifier = Modifier,
    throttleFallbackPercent: Double? = null,
    height: Dp = OverlayHudDefaults.PedalBarsHeight,
    readoutStyle: TextStyle? = null,
) {
    val theme = LocalOverlayHudTheme.current
    val colors = theme.colors
    val typography = theme.typography
    val spacing = theme.spacing
    val numberStyle = readoutStyle ?: typography.readout

    val effectiveAccel = accelPercent ?: throttleFallbackPercent
    val hasAccel = effectiveAccel != null && effectiveAccel.isFinite()
    val hasBrake = brakePercent != null && brakePercent.isFinite()

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        verticalAlignment = Alignment.Bottom,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            BasicText(
                text = formatPercent(effectiveAccel),
                style = numberStyle.copy(color = if (hasAccel) colors.text else colors.textDim),
                maxLines = 1,
            )
            Spacer(modifier = Modifier.height(spacing.xs))
            Canvas(
                modifier = Modifier
                    .width(OverlayHudDefaults.PedalBarWidth)
                    .height(height),
            ) {
                drawPedalBar(
                    percent = effectiveAccel,
                    trackColor = colors.tube,
                    fillBrush = Brush.verticalGradient(
                        colors = listOf(colors.acceleratorHigh, colors.acceleratorLow),
                        startY = 0f,
                        endY = size.height,
                    ),
                )
            }
            Spacer(modifier = Modifier.height(spacing.xs))
            BasicText(
                text = "ACC",
                style = typography.label.copy(color = colors.textDim),
                maxLines = 1,
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            BasicText(
                text = formatPercent(brakePercent),
                style = numberStyle.copy(color = if (hasBrake) colors.text else colors.textDim),
                maxLines = 1,
            )
            Spacer(modifier = Modifier.height(spacing.xs))
            Canvas(
                modifier = Modifier
                    .width(OverlayHudDefaults.PedalBarWidth)
                    .height(height),
            ) {
                drawPedalBar(
                    percent = brakePercent,
                    trackColor = colors.tube,
                    fillBrush = SolidColor(colors.brake),
                )
            }
            Spacer(modifier = Modifier.height(spacing.xs))
            BasicText(
                text = "BRK",
                style = typography.label.copy(color = colors.textDim),
                maxLines = 1,
            )
        }
    }
}

private fun DrawScope.drawPedalBar(
    percent: Double?,
    trackColor: Color,
    fillBrush: Brush,
) {
    if (size.width <= 0f || size.height <= 0f) return
    val radius = size.width / 2f
    val corner = CornerRadius(radius, radius)

    drawRoundRect(
        color = trackColor,
        topLeft = Offset.Zero,
        size = size,
        cornerRadius = corner,
    )

    if (percent == null || !percent.isFinite()) return
    val fraction = (percent.coerceIn(0.0, 100.0) / 100.0).toFloat()
    if (fraction <= 0f) return

    val fillHeight = size.height * fraction
    val clip = Path().apply {
        addRoundRect(
            RoundRect(
                rect = Rect(Offset.Zero, size),
                cornerRadius = corner,
            ),
        )
    }
    clipPath(clip) {
        drawRect(
            brush = fillBrush,
            topLeft = Offset(0f, size.height - fillHeight),
            size = Size(size.width, fillHeight),
        )
    }
}

@Preview
@Composable
private fun PedalBarsGaugePreview() {
    ProvideOverlayHudTheme {
        val spacing = LocalOverlayHudTheme.current.spacing
        Box(
            modifier = Modifier
                .background(OverlayHudDefaults.PreviewBackdrop)
                .padding(spacing.lg),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.xl)) {
                PedalBarsGauge(accelPercent = 68.0, brakePercent = 12.0)
                PedalBarsGauge(accelPercent = null, brakePercent = null, throttleFallbackPercent = 35.0)
                PedalBarsGauge(accelPercent = null, brakePercent = null)
            }
        }
    }
}
