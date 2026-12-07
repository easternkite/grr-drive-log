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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.easternkite.grrdrivelog.core.GForcePoint
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private const val G_RING_STEPS: Int = 4
private const val G_TRAIL_MIN_STROKE_FRACTION: Float = 3f / 204f
private const val G_TRAIL_MAX_STROKE_FRACTION: Float = 10f / 204f
private const val G_TRAIL_MIN_ALPHA: Float = 8f / 255f
private const val G_TRAIL_MAX_ALPHA: Float = 170f / 255f
private const val G_OUTER_FRACTION: Float = 0.46f
private const val G_DOT_HALO_FRACTION: Float = 15f / 204f
private const val G_DOT_FRACTION: Float = 10f / 204f
private const val G_DOT_CORE_FRACTION: Float = 4f / 204f
private const val G_PEAK_RING_FRACTION: Float = 10f / 204f
private const val G_RING_STROKE: Float = 2f
private const val G_CROSSHAIR_STROKE: Float = 2f
private const val G_RING_LABEL_INSET: Float = 3f
private const val G_SATURATION_DISTANCE_FRACTION: Float = 1.12f
private const val G_SATURATION_DOT_FRACTION: Float = 0.02f

/**
 * Friction-circle load-transfer meter: a ±[rangeG] g-g plot whose four rings and their labels follow
 * [rangeG] (1.0 g ⇒ 0.25/0.50/0.75/1.00 g), a fading 1.5 s trail of smoothed load points ([trail]),
 * the session peak ([peak]) and a bright current point.
 *
 * The dot is placed from [lateralG] (right) and [longitudinalG] (up = accelerating) and clamped to
 * the dial circle by the reading's magnitude, so a diagonal 1.1 g reading lands on the ring rather
 * than in the corner of the square. A raw value beyond the range paints a saturation dot outside the
 * rim in the reading's direction — clear of the live point — so a 1.1 g corner is not silently drawn
 * as 1.0 g. When either reading is unknown the point is omitted and the rings stay readable,
 * matching the other gauges' en-dash convention.
 *
 * [showAxisBars] adds the 160×8 lateral bar under the circle and the 8×136 longitudinal bar to its
 * left for stand-alone use; inside the twin pod those bars are replaced by the numeric column.
 */
@Composable
public fun GForceGauge(
    lateralG: Double?,
    longitudinalG: Double?,
    modifier: Modifier = Modifier,
    trail: List<GForcePoint> = emptyList(),
    peak: GForcePoint? = null,
    rangeG: Double = 1.0,
    size: Dp = OverlayHudDefaults.GForceGaugeSize,
    showAxisBars: Boolean = false,
) {
    val theme = LocalOverlayHudTheme.current
    val spacing = theme.spacing
    val lateral = lateralG?.takeIf { it.isFinite() }
    val longitudinal = longitudinalG?.takeIf { it.isFinite() }
    val safeRange = if (rangeG.isFinite() && rangeG > 0.0) rangeG else 1.0
    val ringLabels = rememberGForceRingLabels(size, safeRange)

    if (!showAxisBars) {
        Box(modifier = modifier.size(size)) {
            GForceCircleCanvas(lateral, longitudinal, trail, peak, safeRange, ringLabels)
        }
        return
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(
                modifier = Modifier
                    .width(OverlayHudDefaults.GForceAxisBarThickness)
                    .height(OverlayHudDefaults.GForceLongitudinalBarLength),
            ) {
                drawLongitudinalBar(longitudinal, safeRange, theme.colors)
            }
            Spacer(modifier = Modifier.width(spacing.sm))
            Box(modifier = Modifier.size(size)) {
                GForceCircleCanvas(lateral, longitudinal, trail, peak, safeRange, ringLabels)
            }
        }
        Spacer(modifier = Modifier.height(spacing.sm))
        Canvas(
            modifier = Modifier
                .width(OverlayHudDefaults.GForceAxisBarLength)
                .height(OverlayHudDefaults.GForceAxisBarThickness)
                .offset(x = (OverlayHudDefaults.GForceAxisBarThickness + spacing.sm) / 2f),
        ) {
            drawLateralBar(lateral, safeRange, theme.colors)
        }
    }
}

/**
 * The two ring labels (`0.5` and `1.0` at the default range), measured once and only when the dial is
 * large enough for them to stay apart — at the 96 dp cluster size they would collide with each other
 * and with the dot, so the rings alone carry the scale there. The labels follow [rangeG]: a 0.5 g
 * dial reads `0.25` / `0.5`, not a misleading `0.5` / `1.0`.
 */
private data class GForceRingLabels(
    val half: TextLayoutResult,
    val full: TextLayoutResult,
)

// WEFT_MISSING_COMPOSE_PREVIEW: measurement helper for the dial, covered by GForceGaugePreview.
@Suppress("WEFT_MISSING_COMPOSE_PREVIEW")
@Composable
private fun rememberGForceRingLabels(size: Dp, rangeG: Double): GForceRingLabels? {
    val theme = LocalOverlayHudTheme.current
    val measurer = rememberTextMeasurer()
    val style = theme.typography.micro.copy(color = theme.colors.textDim.copy(alpha = 0.5f))
    return remember(measurer, style, size, rangeG) {
        if (size < OverlayHudDefaults.GForceRingLabelMinSize) {
            null
        } else {
            GForceRingLabels(
                half = measurer.measure(AnnotatedString(ringLabelText(rangeG / 2.0)), style),
                full = measurer.measure(AnnotatedString(ringLabelText(rangeG)), style),
            )
        }
    }
}

/** `1.0`, `0.5`, `0.25`: one decimal for a g or more, two below 0.1. */
internal fun ringLabelText(g: Double): String {
    if (!g.isFinite() || g <= 0.0) return "0.0"
    val hundredths = (g * 100.0).roundToInt()
    val whole = hundredths / 100
    val fraction = hundredths % 100
    return when {
        fraction == 0 -> "$whole.0"
        fraction % 10 == 0 -> "$whole.${fraction / 10}"
        fraction < 10 -> "$whole.0$fraction"
        else -> "$whole.$fraction"
    }
}

// WEFT_MISSING_COMPOSE_PREVIEW: Dial drawing surface; covered by GForceGaugePreview.
@Suppress("WEFT_MISSING_COMPOSE_PREVIEW")
@Composable
private fun GForceCircleCanvas(
    lateral: Double?,
    longitudinal: Double?,
    trail: List<GForcePoint>,
    peak: GForcePoint?,
    rangeG: Double,
    ringLabels: GForceRingLabels?,
) {
    val colors = LocalOverlayHudTheme.current.colors
    Canvas(modifier = Modifier.fillMaxSize()) {
        val dialCenter = Offset(this.size.width / 2f, this.size.height / 2f)
        val outer = this.size.minDimension * G_OUTER_FRACTION
        if (outer <= 0f) return@Canvas

        // Dial face and rim.
        drawCircle(color = colors.surface, radius = outer * 1.02f, center = dialCenter)
        drawCircle(
            color = colors.tube,
            radius = outer * 1.02f,
            center = dialCenter,
            style = Stroke(width = G_RING_STROKE),
        )

        // 0.25 / 0.50 / 0.75 / 1.00 g reference rings and the centre crosshair.
        for (ring in 1..G_RING_STEPS) {
            drawCircle(
                color = colors.grid,
                radius = outer * ring / G_RING_STEPS,
                center = dialCenter,
                style = Stroke(width = G_RING_STROKE),
            )
        }
        drawLine(
            color = colors.grid,
            start = Offset(dialCenter.x - outer, dialCenter.y),
            end = Offset(dialCenter.x + outer, dialCenter.y),
            strokeWidth = G_CROSSHAIR_STROKE,
        )
        drawLine(
            color = colors.grid,
            start = Offset(dialCenter.x, dialCenter.y - outer),
            end = Offset(dialCenter.x, dialCenter.y + outer),
            strokeWidth = G_CROSSHAIR_STROKE,
        )

        // Ring labels, right-aligned inside their ring so the plot stays readable and the dot draws
        // over them when it passes 3 o'clock.
        if (ringLabels != null) {
            drawRingLabel(ringLabels.half, dialCenter, outer * 0.5f)
            drawRingLabel(ringLabels.full, dialCenter, outer)
        }

        // Fading trail: the oldest segment is thinnest and faintest, the newest sits under the dot.
        if (trail.size > 1) {
            val strokeStep = (G_TRAIL_MAX_STROKE_FRACTION - G_TRAIL_MIN_STROKE_FRACTION) /
                (trail.size - 1).toFloat()
            for (index in 1 until trail.size) {
                val progress = index / (trail.size - 1).toFloat()
                val alpha = G_TRAIL_MIN_ALPHA + (G_TRAIL_MAX_ALPHA - G_TRAIL_MIN_ALPHA) * progress
                drawLine(
                    color = colors.accent.copy(alpha = alpha),
                    start = gOffset(trail[index - 1], dialCenter, outer, rangeG),
                    end = gOffset(trail[index], dialCenter, outer, rangeG),
                    strokeWidth = this.size.minDimension *
                        (G_TRAIL_MIN_STROKE_FRACTION + strokeStep * index),
                    cap = StrokeCap.Round,
                )
            }
        }

        // Peak of the session: a hollow white ring on the raw maximum.
        if (peak != null) {
            drawCircle(
                color = colors.text.copy(alpha = 0.6f),
                radius = this.size.minDimension * G_PEAK_RING_FRACTION,
                center = gOffset(peak, dialCenter, outer, rangeG),
                style = Stroke(width = G_RING_STROKE),
            )
        }

        // Saturation marker when the reading's magnitude exceeds the range: a dot outside the rim,
        // in the same direction as the live point, so the point's own clamp cannot cover it.
        if (lateral != null && longitudinal != null && hypot(lateral, longitudinal) > rangeG) {
            val magnitude = hypot(lateral, longitudinal)
            val directionX = (lateral / magnitude).toFloat()
            val directionY = (longitudinal / magnitude).toFloat()
            val distance = outer * G_SATURATION_DISTANCE_FRACTION
            drawCircle(
                color = colors.text.copy(alpha = 0.85f),
                radius = this.size.minDimension * G_SATURATION_DOT_FRACTION,
                center = Offset(
                    dialCenter.x + directionX * distance,
                    dialCenter.y - directionY * distance,
                ),
            )
        }

        // Live point: halo, accent ring, bright core.
        if (lateral != null && longitudinal != null) {
            val point = gOffset(GForcePoint(lateral, longitudinal), dialCenter, outer, rangeG)
            drawCircle(
                color = colors.accent.copy(alpha = 0.25f),
                radius = this.size.minDimension * G_DOT_HALO_FRACTION,
                center = point,
            )
            drawCircle(
                color = colors.accent,
                radius = this.size.minDimension * G_DOT_FRACTION,
                center = point,
            )
            drawCircle(
                color = colors.text,
                radius = this.size.minDimension * G_DOT_CORE_FRACTION,
                center = point,
            )
        }
    }
}

private fun DrawScope.drawRingLabel(label: TextLayoutResult, center: Offset, radius: Float) {
    val x = center.x + radius - label.size.width - G_RING_LABEL_INSET
    val y = center.y - label.size.height / 2f
    drawText(label, topLeft = Offset(x, y))
}

/**
 * The point on the dial for [point], clamped to the circle (not to the square around it): an
 * over-range reading is scaled down by its own magnitude, so `(0.8, 0.8)` g at a 1.0 g range lands
 * on the rim at 45° instead of 1.13 × the radius in the corner.
 */
private fun gOffset(point: GForcePoint, center: Offset, outer: Float, rangeG: Double): Offset {
    var x = point.lateral / rangeG
    var y = point.longitudinal / rangeG
    val magnitude = hypot(x, y)
    if (!magnitude.isFinite()) return center
    if (magnitude > 1.0) {
        x /= magnitude
        y /= magnitude
    }
    return Offset(
        x = center.x + (x * outer).toFloat(),
        y = center.y - (y * outer).toFloat(),
    )
}

private fun DrawScope.drawLateralBar(value: Double?, rangeG: Double, colors: OverlayHudColors) {
    if (size.width <= 0f || size.height <= 0f) return
    val radius = CornerRadius(size.height / 2f, size.height / 2f)
    drawRoundRect(color = colors.tube, topLeft = Offset.Zero, size = size, cornerRadius = radius)
    val half = size.width / 2f
    drawLine(
        color = colors.grid,
        start = Offset(half, 0f),
        end = Offset(half, size.height),
        strokeWidth = 1f,
    )
    if (value == null) return
    val fraction = (value / rangeG).coerceIn(-1.0, 1.0).toFloat()
    if (fraction == 0f) return
    val length = half * abs(fraction)
    drawRoundRect(
        color = colors.accent,
        topLeft = Offset(if (fraction >= 0f) half else half - length, 0f),
        size = Size(length, size.height),
        cornerRadius = radius,
    )
}

private fun DrawScope.drawLongitudinalBar(value: Double?, rangeG: Double, colors: OverlayHudColors) {
    if (size.width <= 0f || size.height <= 0f) return
    val radius = CornerRadius(size.width / 2f, size.width / 2f)
    drawRoundRect(color = colors.tube, topLeft = Offset.Zero, size = size, cornerRadius = radius)
    val half = size.height / 2f
    drawLine(
        color = colors.grid,
        start = Offset(0f, half),
        end = Offset(size.width, half),
        strokeWidth = 1f,
    )
    if (value == null) return
    val fraction = (value / rangeG).coerceIn(-1.0, 1.0).toFloat()
    if (fraction == 0f) return
    val length = half * abs(fraction)
    // Accelerating paints up in `success`, braking down in `brake`.
    val color = if (fraction >= 0f) colors.acceleratorHigh else colors.brake
    drawRoundRect(
        color = color,
        topLeft = Offset(0f, if (fraction >= 0f) half - length else half),
        size = Size(size.width, length),
        cornerRadius = radius,
    )
}

/** `"+0.42"`, `"-0.18"`, or an en dash when the value is unknown. */
public fun formatG(value: Double?): String {
    if (value == null || !value.isFinite()) return "\u2013"
    val rounded = (value * 100.0).roundToInt() / 100.0
    if (abs(rounded) < 0.005) return "0.00"
    return (if (rounded > 0) "+" else "") + rounded.toString()
}

/** `"0.84"` for the peak line; an en dash when the session has no G reading. */
public fun formatPeakG(value: Double?): String {
    if (value == null || !value.isFinite()) return "\u2013"
    return ((value * 100.0).roundToInt() / 100.0).toString()
}

@Preview
@Composable
private fun GForceGaugePreview() {
    ProvideOverlayHudTheme {
        Box(modifier = Modifier.background(OverlayHudDefaults.PreviewBackdrop).padding(16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                GForceGauge(
                    lateralG = 0.42,
                    longitudinalG = -0.31,
                    trail = previewTrail,
                    peak = GForcePoint(0.62, 0.55),
                )
                GForceGauge(
                    lateralG = -0.72,
                    longitudinalG = 0.44,
                    trail = previewTrail.reversed(),
                    peak = GForcePoint(0.62, 0.55),
                    size = 160.dp,
                )
                GForceGauge(lateralG = null, longitudinalG = null, size = 120.dp)
            }
        }
    }
}

private val previewTrail: List<GForcePoint> = listOf(
    GForcePoint(0.05, 0.10),
    GForcePoint(0.18, 0.02),
    GForcePoint(0.32, -0.12),
    GForcePoint(0.44, -0.24),
    GForcePoint(0.52, -0.30),
    GForcePoint(0.58, -0.28),
    GForcePoint(0.62, -0.20),
    GForcePoint(0.55, -0.18),
    GForcePoint(0.48, -0.25),
    GForcePoint(0.42, -0.31),
)
