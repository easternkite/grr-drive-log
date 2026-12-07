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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp

/**
 * Vector steering wheel gauge rotated by [steeringAngleDeg] (clockwise positive), clamped to
 * `±[maxAngleDeg]`, with a fixed 12 o'clock reference index and a rotating rim marker.
 *
 * When [steeringAngleDeg] is `null` or non-finite, the wheel rests at `0°` in dimmed track colours
 * and shows an en dash (`"–"`).
 */
@Composable
public fun SteeringWheelGauge(
    steeringAngleDeg: Double?,
    modifier: Modifier = Modifier,
    maxAngleDeg: Double = 540.0,
    size: Dp = OverlayHudDefaults.SteeringWheelSize,
    readoutStyle: TextStyle? = null,
) {
    val theme = LocalOverlayHudTheme.current
    val colors = theme.colors
    val typography = theme.typography
    val spacing = theme.spacing
    val numberStyle = readoutStyle ?: typography.readout

    val hasAngle = steeringAngleDeg != null && steeringAngleDeg.isFinite()
    val safeMax = maxAngleDeg.coerceAtLeast(1.0)
    val clampedAngle = if (hasAngle) steeringAngleDeg.coerceIn(-safeMax, safeMax).toFloat() else 0f

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(modifier = Modifier.size(size)) {
            drawSteeringWheel(
                angleDeg = clampedAngle,
                active = hasAngle,
                colors = colors,
            )
        }
        Spacer(modifier = Modifier.height(spacing.xs))
        BasicText(
            text = formatSteeringDegrees(steeringAngleDeg),
            style = numberStyle.copy(color = if (hasAngle) colors.text else colors.textDim),
            maxLines = 1,
        )
        BasicText(
            text = "STEER",
            style = typography.label.copy(color = colors.textDim),
            maxLines = 1,
        )
    }
}

private fun DrawScope.drawSteeringWheel(
    angleDeg: Float,
    active: Boolean,
    colors: OverlayHudColors,
) {
    val minDim = size.minDimension
    if (minDim <= 0f) return

    val rimStroke = minDim * 0.11f
    val spokeStroke = minDim * 0.08f
    val hubStroke = minDim * 0.035f
    val outerRadius = minDim * 0.38f
    val hubRadius = minDim * 0.135f
    val topIndexHeight = minDim * 0.065f
    val topIndexGap = minDim * 0.03f

    // Fixed 12 o'clock index mark outside the rotating rim.
    val indexBottomY = center.y - outerRadius - rimStroke * 0.5f - topIndexGap
    val indexTopY = (indexBottomY - topIndexHeight).coerceAtLeast(0f)
    drawLine(
        color = colors.textDim,
        start = Offset(center.x, indexTopY),
        end = Offset(center.x, indexBottomY),
        strokeWidth = hubStroke,
        cap = StrokeCap.Round,
    )

    val rimColor = colors.tube
    val spokeColor = if (active) colors.textDim else colors.tube
    val markerColor = if (active) colors.accent else colors.textDim

    rotate(degrees = angleDeg, pivot = center) {
        // Outer wheel rim.
        drawCircle(
            color = rimColor,
            radius = outerRadius,
            center = center,
            style = Stroke(width = rimStroke),
        )

        // Three spokes: left (180 deg), right (0 deg), and bottom (90 deg).
        val spokeReach = outerRadius - rimStroke * 0.35f
        drawLine(
            color = spokeColor,
            start = Offset(center.x - hubRadius, center.y),
            end = Offset(center.x - spokeReach, center.y),
            strokeWidth = spokeStroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = spokeColor,
            start = Offset(center.x + hubRadius, center.y),
            end = Offset(center.x + spokeReach, center.y),
            strokeWidth = spokeStroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = spokeColor,
            start = Offset(center.x, center.y + hubRadius),
            end = Offset(center.x, center.y + spokeReach),
            strokeWidth = spokeStroke,
            cap = StrokeCap.Round,
        )

        // Inner hub circle.
        drawCircle(
            color = colors.surface,
            radius = hubRadius,
            center = center,
        )
        drawCircle(
            color = spokeColor,
            radius = hubRadius,
            center = center,
            style = Stroke(width = hubStroke),
        )

        // Small accent marker at 12 o'clock on the rotating rim.
        val rimArcTopLeft = Offset(center.x - outerRadius, center.y - outerRadius)
        val rimArcSize = Size(outerRadius * 2f, outerRadius * 2f)
        drawArc(
            color = markerColor,
            startAngle = -99f,
            sweepAngle = 18f,
            useCenter = false,
            topLeft = rimArcTopLeft,
            size = rimArcSize,
            style = Stroke(width = rimStroke, cap = StrokeCap.Butt),
        )
    }
}

@Preview
@Composable
private fun SteeringWheelGaugePreview() {
    ProvideOverlayHudTheme {
        val spacing = LocalOverlayHudTheme.current.spacing
        Box(
            modifier = Modifier
                .background(OverlayHudDefaults.PreviewBackdrop)
                .padding(spacing.lg),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.xl)) {
                SteeringWheelGauge(steeringAngleDeg = 124.0)
                SteeringWheelGauge(steeringAngleDeg = null)
            }
        }
    }
}
