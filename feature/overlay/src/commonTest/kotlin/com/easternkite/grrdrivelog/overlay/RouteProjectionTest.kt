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
        // Mercator puts the 37.5 midpoint a hair above the centre of a 37..38 span.
        assertClose(0.5015f, points[1].y, tolerance = 1e-3f)
        assertClose(inset, points[2].y)
    }

    @Test
    fun latitudeIsPlacedByMercatorSoTheCardMatchesTheMap() {
        // At 60 degrees north, 2 deg of longitude covers the same ground as 1 deg of latitude, and
        // Web Mercator draws exactly that as a square: the track and the roads under it agree.
        val inset = 0.10f
        val samples = listOf(
            sample(0L, 59.5, 10.0),
            sample(1_000L, 60.5, 12.0),
        )
        val points = normalizeRoute(samples, inset = inset)
        assertEquals(2, points.size)
        val spanX = points[1].x - points[0].x
        val spanY = points[0].y - points[1].y
        assertClose(1f - 2f * inset, spanY, tolerance = 1e-3f)
        assertClose(1f - 2f * inset, spanX, tolerance = 1e-3f)

        // A north-south span of the same Mercator height halves the ground width, so the card
        // stretches latitude rather than the longitude.
        val tall = normalizeRoute(listOf(sample(0L, 59.5, 10.0), sample(1_000L, 60.5, 10.0)), inset)
        assertClose(0f, tall[1].x - tall[0].x, tolerance = 1e-6f)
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

    @Test
    fun backdropBoxCoversTheWholeCardUnderTheSameProjection() {
        val samples = listOf(
            sample(0L, 37.50, 127.000),
            sample(1_000L, 37.52, 127.002),
        )
        val projection = normalizeProjection(samples)
        val backdrop = projection.backdropBox()

        // Every route fix keeps its position when the map image of the backdrop box is stretched
        // over the card: that is the whole point of sharing the frame.
        for (cardWidth in listOf(200f, 320f)) {
            val cardHeight = if (cardWidth == 200f) 204f else 320f
            for (sample in samples) {
                val onRoute = projection.project(sample.lat, sample.lon)
                val onImage = imagePosition(sample.lat, sample.lon, backdrop)
                assertClose(onRoute.x * cardWidth, onImage.x * cardWidth, tolerance = 0.5f)
                assertClose(onRoute.y * cardHeight, onImage.y * cardHeight, tolerance = 0.5f)
            }
        }
        // The box's own edges land on the card's edges.
        assertClose(0f, imagePosition(backdrop.maxLat, backdrop.minLon, backdrop).y)
        assertClose(1f, imagePosition(backdrop.minLat, backdrop.maxLon, backdrop).x)
        assertClose(1f, imagePosition(backdrop.minLat, backdrop.minLon, backdrop).y)
    }

    @Test
    fun anElongatedRouteKeepsItsShapeInsteadOfFillingTheCard() {
        // 0.02 deg north-south against 0.002 deg east-west: a stretch-to-fill backdrop would put the
        // start at x≈11 px of a 200 px card, while the track starts at ≈93 px.
        val samples = listOf(
            sample(0L, 37.50, 127.000),
            sample(1_000L, 37.52, 127.002),
        )
        val projection = normalizeProjection(samples)
        val points = normalizeRoute(samples)
        val cardWidth = 200f

        assertClose(93f, points[0].x * cardWidth, tolerance = 2f)
        // The backdrop box is wider than the route box, so the map image is zoomed out enough for
        // the track to stay where the projection puts it.
        val backdrop = projection.backdropBox()
        assertTrue(backdrop.lonSpan > samples[1].lon - samples[0].lon)
        assertTrue(backdrop.latSpan > samples[1].lat - samples[0].lat)
        assertTrue(
            projection.spanX / projection.spanY in 0.05..0.15,
            "the route must stay much taller than wide, got ${projection.spanX / projection.spanY}",
        )
    }

    @Test
    fun aParkedLogStillGetsAUsableFrame() {
        val parked = listOf(
            sample(0L, 37.5, 127.0),
            sample(1_000L, 37.5, 127.0),
        )
        val projection = normalizeProjection(parked)
        assertTrue(projection.isDegenerate)
        val backdrop = projection.backdropBox()
        assertTrue(backdrop.latSpan > 0.0)
        assertTrue(backdrop.lonSpan > 0.0)
        assertEquals(listOf(RoutePoint(0.5f, 0.5f)), normalizeRoute(parked))
    }

    @Test
    fun headingFollowsTheSegmentUnderTheMarker() {
        val samples = listOf(
            sample(0L, 37.50, 127.00),
            sample(1_000L, 37.51, 127.00), // due north
            sample(2_000L, 37.51, 127.01), // due east
        )
        assertClose(0f, routeHeadingDegrees(samples, 0f)!!, tolerance = 0.5f)
        assertClose(90f, routeHeadingDegrees(samples, 1f)!!, tolerance = 0.5f)
        assertClose(90f, routeHeadingDegrees(samples, 0.75f)!!, tolerance = 0.5f)
    }

    @Test
    fun headingIsNullWithoutASegment() {
        assertEquals(null, routeHeadingDegrees(emptyList(), 0f))
        assertEquals(
            null,
            routeHeadingDegrees(listOf(sample(0L, 37.5, 127.0)), 0f),
        )
        assertEquals(
            null,
            routeHeadingDegrees(
                listOf(sample(0L, 37.5, 127.0), sample(1_000L, 37.5, 127.0)),
                0f,
            ),
        )
    }

    @Test
    fun thePoiMarkerFitsInsideTheRouteInset() {
        // The marker is centred on the fix, so half of it has to fit in the inset the route leaves
        // at its endpoints — otherwise the car's nose is clipped at the end of a northbound drive.
        assertTrue(
            POI_MARKER_HEIGHT_FRACTION / 2f < DEFAULT_ROUTE_INSET,
            "marker ${POI_MARKER_HEIGHT_FRACTION} does not fit the ${DEFAULT_ROUTE_INSET} inset",
        )
    }

    @Test
    fun ringLabelsFollowTheRange() {
        assertEquals("1.0", ringLabelText(1.0))
        assertEquals("0.5", ringLabelText(0.5))
        assertEquals("0.25", ringLabelText(0.25))
        assertEquals("0.05", ringLabelText(0.05))
        assertEquals("1.5", ringLabelText(1.5))
    }

    private fun normalizeProjection(samples: List<DriveSample>): RouteProjection =
        requireNotNull(routeProjection(samples))

    /** Where the backdrop image of [box] puts a fix, in unit coordinates (Mercator, like the image). */
    private fun imagePosition(lat: Double, lon: Double, box: GeoBox): RoutePoint = RoutePoint(
        x = ((lon - box.minLon) / box.lonSpan).toFloat(),
        y = ((mercatorY(box.maxLat) - mercatorY(lat)) / (mercatorY(box.maxLat) - mercatorY(box.minLat)))
            .toFloat(),
    )

    private fun assertClose(expected: Float, actual: Float, tolerance: Float = 1e-4f) {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "Expected $expected ± $tolerance but got $actual",
        )
    }
}
