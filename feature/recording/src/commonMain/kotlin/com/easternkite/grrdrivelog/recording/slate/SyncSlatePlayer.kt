package com.easternkite.grrdrivelog.recording.slate

/**
 * Platform contract for the start slate: one short beep the dash camera's microphone can hear.
 *
 * The beep is the Audio version of a film clapper board. The app plays it as the session starts, the
 * sound lands in the camera's audio track, and the recording stamps the moment it asked for it into
 * `SessionMeta.syncBeepAtMillis`. Subtracting the two gives the video second of the log's `t = 0`, so
 * no one has to measure an offset by hand for every drive.
 *
 * The contract returns no timestamp on purpose: `ToneGenerator` returns nothing at all and an
 * `AudioTrack` only reports a frame count, so the controller stamps the wall clock right after the
 * request instead, and the constant playback latency of a device is corrected later by the offset
 * tool rather than baked into the log.
 */
public interface SyncSlatePlayer {
    /**
     * Requests the beep and returns once it is scheduled.
     *
     * Returns `false` when the platform cannot play it (no audio stream, a refused generator, no
     * output device), and the session then records normally without a stamp: the slate is decoration
     * on a drive, never a condition for recording it. Implementations must not block the caller for
     * the length of the beep.
     */
    public fun emit(): Boolean
}
