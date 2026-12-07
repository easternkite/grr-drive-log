package com.easternkite.grrdrivelog.overlay.render

import com.easternkite.grrdrivelog.core.DriveSample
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
    ): MapBackdropConfig = MapBackdropConfig(
        style = "dark_all",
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
    fun identicalSmallPlaceholderTilesAreRejected() {
        val watermark = solidPng(512, Color(20, 20, 20))
        val logs = mutableListOf<String>()
        val loader = CartoMapBackdropLoader(
            config = config(),
            fetcher = { watermark },
            logger = { logs += it },
        )

        assertNull(loader.prepare(route(), 200, 204))
        assertTrue(logs.any { it.contains("placeholder") }, "logs: $logs")

        // A provider placeholder must never reach the tile cache, where it would poison a later run
        // that does carry a working key.
        val cachedFiles = Files.walk(cacheDirectory).use { stream ->
            stream.filter { Files.isRegularFile(it) }.toList()
        }
        assertTrue(cachedFiles.isEmpty(), "placeholder tiles were cached: $cachedFiles")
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
    fun routeBoundsPadTheBoxAndFitZoomStaysInRange() {
        val bounds = assertNotNull(routeBounds(route()))
        assertTrue(bounds.minLon < 127.0000)
        assertTrue(bounds.maxLon > 127.0011)
        assertTrue(bounds.minLat < 37.5000)

        val zoom = fitZoom(bounds, cardPx = 204)
        assertTrue(zoom in MIN_ZOOM..MAX_ZOOM, "zoom=$zoom")
        assertNotNull(tileRange(bounds, zoom))
    }

    @Test
    fun aStandstillStillGetsAUsableView() {
        val parked = listOf(
            DriveSample(offsetMillis = 0L, lat = 37.5, lon = 127.0),
            DriveSample(offsetMillis = 1_000L, lat = 37.5, lon = 127.0),
        )
        val bounds = assertNotNull(routeBounds(parked))
        assertTrue(bounds.lonSpan > 0.0)
        assertTrue(bounds.latSpan > 0.0)
    }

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
