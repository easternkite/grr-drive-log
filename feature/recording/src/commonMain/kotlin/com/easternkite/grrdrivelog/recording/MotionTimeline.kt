package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.GForceEstimator
import com.easternkite.grrdrivelog.core.MotionSample
import com.easternkite.grrdrivelog.core.DriveSampleSanitizer

/**
 * The high-rate telemetry timeline of one recording session: one [MotionSample] per adapter reading.
 *
 * The location samples are written where the GPS receiver produces them (1–2 Hz), which is all a route
 * needs but far too coarse for the HUD: interpolating the steering angle, the brake and the speed
 * across a whole GPS interval is what makes a hard stop or a corner arrive half a beat late. The
 * adapter answers its fast round several times per second, so this timeline records those answers as
 * they come, and the overlay and the frame renderer read the HUD channels from here instead of
 * guessing between fixes.
 *
 * The entries keep their own cadence rather than a fixed grid: one entry per reading, timestamped at
 * the reading's own clock, so the timeline never claims a measurement that did not happen. Two rules
 * keep that honest:
 *
 * - **no duplicates** — a reading older than the last one recorded is dropped, so a poll round that
 *   repeats yesterday's value cannot stretch the timeline;
 * - **a stationary dropout is a hold, not a gap** — when the car stands still and the adapter goes
 *   quiet, [hold] appends the last measured idle RPM with a zero speed and pedal and marks it
 *   `obdHold`, so a reader can keep the frame still instead of ramping the parked car's accelerator
 *   and RPM back to life on the way to the next moving value.
 *
 * Pure Kotlin with the clock passed in, so the dedupe, the idle-RPM hold and the g derivation are
 * host-tested rather than checked in a car.
 */
public class MotionTimeline(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private var lastSpeed: Double? = null
    private val entries = ArrayList<MotionSample>()
    private val gForces = GForceEstimator()
    private var lastReadingAtMillis: Long? = null
    private var lastEntryOffsetMillis: Long? = null

    /** The newest RPM the adapter reported while the car stood still: the idle value a hold repeats. */
    private var lastStationaryRpm: Double? = null

    /** Forgets the session's timeline, its g baseline and its idle reading. */
    public fun reset() {
        entries.clear()
        lastSpeed = null
        gForces.reset()
        lastReadingAtMillis = null
        lastEntryOffsetMillis = null
        lastStationaryRpm = null
    }

    /** The entries recorded so far, oldest first. */
    public fun snapshot(): List<MotionSample> = entries.toList()

    public val size: Int get() = entries.size

    /** Offset of the newest entry, or `null` while the timeline is empty. */
    public fun lastEntryOffset(): Long? = lastEntryOffsetMillis

    /** The speed the newest entry reports, or `null` while the timeline is empty. */
    public fun lastSpeedKph(): Double? = lastSpeed

    /** The idle RPM a hold would repeat, or `null` when no stationary reading carried one. */
    public fun idleRpm(): Double? = lastStationaryRpm

    /**
     * Appends the entry for a fresh [reading] taken while the session started at [startedAtMillis].
     *
     * Returns `false` when the reading was already recorded (the poll loop asked twice for the same
     * answer), when it is older than the newest entry, or when the timeline reached [maxEntries].
     */
    public fun record(reading: TimedObdTelemetry, startedAtMillis: Long): Boolean {
        val at = reading.atMillis
        val last = lastReadingAtMillis
        if (last != null && at <= last) return false
        val offset = (at - startedAtMillis).coerceAtLeast(0L)
        if (!fits(offset)) return false

        val telemetry = reading.telemetry
        val speed = telemetry.speedKph
        // The g estimate is derived per reading, exactly as the recorder derives it per fix, so the
        // high-rate timeline reads a real speed change instead of an interpolation between fixes.
        val load = gForces.sample(speedKph = speed, steeringAngleDeg = telemetry.steeringAngleDeg, atMillis = at)
        val entry = MotionSample(
            offsetMillis = offset,
            rpm = telemetry.rpm,
            obdSpeedKph = speed,
            steeringAngleDeg = telemetry.steeringAngleDeg,
            accelPedalPercent = telemetry.accelPedalPercent,
            brakePercent = telemetry.brakePercent
                ?: telemetry.brakePressed?.let { pressed -> if (pressed) 100.0 else 0.0 },
            lateralG = load.lateralG,
            longitudinalG = load.longitudinalG,
        )
        if (speed != null && speed <= STATIONARY_SPEED_KPH) {
            telemetry.rpm?.let { lastStationaryRpm = it }
        }
        append(DriveSampleSanitizer.sanitize(entry))
        lastReadingAtMillis = at
        return true
    }

    /**
     * Appends a hold entry at [offsetMillis]: the car stands still and the adapter has gone quiet.
     *
     * The speed, the accelerator and both g axes are zero because the car is stopped — that is
     * something the GPS position already proves — while the RPM repeats the last stationary reading
     * rather than a made-up constant. `obdHold` marks the entry so no reader mistakes the recorded
     * zeros for a measurement of a moving car.
     */
    public fun hold(offsetMillis: Long): Boolean {
        if (!fits(offsetMillis)) return false
        append(
            DriveSampleSanitizer.sanitize(
                MotionSample(
                    offsetMillis = offsetMillis,
                    rpm = lastStationaryRpm,
                    obdSpeedKph = 0.0,
                    accelPedalPercent = 0.0,
                    lateralG = 0.0,
                    longitudinalG = 0.0,
                    obdHold = true,
                ),
            ),
        )
        return true
    }

    /** Drop only the prefix acknowledged by durable storage. Preserve the filter state. */
    internal fun acknowledge(count: Int) {
        entries.subList(0, count).clear()
    }

    private fun fits(offsetMillis: Long): Boolean {
        if (entries.size >= maxEntries) return false
        val previous = lastEntryOffsetMillis
        return previous == null || offsetMillis >= previous
    }

    private fun append(entry: MotionSample) {
        entries += entry
        lastSpeed = entry.obdSpeedKph
        lastEntryOffsetMillis = entry.offsetMillis
    }

    public companion object {
        /**
         * Ten hours at 10 Hz leaves room for a long tour before the timeline stops growing; the
         * recorder keeps its location samples regardless, so hitting this loses freshness, not a drive.
         */
        public const val DEFAULT_MAX_ENTRIES: Int = 360_000

        /** At or below this speed the car counts as standing still, matching the stationary rule. */
        public const val STATIONARY_SPEED_KPH: Double = 1.8
    }
}
