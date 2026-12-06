package com.easternkite.grrdrivelog.android.exhaust

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import android.util.Log
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustBandMixer
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustGain
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustPreset
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustSynth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Android [ExhaustSynth] powered by a streaming mono `ENCODING_PCM_FLOAT` [AudioTrack] fed from a
 * dedicated `grr-exhaust` audio thread.
 *
 * Each rendered block of 512 frames:
 * 1. Smooths the latest OBD-II target RPM with an asymmetric exponential time constant — 6 ms while
 *    the target climbs, 50 ms while it falls — starting from [ExhaustBandMixer.IDLE_RPM], or drives
 *    a 4.0 s `1,500 → 5,500` RPM ramp during test sweep mode. [updateTarget] leads a rising target by
 *    10 % of the step (at most 400 rpm) so the note moves on the same block the pedal reading
 *    arrives instead of a poll behind it.
 * 2. Resolves the adjacent loop bands, crossfade weight and clamped pitch ratios via
 *    [ExhaustBandMixer.mix].
 * 3. Advances each active band's `Double` read cursor by its pitch ratio and linearly interpolates
 *    samples, wrapping modulo the band length (loops are already cycle-aligned and crossfaded).
 * 4. Crossfades `(1 - mix) * lower + mix * upper`, scales by
 *    `volume * ExhaustGain.forThrottle(throttle) * MASTER_GAIN` and a 120 ms linear start/stop
 *    fade envelope (150 ms fade-out at the end of a test sweep), and soft-clips via
 *    `x / (1 + |x|)` so summed bands never hard-clip.
 */
public class AndroidExhaustSynth(
    context: Context,
    private val scope: CoroutineScope,
) : ExhaustSynth {
    private val bank = ExhaustAssetBank(context)
    private val stateLock = Any()
    private val mutablePlaying = MutableStateFlow(false)
    override val playing: StateFlow<Boolean> = mutablePlaying.asStateFlow()

    @Volatile
    private var targetRpm: Double = ExhaustBandMixer.IDLE_RPM

    @Volatile
    private var latestThrottle: Double? = null

    /** Target of the previous [updateTarget], so a rising step can be led instead of followed. */
    private var previousTargetRpm: Double = ExhaustBandMixer.IDLE_RPM

    private var activeRun: PlaybackRun? = null
    private var fadingRun: PlaybackRun? = null
    private var activePreset: ExhaustPreset? = null
    private var sweepJob: Job? = null

    override fun updateTarget(rpm: Double?, throttlePct: Double?) {
        val current = synchronized(stateLock) { activeRun }
        if (current?.isSweep == true) return
        if (rpm != null && rpm.isFinite()) {
            val next = rpm.coerceAtLeast(0.0)
            val step = next - previousTargetRpm
            // Lead compensation: a rising pedal moves the target ahead of the reading the adapter
            // delivered, so the synth starts climbing while the engine is still pulling. A fall is
            // passed through untouched and the render loop's slower release smooths it.
            val lead = if (step > LEAD_DEADBAND_RPM) {
                (step * LEAD_FRACTION).coerceAtMost(LEAD_MAX_RPM)
            } else {
                0.0
            }
            targetRpm = next + lead
            previousTargetRpm = next
        }
        latestThrottle = throttlePct
    }

    override suspend fun start(preset: ExhaustPreset, volume: Float) {
        val clampedVolume = volume.coerceIn(0f, 1f)
        synchronized(stateLock) {
            val current = activeRun
            if (current != null && !current.isSweep && activePreset == preset && mutablePlaying.value) {
                current.volume = clampedVolume
                return
            }
        }

        val loaded = withContext(Dispatchers.IO) { bank.load(preset) }
        if (loaded == null) {
            synchronized(stateLock) {
                if (activeRun == null) mutablePlaying.value = false
            }
            return
        }

        startRun(loaded = loaded, volume = clampedVolume, isSweep = false)
    }

    override fun stop() {
        val runToFade: PlaybackRun?
        synchronized(stateLock) {
            sweepJob?.cancel()
            sweepJob = null
            runToFade = activeRun
            activeRun = null
            activePreset = null
            mutablePlaying.value = false
            if (runToFade != null) {
                fadingRun?.forceAbort()
                fadingRun = runToFade
            }
        }
        runToFade?.requestFadeOut()
    }

    override fun playTestSweep(preset: ExhaustPreset, volume: Float) {
        val clampedVolume = volume.coerceIn(0f, 1f)
        synchronized(stateLock) {
            sweepJob?.cancel()
            activeRun?.forceAbort()
            activeRun = null
            fadingRun?.forceAbort()
            fadingRun = null
            activePreset = preset
            mutablePlaying.value = true
            sweepJob = scope.launch(Dispatchers.IO) {
                val loaded = bank.load(preset)
                if (loaded == null) {
                    synchronized(stateLock) {
                        if (activeRun == null) {
                            activePreset = null
                            mutablePlaying.value = false
                        }
                    }
                    return@launch
                }
                startRun(loaded = loaded, volume = clampedVolume, isSweep = true)
            }
        }
    }

    override fun release() {
        synchronized(stateLock) {
            sweepJob?.cancel()
            sweepJob = null
            activeRun?.forceAbort()
            activeRun = null
            fadingRun?.forceAbort()
            fadingRun = null
            activePreset = null
            mutablePlaying.value = false
        }
        bank.clear()
    }

    private fun startRun(loaded: LoadedExhaustBank, volume: Float, isSweep: Boolean) {
        val run = PlaybackRun(
            bank = loaded,
            isSweep = isSweep,
            initialVolume = volume,
        )
        synchronized(stateLock) {
            activeRun?.forceAbort()
            fadingRun?.forceAbort()
            fadingRun = null
            activeRun = run
            activePreset = loaded.preset
            mutablePlaying.value = true
        }
        if (!run.start()) {
            onRunFinished(run)
        }
    }

    private fun onRunFinished(run: PlaybackRun) {
        synchronized(stateLock) {
            if (activeRun === run) {
                activeRun = null
                activePreset = null
                mutablePlaying.value = false
            }
            if (fadingRun === run) {
                fadingRun = null
            }
        }
    }

    private inner class PlaybackRun(
        private val bank: LoadedExhaustBank,
        val isSweep: Boolean,
        initialVolume: Float,
    ) {
        @Volatile
        var stopRequested: Boolean = false

        @Volatile
        var forceAborted: Boolean = false

        @Volatile
        var volume: Float = initialVolume.coerceIn(0f, 1f)

        private val trackLock = Any()
        private var track: AudioTrack? = null

        fun start(): Boolean {
            val audioTrack = createAndPlayTrack(bank.sampleRate) ?: return false
            synchronized(trackLock) {
                if (forceAborted) {
                    releaseTrackQuietly(audioTrack)
                    return false
                }
                track = audioTrack
            }

            val worker = Thread(
                {
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                    try {
                        renderLoop(audioTrack)
                    } catch (error: Throwable) {
                        Log.w(TAG, "Exhaust audio loop stopped with error", error)
                    } finally {
                        synchronized(trackLock) {
                            track = null
                        }
                        releaseTrackQuietly(audioTrack)
                        onRunFinished(this)
                    }
                },
                THREAD_NAME,
            )
            worker.isDaemon = true
            worker.start()
            return true
        }

        fun requestFadeOut() {
            stopRequested = true
        }

        fun forceAbort() {
            stopRequested = true
            forceAborted = true
            synchronized(trackLock) {
                // Pausing and flushing unblocks WRITE_BLOCKING; the worker releases the track in finally.
                track?.let { active ->
                    runCatching { active.pause() }
                    runCatching { active.flush() }
                }
            }
        }

        /**
         * Streams 512-frame blocks until [forceAborted], fade-out after [stopRequested], or the
         * natural end of a test sweep.
         */
        private fun renderLoop(audioTrack: AudioTrack) {
            val sampleRate = bank.sampleRate.coerceAtLeast(1)
            val block = FloatArray(BLOCK_FRAMES)
            val positions = DoubleArray(bank.bands.size)
            val blockSeconds = BLOCK_FRAMES.toDouble() / sampleRate.toDouble()
            val riseAlpha = 1.0 - exp(-blockSeconds / RPM_RISE_SMOOTHING_SECONDS)
            val fallAlpha = 1.0 - exp(-blockSeconds / RPM_FALL_SMOOTHING_SECONDS)
            val fadeInStep = 1f / (sampleRate * FADE_SECONDS)
            val fadeOutStep = 1f / (sampleRate * FADE_SECONDS)
            val sweepFrames = (SWEEP_DURATION_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
            val sweepFadeOutStep = 1f / (sampleRate * SWEEP_FADE_OUT_SECONDS)

            var smoothedRpm = if (isSweep) SWEEP_START_RPM else ExhaustBandMixer.IDLE_RPM
            var fadeGain = 0f
            var sweepElapsedFrames = 0

            while (!forceAborted) {
                val currentRpm: Double
                val throttle: Double?
                val fadingOut: Boolean
                val activeFadeOutStep: Float

                if (isSweep) {
                    val progress = (sweepElapsedFrames.toDouble() / sweepFrames.toDouble()).coerceIn(0.0, 1.0)
                    currentRpm = SWEEP_START_RPM + (SWEEP_END_RPM - SWEEP_START_RPM) * progress
                    throttle = SWEEP_THROTTLE_PCT
                    fadingOut = stopRequested || sweepElapsedFrames >= sweepFrames
                    activeFadeOutStep = if (stopRequested) fadeOutStep else sweepFadeOutStep
                } else {
                    val alpha = if (targetRpm > smoothedRpm) riseAlpha else fallAlpha
                    smoothedRpm += (targetRpm - smoothedRpm) * alpha
                    currentRpm = smoothedRpm
                    throttle = latestThrottle
                    fadingOut = stopRequested
                    activeFadeOutStep = fadeOutStep
                }

                val mix = ExhaustBandMixer.mix(bank.bands, currentRpm)
                val baseGain = volume.coerceIn(0f, 1f) * ExhaustGain.forThrottle(throttle) * MASTER_GAIN

                if (mix == null) {
                    block.fill(0f)
                    if (fadingOut) {
                        fadeGain = (fadeGain - activeFadeOutStep * BLOCK_FRAMES).coerceAtLeast(0f)
                    } else {
                        fadeGain = (fadeGain + fadeInStep * BLOCK_FRAMES).coerceAtMost(1f)
                    }
                } else {
                    val lowerSamples = bank.samples[mix.lower]
                    val upperSamples = bank.samples[mix.upper]
                    val sameBand = mix.lower == mix.upper
                    val lowerLen = lowerSamples.size
                    val upperLen = upperSamples.size
                    val lowerStep = mix.lowerRatio.toDouble()
                    val upperStep = mix.upperRatio.toDouble()
                    val upperWeight = mix.mix
                    val lowerWeight = 1f - upperWeight
                    var lowerPos = positions[mix.lower]
                    var upperPos = positions[mix.upper]

                    for (frame in 0 until BLOCK_FRAMES) {
                        fadeGain = if (fadingOut) {
                            (fadeGain - activeFadeOutStep).coerceAtLeast(0f)
                        } else {
                            (fadeGain + fadeInStep).coerceAtMost(1f)
                        }

                        val lowerSample = sampleLinear(lowerSamples, lowerPos)
                        lowerPos += lowerStep
                        if (lowerPos >= lowerLen) lowerPos %= lowerLen

                        val mixed = if (sameBand) {
                            lowerSample
                        } else {
                            val upperSample = sampleLinear(upperSamples, upperPos)
                            upperPos += upperStep
                            if (upperPos >= upperLen) upperPos %= upperLen
                            lowerWeight * lowerSample + upperWeight * upperSample
                        }

                        val scaled = mixed * baseGain * fadeGain
                        block[frame] = scaled / (1f + abs(scaled))
                    }

                    positions[mix.lower] = lowerPos
                    if (!sameBand) {
                        positions[mix.upper] = upperPos
                    }
                }

                val written = audioTrack.write(block, 0, BLOCK_FRAMES, AudioTrack.WRITE_BLOCKING)
                if (written < 0) break

                if (isSweep) {
                    sweepElapsedFrames += BLOCK_FRAMES
                }
                if (fadingOut && fadeGain <= 0f) {
                    break
                }
            }
        }
    }

    private fun createAndPlayTrack(sampleRate: Int): AudioTrack? = runCatching {
        val minBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT,
        ).coerceAtLeast(0)
        // Whole 512-frame blocks so a write never leaves a partial block, and never under the
        // platform minimum: one block (~12 ms at 44.1 kHz) instead of the old ~185 ms, so a new
        // target reaches the speaker on the next block.
        val blockBytes = BLOCK_FRAMES * Float.SIZE_BYTES
        val targetBytes = maxOf(minBytes, MIN_BUFFER_FRAMES * Float.SIZE_BYTES)
        val bufferBytes = ((targetBytes + blockBytes - 1) / blockBytes) * blockBytes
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
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufferBytes)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // The fast audio path of the platform mixer, which is what a pedal-following note needs.
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        builder.build()
            .also { it.play() }
    }.onFailure { error ->
        Log.w(TAG, "Failed to start AudioTrack for virtual exhaust", error)
    }.getOrNull()

    private fun releaseTrackQuietly(audioTrack: AudioTrack) {
        runCatching { audioTrack.pause() }
        runCatching { audioTrack.flush() }
        runCatching { audioTrack.release() }
    }

    private fun sampleLinear(samples: FloatArray, position: Double): Float {
        val length = samples.size
        if (length == 0) return 0f
        val index0 = position.toInt().coerceIn(0, length - 1)
        val index1 = if (index0 + 1 < length) index0 + 1 else 0
        val fraction = (position - index0).toFloat().coerceIn(0f, 1f)
        val s0 = samples[index0]
        return s0 + (samples[index1] - s0) * fraction
    }

    private companion object {
        const val TAG: String = "AndroidExhaustSynth"
        const val THREAD_NAME: String = "grr-exhaust"
        const val BLOCK_FRAMES: Int = 512
        const val MIN_BUFFER_FRAMES: Int = 512

        /** Time constant while the pedal opens: one block of release, so the note jumps with it. */
        const val RPM_RISE_SMOOTHING_SECONDS: Double = 0.006

        /** Time constant while the pedal closes, where a slow decay sounds like a real engine. */
        const val RPM_FALL_SMOOTHING_SECONDS: Double = 0.05

        /** A rise smaller than this is noise from the RPM PID and gets no lead. */
        const val LEAD_DEADBAND_RPM: Double = 40.0

        /** Share of a rising step the target runs ahead by. */
        const val LEAD_FRACTION: Double = 0.10
        const val LEAD_MAX_RPM: Double = 400.0
        const val FADE_SECONDS: Float = 0.12f
        const val MASTER_GAIN: Float = 0.8f
        const val SWEEP_DURATION_SECONDS: Double = 4.0
        const val SWEEP_FADE_OUT_SECONDS: Float = 0.15f
        const val SWEEP_START_RPM: Double = 1_500.0
        const val SWEEP_END_RPM: Double = 5_500.0
        const val SWEEP_THROTTLE_PCT: Double = 100.0
    }
}
