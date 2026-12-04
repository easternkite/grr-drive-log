package com.easternkite.grrdrivelog.recording.exhaust

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExhaustBandMixerTest {
    private val twoBands = listOf(
        ExhaustBand(rpm = 1_500.0, frames = 6_400),
        ExhaustBand(rpm = 3_000.0, frames = 6_400),
    )

    private val tenBands = (0 until 10).map { index ->
        ExhaustBand(rpm = 1_600.0 + index * 550.0, frames = 6_500)
    }

    @Test
    fun emptyBandListReturnsNull() {
        assertNull(ExhaustBandMixer.mix(emptyList(), 2_000.0))
    }

    @Test
    fun belowLowestBandUsesFirstBandAndClampsRatio() {
        val nearLowest = assertNotNull(ExhaustBandMixer.mix(twoBands, 1_200.0))
        assertEquals(0, nearLowest.lower)
        assertEquals(0, nearLowest.upper)
        assertEquals(0f, nearLowest.mix)
        assertNear(0.8f, nearLowest.lowerRatio)
        assertNear(0.8f, nearLowest.upperRatio)

        val veryLow = assertNotNull(ExhaustBandMixer.mix(twoBands, 400.0))
        assertEquals(0, veryLow.lower)
        assertEquals(0, veryLow.upper)
        assertEquals(0f, veryLow.mix)
        assertEquals(ExhaustBandMixer.MIN_PITCH_RATIO, veryLow.lowerRatio)
        assertEquals(ExhaustBandMixer.MIN_PITCH_RATIO, veryLow.upperRatio)
    }

    @Test
    fun insideTwoBandsSelectsPairAndCrossfadeWeight() {
        val midpoint = assertNotNull(ExhaustBandMixer.mix(twoBands, 2_250.0))
        assertEquals(0, midpoint.lower)
        assertEquals(1, midpoint.upper)
        assertNear(0.5f, midpoint.mix)
        assertNear(1.5f, midpoint.lowerRatio)
        assertNear(0.75f, midpoint.upperRatio)
    }

    @Test
    fun insideTenBandsSelectsAdjacentPairAndMixFraction() {
        // Band 3 = 3250 RPM, Band 4 = 3800 RPM -> 3387.5 is 25% of the way from 3 to 4.
        val result = assertNotNull(ExhaustBandMixer.mix(tenBands, 3_387.5))
        assertEquals(3, result.lower)
        assertEquals(4, result.upper)
        assertNear(0.25f, result.mix)
        assertNear((3_387.5 / 3_250.0).toFloat(), result.lowerRatio)
        assertNear((3_387.5 / 3_800.0).toFloat(), result.upperRatio)
    }

    @Test
    fun aboveHighestBandUsesLastBandAndClampsRatio() {
        val slightOver = assertNotNull(ExhaustBandMixer.mix(twoBands, 3_600.0))
        assertEquals(1, slightOver.lower)
        assertEquals(1, slightOver.upper)
        assertEquals(0f, slightOver.mix)
        assertNear(1.2f, slightOver.lowerRatio)
        assertNear(1.2f, slightOver.upperRatio)

        val extremeOver = assertNotNull(ExhaustBandMixer.mix(twoBands, 9_000.0))
        assertEquals(1, extremeOver.lower)
        assertEquals(1, extremeOver.upper)
        assertEquals(0f, extremeOver.mix)
        assertEquals(ExhaustBandMixer.MAX_PITCH_RATIO, extremeOver.lowerRatio)
        assertEquals(ExhaustBandMixer.MAX_PITCH_RATIO, extremeOver.upperRatio)
    }

    @Test
    fun pitchRatiosStayClampedAcrossWideBandSpacing() {
        val wideBands = listOf(
            ExhaustBand(rpm = 1_000.0, frames = 6_400),
            ExhaustBand(rpm = 6_000.0, frames = 6_400),
        )
        val result = assertNotNull(ExhaustBandMixer.mix(wideBands, 2_500.0))
        assertEquals(ExhaustBandMixer.MAX_PITCH_RATIO, result.lowerRatio)
        assertEquals(ExhaustBandMixer.MIN_PITCH_RATIO, result.upperRatio)
        assertTrue(result.mix in 0f..1f)
    }

    @Test
    fun throttleGainHandlesNullBoundsAndMidpoints() {
        assertNear(0.45f, ExhaustGain.forThrottle(null))
        assertNear(0.35f, ExhaustGain.forThrottle(0.0))
        assertNear(0.675f, ExhaustGain.forThrottle(50.0))
        assertNear(1.0f, ExhaustGain.forThrottle(100.0))
        assertNear(0.35f, ExhaustGain.forThrottle(-25.0))
        assertNear(1.0f, ExhaustGain.forThrottle(140.0))
    }

    @Test
    fun presetFromIdResolvesAllKnownPresetsAndFallsBackToDefault() {
        ExhaustPreset.entries.forEach { preset ->
            assertEquals(preset, ExhaustPreset.fromId(preset.id))
        }
        assertEquals(ExhaustPreset.DEFAULT, ExhaustPreset.fromId(null))
        assertEquals(ExhaustPreset.DEFAULT, ExhaustPreset.fromId(""))
        assertEquals(ExhaustPreset.DEFAULT, ExhaustPreset.fromId("unknown-v12"))
    }

    private fun assertNear(expected: Float, actual: Float, tolerance: Float = 1e-4f) {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "Expected $expected ± $tolerance but got $actual",
        )
    }
}
