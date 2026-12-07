package com.easternkite.grrdrivelog.overlay

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Guards the measured twin-pod rectangles from the HUD research: the pods must stay inside the
 * 1920×1080 frame, keep the marching-distance from the wheel/cluster/head-unit areas, and hold
 * their own children.
 */
class HudPodsGeometryTest {
    @Test
    fun podsStayInsideTheReferenceFrame() {
        assertTrue(HudPodsGeometry.LeftPod.right <= 1920.dp)
        assertTrue(HudPodsGeometry.LeftPod.bottom <= 1080.dp)
        assertTrue(HudPodsGeometry.RightPod.right <= 1920.dp)
        assertTrue(HudPodsGeometry.RightPod.bottom <= 1080.dp)
        assertEquals(624.dp, HudPodsGeometry.LeftPod.right)
        assertEquals(968.dp, HudPodsGeometry.LeftPod.bottom)
        assertEquals(1872.dp, HudPodsGeometry.RightPod.right)
        assertEquals(1032.dp, HudPodsGeometry.RightPod.bottom)
    }

    @Test
    fun podsKeepTheInstrumentClusterAndHeadUnitClear() {
        val cards = listOf(HudPodsGeometry.LeftPod, HudPodsGeometry.RightPod)
        val occupied = listOf(
            HudPodsGeometry.InstrumentCluster,
            HudPodsGeometry.HeadUnit,
        )
        for (card in cards) {
            for (area in occupied) {
                assertFalse(card.overlaps(area), "$card overlaps $area")
            }
        }
    }

    @Test
    fun theOnlyWheelContactIsTheMeasuredRimEdge() {
        // The research measured a 1.4% wheel-rim touch from the left pod's right edge, so the pod
        // may graze the wheel safe box but must not reach into it beyond that rim lip.
        val wheel = HudPodsGeometry.WheelSafeArea
        for (card in listOf(HudPodsGeometry.LeftPod, HudPodsGeometry.RightPod)) {
            if (!card.overlaps(wheel)) continue
            val overlapWidth = minOf(card.right, wheel.right) - maxOf(card.left, wheel.left)
            val overlapHeight = minOf(card.bottom, wheel.bottom) - maxOf(card.top, wheel.top)
            assertTrue(
                overlapWidth <= 24.dp,
                "overlap width $overlapWidth exceeds the 24 dp rim lip for $card",
            )
            assertTrue(overlapHeight > 0.dp, "a positive-height contact is expected for $card")
        }
    }

    @Test
    fun leftPodHoldsTheArcPedalsAndSteering() {
        assertContains(HudPodsGeometry.LeftPod, HudPodsGeometry.SpeedArc)
        assertContains(HudPodsGeometry.LeftPod, HudPodsGeometry.PedalBars)
        assertContains(HudPodsGeometry.LeftPod, HudPodsGeometry.SteeringWheel)
        assertEquals(292.dp, HudPodsGeometry.SpeedArc.width)
        assertEquals(176.dp, HudPodsGeometry.PedalBars.height)
        assertEquals(116.dp, HudPodsGeometry.SteeringWheel.width)
    }

    @Test
    fun leftPodStaysCompactUnderTheArc() {
        assertEquals(HudPodsGeometry.SpeedArc.bottom + 24.dp, HudPodsGeometry.LeftPod.bottom)
        assertTrue(
            HudPodsGeometry.LeftPod.bottom < HudPodsGeometry.RightPod.bottom,
            "left pod bottom (${HudPodsGeometry.LeftPod.bottom}) should sit above right pod bottom (${HudPodsGeometry.RightPod.bottom})",
        )
    }

    @Test
    fun pedalReadoutsStayClearOfTheSteeringWheelAtFullScale() {
        // Two `100` readouts at 24 sp monospace are ~43 dp each, separated by the 8 dp spacing: the
        // reserved group has to hold both and still finish before the steering wheel starts.
        val readoutWidth = 43.dp
        val groupWidth = readoutWidth * 2 + 8.dp
        assertTrue(
            HudPodsGeometry.PedalBars.width >= groupWidth,
            "PedalBars reserves ${HudPodsGeometry.PedalBars.width}, needs $groupWidth",
        )
        assertTrue(
            HudPodsGeometry.PedalBars.right < HudPodsGeometry.SteeringWheel.left,
            "the pedal group runs into the steering wheel",
        )
        assertTrue(HudPodsGeometry.PedalBars.right + 8.dp <= HudPodsGeometry.SteeringWheel.left)
    }

    @Test
    fun rightPodHoldsTheCircleNumbersAndRouteCard() {
        assertContains(HudPodsGeometry.RightPod, HudPodsGeometry.GForceCircle)
        assertContains(HudPodsGeometry.RightPod, HudPodsGeometry.GForceReadouts)
        assertContains(HudPodsGeometry.RightPod, HudPodsGeometry.RouteCard)
        assertEquals(204.dp, HudPodsGeometry.GForceCircle.width)
        assertEquals(200.dp, HudPodsGeometry.RouteCard.width)
        assertEquals(204.dp, HudPodsGeometry.RouteCard.height)
    }

    @Test
    fun podsAndChildrenDoNotOverlapEachOther() {
        val siblings = listOf(
            HudPodsGeometry.GForceCircle,
            HudPodsGeometry.GForceReadouts,
            HudPodsGeometry.RouteCard,
        )
        for (index in siblings.indices) {
            for (other in index + 1 until siblings.size) {
                assertFalse(
                    siblings[index].overlaps(siblings[other]),
                    "${siblings[index]} overlaps ${siblings[other]}",
                )
            }
        }
        assertFalse(HudPodsGeometry.LeftPod.overlaps(HudPodsGeometry.RightPod))
    }

    @Test
    fun overlapHelperIgnoresTouchingEdges() {
        val left = HudRect(0.dp, 0.dp, 10.dp, 10.dp)
        val touching = HudRect(10.dp, 0.dp, 10.dp, 10.dp)
        val inside = HudRect(2.dp, 2.dp, 4.dp, 4.dp)
        assertFalse(left.overlaps(touching))
        assertTrue(left.overlaps(inside))
    }

    private fun assertContains(container: HudRect, child: HudRect) {
        assertTrue(
            child.left >= container.left && child.top >= container.top &&
                child.right <= container.right && child.bottom <= container.bottom,
            "$child is not inside $container",
        )
    }
}
