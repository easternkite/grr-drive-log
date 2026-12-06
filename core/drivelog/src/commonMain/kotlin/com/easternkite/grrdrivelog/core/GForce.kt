package com.easternkite.grrdrivelog.core

import kotlin.math.abs
import kotlin.math.tan

/** Longitudinal and lateral load transfer of one moment of a drive, in g (1 g = 9.80665 m/s²). */
public data class GForces(
    /** Speed change per second: positive while accelerating, negative while braking. */
    public val longitudinalG: Double? = null,
    /** Cornering load: positive in a right-hand turn, negative in a left-hand turn. */
    public val lateralG: Double? = null,
)

/**
 * Cornering load in g for [speedKph] and a steering-wheel angle, or `null` when either is unknown.
 *
 * The road-wheel angle is the steering angle divided by [steeringRatio]; the turn radius is
 * `wheelbase / tan(angle)`, and `v² / R` is the centripetal acceleration. A right turn (positive
 * steering, matching the Grandeur IG MDPS sign) reads positive.
 */
public fun lateralGFromSteering(
    speedKph: Double?,
    steeringAngleDeg: Double?,
    wheelbaseMeters: Double = GForceEstimator.DEFAULT_WHEELBASE_METERS,
    steeringRatio: Double = GForceEstimator.DEFAULT_STEERING_RATIO,
): Double? {
    if (speedKph == null || steeringAngleDeg == null) return null
    if (!speedKph.isFinite() || !steeringAngleDeg.isFinite()) return null
    val speed = speedKph.coerceAtLeast(0.0) / 3.6
    if (speed < 0.5) return 0.0
    val roadWheelRadians = steeringAngleDeg / steeringRatio * 0.017453292519943295
    if (abs(roadWheelRadians) < 0.002) return 0.0
    val lateral = speed * speed * tan(roadWheelRadians) /
        (wheelbaseMeters * GForceEstimator.STANDARD_GRAVITY)
    return lateral.coerceIn(-GForceEstimator.MAX_G, GForceEstimator.MAX_G)
}

/**
 * Estimates the load transfer a driver feels from the signals the app already records.
 *
 * - **Longitudinal** comes from the speed difference between two fixes (`dv / dt`), which is the same
 *   quantity a longitudinal accelerometer reports once the road grade is small.
 * - **Lateral** comes from the steering angle and the speed: the road-wheel angle
 *   (`steering / [steeringRatio]`) sets the turn radius `R = wheelbase / tan(angle)`, and
 *   `v² / R` is the centripetal acceleration. The sign follows the steering wheel, so a right turn
 *   reads positive.
 *
 * Values are clamped to ±[maxG] and a sample that cannot be derived (first fix, a gap longer than
 * [maxGapMillis], a stall without a speed) reports `null` while still refreshing the baseline, so one
 * missing answer does not poison the next one. Pure Kotlin, so the arithmetic is covered by host
 * tests instead of a car.
 */
public class GForceEstimator(
    private val wheelbaseMeters: Double = DEFAULT_WHEELBASE_METERS,
    private val steeringRatio: Double = DEFAULT_STEERING_RATIO,
    private val maxG: Double = MAX_G,
) {
    private var lastSpeedKph: Double? = null
    private var lastAtMillis: Long? = null

    /** Forgets the previous fix, so a new session starts without a jump from the old one. */
    public fun reset() {
        lastSpeedKph = null
        lastAtMillis = null
    }

    /**
     * Returns the load transfer at [atMillis] for [speedKph] and [steeringAngleDeg].
     *
     * A `null` speed or steering angle still updates the speed baseline for the longitudinal term and
     * reports that axis as unknown.
     */
    public fun sample(
        speedKph: Double?,
        steeringAngleDeg: Double?,
        atMillis: Long,
    ): GForces {
        val speed = speedKph?.takeIf { it.isFinite() && it >= 0.0 }
        val longitudinal = longitudinal(speed, atMillis)
        val lateral = lateral(speed, steeringAngleDeg)
        if (speed != null) lastSpeedKph = speed
        lastAtMillis = atMillis
        return GForces(longitudinalG = longitudinal, lateralG = lateral)
    }

    private fun longitudinal(speedKph: Double?, atMillis: Long): Double? {
        val previousSpeed = lastSpeedKph ?: return null
        val previousAt = lastAtMillis ?: return null
        if (speedKph == null) return null
        val elapsed = atMillis - previousAt
        if (elapsed < MIN_STEP_MILLIS || elapsed > MAX_GAP_MILLIS) return null
        val metersPerSecond = (speedKph - previousSpeed) / KPH_TO_METERS_PER_SECOND
        val acceleration = metersPerSecond / (elapsed / MILLIS_PER_SECOND)
        return (acceleration / STANDARD_GRAVITY).coerceIn(-maxG, maxG)
    }

    private fun lateral(speedKph: Double?, steeringAngleDeg: Double?): Double? =
        lateralGFromSteering(speedKph, steeringAngleDeg, wheelbaseMeters, steeringRatio)

    public companion object {
        /** Grandeur IG wheelbase. */
        public const val DEFAULT_WHEELBASE_METERS: Double = 2.845

        /** Steering wheel to road wheel ratio of the reference car's MDPS. */
        public const val DEFAULT_STEERING_RATIO: Double = 14.5

        public const val STANDARD_GRAVITY: Double = 9.80665
        public const val MAX_G: Double = 1.5

        private const val KPH_TO_METERS_PER_SECOND: Double = 3.6
        private const val MILLIS_PER_SECOND: Double = 1_000.0
        private const val MIN_STEP_MILLIS: Long = 150L
        private const val MAX_GAP_MILLIS: Long = 3_000L
    }
}
