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
import androidx.compose.ui.graphics.ColorFilter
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
 * Compact north-up route card.
 *
 * In its follow mode (a [fix] and a [mapTiles] source) the card is a high-zoom chase camera: the
 * basemap tile under the car is cropped to the card, the car sits dead centre, and only the road
 * still ahead of it is drawn — in bright cyan. The travelled road is erased rather than dimmed, and
 * only the car turns as the heading changes; the map itself always stays north up. That is the mode
 * the video HUD uses, because street and district names need a scale a whole-drive inset map cannot
 * reach.
 *
 * Without a tile source it keeps the older whole-route inset: the full track in `routeDim`, the
 * travelled part up to [progress] in `accent`, a start dot, and the live marker at the tip. A
 * missing key, an offline run or a failed tile fetch therefore degrades to a readable card instead
 * of an empty one. [credit] prints the map attribution and [showNorth] the north-up tick.
 *
 * [background] is a prepared whole-route backdrop image, drawn under the track; in follow mode the
 * tiles replace it.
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
    fix: RouteFix? = null,
    mapTiles: MapTileSource? = null,
    viewWidthMeters: Double = FollowMapDefaults.VIEW_WIDTH_METERS,
) {
    val theme = LocalOverlayHudTheme.current
    val colors = theme.colors
    val cardShape = theme.shapes.large
    val normalized = remember(samples) { normalizeRoute(samples) }
    val marker = remember { poiMarkerImage() }
    val follow = fix != null && mapTiles != null
    val heading = headingDegrees ?: remember(samples, progress, fix) {
        val at = if (fix != null && samples.size > 1) {
            fix.index.coerceIn(0, samples.lastIndex).toFloat() / samples.lastIndex
        } else {
            progress
        }
        routeHeadingDegrees(samples, at)
    }

    Box(
        modifier = modifier
            .size(width = size, height = height)
            .clip(cardShape)
            .background(colors.surface)
            .border(OverlayHudDefaults.SurfaceStrokeWidth, colors.surfaceStroke, cardShape),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (follow) {
                drawFollowRouteMap(
                    samples = samples,
                    fix = fix,
                    tileAt = mapTiles!!,
                    viewWidthMeters = viewWidthMeters,
                    colors = colors,
                    marker = marker,
                    headingDegrees = heading,
                )
            } else {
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
                    markerHeightFraction = POI_MARKER_HEIGHT_FRACTION,
                )
            }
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

/**
 * Draws one basemap tile of [tile]'s geographic box into the card's [view] box, cropped by the card
 * clip. The tile keeps its Mercator projection, so the roads under the cyan track are exactly the
 * roads the projection puts the track on; a tile that does not reach the card edge (a corner of the
 * prepared set) leaves the card fill showing instead of stretching.
 */
private fun DrawScope.drawMapTile(tile: MapTileImage, view: GeoBox) {
    if (size.width <= 0f || size.height <= 0f) return
    val lonSpan = view.lonSpan
    val viewTop = mercatorY(view.maxLat)
    val viewSpan = viewTop - mercatorY(view.minLat)
    if (lonSpan <= 0.0 || viewSpan <= 0.0) return
    val left = ((tile.box.minLon - view.minLon) / lonSpan * size.width).toFloat()
    val right = ((tile.box.maxLon - view.minLon) / lonSpan * size.width).toFloat()
    val top = ((viewTop - mercatorY(tile.box.maxLat)) / viewSpan * size.height).toFloat()
    val bottom = ((viewTop - mercatorY(tile.box.minLat)) / viewSpan * size.height).toFloat()
    val width = (right - left).roundToInt()
    val height = (bottom - top).roundToInt()
    if (width <= 0 || height <= 0) return
    drawImage(
        image = tile.image,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(tile.image.width, tile.image.height),
        dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
        dstSize = IntSize(width, height),
    )
}

/**
 * The chase-camera card: the basemap under the car, the road ahead in `routeAhead`, and the car
 * image at the centre turned to its heading. Nothing behind the car is drawn.
 */
private fun DrawScope.drawFollowRouteMap(
    samples: List<DriveSample>,
    fix: RouteFix,
    tileAt: MapTileSource,
    viewWidthMeters: Double,
    colors: OverlayHudColors,
    marker: ImageBitmap?,
    headingDegrees: Float?,
) {
    if (size.width <= 0f || size.height <= 0f) return
    val view = followViewBox(
        centerLat = fix.lat,
        centerLon = fix.lon,
        widthMeters = viewWidthMeters,
        aspect = size.width.toDouble() / size.height.toDouble(),
    )
    val tile = tileAt.tileAt(view)

    clipRect {
        if (tile != null) {
            drawMapTile(tile, view)
        }

        val ahead = remainingRoute(samples, fix.index)
        val center = Offset(size.width / 2f, size.height / 2f)
        // The path starts at the car itself (the fix can sit between two samples) and then follows
        // every sample still ahead, so the cyan line leaves the car instead of a stale fix point.
        // A coarse (`apx`) fix is left out: it would drag the road to wherever the network placed
        // the car, and the chase camera is read at a scale where that is a wrong turn.
        val points = ArrayList<Offset>(ahead.size)
        points += center
        for (index in 1 until ahead.size) {
            val sample = ahead[index]
            if (sample.approx == true) continue
            val point = projectIntoBox(view, sample.lat, sample.lon)
            points += Offset(point.x * size.width, point.y * size.height)
        }
        val routeStroke = (size.minDimension * 0.022f).coerceAtLeast(2f)

        if (points.size > 1) {
            val path = Path().apply {
                points.forEachIndexed { index, point ->
                    if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y)
                }
            }
            // Dark casing first, so the bright line keeps its contrast on a light map block.
            drawPath(
                path = path,
                color = colors.surface.copy(alpha = 0.55f),
                style = Stroke(width = routeStroke * 2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            drawPath(
                path = path,
                color = colors.routeAhead,
                style = Stroke(width = routeStroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }

        // The fix is the centre of the camera by construction.
        if (samples.getOrNull(fix.index)?.approx == true) {
            // The centre is a network estimate: say so rather than drawing a confident car.
            drawConfidenceRing(center = center, routeStroke = routeStroke, colors = colors)
        }
        if (marker != null) {
            drawPoiMarker(
                marker = marker,
                center = center,
                headingDegrees = headingDegrees,
                colors = colors,
                heightFraction = FOLLOW_POI_MARKER_HEIGHT_FRACTION,
            )
        } else {
            drawCircle(color = colors.routeAhead.copy(alpha = 0.30f), radius = routeStroke * 2.8f, center = center)
            drawCircle(color = colors.routeAhead, radius = routeStroke * 1.65f, center = center)
            drawCircle(color = colors.text, radius = routeStroke * 0.85f, center = center)
        }
    }
}

/**
 * A path through [points] from [from] to [to], both inclusive. Separate pieces rather than one path
 * keep a coarse fix's gap visible instead of silently joining across it.
 */
private fun polyline(points: List<Offset>, from: Int, to: Int): Path = Path().apply {
    moveTo(points[from].x, points[from].y)
    for (index in (from + 1)..to) {
        lineTo(points[index].x, points[index].y)
    }
}

/**
 * The "this position is a guess" halo: a thin ring around the marker while the fix is coarse.
 *
 * The node renderer labels the same condition with `GPS ~` on the card; a ring says it without
 * adding text that would be unreadable at the pod cards' size.
 */
private fun DrawScope.drawConfidenceRing(
    center: Offset,
    routeStroke: Float,
    colors: OverlayHudColors,
) {
    drawCircle(
        color = colors.textDim.copy(alpha = 0.55f),
        radius = routeStroke * 3.6f,
        center = center,
        style = Stroke(width = (routeStroke * 0.5f).coerceAtLeast(1f)),
    )
}

private fun DrawScope.drawMiniRouteMap(
    points: List<RoutePoint>,
    progress: Float,
    showGrid: Boolean,
    colors: OverlayHudColors,
    marker: ImageBitmap?,
    headingDegrees: Float?,
    markerHeightFraction: Float,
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

        // The track keeps every vertex but breaks at a coarse fix: joining across one would draw a
        // plausible detour to wherever the network put the car, which is the one thing the recorder
        // kept the fix to avoid. `routeRuns` is the node renderer's rule, point for point.
        for (run in routeRuns(points)) {
            drawPath(
                path = polyline(pixelPoints, run.first, run.last),
                color = colors.routeDim,
                style = Stroke(width = routeStroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }

        val clampedProgress = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        var positionIsCoarse = points[0].approx
        val currentOffset = if (pixelPoints.size == 1) {
            pixelPoints[0]
        } else {
            val exactIndex = clampedProgress * pixelPoints.lastIndex
            val wholeIndex = exactIndex.toInt().coerceIn(0, pixelPoints.lastIndex)
            val frac = (exactIndex - wholeIndex).coerceIn(0f, 1f)
            // The marker is a guess while it sits on a coarse fix, or while it moves toward one.
            val tipIsTowardCoarse = frac > 0f &&
                wholeIndex < points.lastIndex && points[wholeIndex + 1].approx
            positionIsCoarse = points[wholeIndex].approx || tipIsTowardCoarse
            val tip = if (wholeIndex < pixelPoints.lastIndex && frac > 0f) {
                val a = pixelPoints[wholeIndex]
                val b = pixelPoints[wholeIndex + 1]
                Offset(a.x + (b.x - a.x) * frac, a.y + (b.y - a.y) * frac)
            } else {
                pixelPoints[wholeIndex]
            }

            if (exactIndex > 0f) {
                for (run in routeRuns(points, wholeIndex)) {
                    val travelledPath = polyline(pixelPoints, run.first, run.last)
                    // The last run reaches the marker itself, which sits between two fixes — unless the
                    // next fix is a guess: the road driven is certain only up to the last trusted fix,
                    // so the highlight stops there instead of reaching into the estimate.
                    if (run.last == wholeIndex && !tipIsTowardCoarse && tip != pixelPoints[wholeIndex]) {
                        travelledPath.lineTo(tip.x, tip.y)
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
            }
            tip
        }

        // Start dot.
        drawCircle(
            color = colors.acceleratorHigh,
            radius = routeStroke * 1.3f,
            center = pixelPoints.first(),
        )

        // A coarse fix can sit outside the frame the card was fitted to, so its marker is brought back
        // onto the card; the ring below, not the edge, says the position is the doubtful part.
        val markerOffset = if (positionIsCoarse) {
            val markerHeight = size.minDimension * markerHeightFraction
            val margin = (markerHeight * 0.55f).coerceAtLeast(routeStroke * 2.8f)
            val clamped = clampIntoCard(
                RoutePoint(
                    x = (currentOffset.x / size.width).takeIf { it.isFinite() } ?: 0.5f,
                    y = (currentOffset.y / size.height).takeIf { it.isFinite() } ?: 0.5f,
                    approx = true,
                ),
                marginX = margin / size.width,
                marginY = margin / size.height,
            )
            Offset(clamped.x * size.width, clamped.y * size.height)
        } else {
            currentOffset
        }

        if (positionIsCoarse) {
            drawConfidenceRing(center = markerOffset, routeStroke = routeStroke, colors = colors)
        }

        if (marker != null) {
            drawPoiMarker(marker, markerOffset, headingDegrees, colors, markerHeightFraction)
        } else {
            // Fallback position dot: translucent accent halo ring + accent ring + bright core.
            drawCircle(
                color = colors.accent.copy(alpha = 0.30f),
                radius = routeStroke * 2.8f,
                center = markerOffset,
            )
            drawCircle(
                color = colors.accent,
                radius = routeStroke * 1.65f,
                center = markerOffset,
            )
            drawCircle(
                color = colors.text,
                radius = routeStroke * 0.85f,
                center = markerOffset,
            )
        }
    }
}

/**
 * The live-position marker: the top-down car image, centred on [center] and turned clockwise by
 * [headingDegrees] (0 = north, so a north-up card needs no adjustment). The image already points up,
 * which is why the rotation can be passed straight to the canvas — the map behind it never turns.
 *
 * A dark soft shadow under the car keeps a black body readable over the dark basemap and over the
 * accent-coloured travelled line.
 */
private fun DrawScope.drawPoiMarker(
    marker: ImageBitmap,
    center: Offset,
    headingDegrees: Float?,
    colors: OverlayHudColors,
    heightFraction: Float,
) {
    if (size.width <= 0f || size.height <= 0f) return
    val markerHeight = size.minDimension * heightFraction
    val markerWidth = markerHeight * marker.width / marker.height
    val rotation = headingDegrees?.takeIf { it.isFinite() } ?: 0f

    drawCircle(
        color = colors.surface.copy(alpha = 0.45f),
        radius = markerHeight * 0.42f,
        center = center,
    )
    rotate(degrees = rotation, pivot = center) {
        // A cyan silhouette one step larger than the car: the body is black and the basemap is
        // dark, so without it a large marker reads as a shadow blob instead of a vehicle.
        drawImage(
            image = marker,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(marker.width, marker.height),
            dstOffset = IntOffset(
                x = (center.x - markerWidth * 0.55f).roundToInt(),
                y = (center.y - markerHeight * 0.55f).roundToInt(),
            ),
            dstSize = IntSize((markerWidth * 1.1f).roundToInt(), (markerHeight * 1.1f).roundToInt()),
            colorFilter = ColorFilter.tint(colors.routeAhead.copy(alpha = 0.55f)),
        )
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

/**
 * Marker height on the chase camera: 34 % of the card's short side, about 68 dp on the 200 dp pod
 * card. The car is centred there, so it can fill that much of the frame without touching an edge,
 * and it reads as the vehicle exploring the map rather than as a dot on a line.
 */
internal const val FOLLOW_POI_MARKER_HEIGHT_FRACTION: Float = 0.34f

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
