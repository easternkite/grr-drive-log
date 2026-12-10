package com.easternkite.grrdrivelog.recording

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How a profile query turns into "connected", "gone" or "cannot tell".
 *
 * The distinction between the last two is the fix for the two-minute cutoff: the source used to report
 * a query that never answered as `false`, and the controller ends the drive on `false`.
 */
class CarLinkProbePolicyTest {
    @Test
    fun oneProfileAnsweringConnectedKeepsTheLink() {
        assertEquals(CarLinkProbe.CONNECTED, CarLinkProbePolicy.verdict(listOf(true, false)))
        assertEquals(CarLinkProbe.CONNECTED, CarLinkProbePolicy.verdict(listOf(false, true)))
        assertEquals(CarLinkProbe.CONNECTED, CarLinkProbePolicy.verdict(listOf(null, true)))
    }

    @Test
    fun everyProfileAnsweringEmptyIsADisconnect() {
        assertEquals(CarLinkProbe.DISCONNECTED, CarLinkProbePolicy.verdict(listOf(false, false)))
    }

    @Test
    fun silenceIsNotADisconnect() {
        assertEquals(CarLinkProbe.UNKNOWN, CarLinkProbePolicy.verdict(listOf(null, null)))
        assertEquals(CarLinkProbe.UNKNOWN, CarLinkProbePolicy.verdict(listOf(false, null)))
        assertEquals(CarLinkProbe.UNKNOWN, CarLinkProbePolicy.verdict(listOf(null, false)))
    }

    @Test
    fun noAnswerAtAllIsUnknown() {
        assertEquals(CarLinkProbe.UNKNOWN, CarLinkProbePolicy.verdict(emptyList()))
    }

    @Test
    fun anUnansweredRoundIsWorthRepeating() {
        assertTrue(CarLinkProbePolicy.needsAnotherRound(CarLinkProbe.UNKNOWN, round = 0, rounds = 3))
        assertTrue(CarLinkProbePolicy.needsAnotherRound(CarLinkProbe.UNKNOWN, round = 1, rounds = 3))
        assertFalse(CarLinkProbePolicy.needsAnotherRound(CarLinkProbe.UNKNOWN, round = 2, rounds = 3))
    }

    @Test
    fun anAnswerIsNeverRetried() {
        assertFalse(CarLinkProbePolicy.needsAnotherRound(CarLinkProbe.CONNECTED, round = 0, rounds = 3))
        assertFalse(CarLinkProbePolicy.needsAnotherRound(CarLinkProbe.DISCONNECTED, round = 0, rounds = 3))
    }

    @Test
    fun theSourceContractKeepsSilenceAsNull() {
        assertEquals(true, CarLinkProbePolicy.toAnswer(CarLinkProbe.CONNECTED))
        assertEquals(false, CarLinkProbePolicy.toAnswer(CarLinkProbe.DISCONNECTED))
        assertNull(CarLinkProbePolicy.toAnswer(CarLinkProbe.UNKNOWN))
    }
}
