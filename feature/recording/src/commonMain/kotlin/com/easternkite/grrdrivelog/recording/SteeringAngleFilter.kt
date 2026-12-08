package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.GForceEstimator
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.tan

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
 *
 * A fold keeps the trusted angle, so it is only as good as that angle. One adopted below
 * [tierMinSpeedKph] can be a torn pair itself, and then every honest reading a tier away from it
 * folds back onto it: the wheel reads `±25.6°` while the car runs straight, a fold counts as settled
 * so the reject counter never runs, and at 20–60 km/h nothing else re-anchors the angle — in the same
 * log that state lasted about 40 s (329 s: `-1.1°` recorded as `-26.7°`). The steering channel alone
 * cannot tell a stale angle from a torn pair (a torn pair can hold for tens of seconds just as well),
 * so [accept] also takes the receiver's course and **releases** a fold when the course over the last
 * few fixes fits the raw reading far better than the folded one. A session without a course keeps
 * exactly the rules above.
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

    /** The last few fixes, each with the angle that was published for it and the raw reading. */
    private val courseWindow: MutableList<Fix> = mutableListOf()

    private class Fix(
        val atMillis: Long,
        val courseDeg: Double?,
        val publishedDeg: Double,
        val rawDeg: Double,
        val speedKph: Double?,
    )

    /** Clears the trusted angle for the start of a new session. */
    public fun reset() {
        lastAcceptedDeg = null
        lastReadingAtMillis = null
        consecutiveRejects = 0
        courseWindow.clear()
    }

    /**
     * The angle to record for a reading of [rawDeg] taken at [atMillis] while the car did [speedKph]
     * and, when the receiver reported one, was heading [courseDeg].
     *
     * Returns `null` for a missing reading without touching the trusted angle; otherwise the raw value,
     * a tier-folded value, or the last trusted angle while an implausible jump is held.
     */
    public fun accept(rawDeg: Double?, speedKph: Double?, atMillis: Long, courseDeg: Double? = null): Double? {
        if (rawDeg == null) return null
        val base = lastAcceptedDeg
        if (base == null) return settle(rawDeg, atMillis, courseDeg, rawDeg, speedKph)

        val gap = lastReadingAtMillis?.let { atMillis - it }
        if (gap != null && (gap <= 0L || gap > gapResetMillis)) {
            courseWindow.clear()
            return settle(rawDeg, atMillis, courseDeg, rawDeg, speedKph)
        }

        if (speedKph != null && speedKph >= tierMinSpeedKph) {
            val folded = foldedTier(rawDeg, base, speedKph)
            if (folded != null) {
                // A fold keeps the trusted angle: only the course can say that angle is the stale one.
                return if (courseRejectsFold(folded, rawDeg, speedKph, atMillis, courseDeg)) {
                    settle(rawDeg, atMillis, courseDeg, rawDeg, speedKph)
                } else {
                    settle(folded, atMillis, courseDeg, rawDeg, speedKph)
                }
            }
        }

        val delta = rawDeg - base
        val maxDelta = maxRateDegPerSec(speedKph) * ((gap ?: 1_000L) / 1_000.0)
        if (abs(delta) <= maxDelta) return settle(rawDeg, atMillis, courseDeg, rawDeg, speedKph)

        if (consecutiveRejects >= maxConsecutiveRejects) return settle(rawDeg, atMillis, courseDeg, rawDeg, speedKph)
        consecutiveRejects += 1
        // The hold keeps the trusted angle but not its clock: the next gap is measured from this
        // reading, so a rejected run cannot slowly become plausible just by lasting.
        lastReadingAtMillis = atMillis
        rememberFix(atMillis, courseDeg, base, rawDeg, speedKph)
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

    /**
     * True when the recorded course fits the raw reading far better than the folded one, i.e. the
     * trusted angle this fold protects is the stale value and the reading is honest.
     *
     * Both hypotheses are scored by how far the car would have turned under them over the last few
     * fixes, against the course the receiver recorded over the same fixes. The check abstains (and the
     * fold stands) when the session carries no course or the window is too short to tell.
     */
    private fun courseRejectsFold(
        folded: Double,
        rawDeg: Double,
        speedKph: Double,
        atMillis: Long,
        courseDeg: Double?,
    ): Boolean {
        val nodes = evidenceWindow(Fix(atMillis, courseDeg, folded, rawDeg, speedKph)) ?: return false
        val candidate = nodes.lastIndex
        val published = courseErrors(nodes) { index -> if (index == candidate) folded else nodes[index].publishedDeg }
            ?: return false
        val raw = courseErrors(nodes) { index -> if (index == candidate) rawDeg else nodes[index].rawDeg }
            ?: return false
        // The window total keeps a single noisy course step from deciding on its own, but a window of
        // honest readings must not admit a new torn one either: the candidate's own segment has to
        // support its release, so a reading a different tier away cannot ride on earlier evidence.
        return published.sum() >= COURSE_MIN_MISMATCH_DEG &&
            raw.sum() <= published.sum() * COURSE_IMPROVEMENT_RATIO &&
            raw[candidate] <= published[candidate] * COURSE_IMPROVEMENT_RATIO
    }

    /**
     * The recent fixes the course is read over, oldest first and ending with [candidate]; `null` when
     * they do not reach [COURSE_MIN_SPAN_MILLIS].
     *
     * The history is kept by elapsed coverage, not by a count: three fixes 500 ms apart span only
     * 1500 ms, which would abstain for a whole drive at the recorder's 500 ms sampling floor, while a
     * longer history would let old readings outvote the candidate. So a fix older than the newest
     * COURSE_WINDOW_SAMPLES is kept only while the rest still covers the minimum span.
     */
    private fun evidenceWindow(candidate: Fix): List<Fix>? {
        if (courseWindow.size < COURSE_WINDOW_SAMPLES) return null
        val fixes = courseWindow + candidate
        val latest = fixes.last().atMillis
        var start = 0
        while (fixes.size - start - 1 > COURSE_WINDOW_SAMPLES &&
            latest - fixes[start + 1].atMillis >= COURSE_MIN_SPAN_MILLIS
        ) {
            start += 1
        }
        val nodes = fixes.subList(start, fixes.size)
        if (nodes.last().atMillis - nodes.first().atMillis < COURSE_MIN_SPAN_MILLIS) return null
        return nodes
    }

    /**
     * Heading error, in degrees, of one hypothesis against the course over [nodes], one entry per
     * interval and index `0` unused.
     *
     * Each interval is scored with the reading in effect over it, which is the later of its two fixes:
     * the move from one fix to the next is what that reading produced, so the candidate's own segment
     * is scored with the value being released instead of the reading before it.
     */
    private fun courseErrors(nodes: List<Fix>, heldAt: (Int) -> Double?): List<Double>? {
        val errors = MutableList(nodes.size) { 0.0 }
        for (index in 1..nodes.lastIndex) {
            val before = nodes[index - 1]
            val after = nodes[index]
            val held = heldAt(index) ?: return null
            val fromCourse = before.courseDeg ?: return null
            val toCourse = after.courseDeg ?: return null
            val speed = before.speedKph ?: return null
            val elapsed = after.atMillis - before.atMillis
            if (elapsed <= 0L) return null
            errors[index] = abs(shortestTurnDeg(fromCourse, toCourse) - headingChangeDeg(held, speed, elapsed))
        }
        return errors
    }

    private fun rememberFix(atMillis: Long, courseDeg: Double?, publishedDeg: Double, rawDeg: Double, speedKph: Double?) {
        if (courseDeg == null) return
        courseWindow.add(Fix(atMillis, courseDeg, publishedDeg, rawDeg, speedKph))
        // Hold the newest fixes until they cover the minimum span, so a 500 ms cadence reaches the
        // 2000 ms the guard needs; the cap keeps a burst of denser fixes than the recorder produces bounded.
        val latest = courseWindow.last().atMillis
        while (courseWindow.size > 2 && latest - courseWindow[1].atMillis >= COURSE_MIN_SPAN_MILLIS) {
            courseWindow.removeAt(0)
        }
        while (courseWindow.size > COURSE_MAX_SAMPLES) courseWindow.removeAt(0)
    }

    private fun settle(
        value: Double,
        atMillis: Long,
        courseDeg: Double?,
        rawDeg: Double,
        speedKph: Double?,
    ): Double {
        lastAcceptedDeg = value
        lastReadingAtMillis = atMillis
        consecutiveRejects = 0
        rememberFix(atMillis, courseDeg, value, rawDeg, speedKph)
        return value
    }

    /** Shortest signed turn from one course to another, in degrees within (-180, 180]. */
    private fun shortestTurnDeg(fromDeg: Double, toDeg: Double): Double {
        val delta = (toDeg - fromDeg + 540.0) % 360.0 - 180.0
        return if (delta == -180.0) 180.0 else delta
    }

    /** How far the car turns, in degrees, while the wheel holds [steeringDeg] for [elapsedMillis]. */
    private fun headingChangeDeg(steeringDeg: Double, speedKph: Double, elapsedMillis: Long): Double {
        val speed = (if (speedKph < 0.0) 0.0 else speedKph) / 3.6
        val roadWheel = steeringDeg / GForceEstimator.DEFAULT_STEERING_RATIO * DEG_TO_RAD
        return speed * tan(roadWheel) / GForceEstimator.DEFAULT_WHEELBASE_METERS *
            (elapsedMillis / 1_000.0) * RAD_TO_DEG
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

        /** Fixes the course guard compares each fold against. */
        public const val COURSE_WINDOW_SAMPLES: Int = 3

        /** Most fixes the guard retains, so even a burst denser than the recorder's floor stays bounded. */
        public const val COURSE_MAX_SAMPLES: Int = 16

        /** The window must cover at least this much time before the course can reject a fold. */
        public const val COURSE_MIN_SPAN_MILLIS: Long = 2_000L

        /** How far the folded hypothesis may miss the recorded heading before the course is heard. */
        public const val COURSE_MIN_MISMATCH_DEG: Double = 8.0

        /** The raw reading must explain the recorded heading at least this much better than the fold. */
        public const val COURSE_IMPROVEMENT_RATIO: Double = 0.7

        private const val DEG_TO_RAD: Double = 0.017453292519943295
        private const val RAD_TO_DEG: Double = 57.29577951308232
    }
}
