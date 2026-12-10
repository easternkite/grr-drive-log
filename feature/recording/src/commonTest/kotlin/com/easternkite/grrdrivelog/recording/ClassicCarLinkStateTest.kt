package com.easternkite.grrdrivelog.recording

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The profile evidence behind a car-link status.
 *
 * These cases are the v0.2.22 false-disconnect bugs written down: one profile dropping is not the car
 * leaving, and one profile connecting is not evidence about the other.
 */
class ClassicCarLinkStateTest {
    @Test
    fun nothingObservedYetIsUnknown() {
        val state = ClassicCarLinkState()
        assertNull(state.connectedOrNull)
        assertEquals(emptySet(), state.connectedProfiles)
    }

    @Test
    fun oneProfileDroppingLeavesTheOtherConnected() {
        val state = ClassicCarLinkState()
        state.onProfileConnected(ClassicLinkProfile.HEADSET)
        state.onProfileConnected(ClassicLinkProfile.A2DP)

        // The head unit hands media back to the radio: A2DP goes, the hands-free link stays.
        state.onProfileDisconnected(ClassicLinkProfile.A2DP)

        assertEquals(true, state.connectedOrNull)
        assertEquals(setOf(ClassicLinkProfile.HEADSET), state.connectedProfiles)
    }

    @Test
    fun theLastProfileGoingEndsTheLink() {
        val state = ClassicCarLinkState()
        state.onProfileConnected(ClassicLinkProfile.HEADSET)
        state.onProfileConnected(ClassicLinkProfile.A2DP)

        state.onProfileDisconnected(ClassicLinkProfile.A2DP)
        state.onProfileDisconnected(ClassicLinkProfile.HEADSET)

        assertEquals(false, state.connectedOrNull)
        assertTrue(state.observed)
    }

    @Test
    fun connectingOneProfileDoesNotClaimTheOther() {
        val state = ClassicCarLinkState()
        state.onProfileConnected(ClassicLinkProfile.HEADSET)

        assertEquals(setOf(ClassicLinkProfile.HEADSET), state.connectedProfiles)

        // With the fabricating `accept(CONNECTED)` this stayed "connected" forever: A2DP had never
        // been connected, and no broadcast would ever come to take it away.
        state.onProfileDisconnected(ClassicLinkProfile.HEADSET)
        assertEquals(false, state.connectedOrNull)
    }

    @Test
    fun aWholeLinkDropClearsEveryProfile() {
        val state = ClassicCarLinkState()
        state.onProfileConnected(ClassicLinkProfile.HEADSET)
        state.onProfileConnected(ClassicLinkProfile.A2DP)

        state.onLinkDown()

        assertEquals(false, state.connectedOrNull)
        assertEquals(emptySet(), state.connectedProfiles)
    }

    @Test
    fun aProbeResultRepairsTheState() {
        val state = ClassicCarLinkState()
        state.onLinkDown()

        state.onProbeResult(setOf(ClassicLinkProfile.A2DP))

        assertEquals(true, state.connectedOrNull)
        assertEquals(setOf(ClassicLinkProfile.A2DP), state.connectedProfiles)
    }

    @Test
    fun anEmptyProbeResultChangesNothing() {
        val state = ClassicCarLinkState()
        state.onProfileConnected(ClassicLinkProfile.HEADSET)

        state.onProbeResult(emptySet())

        // A query that found nothing must not be able to *add* a profile, and must not silently
        // clear one either: the caller decides what an empty answer means.
        assertEquals(setOf(ClassicLinkProfile.HEADSET), state.connectedProfiles)
    }

    @Test
    fun resetForgetsEverything() {
        val state = ClassicCarLinkState()
        state.onProfileConnected(ClassicLinkProfile.HEADSET)

        state.reset()

        assertNull(state.connectedOrNull)
        assertEquals(emptySet(), state.connectedProfiles)
    }
}
