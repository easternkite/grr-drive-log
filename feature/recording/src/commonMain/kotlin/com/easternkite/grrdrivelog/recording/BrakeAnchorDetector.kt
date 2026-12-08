package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.SyncAnchor
import com.easternkite.grrdrivelog.core.SyncAnchorKind

/**
 * Recognises the deliberate pre-drive brake mark that a dash-camera video can be cut against.
 *
 * The start beep is the audio cue, but a radio, a phone call or the engine can cover it. The brake
 * lamps cannot: a full brake press and release while the car stands still is in the picture, and the
 * ABS controller reports the same switch through `7D1 22C101`. So while the car has not started
 * moving, this detector waits for one press that lasts long enough to be deliberate, and reports the
 * instant the pedal was released — the frame in which the lamps go out — as a [SyncAnchor].
 *
 * The rules are deliberately narrow, because a wrong anchor is worse than none:
 *
 * - it only runs inside the first [armWindowMillis] of a session, so a braking event mid-drive can
 *   never be taken for a mark;
 * - it only arms while the car is stationary ([stationarySpeedKph]); the first moving reading closes
 *   the window for good;
 * - it needs a press of at least [minPressMillis], which a traffic-light tap or a torn CAN frame
 *   cannot fake;
 * - it records once per session and is pure Kotlin with the clock passed in, so the rule is
 *   host-tested instead of tuned in traffic.
 */
public class BrakeAnchorDetector(
    private val armWindowMillis: Long = DEFAULT_ARM_WINDOW_MILLIS,
    private val stationarySpeedKph: Double = DEFAULT_STATIONARY_SPEED_KPH,
    private val minPressMillis: Long = DEFAULT_MIN_PRESS_MILLIS,
    private val pressThresholdPercent: Double = DEFAULT_PRESS_THRESHOLD_PERCENT,
) {
    private var pressedSinceMillis: Long? = null
    private var resolved: Boolean = false

    /** Forgets the session's state, so the next recording can mark again. */
    public fun reset() {
        pressedSinceMillis = null
        resolved = false
    }

    /**
     * Feeds one brake reading of the round that arrived at [atMillis] and returns the anchor when the
     * mark is complete, or `null` while it is not (or can no longer be).
     *
     * [speedKph] is the car's speed from the same moment — the GPS readout the recorder already keeps,
     * or the ECU speed when the GPS has none. A missing speed does not close the window; a speed above
     * [stationarySpeedKph] does, because the drive has begun.
     */
    public fun observe(
        brakePressed: Boolean?,
        brakePercent: Double?,
        speedKph: Double?,
        atMillis: Long,
        startedAtMillis: Long,
    ): SyncAnchor? {
        if (resolved) return null
        if (atMillis - startedAtMillis > armWindowMillis) {
            resolved = true
            return null
        }
        if (speedKph != null && speedKph > stationarySpeedKph) {
            resolved = true
            return null
        }
        val pressed = brakePressed ?: brakePercent?.let { it >= pressThresholdPercent } ?: return null
        if (pressed) {
            if (pressedSinceMillis == null) pressedSinceMillis = atMillis
            return null
        }
        val since = pressedSinceMillis ?: return null
        pressedSinceMillis = null
        if (atMillis - since < minPressMillis) return null
        resolved = true
        return SyncAnchor(kind = SyncAnchorKind.BRAKE_RELEASE, atMillis = atMillis)
    }

    public companion object {
        /** The mark belongs to the minutes before the drive, not to the drive itself. */
        public const val DEFAULT_ARM_WINDOW_MILLIS: Long = 120_000L

        /** Above this the car is moving; the pre-drive mark is over. */
        public const val DEFAULT_STATIONARY_SPEED_KPH: Double = 5.0

        /** A deliberate press holds the pedal far longer than a tap or a torn frame. */
        public const val DEFAULT_MIN_PRESS_MILLIS: Long = 300L

        /** A pedal reading at or above this counts as pressed when the switch itself is missing. */
        public const val DEFAULT_PRESS_THRESHOLD_PERCENT: Double = 20.0
    }
}
