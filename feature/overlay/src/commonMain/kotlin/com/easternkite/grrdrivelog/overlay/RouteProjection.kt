package com.easternkite.grrdrivelog.overlay

import androidx.compose.runtime.Immutable
import com.easternkite.grrdrivelog.core.DriveSample
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.tan

private const val DEGENERATE_SPAN_EPSILON: Double = 1e-12

/** A standstill still needs a frame: roughly 200 m of latitude and longitude. */
private const val MIN_FRAME_SPAN_DEG: Double = 0.002

/** Web Mercator's latitude limit; a backdrop box never reaches past it. */
public const val MERCATOR_MAX_LAT: Double = 85.05112878

private const val DEGREE_IN_RADIANS: Double = 0.017453292519943295

/** Default inset of the route stroke inside the card, shared by the route and its backdrop. */
public const val DEFAULT_ROUTE_INSET: Float = 0.06f

/**
 * A point of a route fitted into the unit square `[0, 1] x [0, 1]`, y pointing down like Compose's
 * canvas.
 *
 * [approx] carries the fix's own `apx` flag: the point is drawn (the track keeps its vertex there),
 * but it is not a measurement — the frame ignores it, the stroke breaks at it, no heading is derived
 * from a leg that touches it, and the marker says its position is a guess. The node renderer learned
 * the same five rules in v0.2.24 (`interpolate.js`, `scene.js`, `paint.js`); this is the card's copy.
 */
@Immutable
public data class RoutePoint(
    public val x: Float,
    public val y: Float,
    public val approx: Boolean = false,
)

/** A geographic box in degrees; [minLat] is the southern edge. */
@Immutable
public data class GeoBox(
    public val minLat: Double,
    public val maxLat: Double,
    public val minLon: Double,
    public val maxLon: Double,
) {
    public val latSpan: Double get() = maxLat - minLat
    public val lonSpan: Double get() = maxLon - minLon
    public val meanLat: Double get() = (minLat + maxLat) / 2.0
}

/**
 * Mercator y for [lat], in radians — the vertical unit every raster basemap (CARTO, Mapbox) uses.
 * Clamped at the projection's limit.
 */
internal fun mercatorY(lat: Double): Double {
    val clamped = lat.coerceIn(-MERCATOR_MAX_LAT, MERCATOR_MAX_LAT)
    val radians = clamped * PI / 180.0
    return ln(tan(radians) + 1.0 / cos(radians))
}

/** The latitude of a Mercator y in radians: the inverse of [mercatorY]. */
internal fun mercatorLatitude(y: Double): Double = (2.0 * atan(exp(y)) - PI / 2.0) * 180.0 / PI

/**
 * The one projection a route card uses for both the track and its map backdrop: [box] is fitted
 * into the unit square with one Web Mercator scale for both axes, the shorter axis centred and
 * [inset] left free on the longer one.
 *
 * A backdrop image has to be produced from [backdropBox] — the geographic area that [box] leaves
 * uncovered once it is stretched over the whole card — so the map under the line and the line
 * itself use exactly the same transform. Building the image from anything else (for example by
 * stretching each axis' bounding box to the card independently) makes the track drift off the roads
 * on any card that is not the same aspect as the route.
 *
 * Latitude is placed by its Mercator y, not linearly: the backdrop is a Web Mercator image, so a
 * linear latitude would land a fix at a different height than the road it belongs to — a ~6 px
 * offset at 50° over an 11° span, and growing with the latitude span of the route.
 */
@Immutable
public class RouteProjection internal constructor(
    public val box: GeoBox,
    public val inset: Double,
    public val scale: Double,
    public val offsetX: Double,
    public val offsetY: Double,
    /** Mercator y (radians) of [box]'s southern and northern edges. */
    public val mercatorMinY: Double,
    public val mercatorMaxY: Double,
    public val isDegenerate: Boolean,
) {
    /** Longitude span in Mercator x (radians). */
    public val spanX: Double get() = box.lonSpan * DEGREE_IN_RADIANS

    /** Latitude span in Mercator y (radians) — what the map image itself spans vertically. */
    public val spanY: Double get() = mercatorMaxY - mercatorMinY

    /** Projects a fix into the unit square the card draws. */
    public fun project(lat: Double, lon: Double): RoutePoint = RoutePoint(
        x = (offsetX + (lon - box.minLon) * DEGREE_IN_RADIANS * scale).toFloat(),
        y = (offsetY + (mercatorMaxY - mercatorY(lat)) * scale).toFloat(),
    )

    /**
     * The geographic area this projection stretches over the whole card: [box] widened on both
     * axes so that its edges land on `0` and `1`. An image of this box, drawn across the full card,
     * puts every fix exactly where [project] draws it.
     */
    public fun backdropBox(): GeoBox {
        val lonPad = offsetX / (DEGREE_IN_RADIANS * scale)
        // The padding is a Mercator distance, so it converts back to a latitude through the
        // projection's own inverse rather than by degrees.
        val latPad = offsetY / scale
        val limitY = mercatorY(MERCATOR_MAX_LAT)
        return GeoBox(
            minLat = mercatorLatitude((mercatorMinY - latPad).coerceAtLeast(-limitY)),
            maxLat = mercatorLatitude((mercatorMaxY + latPad).coerceAtMost(limitY)),
            minLon = box.minLon - lonPad,
            maxLon = box.maxLon + lonPad,
        )
    }
}

/**
 * Fits [samples] into `[0, 1] x `[0, 1]` with one scale for both axes — Web Mercator's, so a route
 * keeps the shape the basemap draws — a small [inset] so the stroke is not clipped, and latitude
 * flipped so north is up (`y = inset` at the northernmost point).
 *
 * An empty list returns an empty list; a single point or a degenerate (zero-span) route returns one
 * centered point `(0.5f, 0.5f)`. Otherwise the longer axis fills `1 - 2 * inset` and the shorter
 * axis is centered.
 *
 * Every sample gets a point, coarse fixes included — dropping them would tear the line where the
 * phone reported through a tunnel. The point carries [RoutePoint.approx] so the caller can break the
 * stroke and mark the position as a guess.
 */
public fun normalizeRoute(
    samples: List<DriveSample>,
    inset: Float = DEFAULT_ROUTE_INSET,
): List<RoutePoint> {
    if (samples.isEmpty()) return emptyList()
    if (samples.size == 1) return listOf(centeredPoint(samples.first()))
    val projection = routeProjection(samples, inset) ?: return listOf(centeredPoint(samples.first()))
    if (projection.isDegenerate) return listOf(centeredPoint(samples.first()))
    return samples.map { sample ->
        val point = projection.project(sample.lat, sample.lon)
        if (sample.approx == true) RoutePoint(point.x, point.y, approx = true) else point
    }
}

/** The single point a standstill or a zero-span route collapses to, keeping its confidence. */
private fun centeredPoint(sample: DriveSample): RoutePoint =
    if (sample.approx == true) RoutePoint(0.5f, 0.5f, approx = true) else RoutePoint(0.5f, 0.5f)

/**
 * The projection [normalizeRoute] uses for [samples], exposed so the card's map backdrop can be
 * built from the very same frame, or `null` when no sample carries a usable coordinate.
 *
 * A zero-span route (parked, or a single fix) is given a ~200 m frame centred on it, and a route
 * wider than 180° of longitude is rejected — both would otherwise divide by zero or wrap.
 * Non-finite coordinates are ignored and the remaining samples decide the frame.
 *
 * Coarse fixes decide nothing: the frame is measured between trusted fixes, because a tunnel's
 * network fix can sit a block off the road and would otherwise widen the card and shrink the track
 * inside it. A route whose every fix is coarse still needs a frame, so it falls back to all of them.
 */
public fun routeProjection(
    samples: List<DriveSample>,
    inset: Float = DEFAULT_ROUTE_INSET,
): RouteProjection? {
    val finite = samples.filter { sample -> sample.lat.isFinite() && sample.lon.isFinite() }
    val trusted = finite.filter { sample -> sample.approx != true }
    val frame = trusted.ifEmpty { finite }
    if (frame.isEmpty()) return null
    var minLat = Double.POSITIVE_INFINITY
    var maxLat = Double.NEGATIVE_INFINITY
    var minLon = Double.POSITIVE_INFINITY
    var maxLon = Double.NEGATIVE_INFINITY
    for (sample in frame) {
        if (sample.lat < minLat) minLat = sample.lat
        if (sample.lat > maxLat) maxLat = sample.lat
        if (sample.lon < minLon) minLon = sample.lon
        if (sample.lon > maxLon) maxLon = sample.lon
    }
    if (maxLon - minLon > 180.0) return null

    var latSpan = maxLat - minLat
    var lonSpan = maxLon - minLon
    val degenerate = !latSpan.isFinite() || !lonSpan.isFinite() ||
        maxOf(latSpan, lonSpan) <= DEGENERATE_SPAN_EPSILON
    if (degenerate) {
        val latCenter = (minLat + maxLat) / 2.0
        val lonCenter = (minLon + maxLon) / 2.0
        minLat = latCenter - MIN_FRAME_SPAN_DEG / 2.0
        maxLat = latCenter + MIN_FRAME_SPAN_DEG / 2.0
        minLon = lonCenter - MIN_FRAME_SPAN_DEG / 2.0
        maxLon = lonCenter + MIN_FRAME_SPAN_DEG / 2.0
        latSpan = MIN_FRAME_SPAN_DEG
        lonSpan = MIN_FRAME_SPAN_DEG
    }

    val mercatorMinY = mercatorY(minLat)
    val mercatorMaxY = mercatorY(maxLat)
    val spanX = lonSpan * DEGREE_IN_RADIANS
    val spanY = mercatorMaxY - mercatorMinY
    val maxSpan = maxOf(spanX, spanY)
    if (!maxSpan.isFinite() || maxSpan <= DEGENERATE_SPAN_EPSILON) return null

    val clampedInset = inset.coerceIn(0f, 0.49f).toDouble()
    val usableFraction = 1.0 - 2.0 * clampedInset
    val scale = usableFraction / maxSpan
    return RouteProjection(
        box = GeoBox(minLat = minLat, maxLat = maxLat, minLon = minLon, maxLon = maxLon),
        inset = clampedInset,
        scale = scale,
        offsetX = (1.0 - spanX * scale) / 2.0,
        offsetY = (1.0 - spanY * scale) / 2.0,
        mercatorMinY = mercatorMinY,
        mercatorMaxY = mercatorMaxY,
        isDegenerate = degenerate,
    )
}

/**
 * The compass heading of the route at [progress] (`0f..1f` along the sample list), in degrees
 * clockwise from north — the rotation a north-up card applies to its position marker.
 *
 * The heading is the initial bearing of the segment the marker sits on, so a track that turns at a
 * sample turns the marker there too. A leg that touches a coarse fix is not a direction — the fix
 * says nothing about which way the car points — so the search walks outwards to the nearest leg with
 * two trusted fixes, exactly as the node renderer holds the last real heading. Returns `null` when
 * there is no such leg (a single point, a parked log, or a route that is coarse end to end).
 */
public fun routeHeadingDegrees(samples: List<DriveSample>, progress: Float): Float? {
    if (samples.size < 2) return null
    val clamped = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    val exactIndex = clamped * (samples.size - 1)
    val index = exactIndex.toInt().coerceIn(0, samples.size - 2)
    // Prefer the segment ahead of the marker, then look back for a standstill tail.
    for (offset in 0 until samples.size - 1) {
        val ahead = index + offset
        if (ahead <= samples.lastIndex - 1) {
            trustedBearing(samples, ahead)?.let { return it }
        }
        val behind = index - offset
        if (behind in 0..samples.lastIndex - 1) {
            trustedBearing(samples, behind)?.let { return it }
        }
    }
    return null
}

/**
 * The contiguous stretches of [points] that a stroke may draw, as inclusive index ranges.
 *
 * A coarse fix breaks the line: joining across it would draw a plausible-looking detour to wherever
 * the network placed the car, which is the one thing the recorder kept the fix to avoid. Runs of one
 * point are dropped — a lone vertex between two guesses is not a line. `endIndex` bounds the range so
 * the travelled part of the track is cut from the same runs as the whole one; the node renderer's
 * `routeRuns(approx, end)` is the same rule.
 */
public fun routeRuns(points: List<RoutePoint>, endIndex: Int = points.lastIndex): List<IntRange> {
    if (points.isEmpty() || endIndex < 0) return emptyList()
    val last = endIndex.coerceAtMost(points.lastIndex)
    val runs = mutableListOf<IntRange>()
    var start = -1
    for (index in 0..last) {
        if (points[index].approx) {
            if (start >= 0) {
                runs += start..(index - 1)
                start = -1
            }
            continue
        }
        if (start < 0) start = index
    }
    if (start >= 0) runs += start..last
    return runs.filter { run -> run.last > run.first }
}

/**
 * Keeps [point] inside the card, [marginX] of the width and [marginY] of the height clear at each edge.
 *
 * The frame is fitted to trusted fixes only, so a coarse (`apx`) fix can sit a block outside it — which
 * is the point of leaving it out, but it means the marker for that position would be drawn off the card
 * and clipped away. The driver would see no car at all at the moment the position is least certain. The
 * node renderer clamps the same marker into its card and keeps the doubt in the ring around it; this is
 * the card's copy. A trusted point never needs this: the frame is fitted to those, so they cannot leave
 * the card.
 */
public fun clampIntoCard(point: RoutePoint, marginX: Float = 0f, marginY: Float = 0f): RoutePoint {
    if (!point.x.isFinite() || !point.y.isFinite()) return point
    val mx = marginX.coerceIn(0f, 0.5f)
    val my = marginY.coerceIn(0f, 0.5f)
    return point.copy(
        x = point.x.coerceIn(mx, 1f - mx),
        y = point.y.coerceIn(my, 1f - my),
    )
}

/** The bearing of the segment starting at [index], or `null` when it touches a coarse fix. */
private fun trustedBearing(samples: List<DriveSample>, index: Int): Float? {
    val from = samples.getOrNull(index) ?: return null
    val to = samples.getOrNull(index + 1) ?: return null
    if (from.approx == true || to.approx == true) return null
    return bearing(from, to)
}

/** Initial great-circle bearing from [from] to [to] in degrees clockwise from north, or `null`. */
private fun bearing(from: DriveSample, to: DriveSample): Float? {
    if (!from.lat.isFinite() || !from.lon.isFinite()) return null
    if (!to.lat.isFinite() || !to.lon.isFinite()) return null
    val lat1 = from.lat * PI / 180.0
    val lat2 = to.lat * PI / 180.0
    val dLon = (to.lon - from.lon) * PI / 180.0
    val y = sin(dLon) * cos(lat2)
    val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
    if (x == 0.0 && y == 0.0) return null
    val degrees = atan2(y, x) * 180.0 / PI
    return ((degrees + 360.0) % 360.0).toFloat()
}
