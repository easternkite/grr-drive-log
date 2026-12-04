package com.easternkite.grrdrivelog.recording.exhaust

import kotlinx.coroutines.flow.StateFlow

/** Platform contract for real-time RPM-synced virtual exhaust playback. */
public interface ExhaustSynth {
    /** True while sound is being produced (including the test sweep). */
    public val playing: StateFlow<Boolean>

    /** Feeds the newest OBD reading. A null rpm keeps the last target; null throttle uses the idle gain. */
    public fun updateTarget(rpm: Double?, throttlePct: Double?)

    /** Loads [preset] and starts playback at [volume] (0..1). Idempotent while already playing that preset. */
    public suspend fun start(preset: ExhaustPreset, volume: Float)

    /** Fades out and stops. Safe when already stopped. */
    public fun stop()

    /** Plays the 4 s 1,500 → 5,500 rpm demo sweep and stops itself; ignores updateTarget while it runs. */
    public fun playTestSweep(preset: ExhaustPreset, volume: Float)

    /** Stops and releases the platform audio resources for good. */
    public fun release()
}
