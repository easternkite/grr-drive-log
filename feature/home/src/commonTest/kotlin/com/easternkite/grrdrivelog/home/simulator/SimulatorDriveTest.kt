package com.easternkite.grrdrivelog.home.simulator

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SimulatorDriveTest {
    @Test
    fun allSampledTelemetryValuesStayWithinDocumentedRanges() {
        var sawBraking = false
        var sawThrottle = false
        var sawLeftTurn = false
        var sawRightTurn = false

        for (step in 0..120) {
            val elapsed = step * 250L
            val telemetry = SimulatorDrive.telemetryAt(elapsed)

            assertTrue(telemetry.rpm in 850.0..4_200.0, "rpm out of range: ${telemetry.rpm}")
            assertTrue(telemetry.speedKph in 0.0..130.0, "speed out of range: ${telemetry.speedKph}")
            assertTrue(telemetry.throttlePercent in 0.0..100.0, "throttle out of range: ${telemetry.throttlePercent}")
            assertTrue(telemetry.brakePercent in 0.0..100.0, "brake out of range: ${telemetry.brakePercent}")
            assertTrue(
                telemetry.steeringAngleDeg in -210.0..210.0,
                "steering out of range: ${telemetry.steeringAngleDeg}",
            )
            assertTrue(telemetry.progress in 0f..1f, "progress out of range: ${telemetry.progress}")
            assertTrue(telemetry.distanceMeters >= 0.0, "distance must be non-negative")

            if (telemetry.brakePercent > 0.0) sawBraking = true
            if (telemetry.throttlePercent > 25.0) sawThrottle = true
            if (telemetry.steeringAngleDeg < -30.0) sawLeftTurn = true
            if (telemetry.steeringAngleDeg > 30.0) sawRightTurn = true
        }

        assertTrue(sawBraking, "expected braking intervals during deceleration")
        assertTrue(sawThrottle, "expected throttle intervals during acceleration")
        assertTrue(sawLeftTurn && sawRightTurn, "expected both left and right cornering")
    }

    @Test
    fun progressStaysInUnitRangeAndIncreasesAcrossLoop() {
        var previousProgress = -1f
        for (elapsed in 0L until SimulatorDrive.loopMillis step 500L) {
            val telemetry = SimulatorDrive.telemetryAt(elapsed)
            assertTrue(telemetry.progress in 0f..1f)
            assertTrue(
                telemetry.progress > previousProgress,
                "expected progress to increase at $elapsed ms (${telemetry.progress} <= $previousProgress)",
            )
            previousProgress = telemetry.progress
        }

        val wrapped = SimulatorDrive.telemetryAt(SimulatorDrive.loopMillis)
        assertEquals(0f, wrapped.progress)
        assertTrue(wrapped.distanceMeters > 0.0)
    }

    @Test
    fun frameForMatchesTelemetryValues() {
        val telemetry = SimulatorDrive.telemetryAt(7_500L)
        val frame = SimulatorDrive.frameFor(telemetry, tMs = 9_999L)

        assertEquals(9_999L, frame.tMs)
        assertEquals(telemetry.elapsedMillis, frame.elapsedMs)
        assertEquals(telemetry.speedKph, frame.speedKph)
        assertEquals(telemetry.rpm, frame.rpm)
        assertEquals(telemetry.steeringAngleDeg, frame.steeringAngleDeg)
        assertEquals(telemetry.throttlePercent, frame.throttlePercent)
        assertEquals(telemetry.throttlePercent, frame.accelPedalPercent)
        assertEquals(telemetry.brakePercent, frame.brakePercent)
        assertEquals(telemetry.progress, frame.progress)
        assertEquals(telemetry.distanceMeters, frame.distanceMeters)
        assertEquals(telemetry.gear, frame.gear)
        assertFalse(frame.held)
        assertTrue(frame.index in SimulatorDrive.route.indices)
        assertTrue(frame.lat in 37.52..37.53)
        assertTrue(frame.lon in 126.92..126.94)
    }

    @Test
    fun theScriptedDriveShiftsThroughTheGearsAndIdlesInNeutral() {
        val gears = mutableSetOf<Int>()
        for (elapsed in 0L until SimulatorDrive.loopMillis step 250L) {
            val telemetry = SimulatorDrive.telemetryAt(elapsed)
            assertTrue(telemetry.gear in 0..6, "gear out of range: ${telemetry.gear}")
            // Neutral only below walking pace; every forward gear is a real speed band.
            if (telemetry.speedKph < 3.0) assertEquals(0, telemetry.gear) else assertTrue(telemetry.gear > 0)
            gears += telemetry.gear
        }
        assertTrue(gears.contains(0), "the lap must pass through a stop")
        assertTrue(gears.size >= 4, "expected several gears across the lap, got $gears")
    }

    @Test
    fun routeHasValidClosedSeoulCoordinatesAndIncreasingOffsets() {
        val route = SimulatorDrive.route
        assertTrue(route.size >= 2, "route must have at least two samples")
        assertTrue(route.size in 40..50, "expected ~45 samples, got ${route.size}")

        var previousOffset = -1L
        for (sample in route) {
            assertTrue(sample.offsetMillis > previousOffset, "offsets must strictly increase")
            assertTrue(sample.lat in 37.52..37.53, "lat outside Seoul riverside block: ${sample.lat}")
            assertTrue(sample.lon in 126.92..126.94, "lon outside Seoul riverside block: ${sample.lon}")
            previousOffset = sample.offsetMillis
        }

        assertEquals(0L, route.first().offsetMillis)
        assertEquals(route.first().lat, route.last().lat)
        assertEquals(route.first().lon, route.last().lon)
    }
}
