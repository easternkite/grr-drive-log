package com.easternkite.grrdrivelog.overlay.render

import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.SessionMeta
import com.easternkite.grrdrivelog.overlay.OverlayHudLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OverlayFrameRendererTest {
    @Test
    fun verifyPixelFormatMatchesStraightRgbaAndTransparentAlpha() {
        System.setProperty("java.awt.headless", "true")
        val summary = verifyPixelFormat()
        assertTrue(summary.contains("255,0,0,255"), "Unexpected summary: $summary")
        assertTrue(summary.contains("0,0,0,0"), "Unexpected summary: $summary")
    }

    @Test
    fun rendersSmallSceneToExpectedRgbaLengthAndPngHeader() {
        System.setProperty("java.awt.headless", "true")
        val log = twoSampleLog()

        val width = 64
        val height = 36
        val renderer = OverlayFrameRenderer(
            log = log,
            width = width,
            height = height,
            layout = OverlayHudLayout.Corner,
        )
        renderer.use {
            val rgba = it.renderFrameRgba(2_500L)
            assertEquals(width * height * 4, rgba.size)

            val png = it.renderFramePng(2_500L)
            assertTrue(png.size > 8, "PNG output was unexpectedly short: ${png.size} bytes")
            assertEquals(0x89.toByte(), png[0])
            assertEquals('P'.code.toByte(), png[1])
            assertEquals('N'.code.toByte(), png[2])
            assertEquals('G'.code.toByte(), png[3])
        }
        // Double close must be a no-op.
        renderer.close()
    }

    @Test
    fun podsLayoutLeavesTheWindshieldAboveThePodsClear() {
        // The twin pods live below 58 % of the 1920×1080 reference frame. Removing the old
        // `GRR DRIVE LOG` top-left wordmark means nothing may paint above them, where the dashcam
        // footage shows the windshield.
        System.setProperty("java.awt.headless", "true")
        val width = 480
        val height = 270
        val renderer = OverlayFrameRenderer(
            log = twoSampleLog(),
            width = width,
            height = height,
            layout = OverlayHudLayout.Pods,
        )
        renderer.use {
            val rgba = it.renderFrameRgba(2_500L)
            val firstPodRow = (height * 0.55f).toInt()
            var paintedAbovePods = 0
            var paintedInPods = 0
            for (y in 0 until height) {
                for (x in 0 until width) {
                    if (rgba[(y * width + x) * 4 + 3].toInt() != 0) {
                        if (y < firstPodRow) paintedAbovePods++ else paintedInPods++
                    }
                }
            }
            assertEquals(0, paintedAbovePods, "$paintedAbovePods px painted above the pods")
            assertTrue(paintedInPods > 0, "the pods layout painted nothing")
        }
    }

    private fun twoSampleLog(): DriveLog = DriveLog(
        session = SessionMeta(
            id = "20261204T143000-test",
            startedAtMillis = 1_764_826_200_000L,
            endedAtMillis = 1_764_826_205_000L,
        ),
        samples = listOf(
            DriveSample(
                offsetMillis = 0L,
                lat = 37.3945,
                lon = 127.1110,
                speedKph = 12.0,
                bearingDegrees = 45.0,
                rpm = 1400.0,
                throttlePct = 20.0,
                steeringAngleDeg = 0.0,
                brakePercent = 0.0,
                accelPedalPercent = 22.0,
            ),
            DriveSample(
                offsetMillis = 5_000L,
                lat = 37.3955,
                lon = 127.1120,
                speedKph = 64.0,
                bearingDegrees = 45.0,
                rpm = 2400.0,
                throttlePct = 38.0,
                steeringAngleDeg = 15.0,
                brakePercent = 0.0,
                accelPedalPercent = 40.0,
            ),
        ),
    )
}
