package com.easternkite.grrdrivelog.overlay

import com.easternkite.grrdrivelog.core.DriveSample
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The card's half of the v0.2.24 `apx` work: a coarse fix is drawn but is not a measurement.
 *
 * The node renderer learned these five rules when `apx` was added (`interpolate.js` measures distance
 * and heading between trusted fixes, `scene.js` frames the track on them, `paint.js` breaks the stroke
 * at one and marks the marker). The card behind `OverlayFrameRenderer` and the app HUD read the same
 * logs, so it has to draw the same picture — this file pins the rules the projection can decide, and
 * [OverlayTimelineSamplerApproxTest] covers the distance/bearing half in `core:drivelog`.
 */
class RouteProjectionApproxTest {
    private fun trusted(t: Long, lat: Double, lon: Double): DriveSample =
        DriveSample(offsetMillis = t, lat = lat, lon = lon)

    private fun coarse(t: Long, lat: Double, lon: Double): DriveSample =
        DriveSample(offsetMillis = t, lat = lat, lon = lon, approx = true)

    @Test
    fun aCoarseFixDoesNotWidenTheFrame() {
        // A drive north with one tunnel fix four-and-a-half kilometres to the east: the frame must be
        // the trusted track's, or the track shrinks to a hairline inside a box the size of the block
        // the network guessed.
        val samples = listOf(
            trusted(0L, 37.5000, 127.0000),
            trusted(1_000L, 37.5100, 127.0000),
            coarse(2_000L, 37.5100, 127.0500),
        )

        val projection = assertNotNull(routeProjection(samples))
        assertEquals(127.0, projection.box.minLon, absoluteTolerance = 1e-9)
        assertEquals(127.0, projection.box.maxLon, absoluteTolerance = 1e-9)
        assertEquals(37.5, projection.box.minLat, absoluteTolerance = 1e-9)
        assertEquals(37.51, projection.box.maxLat, absoluteTolerance = 1e-9)
    }

    @Test
    fun aCoarseFixIsStillProjectedSoTheLineKeepsItsVertex() {
        val samples = listOf(
            trusted(0L, 37.5000, 127.0000),
            trusted(1_000L, 37.5100, 127.0000),
            coarse(2_000L, 37.5100, 127.0500),
        )

        val points = normalizeRoute(samples)

        // Every sample is drawn — dropping one would tear the line where the phone reported through a
        // tunnel — and the coarse one is flagged so the stroke can break there.
        assertEquals(listOf(false, false, true), points.map { point -> point.approx })
        assertTrue(points[2].x > 1f, "a coarse fix far off the frame projects outside it: ${points[2].x}")
    }

    @Test
    fun anAllCoarseRouteStillGetsAFrame() {
        // Nothing trusted to measure against: fall back to every fix rather than dividing by zero or
        // drawing nothing at all.
        val samples = listOf(
            coarse(0L, 37.5000, 127.0000),
            coarse(1_000L, 37.5100, 127.0100),
        )

        val projection = assertNotNull(routeProjection(samples))
        assertFalse(projection.isDegenerate)
        val points = normalizeRoute(samples)
        assertEquals(2, points.size)
        points.forEach { point ->
            assertTrue(point.x in 0f..1f && point.y in 0f..1f, "inside the card: $point")
        }
    }

    @Test
    fun aCoarseFixBreaksTheStroke() {
        // trusted, trusted, coarse, trusted, trusted: two runs, and nothing drawn across the gap.
        val points = listOf(
            RoutePoint(0.0f, 0.0f),
            RoutePoint(0.1f, 0.1f),
            RoutePoint(0.5f, 0.2f, approx = true),
            RoutePoint(0.8f, 0.3f),
            RoutePoint(0.9f, 0.4f),
        )

        assertEquals(listOf(0..1, 3..4), routeRuns(points))
    }

    @Test
    fun aLoneTrustedPointBetweenTwoCoarseFixesIsNotALine() {
        // One vertex between two guesses would draw a segment that is entirely invented.
        val points = listOf(
            RoutePoint(0.0f, 0.0f),
            RoutePoint(0.5f, 0.1f, approx = true),
            RoutePoint(0.9f, 0.2f),
        )

        assertEquals(emptyList(), routeRuns(points))
        assertEquals(emptyList(), routeRuns(emptyList()))
    }

    @Test
    fun theTravelledPartIsCutFromTheSameRuns() {
        // The travelled line is the same rule with the end at the marker: a coarse fix inside it is
        // still a gap, not a shortcut.
        val points = listOf(
            RoutePoint(0.0f, 0.0f),
            RoutePoint(0.1f, 0.1f),
            RoutePoint(0.5f, 0.2f, approx = true),
            RoutePoint(0.8f, 0.3f),
            RoutePoint(0.9f, 0.4f),
        )

        assertEquals(listOf(0..1), routeRuns(points, endIndex = 2))
        assertEquals(listOf(0..1), routeRuns(points, endIndex = 3))
    }

    @Test
    fun aHeadingIsNotDerivedFromACoarseFix() {
        // Due east, then a coarse fix placed due north of the last trusted one. Deriving the bearing
        // from the segment that touches it would turn the car in the tunnel.
        val samples = listOf(
            trusted(0L, 37.5000, 127.0000),
            trusted(1_000L, 37.5000, 127.0100),
            coarse(2_000L, 37.5300, 127.0100),
        )

        val atStart = assertNotNull(routeHeadingDegrees(samples, 0f))
        assertClose(90f, atStart)
        val atEnd = assertNotNull(routeHeadingDegrees(samples, 1f))
        assertClose(90f, atEnd)
    }

    @Test
    fun anAllCoarseRouteHasNoHeading() {
        val samples = listOf(
            coarse(0L, 37.5000, 127.0000),
            coarse(1_000L, 37.5100, 127.0100),
        )

        assertNull(routeHeadingDegrees(samples, 0f))
        assertNull(routeHeadingDegrees(samples, 0.5f))
        assertNull(routeHeadingDegrees(samples, 1f))
    }

    @Test
    fun aCoarseMarkerIsClampedToTheCard() {
        // The frame ignores the coarse fix, so a marker sitting on it projects outside the card and
        // would be clipped away — no car at all exactly where the position is least certain. The card
        // brings it back to the edge and the confidence ring, not the edge, says why.
        val samples = listOf(
            trusted(0L, 37.5000, 127.0000),
            trusted(1_000L, 37.5100, 127.0000),
            coarse(2_000L, 37.5100, 127.0500),
        )
        val marker = normalizeRoute(samples).last()
        assertTrue(marker.x > 1f, "the premise: a coarse marker can sit outside the card")

        val clamped = clampIntoCard(marker, marginX = 0.07f, marginY = 0.07f)

        assertEquals(0.93f, clamped.x, absoluteTolerance = 1e-6f)
        assertEquals(marker.y.coerceIn(0.07f, 0.93f), clamped.y, absoluteTolerance = 1e-6f)
        assertTrue(clamped.approx, "clamping must not turn a guess into a measurement")
    }

    @Test
    fun aMarkerInsideTheCardKeepsItsPlace() {
        val inside = RoutePoint(0.4f, 0.6f)

        assertEquals(inside, clampIntoCard(inside, marginX = 0.05f, marginY = 0.05f))
    }

    @Test
    fun aMarginWiderThanTheCardCentresInsteadOfFlipping() {
        // A marker taller than a very small card (a preview at a large font scale) must not come out
        // past the opposite edge: the low bound would cross the high one.
        val clamped = clampIntoCard(RoutePoint(0.9f, -4f), marginX = 0.8f, marginY = 0.8f)

        assertEquals(0.5f, clamped.x, absoluteTolerance = 1e-6f)
        assertEquals(0.5f, clamped.y, absoluteTolerance = 1e-6f)
    }

    // A due-east great-circle leg is not exactly 90° once the latitude difference counts, hence the
    // loose tolerance: what is being pinned is that the heading came from the trusted leg at all.
    private fun assertClose(expected: Float, actual: Float, tolerance: Float = 0.05f) {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "Expected $expected ± $tolerance but got $actual",
        )
    }
}
