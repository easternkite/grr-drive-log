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
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.easternkite.grrdrivelog.core.DriveSample
import kotlin.math.roundToInt

/**
 * Compact north-up route card showing the full drive track, the travelled portion up to
 * [progress] (`0f..1f`), a start dot, and the live position marker — the top-down Grandeur IG
 * ([poiMarkerImage]) turned to the fix's bearing, or a plain dot when the image is unavailable.
 *
 * When [background] is supplied it is drawn under the track as the map backdrop; the image is
 * expected to cover exactly the route bounding box plus the same [RoutePoint] inset, which is what
 * `:feature:overlay`'s map loader produces. Without a backdrop the card keeps its 3×3 reference grid
 * so a missing key, an offline run or a failed tile fetch degrades to the previous look instead of
 * an empty card. [credit] prints the required map attribution, [showNorth] the north-up tick.
 */
@Composable
public fun MiniRouteMap(
    samples: List<DriveSample>,
    progress: Float,
    modifier: Modifier = Modifier,
    showGrid: Boolean = true,
    size: Dp = OverlayHudDefaults.MiniRouteMapSize,
    height: Dp = size,
    background: ImageBitmap? = null,
    credit: String? = null,
    showNorth: Boolean = true,
    headingDegrees: Float? = null,
) {
    val theme = LocalOverlayHudTheme.current
    val colors = theme.colors
    val cardShape = theme.shapes.large
    val normalized = remember(samples) { normalizeRoute(samples) }
    val marker = remember { poiMarkerImage() }
    val heading = headingDegrees ?: remember(samples, progress) { routeHeadingDegrees(samples, progress) }

    Box(
        modifier = modifier
            .size(width = size, height = height)
            .clip(cardShape)
            .background(colors.surface)
            .border(OverlayHudDefaults.SurfaceStrokeWidth, colors.surfaceStroke, cardShape),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (background != null) {
                drawMapBackdrop(background)
                // A faint scrim keeps the route line readable over bright map labels.
                drawRect(color = colors.surface.copy(alpha = 0.22f))
            }
            drawMiniRouteMap(
                points = normalized,
                progress = progress,
                showGrid = showGrid && background == null,
                colors = colors,
                marker = marker,
                headingDegrees = heading,
            )
        }

        if (showNorth) {
            BasicText(
                text = "N",
                style = theme.typography.caption.copy(color = colors.text.copy(alpha = 0.75f)),
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = theme.spacing.xs, end = theme.spacing.sm),
            )
        }

        if (credit != null) {
            BasicText(
                text = credit,
                style = theme.typography.caption.copy(color = colors.textDim.copy(alpha = 0.85f)),
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = theme.spacing.sm, bottom = theme.spacing.xs),
            )
        }
    }
}

private fun DrawScope.drawMapBackdrop(image: ImageBitmap) {
    if (size.width <= 0f || size.height <= 0f) return
    drawImage(
        image = image,
        dstOffset = IntOffset.Zero,
        dstSize = IntSize(size.width.toInt(), size.height.toInt()),
    )
}

private fun DrawScope.drawMiniRouteMap(
    points: List<RoutePoint>,
    progress: Float,
    showGrid: Boolean,
    colors: OverlayHudColors,
    marker: ImageBitmap?,
    headingDegrees: Float?,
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

        if (marker != null) {
            drawPoiMarker(marker, currentOffset, headingDegrees, colors)
        } else {
            // Fallback position dot: translucent accent halo ring + accent ring + bright core.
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
}

/**
 * The live-position marker: the top-down car image, centred on [center] and turned clockwise by
 * [headingDegrees] (0 = north, so a north-up card needs no adjustment). The image already points up,
 * which is why the rotation can be passed straight to the canvas.
 *
 * A dark soft shadow under the car keeps a black body readable over the dark basemap and over the
 * accent-coloured travelled line.
 */
private fun DrawScope.drawPoiMarker(
    marker: ImageBitmap,
    center: Offset,
    headingDegrees: Float?,
    colors: OverlayHudColors,
) {
    if (size.width <= 0f || size.height <= 0f) return
    val markerHeight = size.minDimension * POI_MARKER_HEIGHT_FRACTION
    val markerWidth = markerHeight * marker.width / marker.height
    val rotation = headingDegrees?.takeIf { it.isFinite() } ?: 0f

    drawCircle(
        color = colors.surface.copy(alpha = 0.45f),
        radius = markerHeight * 0.42f,
        center = center,
    )
    rotate(degrees = rotation, pivot = center) {
        drawImage(
            image = marker,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(marker.width, marker.height),
            dstOffset = IntOffset(
                x = (center.x - markerWidth / 2f).roundToInt(),
                y = (center.y - markerHeight / 2f).roundToInt(),
            ),
            dstSize = IntSize(markerWidth.roundToInt(), markerHeight.roundToInt()),
        )
    }
}

/**
 * Marker height as a share of the card's short side: ~22 dp on a 200 dp card.
 *
 * It has to fit inside [DEFAULT_ROUTE_INSET] (6 % per side), because the marker is centred on the
 * fix: at the route's last point the car's nose would otherwise be clipped by the card's edge. Half
 * of 11 % is under the 6 % inset with a pixel to spare.
 */
internal const val POI_MARKER_HEIGHT_FRACTION: Float = 0.11f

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
                MiniRouteMap(
                    samples = samplePreviewRoute,
                    progress = 0.65f,
                    size = 320.dp,
                    credit = "© OpenStreetMap © CARTO",
                )
                MiniRouteMap(samples = emptyList(), progress = 0f, size = 200.dp, height = 204.dp)
            }
        }
    }
}
