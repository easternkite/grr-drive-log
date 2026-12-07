package com.easternkite.grrdrivelog.overlay.render

import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.overlay.GeoBox
import com.easternkite.grrdrivelog.overlay.mercatorY
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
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

class MapBackdropLoaderTest {
    private lateinit var cacheDirectory: Path

    @BeforeTest
    fun setUp() {
        cacheDirectory = createTempDirectory("grr-map-cache")
    }

    @AfterTest
    fun tearDown() {
        cacheDirectory.toFile().deleteRecursively()
    }

    private fun config(
        apiKey: String? = "test-key",
        supersample: Int = 1,
        zoom: Int? = null,
        provider: MapBackdropProvider = MapBackdropProvider.Carto,
        style: String = "",
    ): MapBackdropConfig = MapBackdropConfig(
        provider = provider,
        style = style,
        apiKey = apiKey,
        zoom = zoom,
        supersample = supersample,
        cacheDirectory = cacheDirectory,
        timeoutMillis = 50,
    )

    private fun route(): List<DriveSample> = listOf(
        DriveSample(offsetMillis = 0L, lat = 37.5000, lon = 127.0000, speedKph = 40.0),
        DriveSample(offsetMillis = 1_000L, lat = 37.5012, lon = 127.0011, speedKph = 45.0),
        DriveSample(offsetMillis = 2_000L, lat = 37.5020, lon = 127.0006, speedKph = 42.0),
    )

    /** The route CodeRabbit used: 0.03 deg square, where supersampling lands on 25 tiles at z15. */
    private fun wideRoute(): List<DriveSample> = listOf(
        DriveSample(offsetMillis = 0L, lat = 37.50, lon = 127.00, speedKph = 40.0),
        DriveSample(offsetMillis = 1_000L, lat = 37.53, lon = 127.03, speedKph = 40.0),
    )

    private fun cachedFiles(): List<Path> = Files.walk(cacheDirectory).use { stream ->
        stream.filter { Files.isRegularFile(it) }.toList()
    }

    /** Cache keys as written, with a forward slash on every host so the tile split works on Windows. */
    private fun cacheKey(path: Path): String = path.toString().replace('\\', '/')

    private fun tileFiles(): List<Path> = cachedFiles().filter { "/tiles/" in cacheKey(it) }

    private fun compositeFiles(): List<Path> = cachedFiles().filter { "/tiles/" !in cacheKey(it) }

    @Test
    fun missingKeyFallsBackToTheGridWithoutTouchingTheNetwork() {
        var fetches = 0
        val logs = mutableListOf<String>()
        val loader = CartoMapBackdropLoader(
            config = config(apiKey = null),
            fetcher = { fetches += 1; null },
            logger = { logs += it },
        )

        assertNull(loader.prepare(route(), 200, 204))
        assertEquals(0, fetches)
        assertTrue(logs.any { it.contains("no API key") }, "logs: $logs")
    }

    @Test
    fun failedTileFetchFallsBackToTheGrid() {
        val logs = mutableListOf<String>()
        val loader = CartoMapBackdropLoader(
            config = config(),
            fetcher = { null },
            logger = { logs += it },
        )

        assertNull(loader.prepare(route(), 200, 204))
        assertTrue(logs.any { it.contains("unavailable") }, "logs: $logs")
    }

    @Test
    fun theProviderWatermarkIsRejectedAndNeverCached() {
        // CARTO answers a key-less request with one 256×256 panel reading "API KEY REQUIRED".
        val watermark = solidPng(256, Color(38, 38, 38))
        val logs = mutableListOf<String>()
        val loader = CartoMapBackdropLoader(
            config = config(),
            fetcher = { watermark },
            logger = { logs += it },
        )

        assertNull(loader.prepare(route(), 200, 204))
        assertTrue(logs.any { it.contains("unavailable") }, "logs: $logs")

        // A provider placeholder must never reach the tile cache, where it would poison a later run
        // that does carry a working key.
        assertTrue(tileFiles().isEmpty(), "placeholder tiles were cached: ${tileFiles()}")
    }

    @Test
    fun aWatermarkInAMixedCachedAndFetchedSetIsRejected() {
        // First run: every tile is real and distinct, so all of them reach the tile cache.
        var color = 0
        val seed = CartoMapBackdropLoader(
            config = config(),
            fetcher = { color += 1; solidPng(512, Color(60 + color * 3, 70, 90)) },
            logger = {},
        )
        assertNotNull(seed.prepare(route(), 200, 204))
        val cachedTiles = tileFiles()
        assertTrue(cachedTiles.size >= 4, "expected a multi-tile route, got $cachedTiles")

        // A later render drops two cached tiles and the provider answers those with its watermark.
        cachedTiles.take(2).forEach { Files.delete(it) }
        val watermark = solidPng(256, Color(38, 38, 38))
        val logs = mutableListOf<String>()
        val loader = CartoMapBackdropLoader(
            config = config(),
            fetcher = { watermark },
            logger = { logs += it },
        )

        // A different card size keeps the same tiles but asks for a new composite, so the run goes
        // through the tile path instead of the seed's cached image.
        assertNull(loader.prepare(route(), 200, 206))
        assertTrue(logs.any { it.contains("unavailable") }, "logs: $logs")
        // The watermark never became a cache entry, and the real cached tiles stay usable.
        assertEquals(cachedTiles.size - 2, tileFiles().size)
        assertTrue(tileFiles().none { Files.readAllBytes(it).contentEquals(watermark) })
        assertEquals(1, compositeFiles().size, "a rejected preparation must not cache a composite")
    }

    @Test
    fun twoIdenticalValidTilesDoNotCostTheRouteItsMap() {
        // Plain water renders to the same bytes for two neighbouring tiles; that is not a watermark.
        val loader = CartoMapBackdropLoader(
            config = config(),
            fetcher = { solidPng(512, Color(11, 22, 38)) },
            logger = {},
        )

        assertNotNull(loader.prepare(route(), 200, 204))
    }

    @Test
    fun anUndecodableTileFallsBackInsteadOfCachingAPartialMap() {
        val logs = mutableListOf<String>()
        val loader = CartoMapBackdropLoader(
            config = config(),
            fetcher = { "<html>rate limited</html>".toByteArray() },
            logger = { logs += it },
        )

        assertNull(loader.prepare(route(), 200, 204))
        assertTrue(tileFiles().isEmpty(), "an undecodable payload was cached: ${tileFiles()}")
        assertTrue(compositeFiles().isEmpty())
    }

    @Test
    fun anInvalidCompositeCacheEntryIsRebuilt() {
        var fetches = 0
        val loader = CartoMapBackdropLoader(
            config = config(),
            fetcher = { fetches += 1; solidPng(512, Color(40 + fetches % 100, 80, 120)) },
            logger = {},
        )
        assertNotNull(loader.prepare(route(), 200, 204))
        val composite = compositeFiles().single()
        // An interrupted write leaves a nonempty but undecodable file behind.
        Files.write(composite, byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3))

        val rebuilt = assertNotNull(loader.prepare(route(), 200, 204))
        assertTrue(!rebuilt.fromCache, "the broken cache file was served as a hit")
        val image = ImageIO.read(ByteArrayInputStream(rebuilt.pngBytes))
        assertEquals(200, image.width)
        assertEquals(204, image.height)
    }

    @Test
    fun automaticZoomDropsALevelBeforeTheGridFallback() {
        // A 1200 px card (4× the route card) makes the fit zoom and its supersampled step straddle
        // the tile budget: the fit needs 9 tiles, one step up needs 30.
        val box = routeBox(wideRoute())
        val fit = fitZoom(box, 1200)
        assertEquals(9, tileRange(box, fit)?.count, "fit zoom $fit")
        assertNull(tileRange(box, fit + 1))

        val logs = mutableListOf<String>()
        var color = 0
        val loader = CartoMapBackdropLoader(
            config = config(supersample = 2),
            // Distinct tiles, so only the zoom path is under test here.
            fetcher = { color += 1; solidPng(512, Color(70 + color, 90, 110)) },
            logger = { logs += it },
        )
        val loaded = assertNotNull(loader.prepare(wideRoute(), 1200, 1200))
        assertEquals(fit, loaded.zoom, "auto zoom should have stepped down to z$fit, logs: $logs")
        assertTrue(loaded.tileCount <= MAX_TILES, "tiles=${loaded.tileCount}")
    }

    @Test
    fun anExplicitZoomIsKeptAndFallsBackWhenItIsTooWide() {
        val logs = mutableListOf<String>()
        val loader = CartoMapBackdropLoader(
            config = config(zoom = 15),
            fetcher = { solidPng(512, Color(70, 90, 110)) },
            logger = { logs += it },
        )
        assertNull(tileRange(routeBox(wideRoute()), 15))
        assertNull(loader.prepare(wideRoute(), 320, 320))
        assertTrue(logs.any { it.contains("grid fallback") }, "logs: $logs")
    }

    @Test
    fun aBoxSpanningHalfTheWorldIsRejectedWithoutOverflowing() {
        val world = GeoBox(minLat = -50.0, maxLat = 50.0, minLon = -90.0, maxLon = 90.0)
        // 73402 × 49444 tiles: the Int product wraps negative, the Long comparison does not.
        assertNull(tileRange(world, 17))

        var fetches = 0
        val loader = CartoMapBackdropLoader(
            config = config(),
            fetcher = { fetches += 1; solidPng(512, Color(80, 80, 80)) },
            logger = {},
        )
        val samples = listOf(
            DriveSample(offsetMillis = 0L, lat = -50.0, lon = -90.0),
            DriveSample(offsetMillis = 1_000L, lat = 50.0, lon = 90.0),
        )
        assertNull(loader.prepare(samples, 320, 320))
        assertEquals(0, fetches)
    }

    @Test
    fun stitchedTilesProduceACardSizedImageAndAreCached() {
        var fetches = 0
        val loader = CartoMapBackdropLoader(
            config = config(supersample = 1),
            fetcher = {
                fetches += 1
                // Distinct colours per tile, so the placeholder detector must not trip.
                solidPng(512, Color(30 + (fetches * 7) % 200, 40, 60))
            },
            logger = {},
        )

        val loaded = assertNotNull(loader.prepare(route(), 200, 204))

        assertTrue(!loaded.fromCache)
        assertTrue(loaded.tileCount in 1..MAX_TILES, "tiles=${loaded.tileCount}")
        assertEquals(fetches, loaded.tileCount)
        val image = ImageIO.read(ByteArrayInputStream(loaded.pngBytes))
        assertEquals(200, image.width)
        assertEquals(204, image.height)

        // A second loader over the same cache must reuse the composite without any request.
        var secondFetches = 0
        val cachedLoader = CartoMapBackdropLoader(
            config = config(supersample = 1),
            fetcher = { secondFetches += 1; null },
            logger = {},
        )
        val cached = assertNotNull(cachedLoader.prepare(route(), 200, 204))

        assertTrue(cached.fromCache)
        assertEquals(0, secondFetches)
        assertEquals(loaded.pngBytes.size, cached.pngBytes.size)
    }

    @Test
    fun theCompositeCacheIsPartitionedPerKey() {
        var firstFetches = 0
        val loader = CartoMapBackdropLoader(
            config = config(supersample = 1),
            fetcher = {
                firstFetches += 1
                solidPng(512, Color(60, 60, 90 + firstFetches))
            },
            logger = {},
        )
        assertNotNull(loader.prepare(route(), 200, 204))

        // The cache path carries a key fingerprint, so a key-less run must not pick up another
        // key's imagery (it falls back to the grid instead).
        val noKeyLoader = CartoMapBackdropLoader(
            config = config(apiKey = null, supersample = 1),
            fetcher = { null },
            logger = {},
        )
        assertNull(noKeyLoader.prepare(route(), 200, 204))

        // Reusing the same key and cache hits the composite with no network at all.
        var fetches = 0
        val sameKeyLoader = CartoMapBackdropLoader(
            config = config(supersample = 1),
            fetcher = { fetches += 1; null },
            logger = {},
        )
        val cached = assertNotNull(sameKeyLoader.prepare(route(), 200, 204))
        assertTrue(cached.fromCache)
        assertEquals(0, fetches)
    }

    @Test
    fun theBackdropBoxHoldsTheRouteAndFitsTheZoomRange() {
        val box = routeBox(route())
        val projection = com.easternkite.grrdrivelog.overlay.routeProjection(route())
        val routeBox = projection!!.box
        assertTrue(box.minLon <= routeBox.minLon)
        assertTrue(box.maxLon >= routeBox.maxLon)
        assertTrue(box.minLat <= routeBox.minLat)
        assertTrue(box.maxLat >= routeBox.maxLat)
        // The box is what the card stretches over the whole image, so both axes fill the card and
        // their Mercator spans are equal (the image is Web Mercator).
        val mercatorSpan = mercatorY(box.maxLat) - mercatorY(box.minLat)
        assertEquals(
            mercatorSpan,
            box.lonSpan * Math.PI / 180.0,
            absoluteTolerance = mercatorSpan * 0.001,
        )

        val zoom = fitZoom(box, cardPx = 204)
        assertTrue(zoom in MIN_ZOOM..MAX_ZOOM, "zoom=$zoom")
        assertNotNull(tileRange(box, zoom))
    }

    @Test
    fun aStandstillStillGetsAUsableView() {
        val parked = listOf(
            DriveSample(offsetMillis = 0L, lat = 37.5, lon = 127.0),
            DriveSample(offsetMillis = 1_000L, lat = 37.5, lon = 127.0),
        )
        val box = routeBox(parked)
        assertTrue(box.lonSpan > 0.0)
        assertTrue(box.latSpan > 0.0)

        var color = 0
        val loader = CartoMapBackdropLoader(
            config = config(),
            fetcher = { color += 1; solidPng(512, Color(50 + color, 60, 70)) },
            logger = {},
        )
        assertNotNull(loader.prepare(parked, 200, 204))
    }

    @Test
    fun mapboxRequestsTheCardBoxAsOneStaticImage() {
        val box = routeBox(route())
        val (width, height) = mapboxImageSize(box)
        assertEquals(width.toDouble(), height.toDouble(), absoluteTolerance = 2.0)

        val requested = mutableListOf<String>()
        val png = solidPng(640, Color(24, 28, 34))
        val loader = MapboxStaticBackdropLoader(
            config = config(provider = MapBackdropProvider.Mapbox, apiKey = "pk.test-token"),
            fetcher = { url -> requested += url; png },
            logger = {},
        )

        val loaded = assertNotNull(loader.prepare(route(), 200, 204))
        assertTrue(!loaded.fromCache)
        assertEquals(1, loaded.tileCount)
        assertEquals(1, requested.size)
        val url = requested.single()
        assertTrue(url.startsWith("https://api.mapbox.com/styles/v1/mapbox/dark-v11/static/"), url)
        assertTrue(url.contains("/${width}x$height@2x?"), url)
        assertTrue(url.contains("access_token=pk.test-token"), url)
        assertTrue(url.contains("padding=0"), url)
        // The bbox is [minLon,minLat,maxLon,maxLat], percent-encoded brackets included.
        assertTrue(url.contains("/%5B"), url)
        val bbox = url.substringAfter("/static/").substringBefore("/")
            .removePrefix("%5B")
            .removeSuffix("%5D")
        val (minLon, minLat, maxLon, maxLat) = bbox.split(",").map { it.toDouble() }
        assertEquals(box.minLon, minLon, absoluteTolerance = 1e-4)
        assertEquals(box.minLat, minLat, absoluteTolerance = 1e-4)
        assertEquals(box.maxLon, maxLon, absoluteTolerance = 1e-4)
        assertEquals(box.maxLat, maxLat, absoluteTolerance = 1e-4)
        val image = ImageIO.read(ByteArrayInputStream(loaded.pngBytes))
        assertEquals(200, image.width)
        assertEquals(204, image.height)

        // A second run over the same cache must not touch the network.
        var refetches = 0
        val cached = assertNotNull(
            MapboxStaticBackdropLoader(
                config = config(provider = MapBackdropProvider.Mapbox, apiKey = "pk.test-token"),
                fetcher = { refetches += 1; null },
                logger = {},
            ).prepare(route(), 200, 204),
        )
        assertTrue(cached.fromCache)
        assertEquals(0, refetches)
    }

    @Test
    fun mapboxHonoursACustomStyleIdAndNeedsAKey() {
        val box = routeBox(route())
        val custom = mapboxStaticUrl("owner/custom-style", "pk.x", box, 640, 640)
        assertTrue(custom.startsWith("https://api.mapbox.com/styles/v1/owner/custom-style/static/"), custom)

        var fetches = 0
        val loader = MapboxStaticBackdropLoader(
            config = config(provider = MapBackdropProvider.Mapbox, apiKey = null),
            fetcher = { fetches += 1; null },
            logger = {},
        )
        assertNull(loader.prepare(route(), 200, 204))
        assertEquals(0, fetches)
    }

    @Test
    fun aMapboxErrorBodyFallsBackToTheGrid() {
        val logs = mutableListOf<String>()
        val loader = MapboxStaticBackdropLoader(
            config = config(provider = MapBackdropProvider.Mapbox),
            fetcher = { "{\"message\":\"Not Authorized - Invalid Token\"}".toByteArray() },
            logger = { logs += it },
        )

        assertNull(loader.prepare(route(), 200, 204))
        assertTrue(logs.any { it.contains("not an image") }, "logs: $logs")
        assertTrue(compositeFiles().isEmpty())
    }

    private fun routeBox(samples: List<DriveSample>): GeoBox =
        requireNotNull(com.easternkite.grrdrivelog.overlay.routeProjection(samples)).backdropBox()

    private fun solidPng(size: Int, color: Color): ByteArray {
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        try {
            graphics.color = color
            graphics.fillRect(0, 0, size, size)
        } finally {
            graphics.dispose()
        }
        return ByteArrayOutputStream().use { buffer ->
            ImageIO.write(image, "png", buffer)
            buffer.toByteArray()
        }
    }
}
