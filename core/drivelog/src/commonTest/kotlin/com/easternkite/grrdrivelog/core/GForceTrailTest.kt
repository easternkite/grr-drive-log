package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GForceTrailTest {
    private fun log(lateral: List<Double?>, longitudinal: List<Double?>): DriveLog = DriveLog(
        session = SessionMeta(
            id = "20261204T090000-gtrail",
            startedAtMillis = 1_796_371_200_000L,
            endedAtMillis = 1_796_371_200_000L + (lateral.size - 1) * 1_000L,
        ),
        samples = lateral.indices.map { index ->
            DriveSample(
                offsetMillis = index * 1_000L,
                lat = 37.5000 + index * 0.0001,
                lon = 127.0000 + index * 0.0001,
                speedKph = 50.0,
                lateralG = lateral[index],
                longitudinalG = longitudinal[index],
            )
        },
    )

    @Test
    fun trailCarriesTheDefaultWindowAndStepCount() {
        val sampler = OverlayTimelineSampler(
            log(
                lateral = List(5) { 0.4 },
                longitudinal = List(5) { -0.2 },
            ),
        )

        val trail = sampler.gForceTrail(4_000L)

        assertEquals(OverlayTimelineSampler.DEFAULT_G_FORCE_TRAIL_STEPS, trail.size)
        // A constant reading smooths to itself.
        trail.forEach { point ->
            assertEquals(0.4, point.lateral, absoluteTolerance = 1e-9)
            assertEquals(-0.2, point.longitudinal, absoluteTolerance = 1e-9)
        }
    }

    @Test
    fun trailIsEmptyWithoutBothAxes() {
        val sampler = OverlayTimelineSampler(
            log(lateral = List(3) { null }, longitudinal = List(3) { null }),
        )
        assertTrue(sampler.gForceTrail(2_000L).isEmpty())
        assertNull(sampler.peakG())
    }

    @Test
    fun trailSmoothsASpikeBelowTheRawReading() {
        val sampler = OverlayTimelineSampler(
            log(
                lateral = listOf(0.0, 0.9, 0.0, 0.0),
                longitudinal = listOf(0.0, 0.0, 0.0, 0.0),
            ),
        )

        val trail = sampler.gForceTrail(2_000L)
        val highest = trail.maxOf { it.lateral }

        assertEquals(30, trail.size)
        assertTrue(highest < 0.9, "smoothed trail should damp the 0.9 g spike, got $highest")
        assertTrue(highest > 0.0, "the spike must still show up, got $highest")
    }

    @Test
    fun peakUsesRawValuesAndReportsTheLargestMagnitude() {
        val sampler = OverlayTimelineSampler(
            log(
                lateral = listOf(0.2, 0.3, 0.6, 0.1),
                longitudinal = listOf(0.1, 0.2, 0.5, 0.0),
            ),
        )

        val peak = sampler.peakG()
        assertEquals(0.6, peak?.lateral ?: Double.NaN, absoluteTolerance = 1e-9)
        assertEquals(0.5, peak?.longitudinal ?: Double.NaN, absoluteTolerance = 1e-9)
        assertEquals(kotlin.math.hypot(0.6, 0.5), peak?.magnitude ?: Double.NaN, absoluteTolerance = 1e-9)
    }

    @Test
    fun trailClampsToTheSampledWindow() {
        val sampler = OverlayTimelineSampler(
            log(
                lateral = List(4) { 0.1 },
                longitudinal = List(4) { 0.1 },
            ),
        )
        val beyondEnd = sampler.gForceTrail(99_000L)
        val beforeStart = sampler.gForceTrail(-5_000L)

        assertEquals(30, beyondEnd.size)
        assertEquals(30, beforeStart.size)
        beyondEnd.forEach { assertEquals(0.1, it.lateral, absoluteTolerance = 1e-9) }
    }

    @Test
    fun smoothingAlphaGrowsWithTheStep() {
        assertTrue(OverlayTimelineSampler.smoothingAlphaForStep(50L) > 0.5)
        assertEquals(1.0, OverlayTimelineSampler.smoothingAlphaForStep(0L), absoluteTolerance = 1e-9)
        assertTrue(
            OverlayTimelineSampler.smoothingAlphaForStep(17L) <
                OverlayTimelineSampler.smoothingAlphaForStep(51L),
        )
    }
}
