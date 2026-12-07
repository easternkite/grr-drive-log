package com.easternkite.grrdrivelog.overlay

import com.easternkite.grrdrivelog.core.DriveSample
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FollowCameraTest {
    private fun sample(t: Long, lat: Double, lon: Double): DriveSample =
        DriveSample(offsetMillis = t, lat = lat, lon = lon, speedKph = 48.0)

    private fun route(): List<DriveSample> = listOf(
        sample(0L, 37.5000, 127.0000),
        sample(1_000L, 37.5010, 127.0004),
        sample(2_000L, 37.5021, 127.0011),
        sample(3_000L, 37.5030, 127.0019),
        sample(4_000L, 37.5042, 127.0022),
    )

    /** Ground distance in metres between two fixes, by the haversine formula. */
    private fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val radius = 6_371_008.8
        val dLat = (lat2 - lat1) * PI / 180.0
        val dLon = (lon2 - lon1) * PI / 180.0
        val a = kotlin.math.sin(dLat / 2).let { it * it } +
            cos(lat1 * PI / 180.0) * cos(lat2 * PI / 180.0) * kotlin.math.sin(dLon / 2).let { it * it }
        return 2.0 * radius * kotlin.math.asin(kotlin.math.sqrt(a))
    }

    @Test
    fun theFixSitsAtTheCentreOfTheCamera() {
        val box = followViewBox(37.5, 127.0, 400.0, 200.0 / 204.0)
        val center = projectIntoBox(box, 37.5, 127.0)
        assertClose(0.5f, center.x)
        assertClose(0.5f, center.y)
    }

    @Test
    fun theCameraStaysNorthUpWhateverTheCarDoes() {
        // The view is built from the fix alone: there is no bearing input, so a northbound and a
        // southbound car both see north at the top. A fix to the north projects upward, one to the
        // east projects rightward, for every heading the log might carry.
        val box = followViewBox(37.5, 127.0, 400.0, 1.0)
        val north = projectIntoBox(box, 37.5005, 127.0)
        val east = projectIntoBox(box, 37.5, 127.0005)
        assertTrue(north.y < 0.5f, "a northern fix must be above the centre, got ${north.y}")
        assertClose(0.5f, north.x)
        assertTrue(east.x > 0.5f, "an eastern fix must be right of the centre, got ${east.x}")
        assertClose(0.5f, east.y)
        assertTrue(box.maxLat > 37.5 && box.minLat < 37.5)
        assertTrue(box.maxLon > 127.0 && box.minLon < 127.0)
    }

    @Test
    fun theCameraShowsTheRequestedGroundWidthAndKeepsTheCardAspect() {
        val viewWidthMeters = 400.0
        val box = followViewBox(37.5, 127.0, viewWidthMeters, 200.0 / 204.0)
        val width = metres(37.5, box.minLon, 37.5, box.maxLon)
        val height = metres(box.minLat, 127.0, box.maxLat, 127.0)
        assertTrue(
            abs(width - viewWidthMeters) < viewWidthMeters * 0.01,
            "expected ~$viewWidthMeters m across, got $width m",
        )
        assertTrue(
            abs(height - viewWidthMeters * 204.0 / 200.0) < viewWidthMeters * 0.01,
            "expected a 200:204 card aspect, got $height m for $width m",
        )
    }

    @Test
    fun aHigherLatitudeGetsTheSameGroundWidth() {
        // The half-span is converted with cos(latitude), so 60° N does not silently show half the
        // road of the same card in Seoul.
        val seoul = followViewBox(37.5, 127.0, 400.0, 1.0)
        val north = followViewBox(60.0, 25.0, 400.0, 1.0)
        val seoulWidth = metres(37.5, seoul.minLon, 37.5, seoul.maxLon)
        val northWidth = metres(60.0, north.minLon, 60.0, north.maxLon)
        assertTrue(abs(seoulWidth - northWidth) < 4.0, "widths differ: $seoulWidth vs $northWidth")
    }

    @Test
    fun theCardShowsOnlyTheRoadAhead() {
        val samples = route()
        val remaining = remainingRoute(samples, 2)
        assertEquals(3, remaining.size)
        assertEquals(samples[2], remaining.first())
        assertEquals(samples.last(), remaining.last())
        assertTrue(remaining.none { it.offsetMillis < 2_000L }, "a travelled sample leaked into the card")
    }

    @Test
    fun theRoadAheadIsEmptyOnlyPastTheEnd() {
        val samples = route()
        assertEquals(1, remainingRoute(samples, samples.lastIndex).size)
        assertEquals(samples.size, remainingRoute(samples, -5).size)
        assertEquals(1, remainingRoute(samples, 99).size)
        assertTrue(remainingRoute(emptyList(), 0).isEmpty())
    }

    @Test
    fun theCarIsMuchLargerOnTheChaseCameraThanOnTheInsetCard() {
        assertTrue(
            FOLLOW_POI_MARKER_HEIGHT_FRACTION >= 3f * POI_MARKER_HEIGHT_FRACTION,
            "the chase-camera car (${FOLLOW_POI_MARKER_HEIGHT_FRACTION}) is not much larger than " +
                "the inset one (${POI_MARKER_HEIGHT_FRACTION})",
        )
        // Centred, so half the marker must still fit in the card's height.
        assertTrue(FOLLOW_POI_MARKER_HEIGHT_FRACTION < 1f, "the marker would overflow the card")
    }

    @Test
    fun aFixOutsideTheBoxProjectsOutsideTheUnitSquare() {
        val box = followViewBox(37.5, 127.0, 400.0, 1.0)
        val farNorth = projectIntoBox(box, 37.6, 127.0)
        assertTrue(farNorth.y < 0f, "a fix beyond the northern edge must project above it")
    }

    @Test
    fun aViewAtTheMercatorLimitStaysValid() {
        // Web Mercator stops at ±85.05°; a card centred on the limit must still get a usable box
        // instead of one whose northern edge clamps back onto the centre.
        val box = followViewBox(MERCATOR_MAX_LAT, 0.0, 400.0, 1.0)
        assertTrue(box.maxLat <= MERCATOR_MAX_LAT + 1e-9, "the box pokes past the projection limit")
        assertTrue(box.minLat < box.maxLat, "the box collapsed")
        val center = projectIntoBox(box, MERCATOR_MAX_LAT, 0.0)
        assertClose(0.5f, center.x)
        assertTrue(center.y in 0.0f..1.0f, "the fix is not inside its own card: ${center.y}")
    }

    private fun assertClose(expected: Float, actual: Float, tolerance: Float = 1e-4f) {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "Expected $expected ± $tolerance but got $actual",
        )
    }
}
