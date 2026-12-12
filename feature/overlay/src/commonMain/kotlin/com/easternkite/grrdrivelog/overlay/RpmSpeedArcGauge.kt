package com.easternkite.grrdrivelog.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val ARC_START_DEG: Float = 135f
private const val ARC_SWEEP_DEG: Float = 270f
private const val TICK_STEP_RPM: Double = 1000.0

/**
 * 270° tachometer arc with a centered zero-padded speed readout and bottom RPM readout, plus a gear
 * chip above the speed when the log carries a transmission gear.
 *
 * The redline band (`[redlineRpm]..[maxRpm]`) is painted underneath the active `accent` RPM sweep
 * so it remains visible as a red zone even when idle. A `null` [speedKph] renders `"---"`, and a
 * `null` [rpm] leaves the sweep empty and prints `"– RPM"`. [maxSpeedKph] defines the gauge's
 * nominal speed ceiling for callers that also scale speed readouts. Neither [gear] nor [gearSelector]
 * set draws no chip, which keeps a log recorded without an adapter rendering exactly as before; when
 * both are present the selector label wins, because `D3` says more than `3`.
 */
@Composable
public fun RpmSpeedArcGauge(
    speedKph: Double?,
    rpm: Double?,
    modifier: Modifier = Modifier,
    gear: Int? = null,
    gearSelector: String? = null,
    maxSpeedKph: Double = 200.0,
    maxRpm: Double = 8000.0,
    redlineRpm: Double = 6500.0,
    size: Dp = OverlayHudDefaults.RpmSpeedArcSize,
    readoutStyle: TextStyle? = null,
) {
    val theme = LocalOverlayHudTheme.current
    val colors = theme.colors
    val typography = theme.typography
    val spacing = theme.spacing
    val gearStyle = readoutStyle ?: typography.readout

    val hasSpeed = speedKph != null && speedKph.isFinite()
    val clampedSpeed = if (hasSpeed) speedKph.coerceIn(0.0, maxSpeedKph.coerceAtLeast(1.0)) else null

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawTachometerArc(
                rpm = rpm,
                maxRpm = maxRpm,
                redlineRpm = redlineRpm,
                colors = colors,
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (gear != null || gearSelector != null) {
                GearBadge(gear = gear, readoutStyle = gearStyle, selector = gearSelector)
                Spacer(modifier = Modifier.height(spacing.xs))
            }
            BasicText(
                text = if (clampedSpeed != null) formatSpeedKph(clampedSpeed) else "---",
                style = typography.hero.copy(color = if (hasSpeed) colors.text else colors.textDim),
                maxLines = 1,
            )
            BasicText(
                text = "km/h",
                style = typography.label.copy(color = colors.textDim),
                maxLines = 1,
            )
        }

        BasicText(
            text = "${formatRpm(rpm)} RPM",
            style = typography.readout.copy(color = colors.textDim),
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = spacing.sm),
        )
    }
}

private fun DrawScope.drawTachometerArc(
    rpm: Double?,
    maxRpm: Double,
    redlineRpm: Double,
    colors: OverlayHudColors,
) {
    val minDim = size.minDimension
    if (minDim <= 0f || maxRpm <= 0.0) return

    val strokeWidth = minDim * 0.072f
    val inset = strokeWidth * 0.6f
    val arcTopLeft = Offset(inset, inset)
    val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
    val arcStroke = Stroke(width = strokeWidth, cap = StrokeCap.Round)

    // Full 270 deg tube track.
    drawArc(
        color = colors.tube,
        startAngle = ARC_START_DEG,
        sweepAngle = ARC_SWEEP_DEG,
        useCenter = false,
        topLeft = arcTopLeft,
        size = arcSize,
        style = arcStroke,
    )

    // Redline zone drawn under the active accent sweep.
    if (redlineRpm < maxRpm) {
        val redStartFraction = (redlineRpm / maxRpm).coerceIn(0.0, 1.0).toFloat()
        val redStartAngle = ARC_START_DEG + ARC_SWEEP_DEG * redStartFraction
        val redSweep = ARC_SWEEP_DEG * (1f - redStartFraction)
        drawArc(
            color = colors.brake,
            startAngle = redStartAngle,
            sweepAngle = redSweep,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = arcStroke,
        )
    }

    // Small radial tick marks every 1,000 RPM in textDim.
    val radius = (minDim - inset * 2f) / 2f
    val tickOuterR = radius - strokeWidth * 0.75f
    val tickInnerR = tickOuterR - minDim * 0.04f
    val tickStroke = (minDim * 0.01f).coerceAtLeast(1f)
    var tickRpm = 0.0
    while (tickRpm <= maxRpm + 1e-6) {
        val angleDeg = ARC_START_DEG.toDouble() + ARC_SWEEP_DEG.toDouble() * (tickRpm / maxRpm)
        val angleRad = angleDeg * PI / 180.0
        val cosA = cos(angleRad).toFloat()
        val sinA = sin(angleRad).toFloat()
        drawLine(
            color = colors.textDim,
            start = Offset(center.x + tickInnerR * cosA, center.y + tickInnerR * sinA),
            end = Offset(center.x + tickOuterR * cosA, center.y + tickOuterR * sinA),
            strokeWidth = tickStroke,
            cap = StrokeCap.Round,
        )
        tickRpm += TICK_STEP_RPM
    }

    // Active RPM sweep drawn over the redline zone.
    if (rpm != null && rpm.isFinite()) {
        val rpmFraction = (rpm / maxRpm).coerceIn(0.0, 1.0).toFloat()
        if (rpmFraction > 0f) {
            drawArc(
                color = colors.accent,
                startAngle = ARC_START_DEG,
                sweepAngle = ARC_SWEEP_DEG * rpmFraction,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = arcStroke,
            )
        }
    }
}

@Preview
@Composable
private fun RpmSpeedArcGaugePreview() {
    ProvideOverlayHudTheme {
        val spacing = LocalOverlayHudTheme.current.spacing
        Box(
            modifier = Modifier
                .background(OverlayHudDefaults.PreviewBackdrop)
                .padding(spacing.lg),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.xl)) {
                RpmSpeedArcGauge(speedKph = 92.4, rpm = 2450.0, gear = 3)
                RpmSpeedArcGauge(speedKph = null, rpm = null)
            }
        }
    }
}
