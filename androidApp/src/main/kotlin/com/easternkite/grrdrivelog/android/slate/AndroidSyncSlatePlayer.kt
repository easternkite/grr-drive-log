package com.easternkite.grrdrivelog.android.slate

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.os.Build
import android.util.Log
import com.easternkite.grrdrivelog.recording.slate.SyncSlateBeep
import com.easternkite.grrdrivelog.recording.slate.SyncSlatePlayer

/**
 * Android start slate.
 *
 * Two engines produce the same 120 ms tone, and [engine] chooses between them:
 *
 * - [Engine.TONE] (default) asks `ToneGenerator` for the platform's own short beep through the music
 *   stream. It costs fifteen lines, no thread and no asset, and its click-like attack is easy to spot
 *   in a recording. What it cannot do is shape the waveform: the fade, the exact 1 kHz pitch and the
 *   −6 dBFS peak of [SyncSlateBeep] are suggestions to the platform, not guarantees, and how much of
 *   the HAL's queue sits between the call and the speaker (estimated 10–40 ms) is unmeasured.
 * - [Engine.PCM] writes [SyncSlateBeep]'s samples into a low-latency `AudioTrack`, the same audio path
 *   `AndroidExhaustSynth` uses. The waveform is exact, so the onset is the one the spec describes.
 *
 * Switch to [Engine.PCM] when a measurement says the start is off by more than one frame: on 60 fps
 * footage one frame is 16.7 ms, so the target is a standard deviation of ≤ 1 frame over ten takes of
 * the tone beside a visible timecode. Until that is measured, the cheaper engine is the default.
 *
 * Both engines play through `STREAM_MUSIC`, so a phone paired to the car sends the beep to the car's
 * speakers, which the dash camera hears better than the phone's own.
 */
public class AndroidSyncSlatePlayer(
    private val engine: Engine = Engine.TONE,
) : SyncSlatePlayer {
    /** `ToneGenerator` is created once and kept: its constructor pays for the mixer, not the beep. */
    private val tone: ToneGenerator? = if (engine == Engine.TONE) {
        runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, TONE_VOLUME_PERCENT) }
            .onFailure { error -> Log.w(TAG, "ToneGenerator is unavailable; the start slate is silent", error) }
            .getOrNull()
    } else {
        null
    }

    /**
     * One streaming track kept for the process lifetime, so the beep does not pay for a new mixer on
     * every drive. It is empty between sessions; writing the next clip resumes it.
     */
    private var track: AudioTrack? = null

    override fun emit(): Boolean = when (engine) {
        Engine.TONE -> emitTone()
        Engine.PCM -> emitPcm()
    }

    /** Releases the platform audio resources; call only when the process is going away. */
    public fun release() {
        runCatching { track?.pause() }
        runCatching { track?.flush() }
        runCatching { track?.release() }
        track = null
        runCatching { tone?.release() }
    }

    private fun emitTone(): Boolean {
        val generator = tone ?: return false
        return runCatching {
            generator.startTone(ToneGenerator.TONE_PROP_BEEP, SyncSlateBeep.DURATION_MILLIS)
        }.getOrDefault(false)
    }

    private fun emitPcm(): Boolean = runCatching {
        val samples = SyncSlateBeep.pcm()
        val audioTrack = track ?: buildTrack(samples.size * Float.SIZE_BYTES).also { track = it }
        val written = audioTrack.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
        if (written < samples.size) return false
        // `play()` is a no-op on a track that is already playing, which is the normal second session.
        audioTrack.play()
        true
    }.onFailure { error -> Log.w(TAG, "Could not write the start slate into AudioTrack", error) }
        .getOrDefault(false)

    private fun buildTrack(clipBytes: Int): AudioTrack {
        val minimumBytes = AudioTrack.getMinBufferSize(
            SyncSlateBeep.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT,
        )
        // The whole clip must fit in the buffer, or the blocking write would wait for a reader that
        // only exists after it returns.
        val bufferBytes = maxOf(minimumBytes, clipBytes * 2)
        val builder = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(SyncSlateBeep.SAMPLE_RATE_HZ)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufferBytes)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        return builder.build()
    }

    /** Which engine produces the beep. */
    public enum class Engine {
        /** The platform's own short beep; the spec's first choice. */
        TONE,

        /** [SyncSlateBeep]'s exact samples through a low-latency `AudioTrack`. */
        PCM,
    }

    private companion object {
        const val TAG = "GrrSyncSlate"

        /**
         * `ToneGenerator` volume is a percentage of the stream volume; 70 leaves headroom so a phone
         * already near full media volume does not clip the beep the camera is trying to read.
         */
        const val TONE_VOLUME_PERCENT = 70
    }
}
