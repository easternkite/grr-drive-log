package com.easternkite.grrdrivelog.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrackTest {
    private fun sample(offset: Long, lat: Double, lon: Double, kph: Double? = null) =
        DriveSample(offsetMillis = offset, lat = lat, lon = lon, speedKph = kph)

    @Test
    fun haversineMatchesKnownCityDistance() {
        val distance = haversineMeters(37.5665, 126.9780, 37.5720, 126.9769)
        assertEquals(619.2, distance, absoluteTolerance = 1.0)
    }

    @Test
    fun bearingCardinalDirections() {
        assertEquals(0.0, initialBearingDegrees(37.0, 127.0, 38.0, 127.0), absoluteTolerance = 0.01)
        assertEquals(90.0, initialBearingDegrees(37.0, 127.0, 37.0, 128.0), absoluteTolerance = 0.5)
        assertEquals(180.0, initialBearingDegrees(38.0, 127.0, 37.0, 127.0), absoluteTolerance = 0.01)
    }

    @Test
    fun cumulativeDistanceEndsAtTotalAndFlagsGaps() {
        val samples = listOf(
            sample(0, 37.5000, 127.0000),
            sample(1_000, 37.5010, 127.0000),
            sample(2_000, 37.5020, 127.0000),
            sample(120_000, 37.5030, 127.0000),
        )
        val track = TrackDistance.of(samples, gapMillis = 30_000)
        assertEquals(4, track.cumulativeMeters.size)
        assertEquals(track.totalMeters, track.cumulativeMeters.last(), absoluteTolerance = 0.0001)
        assertEquals(1, track.gapCount)
        assertTrue(track.totalMeters > 300.0)
    }

    @Test
    fun stationaryJitterAddsNoDistance() {
        val samples = (0 until 20).map { index ->
            val latitude = if (index % 2 == 0) 37.500044 else 37.499956
            sample(index * 1_000L, latitude, 127.0000, kph = 0.0)
        }

        val track = TrackDistance.of(samples)

        assertEquals(0.0, track.totalMeters, absoluteTolerance = 0.001)
        assertTrue(track.cumulativeMeters.all { it == 0.0 })
    }

    @Test
    fun movingLegKeepsDistance() {
        val previous = sample(0, 37.5000, 127.0000, kph = 40.0)
        val current = sample(1_000, 37.5010, 127.0000, kph = 40.0)

        val distance = legDistanceMeters(previous, current)

        assertTrue(distance > 100.0, "distance $distance")
    }

    @Test
    fun statsComputeDistanceDurationAndSpeeds() {
        val samples = listOf(
            sample(0, 37.5000, 127.0000, kph = 0.0),
            sample(1_000, 37.5010, 127.0000, kph = 40.0),
            sample(2_000, 37.5020, 127.0000, kph = 80.0),
            sample(3_000, 37.5030, 127.0000, kph = 80.0),
        )
        val stats = DriveStats.of(samples)
        assertEquals(4, stats.sampleCount)
        assertEquals(3_000L, stats.durationMillis)
        assertEquals(80.0, stats.maxSpeedKph, absoluteTolerance = 0.001)
        // 3 legs of ~111.2 m = 333.6 m in 3 s -> 400.3 km/h average (synthetic, checks the formula).
        assertTrue(abs(stats.averageSpeedKph - 400.0) < 5.0, "average was ${stats.averageSpeedKph}")
        assertEquals(3_000L, stats.movingDurationMillis)
    }

    @Test
    fun emptySamplesGiveEmptyStats() {
        assertEquals(DriveStats.EMPTY, DriveStats.of(emptyList()))
        assertEquals(TrackDistance.EMPTY, TrackDistance.of(emptyList()))
    }

    @Test
    fun effectiveBearingPrefersGpsThenLegThenPreviousBearing() {
        val a = DriveSample(0, 37.0000, 127.0000)
        val b = DriveSample(1_000, 37.0010, 127.0000)
        assertEquals(0.0, b.effectiveBearingDegrees(previous = a)!!, absoluteTolerance = 0.5)
        assertNull(a.effectiveBearingDegrees(previous = null))
        val withBearing = b.copy(bearingDegrees = 271.5)
        assertEquals(271.5, withBearing.effectiveBearingDegrees(previous = a)!!, absoluteTolerance = 0.001)
    }
}
