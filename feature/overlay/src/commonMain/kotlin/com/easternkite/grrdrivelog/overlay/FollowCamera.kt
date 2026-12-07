package com.easternkite.grrdrivelog.overlay

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import com.easternkite.grrdrivelog.core.DriveSample
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max

/** Web Mercator's sphere radius in metres: the scale every raster basemap is drawn in. */
private const val EARTH_RADIUS_METERS: Double = 6_378_137.0

private const val DEGREES_PER_RADIAN: Double = 180.0 / PI

/** A fetched basemap image and the geographic box it covers. */
@Immutable
public class MapTileImage(
    public val image: ImageBitmap,
    public val box: GeoBox,
)

/** The car's place on a follow-camera card: the fix, and the sample it belongs to. */
@Immutable
public data class RouteFix(
    public val lat: Double,
    public val lon: Double,
    /** Index into the route the card draws, so everything before it is the travelled road. */
    public val index: Int,
)

/** Everything the follow camera needs that is not per-frame. */
public object FollowMapDefaults {
    /**
     * Ground width the card shows, edge to edge. A 200 dp pod card therefore spans 400 m, which is
     * close enough for `dark-v11` street labels (rendered at 640 CSS px for a 1.2 km image) to stay
     * legible once the image is scaled onto the card, while still leaving the next turn in view.
     */
    public const val VIEW_WIDTH_METERS: Double = 400.0

    /**
     * Web Mercator zoom of the cached basemap tiles. At 512 px tiles zoom 15 is 1.9 m per CSS
     * pixel, which is the card's own scale for a 400 m view — so the street labels arrive at their
     * designed size instead of being shrunk to half of it.
     */
    public const val TILE_ZOOM: Int = 15
}

/**
 * The geography a follow-camera card shows when the car sits at [centerLat]/[centerLon]: a Web
 * Mercator square of [widthMeters] across, scaled by [aspect] (`widthPx / heightPx`) on the short
 * side, and always north up — the card never rotates with the bearing.
 *
 * The half-spans are converted with the projection's own local scale (`cos(latitude)`) rather than
 * by degrees, so the box stays square in Mercator pixels at any latitude: a Mercator square is a
 * square on the ground, which is what keeps the roads under the track at the right scale.
 */
public fun followViewBox(
    centerLat: Double,
    centerLon: Double,
    widthMeters: Double,
    aspect: Double,
): GeoBox {
    val safeAspect = if (aspect.isFinite() && aspect > 0.0) aspect else 1.0
    val safeWidth = if (widthMeters.isFinite() && widthMeters > 0.0) widthMeters else
        FollowMapDefaults.VIEW_WIDTH_METERS
    val clampedLat = centerLat.coerceIn(-MERCATOR_MAX_LAT, MERCATOR_MAX_LAT)
    val localScale = max(cos(clampedLat * PI / 180.0), 1e-9)
    val halfXRadians = (safeWidth / 2.0) / (EARTH_RADIUS_METERS * localScale)
    val halfYRadians = (safeWidth / safeAspect / 2.0) / (EARTH_RADIUS_METERS * localScale)
    val centerY = mercatorY(clampedLat)
    // Web Mercator stops at ±85.05°: a view centred on the limit would poke past it, and
    // `mercatorY` would clamp the edge back onto the centre, collapsing the box and moving the
    // fix off centre. Shift the whole box inside the projection instead of squashing it, so the
    // map and the track stay in one frame right up to the limit.
    val limitY = mercatorY(MERCATOR_MAX_LAT)
    var minY = centerY - halfYRadians
    var maxY = centerY + halfYRadians
    if (maxY > limitY) {
        val shift = maxY - limitY
        maxY = limitY
        minY -= shift
    }
    if (minY < -limitY) {
        val shift = -limitY - minY
        minY = -limitY
        maxY += shift
    }
    return GeoBox(
        minLat = mercatorLatitude(minY),
        maxLat = mercatorLatitude(maxY),
        minLon = centerLon - halfXRadians * DEGREES_PER_RADIAN,
        maxLon = centerLon + halfXRadians * DEGREES_PER_RADIAN,
    )
}

/**
 * Projects a fix into [box]'s unit square (`[0, 1] x [0, 1]`, y down, north up), the same frame a
 * basemap image of [box] is drawn in. Points outside the box come back outside `0..1` instead of
 * being clamped, so a track that leaves the card still draws a correct line to the edge.
 */
public fun projectIntoBox(box: GeoBox, lat: Double, lon: Double): RoutePoint {
    val lonSpan = box.lonSpan
    val yMax = mercatorY(box.maxLat)
    val ySpan = yMax - mercatorY(box.minLat)
    val x = if (abs(lonSpan) > 1e-12) (lon - box.minLon) / lonSpan else 0.5
    val y = if (abs(ySpan) > 1e-12) (yMax - mercatorY(lat)) / ySpan else 0.5
    return RoutePoint(x = x.toFloat(), y = y.toFloat())
}

/**
 * The road still ahead of [index] — the samples the follow camera draws in cyan. The sample at
 * [index] is the car's own position, so it is kept; everything before it has been driven and is
 * left out entirely (the card shows no travelled line, no forgotten tail and no start dot).
 */
public fun remainingRoute(samples: List<DriveSample>, index: Int): List<DriveSample> {
    if (samples.isEmpty()) return emptyList()
    val start = index.coerceIn(0, samples.lastIndex)
    return if (start == 0) samples else samples.subList(start, samples.size)
}

/** The tile that covers [view] best: one that contains it outright, else the widest overlap. */
public fun List<MapTileImage>.tileCovering(view: GeoBox): MapTileImage? =
    map { it.box }.bestCoveringIndex(view)?.let { this[it] }

/**
 * Index of the box that covers [view] best: the first one containing it outright, else the largest
 * overlap, or `null` when none touches it. Boxes rather than images, so the choice can be tested
 * without a graphics backend; the loader reuses it on its encoded tiles.
 */
public fun List<GeoBox>.bestCoveringIndex(view: GeoBox): Int? {
    forEachIndexed { index, box -> if (box.contains(view)) return index }
    var best: Int? = null
    var bestOverlap = 0.0
    forEachIndexed { index, box ->
        val overlap = box.overlapWeight(view)
        if (overlap > bestOverlap) {
            best = index
            bestOverlap = overlap
        }
    }
    return best
}

/** True when [other] lies entirely inside this box. */
public fun GeoBox.contains(other: GeoBox): Boolean =
    other.minLat >= minLat && other.maxLat <= maxLat &&
        other.minLon >= minLon && other.maxLon <= maxLon

/**
 * Overlap of two boxes as a positive weight, `0` when they do not touch. Degrees are enough: it
 * only ranks candidate tiles for one small view, never measures real area.
 */
private fun GeoBox.overlapWeight(other: GeoBox): Double {
    val latOverlap = minOf(maxLat, other.maxLat) - maxOf(minLat, other.minLat)
    val lonOverlap = minOf(maxLon, other.maxLon) - maxOf(minLon, other.minLon)
    return if (latOverlap > 0.0 && lonOverlap > 0.0) latOverlap * lonOverlap else 0.0
}

/**
 * Where the card's images come from. The JVM renderer keeps its tiles as encoded bytes and decodes
 * the one in view, so a long render holds a few megabytes instead of a decoded image per tile.
 */
public fun interface MapTileSource {
    /**
     * The tile that covers [view] best, decoded and ready to draw, or `null` to keep the plain
     * card. The view, not the fix, is what has to be covered: a neighbouring tile can hold the fix
     * while reaching only 64 px past it, which would leave the card's edge blank.
     */
    public fun tileAt(view: GeoBox): MapTileImage?
}

/** A [MapTileSource] over tiles that are already decoded (previews, tests, the Android app). */
public class ListMapTileSource(private val tiles: List<MapTileImage>) : MapTileSource {
    override fun tileAt(view: GeoBox): MapTileImage? = tiles.tileCovering(view)
}
