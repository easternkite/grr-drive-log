package com.easternkite.grrdrivelog.overlay

import androidx.compose.runtime.Immutable
import com.easternkite.grrdrivelog.core.DriveSample
import kotlin.math.PI
import kotlin.math.cos

private const val DEGENERATE_SPAN_EPSILON: Double = 1e-12
private const val MIN_COS_LAT: Double = 1e-6

/** A point of a route fitted into the unit square `[0, 1] x [0, 1]`, y pointing down like Compose's canvas. */
@Immutable
public data class RoutePoint(
    public val x: Float,
    public val y: Float,
)

/**
 * Fits [samples] into `[0, 1] x [0, 1]`, preserving the geographic shape (equal metres per axis via
 * `cos(meanLatitude)` longitude scaling) with a small [inset] so the stroke is not clipped, and
 * flipping latitude so north is up (`y = inset` at the northernmost point).
 *
 * An empty list returns an empty list; a single point or a degenerate (zero-span) route returns one
 * centered point `(0.5f, 0.5f)`. Otherwise the longer axis fills `1 - 2 * inset` and the shorter
 * axis is centered.
 */
public fun normalizeRoute(samples: List<DriveSample>, inset: Float = 0.06f): List<RoutePoint> {
    if (samples.isEmpty()) return emptyList()
    if (samples.size == 1) return listOf(RoutePoint(0.5f, 0.5f))

    var minLat = Double.POSITIVE_INFINITY
    var maxLat = Double.NEGATIVE_INFINITY
    var minLon = Double.POSITIVE_INFINITY
    var maxLon = Double.NEGATIVE_INFINITY
    for (sample in samples) {
        if (sample.lat < minLat) minLat = sample.lat
        if (sample.lat > maxLat) maxLat = sample.lat
        if (sample.lon < minLon) minLon = sample.lon
        if (sample.lon > maxLon) maxLon = sample.lon
    }

    val meanLatRad = ((minLat + maxLat) / 2.0) * PI / 180.0
    val lonScale = cos(meanLatRad).coerceAtLeast(MIN_COS_LAT)
    val spanX = (maxLon - minLon) * lonScale
    val spanY = maxLat - minLat
    val maxSpan = maxOf(spanX, spanY)

    if (!maxSpan.isFinite() || maxSpan <= DEGENERATE_SPAN_EPSILON) {
        return listOf(RoutePoint(0.5f, 0.5f))
    }

    val clampedInset = inset.coerceIn(0f, 0.49f).toDouble()
    val usable = 1.0 - 2.0 * clampedInset
    val scale = usable / maxSpan
    val offsetX = (1.0 - spanX * scale) / 2.0
    val offsetY = (1.0 - spanY * scale) / 2.0

    return samples.map { sample ->
        val x = (offsetX + (sample.lon - minLon) * lonScale * scale).toFloat()
        val y = (offsetY + (maxLat - sample.lat) * scale).toFloat()
        RoutePoint(x = x, y = y)
    }
}
