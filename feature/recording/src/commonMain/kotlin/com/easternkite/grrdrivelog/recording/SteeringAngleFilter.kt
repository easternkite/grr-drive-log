package com.easternkite.grrdrivelog.recording

import kotlin.math.abs
import kotlin.math.round

/**
 * Cleans the two steering-angle read faults seen in the 2026-12-06 drive log
 * (`grr-drive-20261206T063354-c4a5`) before a reading reaches a sample.
 *
 * The MDPS answer is a single int16 of `0.1°` counts reassembled from two CAN frames. When the two
 * bytes of that pair come from different frames the sign extension flips, and the decoded angle moves
 * by a whole `256`-count step (`±25.6°`) while the wheel is barely moving: 181 of the 562 samples at
 * 60 km/h and above sat in that band although the car's heading changed by a median of `0.1°` over
 * the same second, and one tier can hold for tens of seconds. Separately, the adapter occasionally
 * returns a frame that decodes to a physically impossible angle (`+0.3°` → `-487.4°` → `-1.4°` at
 * 78.6 km/h).
 *
 * [accept] keeps the last trusted angle and:
 *
 * - **folds a tier step**: at or above [tierMinSpeedKph], a candidate that is one (or, at
 *   [fastSpeedKph] and above, two) `±25.6°` steps away from the trusted angle and lands within
 *   [tierToleranceDeg] of it once that step is removed is a torn byte pair, and the folded angle is
 *   recorded;
 * - **holds through an impossible jump**: a change faster than the speed allows
 *   ([fastMaxRateDegPerSec] at or above [fastSpeedKph], [slowMaxRateDegPerSec] below it) repeats the
 *   last trusted angle, and only a run of [maxConsecutiveRejects] of them re-anchors on the new value,
 *   so a genuinely large movement is followed within a few seconds.
 *
 * Below [tierMinSpeedKph] a real parking turn swings the wheel by hundreds of degrees between samples
 * (up to `414 °/s` in the same log), so the fold stays off and only the slow-speed rate limit applies:
 * a `25.6°` step there is the real wheel movement it usually is. One tier above 20 km/h is not folded
 * at city speeds either, because a genuine sharp turn can move the wheel that far in a second; two
 * tiers are only folded at highway speeds, where they fit the torn-pair signature and no real step of
 * that size exists. Pairs of readings more than [gapResetMillis] apart accept the candidate outright:
 * whatever the wheel did while the adapter was quiet is unknown, not a glitch.
 *
 * Replayed over that log, the filter folds 340 of 1255 readings (2 held), leaves every sample at
 * 60 km/h and above within `±2.1°`, and changes no reading below 20 km/h.
 */
public class SteeringAngleFilter(
    private val tierStepDeg: Double = TIER_STEP_DEG,
    private val tierToleranceDeg: Double = TIER_TOLERANCE_DEG,
    private val tierMinSpeedKph: Double = TIER_MIN_SPEED_KPH,
    private val fastSpeedKph: Double = FAST_SPEED_KPH,
    private val maxSlowTierSteps: Int = MAX_SLOW_TIER_STEPS,
    private val maxFastTierSteps: Int = MAX_FAST_TIER_STEPS,
    private val fastMaxRateDegPerSec: Double = FAST_MAX_RATE_DEG_PER_SEC,
    private val slowMaxRateDegPerSec: Double = SLOW_MAX_RATE_DEG_PER_SEC,
    private val maxConsecutiveRejects: Int = MAX_CONSECUTIVE_REJECTS,
    private val gapResetMillis: Long = GAP_RESET_MILLIS,
) {
    private var lastAcceptedDeg: Double? = null
    private var lastReadingAtMillis: Long? = null
    private var consecutiveRejects: Int = 0

    /** Clears the trusted angle for the start of a new session. */
    public fun reset() {
        lastAcceptedDeg = null
        lastReadingAtMillis = null
        consecutiveRejects = 0
    }

    /**
     * The angle to record for a reading of [rawDeg] taken at [atMillis] while the car did [speedKph],
     * which may be missing when neither the receiver nor the engine controller reported one.
     *
     * Returns `null` for a missing reading without touching the trusted angle; otherwise the raw value,
     * a tier-folded value, or the last trusted angle while an implausible jump is held.
     */
    public fun accept(rawDeg: Double?, speedKph: Double?, atMillis: Long): Double? {
        if (rawDeg == null) return null
        val base = lastAcceptedDeg
        if (base == null) return settle(rawDeg, atMillis)

        val gap = lastReadingAtMillis?.let { atMillis - it }
        if (gap != null && (gap <= 0L || gap > gapResetMillis)) return settle(rawDeg, atMillis)

        if (speedKph != null && speedKph >= tierMinSpeedKph) {
            foldedTier(rawDeg, base, speedKph)?.let { folded -> return settle(folded, atMillis) }
        }

        val delta = rawDeg - base
        val maxDelta = maxRateDegPerSec(speedKph) * ((gap ?: 1_000L) / 1_000.0)
        if (abs(delta) <= maxDelta) return settle(rawDeg, atMillis)

        if (consecutiveRejects >= maxConsecutiveRejects) return settle(rawDeg, atMillis)
        consecutiveRejects += 1
        // The hold keeps the trusted angle but not its clock: the next gap is measured from this
        // reading, so a rejected run cannot slowly become plausible just by lasting.
        lastReadingAtMillis = atMillis
        return base
    }

    /**
     * The candidate with a whole number of `±25.6°` tiers removed, when that lands it back on [base];
     * `null` when the candidate is not a torn pair (a step size the speed does not allow, or a fold
     * that misses the trusted angle).
     */
    private fun foldedTier(candidate: Double, base: Double, speedKph: Double): Double? {
        val steps = round((candidate - base) / tierStepDeg)
        val limit = if (speedKph >= fastSpeedKph) maxFastTierSteps else maxSlowTierSteps
        if (steps == 0.0 || abs(steps) > limit) return null
        val folded = candidate - steps * tierStepDeg
        return folded.takeIf { abs(it - base) <= tierToleranceDeg }
    }

    private fun maxRateDegPerSec(speedKph: Double?): Double =
        if (speedKph != null && speedKph >= fastSpeedKph) fastMaxRateDegPerSec else slowMaxRateDegPerSec

    private fun settle(value: Double, atMillis: Long): Double {
        lastAcceptedDeg = value
        lastReadingAtMillis = atMillis
        consecutiveRejects = 0
        return value
    }

    public companion object {
        /** One `256`-count byte of the int16 answer, in degrees. */
        public const val TIER_STEP_DEG: Double = 25.6

        /** How far from the trusted angle a folded candidate may land and still count as a torn pair. */
        public const val TIER_TOLERANCE_DEG: Double = 3.0

        /** Below this speed a `25.6°` step is a real wheel movement, not torn bytes. */
        public const val TIER_MIN_SPEED_KPH: Double = 20.0

        /** One torn byte pair is folded at any speed; two in a row only where no real step is that big. */
        public const val MAX_SLOW_TIER_STEPS: Int = 1
        public const val MAX_FAST_TIER_STEPS: Int = 2

        /** Fastest wheel movement seen between two samples on a real drive log, in degrees/second. */
        public const val SLOW_MAX_RATE_DEG_PER_SEC: Double = 600.0

        /** At and above [FAST_SPEED_KPH] nobody turns the wheel this fast between two samples. */
        public const val FAST_SPEED_KPH: Double = 40.0
        public const val FAST_MAX_RATE_DEG_PER_SEC: Double = 60.0

        /** Rejected jumps in a row after which the new value is trusted as a real movement. */
        public const val MAX_CONSECUTIVE_REJECTS: Int = 3

        /** Two readings further apart than this are not compared: the adapter was quiet. */
        public const val GAP_RESET_MILLIS: Long = 5_000L
    }
}
