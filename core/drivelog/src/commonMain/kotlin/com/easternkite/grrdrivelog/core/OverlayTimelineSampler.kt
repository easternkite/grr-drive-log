package com.easternkite.grrdrivelog.core

import kotlin.math.pow
import kotlin.math.roundToLong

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
    /** Transmission gear of the sample the frame is holding, `null` when the log has none. */
    public val gear: Int?,
    /**
     * Selector position of the sample the frame is holding (`P`, `R`, `N`, `D3`, `M2`), `null` when
     * the log has none. More specific than [gear]; the HUD chip prefers it.
     */
    public val gearSelector: String?,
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

    /**
     * Telemetry entries of the high-rate timeline inside the same window, oldest first.
     *
     * The location samples hold a fix every second or two; the adapter answered several times inside
     * that interval, and that is where the HUD channels (speed, RPM, steering, pedals, g) come from
     * when this log has them. Empty for a log recorded without an adapter.
     */
    public val motionSlice: List<MotionSample> = log.motion.filter { it.offsetMillis in startMs..endMs }

    /** True when no samples fall inside the requested window. */
    public val isEmpty: Boolean = slice.isEmpty()

    /** Length of the sampled window in milliseconds, or `0` when [isEmpty]. */
    public val durationMs: Long = if (isEmpty) 0L else endMs - startMs

    /**
     * Cumulative track distance (metres) for each sample of [slice], same indices.
     *
     * Distance is measured between trusted fixes: a coarse (`apx`) point's own error would be added
     * to every leg it takes part in, and the recorder wrote it to keep the route continuous, not to
     * move it. A coarse sample therefore repeats the last trusted total, so the marker holds still
     * where the car was last really seen instead of sliding to a network estimate a block away.
     */
    public val cumulativeMeters: DoubleArray = DoubleArray(slice.size).also { cumulative ->
        var lastTrusted = -1
        for (i in slice.indices) {
            val current = slice[i]
            if (current.approx == true) {
                cumulative[i] = if (lastTrusted >= 0) cumulative[lastTrusted] else 0.0
                continue
            }
            if (lastTrusted >= 0) {
                val previous = slice[lastTrusted]
                cumulative[i] = cumulative[lastTrusted] +
                    haversineMeters(previous.lat, previous.lon, current.lat, current.lon)
            }
            lastTrusted = i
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
            return sampled {
                heldFrame(clamped, elapsed, index, current, speedKph = current.effectiveSpeedKph(), held = false)
            }
        }

        val span = next.offsetMillis - current.offsetMillis
        if (span <= 0L) {
            return sampled {
                heldFrame(clamped, elapsed, index, current, speedKph = current.effectiveSpeedKph(), held = false)
            }
        }

        if (span > holdGapMillis) {
            return sampled {
                heldFrame(clamped, elapsed, index, current, speedKph = current.obdSpeedKph ?: 0.0, held = true)
            }
        }

        // A stationary dropout is a hold, not a ramp: interpolating across it is what lifted a parked
        // car's accelerator and RPM back to life on the way to the next moving value. The frame keeps
        // the later fix's own values — the current sample up to the hold, the hold from then on.
        if (current.obdHold == true || next.obdHold == true) {
            return sampled {
                heldFrame(clamped, elapsed, index, current, speedKph = current.effectiveSpeedKph(), held = false)
            }
        }

        val ratio = ((clamped - current.offsetMillis).toDouble() / span.toDouble()).coerceIn(0.0, 1.0)
        val distance = lerp(cumulativeMeters[index], cumulativeMeters[index + 1], ratio)
        return sampled {
            InterpolatedTelemetryFrame(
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
                // A gear is a discrete state, not a number to average: hold the sample's gear across the span.
                gear = current.gear ?: next.gear,
                gearSelector = current.gearSelector ?: next.gearSelector,
                lateralG = lerpNullable(current.lateralG, next.lateralG, ratio),
                longitudinalG = lerpNullable(current.longitudinalG, next.longitudinalG, ratio),
                coolantTempC = lerpNullable(current.coolantTempC, next.coolantTempC, ratio),
                distanceMeters = distance,
                progress = progressFor(distance),
                index = index,
                held = false,
            )
        }
    }

    /** The slice's samples for a route map: first and last are always included. */
    public fun routeSamples(): List<DriveSample> = slice

    /**
     * The fading g-g trail that ends at [tMs]: `[steps]` samples spread over `[tMs - windowMs, tMs]`
     * at `windowMs / (steps - 1)` intervals, each run through an exponential moving average so the
     * derived G values read as a load path instead of per-fix noise.
     *
     * The trail is rebuilt from the timeline on every call, so scrubbing, a non-sequential preview
     * time, or several renderers over one log all produce the same path — no state is carried
     * between frames. The smoothing runs over the trail samples themselves (not over a live frame
     * counter), which makes it frame-rate independent: the per-step coefficient is derived from a
     * 0.35 alpha at 60 fps. A step whose sample lacks either axis is left out and restarts the
     * smoothing, so a log without G values yields an empty trail rather than a flat line through the
     * centre.
     */
    public fun gForceTrail(
        tMs: Long,
        windowMs: Long = DEFAULT_G_FORCE_TRAIL_WINDOW_MILLIS,
        steps: Int = DEFAULT_G_FORCE_TRAIL_STEPS,
    ): List<GForcePoint> {
        if (isEmpty || steps <= 0 || windowMs < 0L) return emptyList()
        val clamped = tMs.coerceIn(startMs, endMs)
        val stepMillis = if (steps == 1) 0L else windowMs / (steps - 1)
        val alpha = smoothingAlphaForStep(stepMillis)
        var smoothedLateral: Double? = null
        var smoothedLongitudinal: Double? = null
        val points = ArrayList<GForcePoint>(steps)
        for (step in 0 until steps) {
            // Each timestamp is a fraction of the whole window, so the last point is exactly [clamped]
            // (integer division of the step would stop a sample short) and a single point samples the
            // clamped current time instead of the window start.
            val fraction = if (steps == 1) 1.0 else step / (steps - 1).toDouble()
            val timeMs = clamped - windowMs + (windowMs * fraction).roundToLong()
            val frame = sampleAt(timeMs)
            val lateral = frame.lateralG?.takeIf { it.isFinite() }
            val longitudinal = frame.longitudinalG?.takeIf { it.isFinite() }
            if (lateral == null || longitudinal == null) {
                smoothedLateral = null
                smoothedLongitudinal = null
                continue
            }
            smoothedLateral = smoothedLateral?.let { it + (lateral - it) * alpha } ?: lateral
            smoothedLongitudinal = smoothedLongitudinal?.let { it + (longitudinal - it) * alpha }
                ?: longitudinal
            points += GForcePoint(smoothedLateral, smoothedLongitudinal)
        }
        return points
    }

    /**
     * The largest load the window ever saw, as an unsmoothed pair of raw sample values.
     *
     * Smoothing would flatten the top of a spike and under-report the peak, so this reads the raw
     * [DriveSample.lateralG] / [DriveSample.longitudinalG] of every sample in the slice. Returns
     * `null` when no sample carries both axes.
     */
    public fun peakG(): GForcePoint? {
        var best: GForcePoint? = null
        for (sample in slice) {
            val lateral = sample.lateralG ?: continue
            val longitudinal = sample.longitudinalG ?: continue
            if (!lateral.isFinite() || !longitudinal.isFinite()) continue
            val candidate = GForcePoint(lateral, longitudinal)
            val current = best
            if (current == null || candidate.magnitude > current.magnitude) best = candidate
        }
        return best
    }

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

    /**
     * Returns [frame] with the high-rate telemetry of [motionSlice] applied: the adapter's own
     * reading at that instant wins over the value interpolated between two GPS fixes, which is the
     * whole point of recording the timeline — a hard stop at 5 Hz is a step, not a one-second ramp.
     *
     * A channel the timeline does not carry keeps the interpolated value, so a log with only some
     * signals recorded (or none) behaves exactly as before.
     */
    private fun applyMotion(frame: InterpolatedTelemetryFrame): InterpolatedTelemetryFrame {
        if (motionSlice.isEmpty()) return frame
        val entry = motionAt(frame.tMs) ?: return frame
        // An entry every 150 ms is normal; one this old means the timeline stopped because the adapter
        // went quiet while the car kept moving, and no hold was written for that (a hold would claim a
        // stationary car). The frame then keeps the value the fixes give instead of the last reading.
        if (frame.tMs - entry.offsetMillis > MOTION_STALE_AFTER_MILLIS) return frame
        return frame.copy(
            speedKph = entry.obdSpeedKph ?: frame.speedKph,
            rpm = entry.rpm ?: frame.rpm,
            steeringAngleDeg = entry.steeringAngleDeg ?: frame.steeringAngleDeg,
            brakePercent = entry.brakePercent ?: frame.brakePercent,
            accelPedalPercent = entry.accelPedalPercent ?: frame.accelPedalPercent,
            lateralG = entry.lateralG ?: frame.lateralG,
            longitudinalG = entry.longitudinalG ?: frame.longitudinalG,
        )
    }

    /** The newest timeline entry at or before [tMs], or `null` when the timeline starts later. */
    private fun motionAt(tMs: Long): MotionSample? {
        var low = 0
        var high = motionSlice.lastIndex
        var result = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (motionSlice[mid].offsetMillis <= tMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return if (result >= 0) motionSlice[result] else null
    }

    /** Builds a frame and layers the high-rate timeline over it. */
    private inline fun sampled(build: () -> InterpolatedTelemetryFrame): InterpolatedTelemetryFrame =
        applyMotion(build())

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
            gear = sample.gear,
            gearSelector = sample.gearSelector,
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

        /**
         * How long a timeline entry may stand in for a channel after it was measured.
         *
         * Only a timeline that stopped reaches this: a running one answers every ~150 ms, and a
         * stationary hold is re-stated once a second while the car stands still.
         */
        public const val MOTION_STALE_AFTER_MILLIS: Long = 2_000L

        /** Window of the fading g-g trail drawn behind the current load point. */
        public const val DEFAULT_G_FORCE_TRAIL_WINDOW_MILLIS: Long = 1_500L

        /** Number of points sampled across [DEFAULT_G_FORCE_TRAIL_WINDOW_MILLIS] (50 ms apart). */
        public const val DEFAULT_G_FORCE_TRAIL_STEPS: Int = 30

        /** Trailing-average weight of one point at 60 fps; heavier frames fade more per step. */
        private const val TRAIL_SMOOTHING_ALPHA_AT_60_FPS: Double = 0.35

        private const val FRAME_MILLIS_AT_60_FPS: Double = 1_000.0 / 60.0

        /**
         * Converts the 60 fps smoothing weight to one step of [stepMillis], so a 50 ms trail step
         * carries the same time constant as a 60 fps frame (`1 - (1 - a)^(dt / 16.7)`).
         */
        internal fun smoothingAlphaForStep(stepMillis: Long): Double {
            if (stepMillis <= 0L) return 1.0
            val ratio = stepMillis / FRAME_MILLIS_AT_60_FPS
            return (1.0 - (1.0 - TRAIL_SMOOTHING_ALPHA_AT_60_FPS).pow(ratio)).coerceIn(0.0, 1.0)
        }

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
            gear = null,
            gearSelector = null,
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
                // A coarse fix says nothing about which way the car points: hold the last real
                // heading, which is also what the node renderer does at an `apx` sample.
                if (sample.approx == true) {
                    result[i] = result.getOrNull(i - 1)
                    continue
                }
                // Neither neighbour of a trusted fix may be a guess, or the bearing is measured to
                // wherever the network put the car.
                val previous = samples.getOrNull(i - 1)?.takeIf { it.approx != true }
                val next = samples.getOrNull(i + 1)?.takeIf { it.approx != true }
                result[i] = when {
                    previous != null &&
                        haversineMeters(previous.lat, previous.lon, sample.lat, sample.lon) > STATIONARY_METERS ->
                        initialBearingDegrees(previous.lat, previous.lon, sample.lat, sample.lon)
                            .takeIf { it.isFinite() }
                    // A coarse (`apx`) neighbour or a standstill: hold the last real heading.
                    result.getOrNull(i - 1) != null ->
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
