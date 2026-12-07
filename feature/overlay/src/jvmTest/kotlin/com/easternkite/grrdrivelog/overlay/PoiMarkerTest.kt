package com.easternkite.grrdrivelog.overlay

import androidx.compose.ui.graphics.toPixelMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PoiMarkerTest {
    @Test
    fun theMarkerImageIsPackagedAndDecodes() {
        val marker = assertNotNull(poiMarkerImage(), "the POI marker resource is missing")
        // 256 px tall, cropped to the body: a Grandeur is a bit under half as wide as it is long.
        assertEquals(256, marker.height)
        val aspect = marker.width.toFloat() / marker.height
        assertTrue(aspect in 0.40f..0.55f, "unexpected marker aspect $aspect")
    }

    @Test
    fun theStudioBackdropIsTransparentAndTheBodyIsNot() {
        val marker = assertNotNull(poiMarkerImage())
        val pixels = marker.toPixelMap()
        // Corners are the removed white studio floor.
        for (point in listOf(0 to 0, marker.width - 1 to 0, 0 to marker.height - 1, marker.width - 1 to marker.height - 1)) {
            val alpha = pixels[point.first, point.second].alpha
            assertTrue(alpha < 0.1f, "corner ${point} alpha $alpha")
        }
        // The roof/glass in the middle stays fully opaque: the flood fill never reached inside.
        val centre = pixels[marker.width / 2, marker.height / 2]
        assertTrue(centre.alpha > 0.95f, "centre alpha ${centre.alpha}")
    }
}
