package com.easternkite.grrdrivelog.overlay

import com.easternkite.grrdrivelog.core.DriveSample
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RouteProjectionTest {
    private fun sample(t: Long, lat: Double, lon: Double): DriveSample =
        DriveSample(offsetMillis = t, lat = lat, lon = lon)

    @Test
    fun emptyListReturnsEmpty() {
        assertEquals(emptyList(), normalizeRoute(emptyList()))
    }

    @Test
    fun singlePointReturnsCenteredPoint() {
        val points = normalizeRoute(listOf(sample(0L, 37.52, 126.92)))
        assertEquals(listOf(RoutePoint(0.5f, 0.5f)), points)
    }

    @Test
    fun degenerateZeroSpanReturnsSingleCenteredPoint() {
        val samples = listOf(
            sample(0L, 37.52, 126.92),
            sample(1_000L, 37.52, 126.92),
            sample(2_000L, 37.52, 126.92),
        )
        assertEquals(listOf(RoutePoint(0.5f, 0.5f)), normalizeRoute(samples))
    }

    @Test
    fun northSouthLinePreservesAxesAndCentersX() {
        val inset = 0.06f
        val samples = listOf(
            sample(0L, 37.00, 127.00), // south -> bottom (1 - inset)
            sample(1_000L, 37.50, 127.00), // middle -> 0.5
            sample(2_000L, 38.00, 127.00), // north -> top (inset)
        )
        val points = normalizeRoute(samples, inset = inset)
        assertEquals(3, points.size)
        points.forEach { assertClose(0.5f, it.x) }
        assertClose(1f - inset, points[0].y)
        assertClose(0.5f, points[1].y)
        assertClose(inset, points[2].y)
    }

    @Test
    fun latitudeScalingPreservesMetricAspectRatio() {
        // At 60 degrees north, cos(60 deg) == 0.5, so 2 deg of longitude equals 1 deg of latitude.
        val inset = 0.10f
        val samples = listOf(
            sample(0L, 59.5, 10.0),
            sample(1_000L, 60.5, 12.0),
        )
        val points = normalizeRoute(samples, inset = inset)
        assertEquals(2, points.size)
        val spanX = points[1].x - points[0].x
        val spanY = points[0].y - points[1].y
        assertClose(1f - 2f * inset, spanX, tolerance = 1e-3f)
        assertClose(1f - 2f * inset, spanY, tolerance = 1e-3f)
    }

    @Test
    fun pointOrderStaysMonotonicAlongPath() {
        val samples = listOf(
            sample(0L, 37.55, 126.90),
            sample(1_000L, 37.54, 126.91),
            sample(2_000L, 37.53, 126.93),
            sample(3_000L, 37.51, 126.96),
            sample(4_000L, 37.50, 127.00),
        )
        val points = normalizeRoute(samples)
        assertEquals(samples.size, points.size)
        for (i in 1 until points.size) {
            assertTrue(points[i].x >= points[i - 1].x, "Expected monotonic x at index $i")
            assertTrue(points[i].y >= points[i - 1].y, "Expected monotonic y at index $i")
        }
    }

    private fun assertClose(expected: Float, actual: Float, tolerance: Float = 1e-4f) {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "Expected $expected ± $tolerance but got $actual",
        )
    }
}
