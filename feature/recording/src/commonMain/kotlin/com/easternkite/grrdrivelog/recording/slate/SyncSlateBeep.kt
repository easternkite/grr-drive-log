package com.easternkite.grrdrivelog.recording.slate

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The one sound the start slate plays.
 *
 * A sine at [FREQUENCY_HZ] for [DURATION_MILLIS], peaked at [PEAK_AMPLITUDE] (−6 dBFS), with a
 * raised-cosine fade of [FADE_MILLIS] at each end. The detections the slate has to survive are an
 * energy onset in a dash-camera recording, so the tone only needs to be unmistakable: a pure 1 kHz
 * tone sits in the flat part of a phone-camera microphone and well above the engine's fundamental
 * (roughly 25–200 Hz) and its exhaust harmonics, and the 120 ms length is seven frames at 60 fps,
 * long enough for a microphone's automatic gain control to react and short enough not to startle the
 * driver. The fade is what removes the speaker click: a step on and off is a broadband impulse whose
 * onset is much harder to place than the tone's own.
 *
 * The envelope is computed here, in plain Kotlin, so the waveform is testable on the host and the
 * Android writer in `:androidApp` only moves the samples into an `AudioTrack`.
 */
public object SyncSlateBeep {
    /** Pitch of the tone. */
    public const val FREQUENCY_HZ: Double = 1_000.0

    /** Length of the tone, in milliseconds. */
    public const val DURATION_MILLIS: Int = 120

    /** Length of the fade at each end, in milliseconds. */
    public const val FADE_MILLIS: Int = 10

    /** Sample rate the PCM writer asks the platform for. */
    public const val SAMPLE_RATE_HZ: Int = 48_000

    /** Peak amplitude: half scale, which leaves headroom for the stream volume the platform applies. */
    public const val PEAK_AMPLITUDE: Float = 0.5f

    /** Frames the clip occupies at [sampleRateHz]; 5,760 at the default 48 kHz. */
    public fun frameCount(sampleRateHz: Int = SAMPLE_RATE_HZ): Int {
        require(sampleRateHz > 0) { "sample rate must be positive: $sampleRateHz" }
        return (sampleRateHz.toLong() * DURATION_MILLIS / 1_000L).toInt()
    }

    /**
     * The whole clip as mono float samples in `[-PEAK_AMPLITUDE, PEAK_AMPLITUDE]`.
     *
     * The first and last frames are silent: the raised-cosine fade starts at zero gain, so a player
     * that begins or ends on a frame boundary still produces no click.
     */
    public fun pcm(sampleRateHz: Int = SAMPLE_RATE_HZ): FloatArray {
        val frames = frameCount(sampleRateHz)
        val fadeFrames = (sampleRateHz.toLong() * FADE_MILLIS / 1_000L).toInt()
        val step = 2.0 * PI * FREQUENCY_HZ / sampleRateHz
        return FloatArray(frames) { index ->
            (PEAK_AMPLITUDE * envelope(index, frames, fadeFrames) * sin(step * index)).toFloat()
        }
    }

    /** Raised-cosine gain: 0 at the silent end of a fade, 1 once the fade is over. */
    private fun envelope(index: Int, frames: Int, fadeFrames: Int): Double {
        if (fadeFrames <= 0) return 1.0
        val fromStart = (index + 1).toDouble() / fadeFrames
        val fromEnd = (frames - index).toDouble() / fadeFrames
        val gain = minOf(1.0, fromStart, fromEnd)
        return 0.5 * (1.0 - cos(PI * gain))
    }
}
