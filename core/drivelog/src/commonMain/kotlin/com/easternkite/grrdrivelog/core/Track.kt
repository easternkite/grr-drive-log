package com.easternkite.grrdrivelog.core

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Mean Earth radius in meters (IUGG). Good to well under a meter at city scale. */
public const val EARTH_RADIUS_METERS: Double = 6_371_008.8

/** Legs shorter than this while the car is stopped are GPS jitter, not movement. */
public const val STATIONARY_DRIFT_FLOOR_METERS: Double = 10.0

/** Distance between two WGS-84 points in meters, using the haversine formula. */
public fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = (lat2 - lat1).toRadians()
    val dLon = (lon2 - lon1).toRadians()
    val a = sin(dLat / 2).pow(2) +
        cos(lat1.toRadians()) * cos(lat2.toRadians()) * sin(dLon / 2).pow(2)
    return 2 * EARTH_RADIUS_METERS * asin(sqrt(a.coerceIn(0.0, 1.0)))
}

/**
 * Distance to add for the leg between [previous] and [current].
 *
 * A leg is dropped when the reported speed is below [DriveStats.MOVING_SPEED_KPH] and the leg is
 * within the GPS accuracy radius (at least [STATIONARY_DRIFT_FLOOR_METERS]); that is the receiver
 * wobbling while the car stands still, and summing it inflates every stopped minute. A leg with no
 * reported speed is always kept, and so is any leg while the car is moving.
 */
public fun legDistanceMeters(previous: DriveSample, current: DriveSample): Double {
    val distance = haversineMeters(previous.lat, previous.lon, current.lat, current.lon)
    if (!distance.isFinite() || distance <= 0.0) return 0.0

    val speed = current.speedKph ?: previous.speedKph
    val stationary = speed != null && speed < DriveStats.MOVING_SPEED_KPH
    if (!stationary) return distance

    val accuracy = listOfNotNull(previous.accuracyMeters, current.accuracyMeters).maxOrNull()
    val driftRadius = maxOf(STATIONARY_DRIFT_FLOOR_METERS, accuracy ?: 0.0)
    return if (distance <= driftRadius) 0.0 else distance
}

/** Initial bearing from the first point to the second, in degrees clockwise from north, [0, 360). */
public fun initialBearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val phi1 = lat1.toRadians()
    val phi2 = lat2.toRadians()
    val dLon = (lon2 - lon1).toRadians()
    val y = sin(dLon) * cos(phi2)
    val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
    return (atan2(y, x).toDegrees() + 360.0) % 360.0
}

/**
 * Bearing for the leg that ends at [index].
 *
 * The GPS bearing the platform reports is used when present. When it is missing, the leg between the
 * neighbouring fixes supplies the direction; the previous leg is reused for a stationary fix so the
 * marker does not snap to north while the car waits at a light.
 */
public fun DriveSample.effectiveBearingDegrees(
    previous: DriveSample?,
    next: DriveSample? = null,
): Double? {
    bearingDegrees?.let { return it }
    val from = previous ?: return next?.let { initialBearingDegrees(lat, lon, it.lat, it.lon) }
    val to = next ?: this
    val leg = initialBearingDegrees(from.lat, from.lon, to.lat, to.lon)
    return if (leg.isFinite()) leg else previous?.bearingDegrees
}

/**
 * Distance along the track, plus the cumulative distance at every sample.
 *
 * Gaps longer than [gapMillis] (a tunnel, a lost fix) still count their straight-line distance but
 * are reported separately so a session summary can warn that the track has holes.
 */
public class TrackDistance(
    public val totalMeters: Double,
    public val cumulativeMeters: DoubleArray,
    public val gapCount: Int,
) {
    public companion object {
        public val EMPTY: TrackDistance = TrackDistance(0.0, DoubleArray(0), 0)

        public fun of(samples: List<DriveSample>, gapMillis: Long = 30_000L): TrackDistance {
            if (samples.isEmpty()) return EMPTY
            val cumulative = DoubleArray(samples.size)
            var total = 0.0
            var gaps = 0
            for (index in 1 until samples.size) {
                val previous = samples[index - 1]
                val current = samples[index]
                total += legDistanceMeters(previous, current)
                if (current.offsetMillis - previous.offsetMillis > gapMillis) gaps++
                cumulative[index] = total
            }
            return TrackDistance(totalMeters = total, cumulativeMeters = cumulative, gapCount = gaps)
        }
    }
}

/** Aggregate statistics for a session. */
public fun DriveStats.Companion.of(samples: List<DriveSample>, endedAtOffsetMillis: Long? = null): DriveStats {
    if (samples.isEmpty()) return EMPTY
    val track = TrackDistance.of(samples)
    val lastOffset = samples.last().offsetMillis
    val duration = (endedAtOffsetMillis ?: lastOffset).coerceAtLeast(0L)
    val speeds = samples.mapNotNull { it.speedKph }
    val maxSpeed = speeds.maxOrNull() ?: 0.0
    val average = if (duration > 0L) track.totalMeters / (duration / 1000.0) * 3.6 else 0.0
    var movingMillis = 0L
    for (index in 1 until samples.size) {
        val previous = samples[index - 1]
        val current = samples[index]
        val speed = current.speedKph ?: previous.speedKph ?: 0.0
        if (speed >= DriveStats.MOVING_SPEED_KPH) {
            movingMillis += (current.offsetMillis - previous.offsetMillis).coerceIn(0L, 60_000L)
        }
    }
    return DriveStats(
        sampleCount = samples.size,
        durationMillis = duration,
        distanceMeters = track.totalMeters,
        maxSpeedKph = maxSpeed,
        averageSpeedKph = if (average.isFinite()) average else 0.0,
        movingDurationMillis = movingMillis,
    )
}

/** Aggregate statistics for a decoded log. */
public fun DriveLog.stats(): DriveStats {
    val endedOffset = session.endedAtMillis?.let { it - session.startedAtMillis }
    // A drive can carry measured vehicle telemetry before the first GPS fix.
    if (samples.isEmpty() && motion.isNotEmpty()) {
        return DriveStats.EMPTY.copy(durationMillis = (endedOffset ?: motion.last().offsetMillis).coerceAtLeast(0L))
    }
    return DriveStats.of(samples, endedOffset)
}

/** A compact list row for [this] log. */
public fun DriveLog.summary(): DriveLogSummary = DriveLogSummary(
    id = session.id,
    startedAtMillis = session.startedAtMillis,
    endedAtMillis = session.endedAtMillis,
    trigger = session.trigger.kind,
    vehicleName = session.vehicle.name,
    stats = stats(),
)

private fun Double.toRadians(): Double = this / 180.0 * kotlin.math.PI

private fun Double.toDegrees(): Double = this * 180.0 / kotlin.math.PI
