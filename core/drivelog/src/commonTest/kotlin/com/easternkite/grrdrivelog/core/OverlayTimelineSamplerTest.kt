package com.easternkite.grrdrivelog.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OverlayTimelineSamplerTest {
    private fun log(vararg samples: DriveSample): DriveLog = DriveLog(
        session = SessionMeta(
            id = "20261204T090000-1a2b",
            startedAtMillis = 1_796_371_200_000L,
            endedAtMillis = 1_796_371_200_000L + (samples.lastOrNull()?.offsetMillis ?: 0L),
            vehicle = VehicleProfile(),
            trigger = TriggerInfo(TriggerKind.MANUAL),
        ),
        samples = samples.toList(),
    )

    @Test
    fun interpolatesMidpointAcrossAllTelemetryAndCoordinates() {
        val a = DriveSample(
            offsetMillis = 0L,
            lat = 37.5000,
            lon = 127.0000,
            speedKph = 40.0,
            bearingDegrees = 90.0,
            rpm = 1_500.0,
            throttlePct = 10.0,
            coolantTempC = 80.0,
            steeringAngleDeg = -30.0,
            brakePercent = 0.0,
            accelPedalPercent = 20.0,
            gear = 3,
        )
        val b = DriveSample(
            offsetMillis = 1_000L,
            lat = 37.5020,
            lon = 127.0040,
            speedKph = 60.0,
            bearingDegrees = 110.0,
            rpm = 2_500.0,
            throttlePct = 30.0,
            coolantTempC = 84.0,
            steeringAngleDeg = 10.0,
            brakePercent = 40.0,
            accelPedalPercent = 60.0,
            gear = 4,
        )
        val sampler = OverlayTimelineSampler(log(a, b))

        val mid = sampler.sampleAt(500L)
        assertEquals(500L, mid.tMs)
        assertEquals(500L, mid.elapsedMs)
        assertEquals(37.5010, mid.lat, absoluteTolerance = 1e-9)
        assertEquals(127.0020, mid.lon, absoluteTolerance = 1e-9)
        assertEquals(50.0, mid.speedKph, absoluteTolerance = 1e-6)
        assertEquals(100.0, mid.headingDegrees!!, absoluteTolerance = 1e-6)
        assertEquals(2_000.0, mid.rpm!!, absoluteTolerance = 1e-6)
        assertEquals(20.0, mid.throttlePercent!!, absoluteTolerance = 1e-6)
        assertEquals(-10.0, mid.steeringAngleDeg!!, absoluteTolerance = 1e-6)
        assertEquals(20.0, mid.brakePercent!!, absoluteTolerance = 1e-6)
        assertEquals(40.0, mid.accelPedalPercent!!, absoluteTolerance = 1e-6)
        // A gear is a discrete state: the frame holds the sample's gear instead of averaging it.
        assertEquals(3, mid.gear)
        assertEquals(82.0, mid.coolantTempC!!, absoluteTolerance = 1e-6)
        assertEquals(sampler.cumulativeMeters[1] / 2.0, mid.distanceMeters, absoluteTolerance = 1e-6)
        assertEquals(0.5f, mid.progress, absoluteTolerance = 1e-5f)
        assertEquals(0, mid.index)
        assertFalse(mid.held)
    }

    @Test
    fun clampsBeforeStartAndAfterEndToBoundarySamples() {
        val samples = arrayOf(
            DriveSample(0L, 37.500, 127.000, speedKph = 12.0, bearingDegrees = 0.0, rpm = 900.0),
            DriveSample(1_000L, 37.501, 127.000, speedKph = 36.0, bearingDegrees = 0.0, rpm = 1_800.0),
            DriveSample(2_000L, 37.502, 127.000, speedKph = 48.0, bearingDegrees = 0.0, rpm = 2_100.0),
        )
        val sampler = OverlayTimelineSampler(log(*samples))

        val before = sampler.sampleAt(-5_000L)
        assertEquals(0L, before.tMs)
        assertEquals(0L, before.elapsedMs)
        assertEquals(37.500, before.lat, absoluteTolerance = 1e-9)
        assertEquals(12.0, before.speedKph, absoluteTolerance = 1e-6)
        assertEquals(900.0, before.rpm!!, absoluteTolerance = 1e-6)
        assertEquals(0f, before.progress, absoluteTolerance = 1e-6f)
        assertEquals(0, before.index)
        assertFalse(before.held)

        val after = sampler.sampleAt(99_000L)
        assertEquals(2_000L, after.tMs)
        assertEquals(2_000L, after.elapsedMs)
        assertEquals(37.502, after.lat, absoluteTolerance = 1e-9)
        assertEquals(48.0, after.speedKph, absoluteTolerance = 1e-6)
        assertEquals(2_100.0, after.rpm!!, absoluteTolerance = 1e-6)
        assertEquals(1f, after.progress, absoluteTolerance = 1e-6f)
        assertEquals(2, after.index)
        assertFalse(after.held)
    }

    @Test
    fun sliceExposesOnlyWindowAndProgressRunsZeroToOneInsideIt() {
        val samples = arrayOf(
            DriveSample(0L, 37.500, 127.000, speedKph = 20.0),
            DriveSample(1_000L, 37.501, 127.000, speedKph = 40.0),
            DriveSample(2_000L, 37.502, 127.000, speedKph = 50.0),
            DriveSample(3_000L, 37.503, 127.000, speedKph = 60.0),
            DriveSample(4_000L, 37.504, 127.000, speedKph = 70.0),
        )
        val sampler = OverlayTimelineSampler(log(*samples), startMillis = 1_000L, endMillis = 3_000L)

        assertEquals(1_000L, sampler.startMs)
        assertEquals(3_000L, sampler.endMs)
        assertEquals(2_000L, sampler.durationMs)
        assertEquals(listOf(1_000L, 2_000L, 3_000L), sampler.slice.map { it.offsetMillis })
        assertEquals(3, sampler.cumulativeMeters.size)
        assertEquals(0.0, sampler.cumulativeMeters.first(), absoluteTolerance = 1e-9)

        val start = sampler.sampleAt(0L)
        assertEquals(1_000L, start.tMs)
        assertEquals(0L, start.elapsedMs)
        assertEquals(0f, start.progress, absoluteTolerance = 1e-6f)
        assertEquals(0, start.index)

        val middle = sampler.sampleAt(2_000L)
        assertEquals(2_000L, middle.tMs)
        assertEquals(1_000L, middle.elapsedMs)
        assertEquals(0.5f, middle.progress, absoluteTolerance = 1e-3f)
        assertEquals(1, middle.index)

        val end = sampler.sampleAt(10_000L)
        assertEquals(3_000L, end.tMs)
        assertEquals(2_000L, end.elapsedMs)
        assertEquals(1f, end.progress, absoluteTolerance = 1e-6f)
        assertEquals(2, end.index)
    }

    @Test
    fun nullableTelemetryHoldsSingleSideAndKeepsBothAbsentAsNull() {
        val a = DriveSample(
            offsetMillis = 0L,
            lat = 37.500,
            lon = 127.000,
            speedKph = null,
            rpm = 1_400.0,
            throttlePct = null,
            steeringAngleDeg = null,
            brakePercent = 15.0,
            accelPedalPercent = null,
            coolantTempC = null,
        )
        val b = DriveSample(
            offsetMillis = 1_000L,
            lat = 37.501,
            lon = 127.000,
            speedKph = null,
            rpm = null,
            throttlePct = 25.0,
            steeringAngleDeg = null,
            brakePercent = null,
            accelPedalPercent = 35.0,
            coolantTempC = null,
        )
        val sampler = OverlayTimelineSampler(log(a, b))

        val mid = sampler.sampleAt(500L)
        assertEquals(0.0, mid.speedKph, absoluteTolerance = 1e-9)
        assertEquals(1_400.0, mid.rpm!!, absoluteTolerance = 1e-9)
        assertEquals(25.0, mid.throttlePercent!!, absoluteTolerance = 1e-9)
        assertEquals(15.0, mid.brakePercent!!, absoluteTolerance = 1e-9)
        assertEquals(35.0, mid.accelPedalPercent!!, absoluteTolerance = 1e-9)
        assertNull(mid.steeringAngleDeg)
        assertNull(mid.coolantTempC)
    }

    @Test
    fun bearingInterpolatesShortArcAcrossNorth() {
        val turning = arrayOf(
            DriveSample(0L, 37.500, 127.000, speedKph = 30.0, bearingDegrees = 350.0),
            DriveSample(1_000L, 37.501, 127.0002, speedKph = 30.0, bearingDegrees = 10.0),
        )
        val sampler = OverlayTimelineSampler(log(*turning))

        val quarter = sampler.sampleAt(250L).headingDegrees!!
        assertEquals(355.0, quarter, absoluteTolerance = 1e-6)

        val mid = sampler.sampleAt(500L).headingDegrees!!
        val distanceFromNorth = minOf(mid, 360.0 - mid)
        assertTrue(distanceFromNorth < 1e-6, "heading $mid should pass through north, not 180")
        assertTrue(mid in 0.0..<360.0, "heading $mid must be normalised to [0, 360)")

        val threeQuarter = sampler.sampleAt(750L).headingDegrees!!
        assertEquals(5.0, threeQuarter, absoluteTolerance = 1e-6)

        // Reverse direction across north (10 -> 350) also passes through 0.
        val reverse = OverlayTimelineSampler(
            log(
                DriveSample(0L, 37.500, 127.000, speedKph = 30.0, bearingDegrees = 10.0),
                DriveSample(1_000L, 37.501, 127.000, speedKph = 30.0, bearingDegrees = 350.0),
            ),
        )
        assertEquals(0.0, reverse.sampleAt(500L).headingDegrees!!, absoluteTolerance = 1e-6)
        assertEquals(355.0, reverse.sampleAt(750L).headingDegrees!!, absoluteTolerance = 1e-6)
    }

    @Test
    fun longSampleGapHoldsEarlierSampleWithZeroSpeed() {
        val gappy = arrayOf(
            DriveSample(
                offsetMillis = 0L,
                lat = 37.500,
                lon = 127.000,
                speedKph = 50.0,
                bearingDegrees = 45.0,
                rpm = 2_000.0,
                steeringAngleDeg = 12.0,
                brakePercent = 5.0,
                accelPedalPercent = 30.0,
            ),
            DriveSample(
                offsetMillis = 6_000L,
                lat = 37.505,
                lon = 127.000,
                speedKph = 60.0,
                bearingDegrees = 90.0,
                rpm = 2_500.0,
                steeringAngleDeg = 0.0,
                brakePercent = 0.0,
                accelPedalPercent = 50.0,
            ),
        )
        val sampler = OverlayTimelineSampler(log(*gappy))

        val inside = sampler.sampleAt(3_000L)
        assertTrue(inside.held)
        assertEquals(0.0, inside.speedKph, absoluteTolerance = 1e-9)
        assertEquals(37.500, inside.lat, absoluteTolerance = 1e-9)
        assertEquals(127.000, inside.lon, absoluteTolerance = 1e-9)
        assertEquals(45.0, inside.headingDegrees!!, absoluteTolerance = 1e-9)
        assertEquals(2_000.0, inside.rpm!!, absoluteTolerance = 1e-9)
        assertEquals(12.0, inside.steeringAngleDeg!!, absoluteTolerance = 1e-9)
        assertEquals(5.0, inside.brakePercent!!, absoluteTolerance = 1e-9)
        assertEquals(30.0, inside.accelPedalPercent!!, absoluteTolerance = 1e-9)
        assertEquals(0.0, inside.distanceMeters, absoluteTolerance = 1e-9)
        assertEquals(0, inside.index)

        val arrived = sampler.sampleAt(6_000L)
        assertFalse(arrived.held)
        assertEquals(37.505, arrived.lat, absoluteTolerance = 1e-9)
        assertEquals(60.0, arrived.speedKph, absoluteTolerance = 1e-9)
        assertEquals(1, arrived.index)
    }

    @Test
    fun emptyLogReturnsZeroFrameWithoutThrowing() {
        val sampler = OverlayTimelineSampler(log())

        assertTrue(sampler.isEmpty)
        assertEquals(0L, sampler.durationMs)
        assertEquals(0, sampler.slice.size)
        assertEquals(0, sampler.cumulativeMeters.size)
        assertTrue(sampler.routeSamples().isEmpty())

        val frame = sampler.sampleAt(5_000L)
        assertEquals(0L, frame.tMs)
        assertEquals(0L, frame.elapsedMs)
        assertEquals(0.0, frame.lat)
        assertEquals(0.0, frame.lon)
        assertEquals(0.0, frame.speedKph)
        assertNull(frame.headingDegrees)
        assertNull(frame.rpm)
        assertNull(frame.throttlePercent)
        assertNull(frame.steeringAngleDeg)
        assertNull(frame.brakePercent)
        assertNull(frame.accelPedalPercent)
        assertNull(frame.coolantTempC)
        assertEquals(0.0, frame.distanceMeters)
        assertEquals(0f, frame.progress)
        assertEquals(-1, frame.index)
        assertFalse(frame.held)
    }

    @Test
    fun singleSampleLogReturnsThatSampleAtEveryTime() {
        val only = DriveSample(
            offsetMillis = 0L,
            lat = 37.5665,
            lon = 126.9780,
            speedKph = 24.0,
            bearingDegrees = 180.0,
            rpm = 1_100.0,
            brakePercent = 10.0,
        )
        val sampler = OverlayTimelineSampler(log(only))

        assertFalse(sampler.isEmpty)
        assertEquals(0L, sampler.durationMs)
        listOf(-1_000L, 0L, 500L, 10_000L).forEach { query ->
            val frame = sampler.sampleAt(query)
            assertEquals(0L, frame.tMs)
            assertEquals(0L, frame.elapsedMs)
            assertEquals(37.5665, frame.lat, absoluteTolerance = 1e-9)
            assertEquals(126.9780, frame.lon, absoluteTolerance = 1e-9)
            assertEquals(24.0, frame.speedKph, absoluteTolerance = 1e-9)
            assertEquals(180.0, frame.headingDegrees!!, absoluteTolerance = 1e-9)
            assertEquals(1_100.0, frame.rpm!!, absoluteTolerance = 1e-9)
            assertEquals(10.0, frame.brakePercent!!, absoluteTolerance = 1e-9)
            assertEquals(0f, frame.progress)
            assertEquals(0, frame.index)
            assertFalse(frame.held)
        }
    }

    @Test
    fun routeSamplesKeepsOrderAndSliceBounds() {
        val samples = arrayOf(
            DriveSample(0L, 37.500, 127.000),
            DriveSample(1_000L, 37.501, 127.001),
            DriveSample(2_000L, 37.502, 127.002),
            DriveSample(3_000L, 37.503, 127.003),
            DriveSample(4_000L, 37.504, 127.004),
        )
        val sampler = OverlayTimelineSampler(log(*samples), startMillis = 1_000L, endMillis = 3_000L)

        val route = sampler.routeSamples()
        assertEquals(3, route.size)
        assertEquals(listOf(1_000L, 2_000L, 3_000L), route.map { it.offsetMillis })
        assertEquals(samples[1], route.first())
        assertEquals(samples[3], route.last())
    }

    @Test
    fun interpolatesLongitudeAcrossAntimeridianTheShortWay() {
        val crossing = arrayOf(
            DriveSample(0L, 0.0, 179.999, speedKph = 20.0, bearingDegrees = 90.0),
            DriveSample(1_000L, 0.0, -179.999, speedKph = 20.0, bearingDegrees = 90.0),
        )
        val sampler = OverlayTimelineSampler(log(*crossing))

        val mid = sampler.sampleAt(500L)
        assertTrue(abs(abs(mid.lon) - 180.0) < 1e-6, "longitude ${mid.lon} should cross at ±180")

        val threeQuarter = sampler.sampleAt(750L)
        assertEquals(-179.9995, threeQuarter.lon, absoluteTolerance = 1e-6)
    }

    @Test
    fun derivesBearingFromLegsAndReusesPreviousWhileStationary() {
        val samples = arrayOf(
            DriveSample(0L, 37.500, 127.000, speedKph = 30.0),
            DriveSample(1_000L, 37.500, 127.002, speedKph = 30.0),
            DriveSample(2_000L, 37.500, 127.002, speedKph = 0.0),
        )
        val sampler = OverlayTimelineSampler(log(*samples))

        assertEquals(90.0, sampler.sampleAt(0L).headingDegrees!!, absoluteTolerance = 0.5)
        assertEquals(90.0, sampler.sampleAt(1_000L).headingDegrees!!, absoluteTolerance = 0.5)
        assertEquals(90.0, sampler.sampleAt(2_000L).headingDegrees!!, absoluteTolerance = 0.5)

        // Single fix with no reported bearing has no derivable heading.
        val stationaryOnly = OverlayTimelineSampler(log(DriveSample(0L, 37.500, 127.000)))
        assertNull(stationaryOnly.sampleAt(0L).headingDegrees)
    }

    @Test
    fun prefersObdSpeedOverGpsAcrossInterpolationBoundaryAndHoldFrames() {
        val samples = arrayOf(
            DriveSample(offsetMillis = 0L, lat = 37.500, lon = 127.000, speedKph = 0.0, obdSpeedKph = 42.0),
            DriveSample(offsetMillis = 1_000L, lat = 37.501, lon = 127.000, speedKph = 0.0, obdSpeedKph = 42.0),
            DriveSample(offsetMillis = 8_000L, lat = 37.505, lon = 127.000, speedKph = 0.0, obdSpeedKph = 60.0),
        )
        val sampler = OverlayTimelineSampler(log(*samples))

        val mid = sampler.sampleAt(500L)
        assertFalse(mid.held)
        assertEquals(42.0, mid.speedKph, absoluteTolerance = 1e-6)

        val held = sampler.sampleAt(4_000L)
        assertTrue(held.held)
        assertEquals(42.0, held.speedKph, absoluteTolerance = 1e-6)

        val end = sampler.sampleAt(8_000L)
        assertFalse(end.held)
        assertEquals(60.0, end.speedKph, absoluteTolerance = 1e-6)
    }

    @Test
    fun fallsBackToGpsSpeedWhenObdSpeedIsAbsent() {
        val samples = arrayOf(
            DriveSample(offsetMillis = 0L, lat = 37.500, lon = 127.000, speedKph = 30.0, obdSpeedKph = null),
            DriveSample(offsetMillis = 1_000L, lat = 37.501, lon = 127.000, speedKph = 50.0, obdSpeedKph = null),
            DriveSample(offsetMillis = 8_000L, lat = 37.505, lon = 127.000, speedKph = 70.0, obdSpeedKph = null),
        )
        val sampler = OverlayTimelineSampler(log(*samples))

        assertEquals(40.0, sampler.sampleAt(500L).speedKph, absoluteTolerance = 1e-6)
        val held = sampler.sampleAt(4_000L)
        assertTrue(held.held)
        assertEquals(0.0, held.speedKph, absoluteTolerance = 1e-6)
        assertEquals(70.0, sampler.sampleAt(8_000L).speedKph, absoluteTolerance = 1e-6)
    }

    @Test
    fun holdsTheGearThroughGapsAndLeavesItNullWithoutOne() {
        val samples = arrayOf(
            DriveSample(offsetMillis = 0L, lat = 37.500, lon = 127.000, speedKph = 40.0, gear = 2),
            DriveSample(offsetMillis = 1_000L, lat = 37.501, lon = 127.000, speedKph = 60.0, gear = 3),
            DriveSample(offsetMillis = 8_000L, lat = 37.509, lon = 127.000, speedKph = 80.0),
        )
        val sampler = OverlayTimelineSampler(log(*samples))

        assertEquals(2, sampler.sampleAt(500L).gear)
        // A gap longer than the hold window keeps the earlier sample, gear included.
        val held = sampler.sampleAt(4_000L)
        assertTrue(held.held)
        assertEquals(3, held.gear)
        // The last sample carries no gear (the adapter dropped it), and a held frame shows only its own.
        assertNull(sampler.sampleAt(8_000L).gear)

        val logless = OverlayTimelineSampler(log(DriveSample(0L, 37.500, 127.000)))
        assertNull(logless.sampleAt(0L).gear)
    }
}
