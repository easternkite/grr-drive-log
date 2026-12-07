package com.easternkite.grrdrivelog.overlay.render

import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.SessionMeta
import com.easternkite.grrdrivelog.overlay.FollowMapDefaults
import com.easternkite.grrdrivelog.overlay.GeoBox
import com.easternkite.grrdrivelog.overlay.bestCoveringIndex
import com.easternkite.grrdrivelog.overlay.followViewBox
import com.easternkite.grrdrivelog.overlay.mercatorY
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FollowMapBackdropTest {
    private lateinit var cacheDirectory: Path

    @BeforeTest
    fun setUp() {
        cacheDirectory = createTempDirectory("grr-follow-cache")
    }

    @AfterTest
    fun tearDown() {
        cacheDirectory.toFile().deleteRecursively()
    }

    private fun config(apiKey: String? = "test-key"): MapBackdropConfig = MapBackdropConfig(
        provider = MapBackdropProvider.Mapbox,
        apiKey = apiKey,
        cacheDirectory = cacheDirectory,
        timeoutMillis = 50,
    )

    /** A fetcher that answers every request with a valid @2x static image and counts the calls. */
    private class CountingFetcher(
        private val body: ByteArray = staticImage(),
        val failAll: Boolean = false,
    ) : MapTileFetcher {
        val urls = mutableListOf<String>()

        override fun fetch(url: String): ByteArray? {
            urls += url
            return if (failAll) null else body
        }
    }

    private fun route(times: Int = 3): List<DriveSample> = List(times) { index ->
        DriveSample(
            offsetMillis = index * 1_000L,
            lat = 37.5000 + index * 0.00002,
            lon = 127.0000 + index * 0.00002,
            speedKph = 40.0,
        )
    }

    @Test
    fun theFirstRunFetchesOneTileForAStillAndTheSecondRunFetchesNothing() {
        val first = CountingFetcher()
        val prepared = prepareFollowMapBackdrop(config(), first, {}, route())
        assertNotNull(prepared)
        assertEquals(1, prepared.fetchedTiles)
        assertEquals(0, prepared.cachedTiles)
        assertEquals(1, first.urls.size)
        assertTrue(first.urls.single().startsWith("https://api.mapbox.com/styles/v1/mapbox/dark-v11/static/"))
        assertTrue(first.urls.single().endsWith("/640x640@2x?access_token=test-key&padding=0&logo=false&attribution=false"))

        val second = CountingFetcher()
        val again = prepareFollowMapBackdrop(config(), second, {}, route())
        assertNotNull(again)
        assertEquals(0, again.fetchedTiles, "a cached tile must not be requested again")
        assertEquals(1, again.cachedTiles)
        assertTrue(second.urls.isEmpty(), "the second run called the API: ${second.urls}")
    }

    @Test
    fun oneRequestIsMadePerCameraCellAlongTheDrive() {
        // Two fixes roughly 1 km apart fall in different 256 px cells at z16 (~480 m each).
        val samples = listOf(
            DriveSample(offsetMillis = 0L, lat = 37.5000, lon = 127.0000, speedKph = 40.0),
            DriveSample(offsetMillis = 1_000L, lat = 37.5090, lon = 127.0000, speedKph = 40.0),
        )
        val fetcher = CountingFetcher()
        val prepared = prepareFollowMapBackdrop(config(), fetcher, {}, samples)
        assertNotNull(prepared)
        assertTrue(
            fetcher.urls.size in 2..3,
            "expected two or three cells for a 1 km leg, got ${fetcher.urls.size}",
        )
        assertEquals(fetcher.urls.toSet().size, fetcher.urls.size, "the same cell was requested twice")
    }

    @Test
    fun aTileCoversTheWholeCardViewportEvenAtACellCorner() {
        val zoom = FollowMapDefaults.TILE_ZOOM
        val cell = cellOf(37.5, 127.0, zoom)
        val box = cellBox(cell)
        // Worst case: the car sits on the cell's south-east corner, so the card reaches as far as
        // it can from the image centre.
        val groundLat = pixelLat((cell.cellY + 1) * FOLLOW_CELL_CSS_PX, zoom)
        val groundLon = pixelLon((cell.cellX + 1) * FOLLOW_CELL_CSS_PX, zoom)
        val view = followViewBox(groundLat, groundLon, FollowViewBoxWidth, 200.0 / 204.0)
        assertTrue(box.maxLat >= view.maxLat, "the tile cuts the card at the north edge")
        assertTrue(box.minLat <= view.minLat, "the tile cuts the card at the south edge")
        assertTrue(box.minLon <= view.minLon, "the tile cuts the card at the west edge")
        assertTrue(box.maxLon >= view.maxLon, "the tile cuts the card at the east edge")
    }

    @Test
    fun aMissingKeyNeverTouchesTheNetwork() {
        val fetcher = CountingFetcher()
        val lines = mutableListOf<String>()
        assertNull(prepareFollowMapBackdrop(config(apiKey = null), fetcher, { lines += it }, route()))
        assertTrue(fetcher.urls.isEmpty())
        assertTrue(lines.any { "no API key" in it }, "expected a key log line, got $lines")
    }

    @Test
    fun aFailedOrNonImageResponseIsNotCached() {
        val failing = CountingFetcher(failAll = true)
        assertNull(prepareFollowMapBackdrop(config(), failing, {}, route()))

        val notAnImage = CountingFetcher(body = "{\"message\":\"Unauthorized\"}".toByteArray())
        assertNull(prepareFollowMapBackdrop(config(), notAnImage, {}, route()))

        val cachedFiles = Files.walk(cacheDirectory).use { stream ->
            stream.filter { Files.isRegularFile(it) }.toList()
        }
        assertTrue(cachedFiles.isEmpty(), "a failed tile was cached: $cachedFiles")
    }

    @Test
    fun theZoomIsCappedWhenTheCardWouldOutgrowTheImage() {
        // A 400 m card needs z15 or lower to stay inside one 640 px image at a cell corner; a 200 m
        // card fits at z16.
        assertEquals(15, maxFollowZoom(37.5, 400.0))
        assertEquals(16, maxFollowZoom(37.5, 200.0))

        val fetcher = CountingFetcher()
        val lines = mutableListOf<String>()
        val prepared = prepareFollowMapBackdrop(
            config().copy(zoom = 17),
            fetcher,
            { lines += it },
            route(),
            viewWidthMeters = 400.0,
        )
        assertNotNull(prepared)
        assertEquals(15, prepared.zoom)
        assertTrue(lines.any { "would leave" in it }, "expected a zoom-cap log line, got $lines")
    }

    @Test
    fun theCartoProviderFallsBackBecauseTheFollowCameraNeedsMapbox() {
        val fetcher = CountingFetcher()
        val lines = mutableListOf<String>()
        assertNull(
            prepareFollowMapBackdrop(
                MapBackdropConfig(
                    provider = MapBackdropProvider.Carto,
                    apiKey = "test-key",
                    cacheDirectory = cacheDirectory,
                ),
                fetcher,
                { lines += it },
                route(),
            ),
        )
        assertTrue(fetcher.urls.isEmpty())
        assertTrue(lines.any { "follow camera needs" in it }, "expected a provider log line, got $lines")
    }

    @Test
    fun theTilesKeepTheirMercatorBoxesSoTheRoadsLineUp() {
        val fetcher = CountingFetcher()
        val prepared = prepareFollowMapBackdrop(config(), fetcher, {}, route())
        assertNotNull(prepared)
        val tile = prepared.tiles.single()
        val spanX = (tile.box.maxLon - tile.box.minLon) * kotlin.math.PI / 180.0
        val spanY = mercatorY(tile.box.maxLat) - mercatorY(tile.box.minLat)
        // A 640 px square in a 512 px tile grid: the image is square in Mercator, so the roads are
        // not stretched under the track.
        assertTrue(kotlin.math.abs(spanX / spanY - 1.0) < 1e-6, "the tile is not a Mercator square")
    }

    private fun pixelLat(pixelY: Double, zoom: Int): Double {
        val world = 512.0 * (1 shl zoom)
        val norm = pixelY / world
        val y = (1.0 - 2.0 * norm) * kotlin.math.PI
        return (2.0 * kotlin.math.atan(kotlin.math.exp(y)) - kotlin.math.PI / 2.0) * 180.0 / kotlin.math.PI
    }

    private fun pixelLon(pixelX: Double, zoom: Int): Double {
        val world = 512.0 * (1 shl zoom)
        return pixelX / world * 360.0 - 180.0
    }

    @Test
    fun theTileIsChosenToCoverTheViewNotJustTheFix() {
        // Two neighbouring images both contain the fix; only one reaches past the card's edge, so
        // that one has to win or the card shows a blank band.
        val wide = GeoBox(37.490, 37.510, 126.990, 127.010)
        val narrow = GeoBox(37.499, 37.503, 126.999, 127.003)
        val view = followViewBox(37.5, 127.0, 400.0, 0.98)
        assertEquals(1, listOf(narrow, wide).bestCoveringIndex(view))
        // With no full cover, the widest overlap wins.
        val wideNorth = GeoBox(37.4970, 37.5005, 126.9970, 127.0020)
        val tallWest = GeoBox(37.4970, 37.5030, 126.9980, 127.0000)
        assertEquals(0, listOf(wideNorth, tallWest).bestCoveringIndex(view))
        assertEquals(1, listOf(tallWest, wideNorth).bestCoveringIndex(view))
        // Nothing near the view: no tile, so the card keeps its plain fill.
        val elsewhere = followViewBox(37.6, 127.2, 400.0, 0.98)
        assertNull(listOf(narrow, wide).bestCoveringIndex(elsewhere))
    }

    @Test
    fun anOversizedMapViewFallsBackInsteadOfThrowing() {
        // A 5 km card cannot be covered by a 640 px image at any zoom in range: the cap drops below
        // the minimum zoom, which must clamp rather than build reversed bounds.
        val fetcher = CountingFetcher()
        val prepared = prepareFollowMapBackdrop(
            config(),
            fetcher,
            {},
            route(),
            viewWidthMeters = 20_000.0,
        )
        if (prepared != null) {
            assertTrue(prepared.zoom >= 12, "zoom fell below the supported range: ${prepared.zoom}")
        }
    }

    @Test
    fun aPreviewFetchesTheNearestFixEvenWhenNoneIsWithinTheMargin() {
        val log = DriveLog(
            session = SessionMeta(
                id = "20261207T000000-test",
                startedAtMillis = 1_765_000_000_000L,
                endedAtMillis = 1_765_000_010_000L,
            ),
            samples = listOf(
                DriveSample(offsetMillis = 0L, lat = 37.5, lon = 127.0, speedKph = 40.0),
                DriveSample(offsetMillis = 10_000L, lat = 37.51, lon = 127.01, speedKph = 40.0),
            ),
        )
        val preview = parseOverlayRenderOptions(
            arrayOf("--session", "drive.json", "--preview-png", "frame.png", "--preview-time", "5"),
        )
        val samples = followWindowSamples(preview, log)
        assertEquals(1, samples.size, "expected the nearest fix, got $samples")
    }

    @Test
    fun aPreviewTimeDefaultsToTheSampledWindowNotTheWholeLog() {
        val log = DriveLog(
            session = SessionMeta(
                id = "20261207T000001-test",
                startedAtMillis = 1_765_000_000_000L,
                endedAtMillis = 1_765_000_090_000L,
            ),
            samples = (0..90).map { second ->
                DriveSample(
                    offsetMillis = second * 1_000L,
                    lat = 37.5 + second * 1e-5,
                    lon = 127.0,
                    speedKph = 40.0,
                )
            },
        )
        // --start 0 --end 10 renders at t = 5 s, so the tiles must come from around 5 s even though
        // the log's own midpoint is 45 s.
        val options = parseOverlayRenderOptions(
            arrayOf(
                "--session", "drive.json", "--preview-png", "frame.png",
                "--start", "0", "--end", "10",
            ),
        )
        val samples = followWindowSamples(options, log)
        assertTrue(samples.isNotEmpty())
        assertTrue(
            samples.all { it.offsetMillis in 3_000L..7_000L },
            "tiles were prepared away from the rendered moment: ${samples.map { it.offsetMillis }}",
        )
    }

    private companion object {
        const val FollowViewBoxWidth = 400.0
    }
}

/** A valid Mapbox @2x static image body, so the loader's decode check passes. */
private fun staticImage(): ByteArray {
    val image = BufferedImage(1280, 1280, BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    try {
        graphics.color = Color(0x10, 0x14, 0x1A)
        graphics.fillRect(0, 0, 1280, 1280)
    } finally {
        graphics.dispose()
    }
    return ByteArrayOutputStream().use { buffer ->
        ImageIO.write(image, "png", buffer)
        buffer.toByteArray()
    }
}
