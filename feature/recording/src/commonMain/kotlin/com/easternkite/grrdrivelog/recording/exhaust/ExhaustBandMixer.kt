package com.easternkite.grrdrivelog.recording.exhaust

/** Metadata for one pre-rendered exhaust loop band. */
public data class ExhaustBand(
    public val rpm: Double,
    public val frames: Int,
)

/**
 * Crossfade and resampling recipe for one audio block at a given RPM.
 *
 * [lower] and [upper] index into the sorted band list, [mix] is the linear crossfade weight on
 * [upper] (`0f..1f`), and [lowerRatio]/[upperRatio] are the playback step ratios that align each
 * band's firing frequency to the target RPM.
 */
public data class ExhaustBandMix(
    public val lower: Int,
    public val upper: Int,
    public val mix: Float,
    public val lowerRatio: Float,
    public val upperRatio: Float,
)

/**
 * Pure band selection, crossfade weight and pitch-ratio math for the virtual exhaust engine.
 *
 * Bands are expected in ascending RPM order. Pitch ratios are clamped so extreme idle or redline
 * RPM readings never stretch a loop past natural timbre.
 */
public object ExhaustBandMixer {
    public const val MIN_PITCH_RATIO: Float = 0.55f
    public const val MAX_PITCH_RATIO: Float = 1.55f
    public const val IDLE_RPM: Double = 850.0

    /**
     * Picks the adjacent bands bracketing [rpm] and computes their clamped pitch ratios.
     *
     * Returns `null` when [bands] is empty.
     */
    public fun mix(bands: List<ExhaustBand>, rpm: Double): ExhaustBandMix? {
        if (bands.isEmpty()) return null

        val first = bands.first()
        if (bands.size == 1 || rpm <= first.rpm) {
            val ratio = clampRatio(rpm, first.rpm)
            return ExhaustBandMix(
                lower = 0,
                upper = 0,
                mix = 0f,
                lowerRatio = ratio,
                upperRatio = ratio,
            )
        }

        val lastIndex = bands.lastIndex
        val last = bands[lastIndex]
        if (rpm >= last.rpm) {
            val ratio = clampRatio(rpm, last.rpm)
            return ExhaustBandMix(
                lower = lastIndex,
                upper = lastIndex,
                mix = 0f,
                lowerRatio = ratio,
                upperRatio = ratio,
            )
        }

        var lowerIndex = 0
        for (index in 0 until lastIndex) {
            if (rpm <= bands[index + 1].rpm) {
                lowerIndex = index
                break
            }
        }
        val upperIndex = lowerIndex + 1
        val lowerBand = bands[lowerIndex]
        val upperBand = bands[upperIndex]
        val span = upperBand.rpm - lowerBand.rpm
        val weight = if (span > 0.0) {
            ((rpm - lowerBand.rpm) / span).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
        return ExhaustBandMix(
            lower = lowerIndex,
            upper = upperIndex,
            mix = weight,
            lowerRatio = clampRatio(rpm, lowerBand.rpm),
            upperRatio = clampRatio(rpm, upperBand.rpm),
        )
    }

    private fun clampRatio(rpm: Double, bandRpm: Double): Float {
        if (!rpm.isFinite() || !bandRpm.isFinite() || bandRpm <= 0.0) return 1f
        return (rpm / bandRpm).toFloat().coerceIn(MIN_PITCH_RATIO, MAX_PITCH_RATIO)
    }
}

/** Maps OBD-II throttle position onto a linear loudness factor for the virtual exhaust. */
public object ExhaustGain {
    private const val NULL_THROTTLE_GAIN: Float = 0.45f
    private const val MIN_THROTTLE_GAIN: Float = 0.35f
    private const val THROTTLE_GAIN_SPAN: Float = 0.65f

    /** Returns an idle gain when [throttlePct] is absent, otherwise scales linearly across `0..100%`. */
    public fun forThrottle(throttlePct: Double?): Float {
        if (throttlePct == null || !throttlePct.isFinite()) return NULL_THROTTLE_GAIN
        val clamped = throttlePct.coerceIn(0.0, 100.0).toFloat()
        return MIN_THROTTLE_GAIN + THROTTLE_GAIN_SPAN * (clamped / 100f)
    }
}
