package com.easternkite.grrdrivelog.overlay.render

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RenderProgressTest {
    @Test
    fun reportsCountAndPercentOfTheWholeRender() {
        assertEquals("frame 0/1800 (0%)", formatRenderProgress(0, 1800, 0.0))
        assertEquals("frame 600/1800 (33%)", formatRenderProgress(600, 1800, 10.0).substringBefore(" eta"))
        assertEquals("frame 1800/1800 (100%)", formatRenderProgress(1800, 1800, 30.0))
    }

    @Test
    fun estimatesTheRemainingTimeFromTheAverageFrameCost() {
        // 600 frames in 10 s is 60 fps of wall clock, so 1200 frames left is another 20 s.
        assertEquals("frame 600/1800 (33%) eta 0:20", formatRenderProgress(600, 1800, 10.0))
        assertEquals("frame 300/2400 (12%) eta 1:10", formatRenderProgress(300, 2400, 10.0))
        assertEquals("frame 120/7200 (1%) eta 4:35:20", formatRenderProgress(120, 7200, 280.0))
    }

    @Test
    fun clampsOutOfRangeCountsAndOmitsTheEstimateWithoutARate() {
        assertEquals("frame 0/10 (0%)", formatRenderProgress(-5, 10, 1.0))
        assertEquals("frame 10/10 (100%)", formatRenderProgress(99, 10, 1.0))
        assertEquals("frame 0/0 (0%)", formatRenderProgress(0, 0, 1.0))
        assertEquals("frame 5/10 (50%)", formatRenderProgress(5, 10, 0.0))
        assertEquals("frame 5/10 (50%)", formatRenderProgress(5, 10, Double.NaN))
    }

    @Test
    fun clampNoticeSpeaksOnlyWhenATimeMoved() {
        assertNull(clampNotice("preview", 5_000L, 5_000L))
        assertEquals(
            "preview: 90000 ms is outside the render window, clamped to 61000 ms",
            clampNotice("preview", 90_000L, 61_000L),
        )
    }
}
