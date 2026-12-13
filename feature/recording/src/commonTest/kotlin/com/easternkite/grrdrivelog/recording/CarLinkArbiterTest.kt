package com.easternkite.grrdrivelog.recording

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The arbiter is what replaced "the last event wins": every channel is weighed, and a positive witness
 * beats silence, which beats an absence. These cases are the ones the app got wrong in the field.
 */
class CarLinkArbiterTest {
    private val headset = ClassicLinkProfile.HEADSET
    private val a2dp = ClassicLinkProfile.A2DP

    @Test
    fun aCircleOfSilenceIsWaitingNotAbsent() {
        val arbiter = CarLinkArbiter()
        val evidence = arbiter.evaluate(1_000L)
        assertEquals(CarLinkVerdict.AWAITING, evidence.verdict)
        assertEquals(CarLinkStatus.UNKNOWN, evidence.status)
    }

    @Test
    fun anAclConnectLinksACarWhoseProfileQueryNeverAnswers() {
        // The GRANDEUR on One UI 9: `getConnectedDevices()` does not name the car, no profile broadcast
        // arrives, and the app sat on `연결 확인 중` with the engine running. The ACL is the transport
        // under both profiles, and it is still reported.
        val arbiter = CarLinkArbiter()
        arbiter.onLinkUp(atMillis = 1_000L)
        val evidence = arbiter.evaluate(2_000L)
        assertEquals(CarLinkVerdict.LINKED, evidence.verdict)
        assertEquals(CarWitness.ACL, evidence.deciding)
        assertEquals(CarLinkConfidence.CONFIRMED, evidence.confidence)
    }

    @Test
    fun theAudioRouteLinksTheCarWhenTheProfilesSayNothing() {
        val arbiter = CarLinkArbiter()
        arbiter.onAudioRoute(true, atMillis = 1_000L)
        assertEquals(CarLinkVerdict.LINKED, arbiter.evaluate(5_000L).verdict)
    }

    @Test
    fun liveAdapterDataOutvotesAProfileQueryThatAnsweredGone() {
        // The profile query said "not connected" for a car that is plainly attached (the platform lies),
        // and then the adapter answered. A reading from the engine bay ends the argument.
        val arbiter = CarLinkArbiter()
        arbiter.onProbe(CarLinkProbe.DISCONNECTED, emptySet(), atMillis = 1_000L)
        assertEquals(CarLinkVerdict.ABSENT, arbiter.evaluate(1_500L).verdict)

        arbiter.onObd(answered = true, atMillis = 2_000L)
        val evidence = arbiter.evaluate(3_000L)
        assertEquals(CarLinkVerdict.LINKED, evidence.verdict)
        assertEquals(CarWitness.OBD, evidence.deciding)
    }

    @Test
    fun oneProfileDroppingLeavesTheLinkUp() {
        // The head unit handed media back to the radio: A2DP dropped, the hands-free link stayed.
        val arbiter = CarLinkArbiter()
        arbiter.onProfile(headset, connected = true, atMillis = 1_000L)
        arbiter.onProfile(a2dp, connected = false, atMillis = 2_000L)
        val evidence = arbiter.evaluate(3_000L)
        assertEquals(CarLinkVerdict.LINKED, evidence.verdict)
        assertEquals(CarWitness.HEADSET, evidence.deciding)
    }

    @Test
    fun aPresenceCallbackIsAHintNotALink() {
        val arbiter = CarLinkArbiter()
        arbiter.onPresence(appeared = true, atMillis = 1_000L)
        val evidence = arbiter.evaluate(2_000L)
        assertEquals(CarLinkVerdict.PRESENT_UNCONFIRMED, evidence.verdict)
        assertEquals(CarLinkStatus.UNKNOWN, evidence.status)
        assertEquals(CarLinkConfidence.PRESUMED, evidence.confidence)
    }

    @Test
    fun presenceKeepsTheCarFromBeingCalledAbsent() {
        val arbiter = CarLinkArbiter()
        arbiter.onProbe(CarLinkProbe.DISCONNECTED, emptySet(), atMillis = 1_000L)
        arbiter.onPresence(appeared = true, atMillis = 2_000L)
        assertEquals(CarLinkVerdict.PRESENT_UNCONFIRMED, arbiter.evaluate(3_000L).verdict)
    }

    @Test
    fun aQueryThatAnsweredGoneForEveryProfileIsAnAbsence() {
        val arbiter = CarLinkArbiter()
        arbiter.onProbe(CarLinkProbe.DISCONNECTED, emptySet(), atMillis = 1_000L)
        val evidence = arbiter.evaluate(2_000L)
        assertEquals(CarLinkVerdict.ABSENT, evidence.verdict)
        assertEquals(CarLinkStatus.DISCONNECTED, evidence.status)
    }

    @Test
    fun aQueryThatAnsweredNothingChangedNothing() {
        val arbiter = CarLinkArbiter()
        arbiter.onProbe(CarLinkProbe.UNKNOWN, emptySet(), atMillis = 1_000L)
        assertEquals(CarLinkVerdict.AWAITING, arbiter.evaluate(2_000L).verdict)
    }

    @Test
    fun anAclDropTakesEveryProfileWithIt() {
        val arbiter = CarLinkArbiter()
        arbiter.onProfile(headset, connected = true, atMillis = 1_000L)
        arbiter.onLinkDown(atMillis = 2_000L)
        assertTrue(arbiter.classic.connectedProfiles.isEmpty())
        assertEquals(CarLinkVerdict.ABSENT, arbiter.evaluate(3_000L).verdict)
    }

    @Test
    fun anAudioRouteStopsCountingWhenItIsNotReRead() {
        // The route is re-read every ten seconds. Two rounds of silence means the phone's audio is no
        // longer the evidence it was, and the other channels decide again.
        val arbiter = CarLinkArbiter()
        arbiter.onAudioRoute(true, atMillis = 1_000L)
        assertEquals(CarLinkVerdict.LINKED, arbiter.evaluate(10_000L).verdict)
        assertEquals(CarLinkVerdict.AWAITING, arbiter.evaluate(1_000L + 25_000L).verdict)
    }

    @Test
    fun presenceExpiresBeforeTheNextCallbackCouldArrive() {
        val arbiter = CarLinkArbiter()
        arbiter.onPresence(appeared = true, atMillis = 1_000L)
        assertEquals(CarLinkVerdict.AWAITING, arbiter.evaluate(1_000L + 46_000L).verdict)
    }

    @Test
    fun aSelectionChangeForgetsEveryWitness() {
        val arbiter = CarLinkArbiter()
        arbiter.onProfile(headset, connected = true, atMillis = 1_000L)
        arbiter.onAudioRoute(true, atMillis = 1_000L)
        arbiter.reset()
        assertEquals(CarLinkVerdict.AWAITING, arbiter.evaluate(2_000L).verdict)
        assertFalse(arbiter.isLinked(2_000L))
    }

    @Test
    fun aConnectedProfileStaysValidWithoutAProbe() {
        // A profile connect is valid until its own disconnect broadcast: there is nothing that will
        // re-read it, and expiring it would turn a live drive into an unknown every minute.
        val arbiter = CarLinkArbiter()
        arbiter.onProfile(headset, connected = true, atMillis = 1_000L)
        assertEquals(CarLinkVerdict.LINKED, arbiter.evaluate(1_000L + 60L * 60_000L).verdict)
    }

    @Test
    fun theAdapterLinkBeatsAProfileQueryThatAnsweredNothing() {
        // 2026-12-13 14:54: on One UI 9 with Android Auto the profile query answered "no profiles" while the
        // ELM327 was plainly connected. The link is the car being present, and it may not be outvoted by a
        // query that cannot see the head unit.
        val arbiter = CarLinkArbiter()
        arbiter.onProbe(CarLinkProbe.DISCONNECTED, emptySet(), atMillis = 1_000L)
        assertEquals(CarLinkVerdict.ABSENT, arbiter.evaluate(1_100L).verdict)

        arbiter.onObdLink(connected = true, atMillis = 1_200L)

        val evidence = arbiter.evaluate(1_300L)
        assertEquals(CarLinkVerdict.LINKED, evidence.verdict)
        assertEquals(CarWitness.OBD_LINK, evidence.deciding)
        assertEquals(CarLinkStatus.CONNECTED, evidence.status)
    }

    @Test
    fun theAdapterLinkExpiresWhenNothingRefreshesIt() {
        val arbiter = CarLinkArbiter()
        arbiter.onObdLink(connected = true, atMillis = 1_000L)

        assertEquals(CarLinkVerdict.LINKED, arbiter.evaluate(1_000L + 19_000L).verdict)
        assertEquals(CarLinkVerdict.AWAITING, arbiter.evaluate(1_000L + 21_000L).verdict)
    }

    @Test
    fun liveAdapterDataIsStrongerThanTheLink() {
        val arbiter = CarLinkArbiter()
        arbiter.onObdLink(connected = true, atMillis = 1_000L)
        arbiter.onObd(answered = true, atMillis = 2_000L)

        assertEquals(CarWitness.OBD, arbiter.evaluate(2_100L).deciding)
    }
}
