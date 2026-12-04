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
}
