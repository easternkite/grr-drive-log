package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.haversineMeters

/** Why a GPS fix was not recorded. */
public enum class GpsSampleRejection {
    LOW_ACCURACY,
    IMPLAUSIBLE_JUMP,
}

/** What the recorder does with one GPS fix. */
public sealed interface GpsSampleDecision {
    /** Record the fix and add the leg from the previous kept fix. */
    public data object Keep : GpsSampleDecision

    /** Record the fix as the new anchor without adding the leg from the old, untrusted anchor. */
    public data object Reanchor : GpsSampleDecision

    /** Leave the fix out of the track. */
    public data class Drop(public val reason: GpsSampleRejection) : GpsSampleDecision
}

/** Filters low-quality fixes and implausible jumps while retaining a path to recover from relocation. */
public class GpsSampleFilter(
    private val maxAccuracyMeters: Double,
    private val maxPlausibleSpeedKph: Double,
    private val maxJumpCheckGapMillis: Long,
    private val maxConsecutiveJumps: Int = 3,
) {
    private var consecutiveJumpCount: Int = 0

    /** Clears the jump history for the start of a new session. */
    public fun reset() {
        consecutiveJumpCount = 0
    }

    /** The decision for [candidate] recorded against [previous], the last kept fix. */
    public fun decide(candidate: DriveSample, previous: DriveSample?): GpsSampleDecision {
        val accuracy = candidate.accuracyMeters
        if (accuracy != null && accuracy > maxAccuracyMeters) {
            consecutiveJumpCount = 0
            return GpsSampleDecision.Drop(GpsSampleRejection.LOW_ACCURACY)
        }

        if (previous != null) {
            val dt = candidate.offsetMillis - previous.offsetMillis
            if (dt > 0L && dt <= maxJumpCheckGapMillis) {
                val impliedKph = haversineMeters(previous.lat, previous.lon, candidate.lat, candidate.lon) /
                    (dt / 1_000.0) * 3.6
                if (impliedKph > maxPlausibleSpeedKph) {
                    if (consecutiveJumpCount >= maxConsecutiveJumps) {
                        consecutiveJumpCount = 0
                        return GpsSampleDecision.Reanchor
                    }
                    consecutiveJumpCount++
                    return GpsSampleDecision.Drop(GpsSampleRejection.IMPLAUSIBLE_JUMP)
                }
            }
        }

        consecutiveJumpCount = 0
        return GpsSampleDecision.Keep
    }
}
