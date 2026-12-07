package com.easternkite.grrdrivelog.overlay.render

import com.easternkite.grrdrivelog.overlay.OverlayHudLayout
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OverlayRenderOptionsTest {
    @Test
    fun parsesDefaultsWithOutOnly() {
        val options = parseOverlayRenderOptions(
            arrayOf("--session", "drive.json", "--out", "hud.mov"),
        )
        assertEquals(Path.of("drive.json"), options.sessionPath)
        assertEquals(Path.of("hud.mov"), options.outputPath)
        assertNull(options.previewPngPath)
        assertNull(options.previewTimeMs)
        assertEquals(60, options.fps)
        assertEquals(0L, options.startMs)
        assertNull(options.endMs)
        assertEquals(1920, options.width)
        assertEquals(1080, options.height)
        assertEquals(OverlayHudLayout.Corner, options.layout)
        assertEquals("ffmpeg", options.ffmpegPath)
    }

    @Test
    fun allowsPreviewPngOnlyAndBothOutputsTogether() {
        val previewOnly = parseOverlayRenderOptions(
            arrayOf("--session", "drive.json", "--preview-png", "frame.png"),
        )
        assertNull(previewOnly.outputPath)
        assertEquals(Path.of("frame.png"), previewOnly.previewPngPath)

        val both = parseOverlayRenderOptions(
            arrayOf("--session", "drive.json", "--out", "hud.mov", "--preview-png", "frame.png"),
        )
        assertEquals(Path.of("hud.mov"), both.outputPath)
        assertEquals(Path.of("frame.png"), both.previewPngPath)
    }

    @Test
    fun rejectsMissingBothOutputs() {
        val error = assertFailsWith<IllegalArgumentException> {
            parseOverlayRenderOptions(arrayOf("--session", "drive.json"))
        }
        assertTrue(error.message.orEmpty().contains(OVERLAY_RENDER_USAGE))
    }

    @Test
    fun convertsSecondsFlagsToMilliseconds() {
        val options = parseOverlayRenderOptions(
            arrayOf(
                "--session", "drive.json",
                "--out", "hud.mov",
                "--preview-png", "frame.png",
                "--start", "12.5",
                "--end", "45.125",
                "--preview-time", "30.004",
            ),
        )
        assertEquals(12_500L, options.startMs)
        assertEquals(45_125L, options.endMs)
        assertEquals(30_004L, options.previewTimeMs)
    }

    @Test
    fun parsesBottomStripLayoutAndCustomDimensions() {
        val options = parseOverlayRenderOptions(
            arrayOf(
                "--session", "drive.json",
                "--out", "hud.mov",
                "--layout", "bottom-strip",
                "--width", "1280",
                "--height", "720",
                "--fps", "30",
                "--ffmpeg", "/usr/local/bin/ffmpeg",
            ),
        )
        assertEquals(OverlayHudLayout.BottomStrip, options.layout)
        assertEquals(1280, options.width)
        assertEquals(720, options.height)
        assertEquals(30, options.fps)
        assertEquals("/usr/local/bin/ffmpeg", options.ffmpegPath)
    }

    @Test
    fun rejectsUnknownFlagWithUsage() {
        val error = assertFailsWith<IllegalArgumentException> {
            parseOverlayRenderOptions(arrayOf("--session", "drive.json", "--out", "hud.mov", "--bogus"))
        }
        assertTrue(error.message.orEmpty().contains(OVERLAY_RENDER_USAGE))
    }

    @Test
    fun rejectsMissingSessionWithUsage() {
        val error = assertFailsWith<IllegalArgumentException> {
            parseOverlayRenderOptions(arrayOf("--out", "hud.mov"))
        }
        assertTrue(error.message.orEmpty().contains(OVERLAY_RENDER_USAGE))
    }

    @Test
    fun rejectsZeroAndOutOfRangeFps() {
        val zeroError = assertFailsWith<IllegalArgumentException> {
            parseOverlayRenderOptions(arrayOf("--session", "drive.json", "--out", "hud.mov", "--fps", "0"))
        }
        assertTrue(zeroError.message.orEmpty().contains(OVERLAY_RENDER_USAGE))

        val highError = assertFailsWith<IllegalArgumentException> {
            parseOverlayRenderOptions(arrayOf("--session", "drive.json", "--out", "hud.mov", "--fps", "241"))
        }
        assertTrue(highError.message.orEmpty().contains(OVERLAY_RENDER_USAGE))
    }

    @Test
    fun helpFlagThrowsHelpSentinel() {
        assertFailsWith<OverlayRenderHelpRequestedException> {
            parseOverlayRenderOptions(arrayOf("--help"))
        }
    }

    @Test
    fun parsesPodsLayoutAndItsAliases() {
        for (name in listOf("pods", "option-a", "twin-pods")) {
            val options = parseOverlayRenderOptions(
                arrayOf("--session", "drive.json", "--out", "hud.mov", "--layout", name),
                environment = emptyMap(),
            )
            assertEquals(OverlayHudLayout.Pods, options.layout, name)
        }
    }

    @Test
    fun mapBackdropDefaultsToNoneAndHasNoCredit() {
        val options = parseOverlayRenderOptions(
            arrayOf("--session", "drive.json", "--out", "hud.mov"),
            environment = emptyMap(),
        )
        assertEquals(MapBackdropMode.None, options.mapBackdrop)
        assertNull(options.mapImagePath)
        assertNull(options.mapApiKey)
        assertNull(options.mapStyle)
        assertNull(options.mapZoom)
        assertEquals(2, options.mapSupersample)
        assertNull(options.mapCredit)
    }

    @Test
    fun parsesCartoFlagsAndFallsBackToTheKeyEnvironmentVariable() {
        val options = parseOverlayRenderOptions(
            arrayOf(
                "--session", "drive.json",
                "--out", "hud.mov",
                "--layout", "pods",
                "--map-backdrop", "carto",
                "--map-style", "voyager",
                "--map-zoom", "16",
                "--map-supersample", "1",
                "--map-cache", "/tmp/grr-map",
            ),
            environment = mapOf(MAP_KEY_ENV to "env-key"),
        )
        assertEquals(MapBackdropMode.Carto, options.mapBackdrop)
        assertEquals("env-key", options.mapApiKey)
        assertEquals("voyager", options.mapStyle)
        assertEquals(16, options.mapZoom)
        assertEquals(1, options.mapSupersample)
        assertEquals(Path.of("/tmp/grr-map"), options.mapCacheDirectory)
        assertEquals("\u00a9 OpenStreetMap \u00a9 CARTO", options.mapCredit)

        val flagged = parseOverlayRenderOptions(
            arrayOf(
                "--session", "drive.json",
                "--preview-png", "frame.png",
                "--map-backdrop", "carto",
                "--map-key", "flag-key",
                "--map-zoom", "auto",
            ),
            environment = mapOf(MAP_KEY_ENV to "env-key"),
        )
        assertEquals("flag-key", flagged.mapApiKey)
        assertNull(flagged.mapZoom)
        assertEquals("GRR_MAP_KEY", MAP_KEY_ENV)
    }

    @Test
    fun parsesTheMapboxBackdropAndItsCredit() {
        val options = parseOverlayRenderOptions(
            arrayOf(
                "--session", "drive.json",
                "--preview-png", "frame.png",
                "--layout", "pods",
                "--map-backdrop", "mapbox",
            ),
            environment = mapOf(MAP_KEY_ENV to "pk.env"),
        )
        assertEquals(MapBackdropMode.Mapbox, options.mapBackdrop)
        assertEquals("pk.env", options.mapApiKey)
        // Blank style keeps the provider's own default (`dark-v11`).
        assertNull(options.mapStyle)
        assertEquals("\u00a9 Mapbox \u00a9 OpenStreetMap", options.mapCredit)
        assertEquals(
            "dark-v11",
            MapBackdropConfig(provider = MapBackdropProvider.Mapbox).resolvedStyle,
        )

        val styled = parseOverlayRenderOptions(
            arrayOf(
                "--session", "drive.json",
                "--preview-png", "frame.png",
                "--map-backdrop", "mapbox",
                "--map-style", "mapbox/satellite-streets-v12",
            ),
            environment = emptyMap(),
        )
        assertEquals("mapbox/satellite-streets-v12", styled.mapStyle)
    }

    @Test
    fun theRouteCardCameraDefaultsToFollowAndCanBeFittedOrWidened() {
        val defaults = parseOverlayRenderOptions(
            arrayOf("--session", "drive.json", "--preview-png", "frame.png"),
        )
        assertEquals(RouteCardCamera.Follow, defaults.mapCamera)
        assertEquals(400.0, defaults.mapViewMeters)

        val fitted = parseOverlayRenderOptions(
            arrayOf(
                "--session", "drive.json",
                "--preview-png", "frame.png",
                "--map-backdrop", "mapbox",
                "--map-camera", "fit",
                "--map-view", "650",
            ),
            environment = emptyMap(),
        )
        assertEquals(RouteCardCamera.Fit, fitted.mapCamera)
        assertEquals(650.0, fitted.mapViewMeters)

        val error = assertFailsWith<IllegalArgumentException> {
            parseOverlayRenderOptions(
                arrayOf(
                    "--session", "drive.json",
                    "--preview-png", "frame.png",
                    "--map-view", "5",
                ),
                environment = emptyMap(),
            )
        }
        assertTrue(error.message.orEmpty().contains("--map-view"))
    }

    @Test
    fun mapImageImpliesTheFileBackdropAndNeedsAFile() {
        val options = parseOverlayRenderOptions(
            arrayOf(
                "--session", "drive.json",
                "--preview-png", "frame.png",
                "--map-image", "basemap.png",
            ),
            environment = emptyMap(),
        )
        assertEquals(MapBackdropMode.File, options.mapBackdrop)
        assertEquals(Path.of("basemap.png"), options.mapImagePath)
        assertNull(options.mapCredit)

        val error = assertFailsWith<IllegalArgumentException> {
            parseOverlayRenderOptions(
                arrayOf("--session", "drive.json", "--out", "hud.mov", "--map-backdrop", "file"),
                environment = emptyMap(),
            )
        }
        assertTrue(error.message.orEmpty().contains("--map-image"))
    }

    @Test
    fun rejectsOutOfRangeMapFlags() {
        val zoomError = assertFailsWith<IllegalArgumentException> {
            parseOverlayRenderOptions(
                arrayOf("--session", "drive.json", "--out", "hud.mov", "--map-zoom", "22"),
                environment = emptyMap(),
            )
        }
        assertTrue(zoomError.message.orEmpty().contains(OVERLAY_RENDER_USAGE))

        val supersampleError = assertFailsWith<IllegalArgumentException> {
            parseOverlayRenderOptions(
                arrayOf("--session", "drive.json", "--out", "hud.mov", "--map-supersample", "3"),
                environment = emptyMap(),
            )
        }
        assertTrue(supersampleError.message.orEmpty().contains(OVERLAY_RENDER_USAGE))

        val unknownError = assertFailsWith<IllegalArgumentException> {
            parseOverlayRenderOptions(
                arrayOf("--session", "drive.json", "--out", "hud.mov", "--map-backdrop", "osm"),
                environment = emptyMap(),
            )
        }
        assertTrue(unknownError.message.orEmpty().contains(OVERLAY_RENDER_USAGE))
    }
}
