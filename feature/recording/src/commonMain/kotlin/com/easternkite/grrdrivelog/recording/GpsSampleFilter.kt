package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.haversineMeters

/** Why a GPS fix was not recorded. */
public enum class GpsSampleRejection {
    /** The fix reported no accuracy, or one worse than the configured maximum. */
    LOW_ACCURACY,

    /** The fix implies a faster movement than the configured maximum over a short gap. */
    IMPLAUSIBLE_JUMP,
}

/** What the recorder does with one GPS fix. */
public sealed interface GpsSampleDecision {
    /** Record the fix and add the leg from the previous kept fix. */
    public data object Keep : GpsSampleDecision

    /** Record the fix as the new anchor without adding the leg from the old, untrusted anchor. */
    public data object Reanchor : GpsSampleDecision

    /**
     * The car is standing still and this fix is the receiver wobbling: leave it out of the track.
     * The session is still live at this fix's time, so the caller keeps its clock running.
     */
    public data object Stationary : GpsSampleDecision

    /** Leave the fix out of the track entirely. */
    public data class Drop(public val reason: GpsSampleRejection) : GpsSampleDecision
}

/**
 * Filters unusable fixes, stationary drift and implausible jumps out of the recorded track.
 *
 * A fix is dropped when it reports no horizontal accuracy or one worse than [maxAccuracyMeters];
 * parked receivers otherwise start a route with a 40 m network-tower fix. Once the first fix is
 * recorded, a fix is held out of the track while the car stands still — the engine controller
 * reports 0 km/h, or the reported speed is missing or below [stationarySpeedKph] and the fix is
 * closer than the larger of [stationaryDriftFloorMeters] and its own accuracy radius. Anything else
 * is real movement, still checked against [maxPlausibleSpeedKph] so a spike is not recorded.
 */
public class GpsSampleFilter(
    private val maxAccuracyMeters: Double,
    private val maxPlausibleSpeedKph: Double,
    private val maxJumpCheckGapMillis: Long,
    private val maxConsecutiveJumps: Int = 3,
    private val stationarySpeedKph: Double = 1.8,
    private val stationaryDriftFloorMeters: Double = 15.0,
) {
    private var consecutiveJumpCount: Int = 0

    /** Clears the jump history for the start of a new session. */
    public fun reset() {
        consecutiveJumpCount = 0
    }

    /** The decision for [candidate] recorded against [previous], the last kept fix. */
    public fun decide(candidate: DriveSample, previous: DriveSample?): GpsSampleDecision {
        val accuracy = candidate.accuracyMeters
        if (accuracy == null || accuracy > maxAccuracyMeters) {
            consecutiveJumpCount = 0
            return GpsSampleDecision.Drop(GpsSampleRejection.LOW_ACCURACY)
        }

        if (previous == null) {
            consecutiveJumpCount = 0
            return GpsSampleDecision.Keep
        }

        val legMeters = haversineMeters(previous.lat, previous.lon, candidate.lat, candidate.lon)
        if (isStationary(candidate, legMeters, accuracy)) {
            consecutiveJumpCount = 0
            return GpsSampleDecision.Stationary
        }

        val dt = candidate.offsetMillis - previous.offsetMillis
        if (dt > 0L && dt <= maxJumpCheckGapMillis) {
            val impliedKph = legMeters / (dt / 1_000.0) * 3.6
            if (impliedKph > maxPlausibleSpeedKph) {
                if (consecutiveJumpCount >= maxConsecutiveJumps) {
                    consecutiveJumpCount = 0
                    return GpsSampleDecision.Reanchor
                }
                consecutiveJumpCount++
                return GpsSampleDecision.Drop(GpsSampleRejection.IMPLAUSIBLE_JUMP)
            }
        }

        consecutiveJumpCount = 0
        return GpsSampleDecision.Keep
    }

    /**
     * True when the car is standing still and [legMeters] is the receiver wobbling around the anchor.
     *
     * The engine controller's 0 km/h wins outright. Without it, a fix counts as stationary only while
     * the receiver also reports no speed (or one under [stationarySpeedKph]) and stays inside the
     * drift radius, so a genuine move out of the parking spot is never swallowed.
     */
    private fun isStationary(candidate: DriveSample, legMeters: Double, accuracyMeters: Double): Boolean {
        if (candidate.obdSpeedKph == 0.0) return true
        val speedKph = candidate.speedKph
        val slowEnough = speedKph == null || speedKph < stationarySpeedKph
        if (!slowEnough) return false
        val driftRadius = maxOf(stationaryDriftFloorMeters, accuracyMeters)
        return legMeters < driftRadius
    }
}
