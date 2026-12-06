package com.easternkite.grrdrivelog.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Compact load-transfer meter: a square g-plot with one dot for the current longitudinal (vertical)
 * and lateral (horizontal) acceleration, plus the two numbers underneath.
 *
 * The plot spans ±[rangeG] (default 0.8 g), so a hard launch, a hard stop and a brisk corner each
 * move the dot a visible distance without the dot pinning at an edge. A missing reading leaves the
 * dot at the centre and prints an en dash, matching the other gauges.
 */
@Composable
public fun GForceGauge(
    lateralG: Double?,
    longitudinalG: Double?,
    modifier: Modifier = Modifier,
    rangeG: Double = 0.8,
    size: Dp = OverlayHudDefaults.GForceGaugeSize,
) {
    val theme = LocalOverlayHudTheme.current
    val colors = theme.colors
    val typography = theme.typography
    val spacing = theme.spacing

    val lateral = lateralG?.takeIf { it.isFinite() }
    val longitudinal = longitudinalG?.takeIf { it.isFinite() }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(
            text = formatG(longitudinal),
            style = typography.readout.copy(color = colors.text),
            maxLines = 1,
        )
        Spacer(modifier = Modifier.height(spacing.xs))
        Canvas(
            modifier = Modifier
                .size(size)
                .clip(theme.shapes.small)
                .background(colors.tube),
        ) {
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val halfWidth = this.size.width / 2f
            val halfHeight = this.size.height / 2f
            drawLine(
                color = colors.grid,
                start = Offset(0f, center.y),
                end = Offset(this.size.width, center.y),
                strokeWidth = 2f,
            )
            drawLine(
                color = colors.grid,
                start = Offset(center.x, 0f),
                end = Offset(center.x, this.size.height),
                strokeWidth = 2f,
            )
            // A 0.5 g reference ring keeps the dot's travel readable between fixed grids.
            drawCircle(
                color = colors.grid,
                radius = minOf(halfWidth, halfHeight) * 0.5f,
                center = center,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f),
            )
            val x = center.x + (clampFraction(lateral, rangeG) * halfWidth)
            // Braking (negative longitudinal g) moves the dot towards the bottom of the plot.
            val y = center.y - (clampFraction(longitudinal, rangeG) * halfHeight)
            drawLine(
                color = colors.accent,
                start = center,
                end = Offset(x, y),
                strokeWidth = 4f,
                cap = StrokeCap.Round,
            )
            drawCircle(color = colors.accent, radius = 8f, center = Offset(x, y))
        }
        Spacer(modifier = Modifier.height(spacing.xs))
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                text = formatG(lateral),
                style = typography.label.copy(color = colors.textDim),
                maxLines = 1,
            )
            Spacer(modifier = Modifier.width(spacing.xxs))
            BasicText(
                text = "G",
                style = typography.label.copy(color = colors.textDim),
                maxLines = 1,
            )
        }
    }
}

/** `"+0.42"`, `"-0.18"`, or an en dash when the value is unknown. */
public fun formatG(value: Double?): String {
    if (value == null || !value.isFinite()) return "\u2013"
    val rounded = (value * 100.0).roundToInt() / 100.0
    if (abs(rounded) < 0.005) return "0.00"
    return (if (rounded > 0) "+" else "") + rounded.toString()
}

private fun clampFraction(value: Double?, range: Double): Float {
    if (value == null || !value.isFinite() || range <= 0.0) return 0f
    return (value / range).coerceIn(-1.0, 1.0).toFloat()
}

@Preview
@Composable
private fun GForceGaugePreview() {
    ProvideOverlayHudTheme {
        Box(modifier = Modifier.background(OverlayHudDefaults.PreviewBackdrop).padding(16.dp)) {
            Row {
                GForceGauge(lateralG = 0.42, longitudinalG = -0.31)
                Spacer(modifier = Modifier.width(16.dp))
                GForceGauge(lateralG = -0.72, longitudinalG = 0.65)
                Spacer(modifier = Modifier.width(16.dp))
                GForceGauge(lateralG = null, longitudinalG = null)
            }
        }
    }
}
