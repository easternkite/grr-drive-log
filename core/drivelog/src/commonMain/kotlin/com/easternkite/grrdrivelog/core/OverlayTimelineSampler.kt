package com.easternkite.grrdrivelog.core

/** One interpolated picture of the car at a frame time. */
public data class InterpolatedTelemetryFrame(
    public val tMs: Long,
    public val elapsedMs: Long,
    public val lat: Double,
    public val lon: Double,
    public val speedKph: Double,
    public val headingDegrees: Double?,
    public val rpm: Double?,
    public val throttlePercent: Double?,
    public val steeringAngleDeg: Double?,
    public val brakePercent: Double?,
    public val accelPedalPercent: Double?,
    public val lateralG: Double?,
    public val longitudinalG: Double?,
    public val coolantTempC: Double?,
    public val distanceMeters: Double,
    public val progress: Float,
    public val index: Int,
    public val held: Boolean,
)

/**
 * Pure-Kotlin timeline sampler that turns a 1 Hz [DriveLog] into smooth telemetry frames for a
 * video overlay.
 *
 * Precomputes cumulative distance and per-sample bearings once for the requested `[startMillis,
 * endMillis]` slice so per-frame lookups at 60 fps stay allocation-light and deterministic without
 * touching any clock, file, or UI framework.
 */
public class OverlayTimelineSampler(
    public val log: DriveLog,
    startMillis: Long = 0L,
    endMillis: Long = Long.MAX_VALUE,
    private val holdGapMillis: Long = DEFAULT_HOLD_GAP_MILLIS,
) {
    private val lastSampleOffset: Long = (log.samples.lastOrNull()?.offsetMillis ?: 0L).coerceAtLeast(0L)

    /** Inclusive start of the sampled window in log offset milliseconds. */
    public val startMs: Long = minOf(maxOf(startMillis, 0L), lastSampleOffset)

    /** Inclusive end of the sampled window in log offset milliseconds. */
    public val endMs: Long = minOf(maxOf(endMillis, startMs), lastSampleOffset)

    /** Ordered samples whose offset falls inside [startMs, endMs]. */
    public val slice: List<DriveSample> = log.samples.filter { it.offsetMillis in startMs..endMs }

    /** True when no samples fall inside the requested window. */
    public val isEmpty: Boolean = slice.isEmpty()

    /** Length of the sampled window in milliseconds, or `0` when [isEmpty]. */
    public val durationMs: Long = if (isEmpty) 0L else endMs - startMs

    /** Cumulative track distance (metres) for each sample of [slice], same indices. */
    public val cumulativeMeters: DoubleArray = DoubleArray(slice.size).also { cumulative ->
        for (i in 1 until slice.size) {
            val previous = slice[i - 1]
            val current = slice[i]
            cumulative[i] = cumulative[i - 1] + haversineMeters(previous.lat, previous.lon, current.lat, current.lon)
        }
    }

    private val bearings: Array<Double?> = computeBearings(slice)

    /**
     * Returns the interpolated car state at [tMs].
     *
     * Out-of-range timestamps are clamped into `[startMs, endMs]` so scrubbing past either edge
     * holds the boundary sample rather than throwing. Speed prefers ECU [DriveSample.obdSpeedKph]
     * over GPS [DriveSample.speedKph]. Spans wider than [holdGapMillis] hold the earlier sample
     * with `held = true` and `speedKph = current.obdSpeedKph ?: 0.0` so the marker does not slide
     * across a tunnel or GPS outage while keeping live ECU speed when available.
     */
    public fun sampleAt(tMs: Long): InterpolatedTelemetryFrame {
        if (isEmpty) return ZERO_FRAME

        val clamped = tMs.coerceIn(startMs, endMs)
        val elapsed = clamped - startMs
        val index = indexAt(clamped)
        val current = slice[index]
        val next = slice.getOrNull(index + 1)

        if (next == null || clamped < current.offsetMillis) {
            return heldFrame(clamped, elapsed, index, current, speedKph = current.effectiveSpeedKph(), held = false)
        }

        val span = next.offsetMillis - current.offsetMillis
        if (span <= 0L) {
            return heldFrame(clamped, elapsed, index, current, speedKph = current.effectiveSpeedKph(), held = false)
        }

        if (span > holdGapMillis) {
            return heldFrame(clamped, elapsed, index, current, speedKph = current.obdSpeedKph ?: 0.0, held = true)
        }

        val ratio = ((clamped - current.offsetMillis).toDouble() / span.toDouble()).coerceIn(0.0, 1.0)
        val distance = lerp(cumulativeMeters[index], cumulativeMeters[index + 1], ratio)
        return InterpolatedTelemetryFrame(
            tMs = clamped,
            elapsedMs = elapsed,
            lat = lerp(current.lat, next.lat, ratio),
            lon = lerpLongitude(current.lon, next.lon, ratio),
            speedKph = lerpNullable(current.effectiveSpeedKphOrNull(), next.effectiveSpeedKphOrNull(), ratio) ?: 0.0,
            headingDegrees = lerpNullableAngle(bearings[index], bearings[index + 1], ratio),
            rpm = lerpNullable(current.rpm, next.rpm, ratio),
            throttlePercent = lerpNullable(current.throttlePct, next.throttlePct, ratio),
            steeringAngleDeg = lerpNullable(current.steeringAngleDeg, next.steeringAngleDeg, ratio),
            brakePercent = lerpNullable(current.brakePercent, next.brakePercent, ratio),
            accelPedalPercent = lerpNullable(current.accelPedalPercent, next.accelPedalPercent, ratio),
            lateralG = lerpNullable(current.lateralG, next.lateralG, ratio),
            longitudinalG = lerpNullable(current.longitudinalG, next.longitudinalG, ratio),
            coolantTempC = lerpNullable(current.coolantTempC, next.coolantTempC, ratio),
            distanceMeters = distance,
            progress = progressFor(distance),
            index = index,
            held = false,
        )
    }

    /** The slice's samples for a route map: first and last are always included. */
    public fun routeSamples(): List<DriveSample> = slice

    private fun indexAt(clampedMs: Long): Int {
        var low = 0
        var high = slice.lastIndex
        var result = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (slice[mid].offsetMillis <= clampedMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    private fun heldFrame(
        tMs: Long,
        elapsedMs: Long,
        index: Int,
        sample: DriveSample,
        speedKph: Double,
        held: Boolean,
    ): InterpolatedTelemetryFrame {
        val distance = cumulativeMeters[index]
        return InterpolatedTelemetryFrame(
            tMs = tMs,
            elapsedMs = elapsedMs,
            lat = sample.lat,
            lon = sample.lon,
            speedKph = speedKph,
            headingDegrees = bearings[index],
            rpm = sample.rpm,
            throttlePercent = sample.throttlePct,
            steeringAngleDeg = sample.steeringAngleDeg,
            brakePercent = sample.brakePercent,
            accelPedalPercent = sample.accelPedalPercent,
            lateralG = sample.lateralG,
            longitudinalG = sample.longitudinalG,
            coolantTempC = sample.coolantTempC,
            distanceMeters = distance,
            progress = progressFor(distance),
            index = index,
            held = held,
        )
    }

    private fun progressFor(distanceMeters: Double): Float {
        if (cumulativeMeters.isEmpty()) return 0f
        val first = cumulativeMeters.first()
        val total = cumulativeMeters.last() - first
        if (total <= 0.0 || !total.isFinite()) return 0f
        return ((distanceMeters - first) / total).toFloat().coerceIn(0f, 1f)
    }

    public companion object {
        /** Longest sample interval interpolated across before holding the earlier fix. */
        public const val DEFAULT_HOLD_GAP_MILLIS: Long = 5_000L

        private const val STATIONARY_METERS: Double = 1.5

        private val ZERO_FRAME: InterpolatedTelemetryFrame = InterpolatedTelemetryFrame(
            tMs = 0L,
            elapsedMs = 0L,
            lat = 0.0,
            lon = 0.0,
            speedKph = 0.0,
            headingDegrees = null,
            rpm = null,
            throttlePercent = null,
            steeringAngleDeg = null,
            brakePercent = null,
            accelPedalPercent = null,
            lateralG = null,
            longitudinalG = null,
            coolantTempC = null,
            distanceMeters = 0.0,
            progress = 0f,
            index = -1,
            held = false,
        )

        private fun computeBearings(samples: List<DriveSample>): Array<Double?> {
            val result = arrayOfNulls<Double>(samples.size)
            for (i in samples.indices) {
                val sample = samples[i]
                val reported = sample.bearingDegrees
                if (reported != null) {
                    result[i] = positiveMod(reported, 360.0)
                    continue
                }
                val previous = samples.getOrNull(i - 1)
                val next = samples.getOrNull(i + 1)
                result[i] = when {
                    previous != null &&
                        haversineMeters(previous.lat, previous.lon, sample.lat, sample.lon) > STATIONARY_METERS ->
                        initialBearingDegrees(previous.lat, previous.lon, sample.lat, sample.lon)
                            .takeIf { it.isFinite() }
                    previous != null && result[i - 1] != null ->
                        result[i - 1]
                    next != null &&
                        haversineMeters(sample.lat, sample.lon, next.lat, next.lon) > STATIONARY_METERS ->
                        initialBearingDegrees(sample.lat, sample.lon, next.lat, next.lon)
                            .takeIf { it.isFinite() }
                    else -> null
                }
            }
            return result
        }
    }
}

private fun DriveSample.effectiveSpeedKphOrNull(): Double? = obdSpeedKph ?: speedKph

private fun DriveSample.effectiveSpeedKph(): Double = effectiveSpeedKphOrNull() ?: 0.0

private fun lerp(a: Double, b: Double, ratio: Double): Double = a + (b - a) * ratio

private fun lerpNullable(a: Double?, b: Double?, ratio: Double): Double? = when {
    a != null && b != null -> lerp(a, b, ratio)
    a != null -> a
    b != null -> b
    else -> null
}

private fun lerpNullableAngle(a: Double?, b: Double?, ratio: Double): Double? = when {
    a != null && b != null -> lerpAngle(a, b, ratio)
    a != null -> a
    b != null -> b
    else -> null
}

/** Interpolates two bearings along the short arc, normalised into `[0, 360)`. */
internal fun lerpAngle(fromDeg: Double, toDeg: Double, ratio: Double): Double {
    var delta = positiveMod(toDeg - fromDeg + 180.0, 360.0) - 180.0
    if (delta == -180.0) delta = 180.0
    return positiveMod(fromDeg + delta * ratio, 360.0)
}

/** Interpolates longitude along the short way around the antimeridian. */
internal fun lerpLongitude(fromLon: Double, toLon: Double, ratio: Double): Double {
    val delta = positiveMod(toLon - fromLon + 180.0, 360.0) - 180.0
    val wrapped = positiveMod(fromLon + delta * ratio + 180.0, 360.0) - 180.0
    return if (wrapped == -180.0 && (fromLon > 0.0 || toLon > 0.0)) 180.0 else wrapped
}

private fun positiveMod(value: Double, modulus: Double): Double {
    val result = ((value % modulus) + modulus) % modulus
    return if (result == modulus || result == 0.0) 0.0 else result
}
