package com.easternkite.grrdrivelog.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The frame sampler's use of the high-rate motion timeline and of the stationary hold. */
class OverlayTimelineSamplerMotionTest {
    private val start = 1_796_371_200_000L

    private fun log(
        samples: List<DriveSample>,
        motion: List<MotionSample> = emptyList(),
    ): DriveLog = DriveLog(
        session = SessionMeta(
            id = "20261204T090000-1a2b",
            startedAtMillis = start,
            endedAtMillis = start + (samples.lastOrNull()?.offsetMillis ?: 0L),
            vehicle = VehicleProfile(),
            trigger = TriggerInfo(TriggerKind.MANUAL),
        ),
        samples = samples,
        motion = motion,
    )

    @Test
    fun aHardStopStepsWithTheAdapterInsteadOfRampingBetweenFixes() {
        // Two GPS fixes a second apart: 60 km/h at t=0, 0 km/h at t=1000. Interpolation alone would
        // read 30 km/h halfway; the adapter measured the stop at 300 ms.
        val samples = listOf(
            DriveSample(offsetMillis = 0L, lat = 37.5, lon = 127.0, speedKph = 60.0, rpm = 2_000.0),
            DriveSample(offsetMillis = 1_000L, lat = 37.5001, lon = 127.0, speedKph = 0.0, rpm = 700.0),
        )
        val motion = listOf(
            MotionSample(0L, rpm = 2_000.0, obdSpeedKph = 60.0),
            MotionSample(100L, rpm = 1_800.0, obdSpeedKph = 54.0, longitudinalG = -0.4),
            MotionSample(200L, rpm = 1_200.0, obdSpeedKph = 20.0, longitudinalG = -0.9),
            MotionSample(300L, rpm = 700.0, obdSpeedKph = 0.0, longitudinalG = -0.6),
            MotionSample(500L, rpm = 680.0, obdSpeedKph = 0.0, longitudinalG = 0.0),
        )
        val sampler = OverlayTimelineSampler(log(samples, motion))

        // 250 ms in, the fix-to-fix interpolation still claims 45 km/h; the adapter already measured
        // the pedal down at 20.
        val early = sampler.sampleAt(250L)
        assertEquals(20.0, early.speedKph, absoluteTolerance = 0.001)
        assertEquals(1_200.0, early.rpm)

        val stopped = sampler.sampleAt(700L)
        assertEquals(0.0, stopped.speedKph, absoluteTolerance = 0.001, message = "the ramp would read 21 km/h")
        assertEquals(680.0, stopped.rpm)
        assertTrue(abs((stopped.longitudinalG ?: 0.0) - 0.0) < 1e-9)
    }

    @Test
    fun aStationaryHoldFreezesTheChannelsInsteadOfInterpolatingThem() {
        val samples = listOf(
            DriveSample(offsetMillis = 0L, lat = 37.5, lon = 127.0, speedKph = 30.0, accelPedalPercent = 40.0, rpm = 2_200.0),
            DriveSample(offsetMillis = 2_000L, lat = 37.5005, lon = 127.0, speedKph = 30.0, accelPedalPercent = 40.0, rpm = 2_200.0),
        )
        val motion = listOf(
            MotionSample(0L, rpm = 640.0, obdSpeedKph = 0.0, accelPedalPercent = 0.0, obdHold = true),
            MotionSample(1_000L, rpm = 640.0, obdSpeedKph = 0.0, accelPedalPercent = 0.0, lateralG = 0.0, obdHold = true),
        )
        val sampler = OverlayTimelineSampler(log(samples, motion))

        val frame = sampler.sampleAt(1_500L)

        assertEquals(0.0, frame.speedKph, absoluteTolerance = 0.001)
        assertEquals(640.0, frame.rpm)
        assertEquals(0.0, frame.accelPedalPercent!!, absoluteTolerance = 0.001)
    }

    @Test
    fun aHoldSpanOnTheSamplesAloneAlsoBlocksInterpolation() {
        val samples = listOf(
            DriveSample(offsetMillis = 0L, lat = 37.5, lon = 127.0, speedKph = 20.0, accelPedalPercent = 30.0),
            DriveSample(
                offsetMillis = 2_000L,
                lat = 37.5002,
                lon = 127.0,
                speedKph = 0.0,
                obdSpeedKph = 0.0,
                accelPedalPercent = 0.0,
                obdHold = true,
            ),
            DriveSample(offsetMillis = 4_000L, lat = 37.5010, lon = 127.0, speedKph = 30.0, accelPedalPercent = 40.0),
        )
        val sampler = OverlayTimelineSampler(log(samples))

        // Halfway to the held sample the ramp would still read 10 km/h and 15 %; the hold says stop.
        val frame = sampler.sampleAt(1_000L)
        assertEquals(20.0, frame.speedKph, absoluteTolerance = 0.001)
        assertEquals(30.0, frame.accelPedalPercent!!, absoluteTolerance = 0.001)

        val atHold = sampler.sampleAt(2_500L)
        assertEquals(0.0, atHold.speedKph, absoluteTolerance = 0.001)
        assertEquals(0.0, atHold.accelPedalPercent!!, absoluteTolerance = 0.001)
    }

    @Test
    fun aTimelineThatStopsIsNotHeldForTheRestOfTheDrive() {
        // The adapter went quiet while the car kept moving, so no hold was written and the timeline
        // simply ends. Past the freshness bound the frame must show what the fixes say.
        val samples = (0..8).map { index ->
            DriveSample(
                offsetMillis = index * 1_000L,
                lat = 37.5 + index * 1e-6,
                lon = 127.0,
                speedKph = 70.0 - index,
                rpm = 1_200.0 + index * 10.0,
            )
        }
        val motion = listOf(MotionSample(0L, rpm = 1_200.0, obdSpeedKph = 70.0))
        val sampler = OverlayTimelineSampler(log(samples, motion))

        assertEquals(70.0, sampler.sampleAt(500L).speedKph, absoluteTolerance = 0.001)

        val stale = sampler.sampleAt(5_400L)
        assertEquals(64.6, stale.speedKph, absoluteTolerance = 0.001, message = "the stale entry would freeze 70 km/h")
        assertEquals(1_254.0, stale.rpm!!, absoluteTolerance = 0.5)
    }

    @Test
    fun aLogWithoutATimelineBehavesExactlyAsBefore() {
        val samples = listOf(
            DriveSample(offsetMillis = 0L, lat = 37.5, lon = 127.0, speedKph = 40.0, rpm = 1_500.0),
            DriveSample(offsetMillis = 1_000L, lat = 37.5010, lon = 127.0, speedKph = 60.0, rpm = 2_500.0),
        )
        val sampler = OverlayTimelineSampler(log(samples))

        val frame = sampler.sampleAt(500L)

        assertEquals(50.0, frame.speedKph, absoluteTolerance = 0.001)
        assertEquals(2_000.0, frame.rpm)
        assertNull(frame.lateralG)
    }
}
