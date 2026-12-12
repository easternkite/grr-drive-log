package com.easternkite.grrdrivelog.home.simulator

import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.InterpolatedTelemetryFrame
import com.easternkite.grrdrivelog.core.haversineMeters
import com.easternkite.grrdrivelog.core.initialBearingDegrees
import com.easternkite.grrdrivelog.core.lateralGFromSteering
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/** One instant of the scripted demo drive the simulator renders and sonifies. */
public data class SimulatorTelemetry(
    public val elapsedMillis: Long,
    public val rpm: Double,
    public val speedKph: Double,
    public val throttlePercent: Double,
    public val brakePercent: Double,
    public val steeringAngleDeg: Double,
    public val progress: Float,
    public val distanceMeters: Double,
    /** Simulated transmission gear: `0` below walking pace, then `1`–`6` by speed band. */
    public val gear: Int = 0,
    /** The selector label the same gear would print on the cluster: `N` at rest, else `D1`–`D6`. */
    public val gearSelector: String = "N",
)

/**
 * Pure-Kotlin scripted drive generator powering the in-app HUD overlay and virtual exhaust
 * simulator without requiring GPS or an ELM327 OBD-II adapter.
 */
public object SimulatorDrive {
    /** Duration of one complete demonstration lap around [route] in milliseconds. */
    public val loopMillis: Long = 24_000L

    private const val ROUTE_SEGMENTS: Int = 44
    private const val CENTER_LAT: Double = 37.5250
    private const val CENTER_LON: Double = 126.9295
    private const val HALF_LAT_SPAN: Double = 0.0038
    private const val HALF_LON_SPAN: Double = 0.0085
    private const val CORNER_EXPONENT: Double = 0.55

    private const val MIN_RPM: Double = 850.0
    private const val MAX_RPM: Double = 4_200.0
    private const val MIN_SPEED_KPH: Double = 0.0
    private const val MAX_SPEED_KPH: Double = 130.0
    private const val MAX_STEERING_DEG: Double = 210.0
    private const val DEMO_COOLANT_TEMP_C: Double = 88.0

    /** Closed demonstration lap around a Seoul riverside block, 45 samples. */
    public val route: List<DriveSample> = buildRoute()

    private val cumulativeMeters: DoubleArray = DoubleArray(route.size).also { cumulative ->
        for (i in 1 until route.size) {
            val previous = route[i - 1]
            val current = route[i]
            cumulative[i] = cumulative[i - 1] +
                haversineMeters(previous.lat, previous.lon, current.lat, current.lon)
        }
    }

    /** Synthesizes smooth drive telemetry for [elapsedMillis] along the looping demo drive. */
    public fun telemetryAt(elapsedMillis: Long): SimulatorTelemetry {
        val safeElapsed = elapsedMillis.coerceAtLeast(0L)
        val loopPosition = ((safeElapsed % loopMillis) + loopMillis) % loopMillis
        val progress = (loopPosition.toDouble() / loopMillis.toDouble()).toFloat().coerceIn(0f, 1f)
        val phase = progress.toDouble() * 2.0 * PI

        // Smooth speed profile combining acceleration, straightaway cruise, and corner slowdowns.
        val speedNorm = (
            0.50 -
                0.38 * cos(phase) +
                0.14 * sin(2.0 * phase) -
                0.08 * cos(3.0 * phase)
            ).coerceIn(0.0, 1.0)
        val speedKph = (speedNorm * MAX_SPEED_KPH).coerceIn(MIN_SPEED_KPH, MAX_SPEED_KPH)

        // Analytical derivative of the speed waveform to separate acceleration from braking zones.
        val speedSlope = 0.38 * sin(phase) + 0.28 * cos(2.0 * phase) + 0.24 * sin(3.0 * phase)

        val throttlePercent = if (speedSlope >= 0.0) {
            val cruiseLoad = (speedKph / MAX_SPEED_KPH) * 28.0
            val accelLoad = (speedSlope / 0.85) * 72.0
            (cruiseLoad + accelLoad).coerceIn(0.0, 100.0)
        } else {
            ((speedKph / MAX_SPEED_KPH) * 12.0 * (1.0 + speedSlope).coerceIn(0.0, 1.0))
                .coerceIn(0.0, 100.0)
        }

        val brakePercent = if (speedSlope < -0.05) {
            (((-speedSlope - 0.05) / 0.75) * 100.0).coerceIn(0.0, 100.0)
        } else {
            0.0
        }

        val revWave = 0.5 + 0.5 * sin(2.0 * phase - 0.4)
        val rpmNormalized = (
            0.15 +
                0.45 * (speedKph / MAX_SPEED_KPH) +
                0.35 * (throttlePercent / 100.0) +
                0.15 * revWave
            ).coerceIn(0.0, 1.0)
        val rpm = (MIN_RPM + rpmNormalized * (MAX_RPM - MIN_RPM)).coerceIn(MIN_RPM, MAX_RPM)

        // Four corner steering sweeps around the riverside block.
        val steeringWave = 0.78 * sin(2.0 * phase) + 0.22 * sin(4.0 * phase)
        val steeringAngleDeg = (steeringWave * MAX_STEERING_DEG)
            .coerceIn(-MAX_STEERING_DEG, MAX_STEERING_DEG)

        val lapDistance = interpolateDistance(progress)
        val completedLaps = safeElapsed / loopMillis
        val totalLoopDistance = cumulativeMeters.lastOrNull() ?: 0.0
        val distanceMeters = (completedLaps * totalLoopDistance + lapDistance).coerceAtLeast(0.0)

        val gear = gearFor(speedKph)
        return SimulatorTelemetry(
            elapsedMillis = safeElapsed,
            rpm = rpm,
            speedKph = speedKph,
            throttlePercent = throttlePercent,
            brakePercent = brakePercent,
            steeringAngleDeg = steeringAngleDeg,
            progress = progress,
            distanceMeters = distanceMeters,
            gear = gear,
            gearSelector = if (gear == 0) "N" else "D$gear",
        )
    }

    /**
     * The gear a six-speed automatic would be in at [speedKph], so the simulator HUD also exercises
     * the gear chip. The bands are illustrative, not a model of the Grandeur's shift map.
     */
    private fun gearFor(speedKph: Double): Int = when {
        speedKph < 3.0 -> 0
        speedKph < 18.0 -> 1
        speedKph < 36.0 -> 2
        speedKph < 58.0 -> 3
        speedKph < 82.0 -> 4
        speedKph < 108.0 -> 5
        else -> 6
    }

    /** Converts [telemetry] into an [InterpolatedTelemetryFrame] consumable by `DriveHudOverlay`. */
    public fun frameFor(
        telemetry: SimulatorTelemetry,
        tMs: Long = telemetry.elapsedMillis,
    ): InterpolatedTelemetryFrame {
        val clampedProgress = telemetry.progress.coerceIn(0f, 1f)
        val lastIndex = route.lastIndex.coerceAtLeast(0)
        val exactIndex = clampedProgress.toDouble() * lastIndex.toDouble()
        val lowerIndex = exactIndex.toInt().coerceIn(0, lastIndex)
        val upperIndex = (lowerIndex + 1).coerceAtMost(lastIndex)
        val segmentRatio = (exactIndex - lowerIndex.toDouble()).coerceIn(0.0, 1.0)

        val from = route[lowerIndex]
        val to = route[upperIndex]
        val lat = from.lat + (to.lat - from.lat) * segmentRatio
        val lon = from.lon + (to.lon - from.lon) * segmentRatio
        val heading = if (lowerIndex < upperIndex) {
            initialBearingDegrees(from.lat, from.lon, to.lat, to.lon).takeIf { it.isFinite() }
        } else {
            val prev = route[(lowerIndex - 1).coerceAtLeast(0)]
            initialBearingDegrees(prev.lat, prev.lon, from.lat, from.lon).takeIf { it.isFinite() }
        }

        return InterpolatedTelemetryFrame(
            tMs = tMs,
            elapsedMs = telemetry.elapsedMillis.coerceAtLeast(0L),
            lat = lat,
            lon = lon,
            speedKph = telemetry.speedKph,
            headingDegrees = heading,
            rpm = telemetry.rpm,
            throttlePercent = telemetry.throttlePercent,
            steeringAngleDeg = telemetry.steeringAngleDeg,
            brakePercent = telemetry.brakePercent,
            accelPedalPercent = telemetry.throttlePercent,
            gear = telemetry.gear,
            gearSelector = telemetry.gearSelector,
            lateralG = lateralGFromSteering(telemetry.speedKph, telemetry.steeringAngleDeg),
            longitudinalG = longitudinalG(telemetry),
            coolantTempC = DEMO_COOLANT_TEMP_C,
            distanceMeters = telemetry.distanceMeters.coerceAtLeast(0.0),
            progress = clampedProgress,
            index = lowerIndex,
            held = false,
        )
    }

    /**
     * Longitudinal load of the scripted drive: the slope of the speed waveform in km/h per loop
     * phase, converted to g through the loop length.
     */
    private fun longitudinalG(telemetry: SimulatorTelemetry): Double {
        val phaseFraction = telemetry.progress.toDouble()
        val phase = phaseFraction * 2.0 * PI
        val speedSlope = 0.38 * sin(phase) + 0.28 * cos(2.0 * phase) + 0.24 * sin(3.0 * phase)
        val radiansPerSecond = 2.0 * PI / (loopMillis / 1_000.0)
        val metersPerSecondSquared = speedSlope * MAX_SPEED_KPH * radiansPerSecond / 3.6
        return (metersPerSecondSquared / 9.80665).coerceIn(-1.5, 1.5)
    }

    private fun interpolateDistance(progress: Float): Double {
        if (cumulativeMeters.isEmpty()) return 0.0
        val lastIndex = cumulativeMeters.lastIndex
        val exactIndex = progress.coerceIn(0f, 1f).toDouble() * lastIndex.toDouble()
        val lowerIndex = exactIndex.toInt().coerceIn(0, lastIndex)
        val upperIndex = (lowerIndex + 1).coerceAtMost(lastIndex)
        val ratio = (exactIndex - lowerIndex.toDouble()).coerceIn(0.0, 1.0)
        return cumulativeMeters[lowerIndex] +
            (cumulativeMeters[upperIndex] - cumulativeMeters[lowerIndex]) * ratio
    }

    private fun buildRoute(): List<DriveSample> = List(ROUTE_SEGMENTS + 1) { index ->
        val sampleIndex = if (index == ROUTE_SEGMENTS) 0 else index
        val theta = (2.0 * PI * sampleIndex.toDouble()) / ROUTE_SEGMENTS.toDouble()
        val sinTheta = sin(theta)
        val cosTheta = cos(theta)
        val lat = CENTER_LAT + HALF_LAT_SPAN * sign(sinTheta) * abs(sinTheta).pow(CORNER_EXPONENT)
        val lon = CENTER_LON + HALF_LON_SPAN * sign(cosTheta) * abs(cosTheta).pow(CORNER_EXPONENT)
        val offsetMillis = (index.toLong() * loopMillis) / ROUTE_SEGMENTS.toLong()
        DriveSample(
            offsetMillis = offsetMillis,
            lat = lat,
            lon = lon,
        )
    }
}
