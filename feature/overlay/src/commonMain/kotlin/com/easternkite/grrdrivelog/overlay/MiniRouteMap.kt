package com.easternkite.grrdrivelog.overlay

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import com.easternkite.grrdrivelog.core.DriveSample

/**
 * Compact north-up route card showing the full drive track, the travelled portion up to
 * [progress] (`0f..1f`), a start dot, and the live position marker.
 *
 * When [samples] is empty, renders the card and optional 3×3 reference grid only.
 */
@Composable
public fun MiniRouteMap(
    samples: List<DriveSample>,
    progress: Float,
    modifier: Modifier = Modifier,
    showGrid: Boolean = true,
    size: Dp = OverlayHudDefaults.MiniRouteMapSize,
) {
    val theme = LocalOverlayHudTheme.current
    val colors = theme.colors
    val cardShape = theme.shapes.large
    val normalized = remember(samples) { normalizeRoute(samples) }

    Box(
        modifier = modifier
            .size(size)
            .clip(cardShape)
            .background(colors.surface)
            .border(OverlayHudDefaults.SurfaceStrokeWidth, colors.surfaceStroke, cardShape),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawMiniRouteMap(
                points = normalized,
                progress = progress,
                showGrid = showGrid,
                colors = colors,
            )
        }
    }
}

private fun DrawScope.drawMiniRouteMap(
    points: List<RoutePoint>,
    progress: Float,
    showGrid: Boolean,
    colors: OverlayHudColors,
) {
    if (size.width <= 0f || size.height <= 0f) return

    clipRect {
        if (showGrid) {
            val gridStroke = (size.minDimension * 0.005f).coerceAtLeast(1f)
            for (index in 1..2) {
                val x = size.width * index / 3f
                val y = size.height * index / 3f
                drawLine(colors.grid, Offset(x, 0f), Offset(x, size.height), strokeWidth = gridStroke)
                drawLine(colors.grid, Offset(0f, y), Offset(size.width, y), strokeWidth = gridStroke)
            }
        }

        if (points.isEmpty()) return@clipRect

        val pixelPoints = points.map { Offset(it.x * size.width, it.y * size.height) }
        val routeStroke = (size.minDimension * 0.018f).coerceAtLeast(2f)

        if (pixelPoints.size > 1) {
            val fullPath = Path().apply {
                pixelPoints.forEachIndexed { index, point ->
                    if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y)
                }
            }
            drawPath(
                path = fullPath,
                color = colors.routeDim,
                style = Stroke(width = routeStroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }

        val clampedProgress = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val currentOffset = if (pixelPoints.size == 1) {
            pixelPoints[0]
        } else {
            val exactIndex = clampedProgress * pixelPoints.lastIndex
            val wholeIndex = exactIndex.toInt().coerceIn(0, pixelPoints.lastIndex)
            val frac = (exactIndex - wholeIndex).coerceIn(0f, 1f)
            val tip = if (wholeIndex < pixelPoints.lastIndex && frac > 0f) {
                val a = pixelPoints[wholeIndex]
                val b = pixelPoints[wholeIndex + 1]
                Offset(a.x + (b.x - a.x) * frac, a.y + (b.y - a.y) * frac)
            } else {
                pixelPoints[wholeIndex]
            }

            if (exactIndex > 0f) {
                val travelledPath = Path().apply {
                    moveTo(pixelPoints[0].x, pixelPoints[0].y)
                    for (i in 1..wholeIndex) {
                        lineTo(pixelPoints[i].x, pixelPoints[i].y)
                    }
                    if (tip != pixelPoints[wholeIndex]) {
                        lineTo(tip.x, tip.y)
                    }
                }
                drawPath(
                    path = travelledPath,
                    color = colors.accent.copy(alpha = 0.28f),
                    style = Stroke(width = routeStroke * 2.8f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
                drawPath(
                    path = travelledPath,
                    color = colors.accent,
                    style = Stroke(width = routeStroke * 1.15f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
            tip
        }

        // Start dot.
        drawCircle(
            color = colors.acceleratorHigh,
            radius = routeStroke * 1.3f,
            center = pixelPoints.first(),
        )

        // Current-position dot: translucent accent halo ring + accent ring + bright text core.
        drawCircle(
            color = colors.accent.copy(alpha = 0.30f),
            radius = routeStroke * 2.8f,
            center = currentOffset,
        )
        drawCircle(
            color = colors.accent,
            radius = routeStroke * 1.65f,
            center = currentOffset,
        )
        drawCircle(
            color = colors.text,
            radius = routeStroke * 0.85f,
            center = currentOffset,
        )
    }
}

internal val samplePreviewRoute: List<DriveSample> = listOf(
    DriveSample(offsetMillis = 0L, lat = 37.5150, lon = 126.9150, speedKph = 24.0),
    DriveSample(offsetMillis = 5_000L, lat = 37.5162, lon = 126.9175, speedKph = 48.0),
    DriveSample(offsetMillis = 10_000L, lat = 37.5180, lon = 126.9205, speedKph = 64.0),
    DriveSample(offsetMillis = 15_000L, lat = 37.5205, lon = 126.9220, speedKph = 82.0),
    DriveSample(offsetMillis = 20_000L, lat = 37.5232, lon = 126.9210, speedKph = 92.0),
    DriveSample(offsetMillis = 25_000L, lat = 37.5250, lon = 126.9240, speedKph = 76.0),
)

@Preview
@Composable
private fun MiniRouteMapPreview() {
    ProvideOverlayHudTheme {
        val spacing = LocalOverlayHudTheme.current.spacing
        Box(
            modifier = Modifier
                .background(OverlayHudDefaults.PreviewBackdrop)
                .padding(spacing.lg),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.xl)) {
                MiniRouteMap(samples = samplePreviewRoute, progress = 0.65f)
                MiniRouteMap(samples = emptyList(), progress = 0f)
            }
        }
    }
}
