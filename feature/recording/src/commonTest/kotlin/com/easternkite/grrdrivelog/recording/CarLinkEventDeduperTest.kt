package com.easternkite.grrdrivelog.recording

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What counts as the same car-link observation twice. */
class CarLinkEventDeduperTest {
    private fun event(
        status: CarLinkStatus = CarLinkStatus.CONNECTED,
        source: String? = "headset",
        name: String? = "GRANDEUR",
        address: String? = "AA:BB",
    ) = CarLinkEvent(status = status, deviceName = name, deviceAddress = address, source = source, atMillis = 1L)

    @Test
    fun theSameObservationIsNotPublishedTwice() {
        val deduper = CarLinkEventDeduper()
        val first = event()
        deduper.record(first)

        assertTrue(deduper.isDuplicate(first.copy(atMillis = 2L)))
    }

    @Test
    fun aDifferentStatusOrSourceIsANewFact() {
        val deduper = CarLinkEventDeduper()
        deduper.record(event())

        assertFalse(deduper.isDuplicate(event(status = CarLinkStatus.DISCONNECTED)))
        assertFalse(deduper.isDuplicate(event(source = "a2dp")))
        assertFalse(deduper.isDuplicate(event(address = "AA:CC")))
    }

    @Test
    fun anEventThatWasNotDeliveredStaysPublishable() {
        val deduper = CarLinkEventDeduper()
        val recovery = event()

        // The publisher asks first and records only after the stream accepted the event. A refused
        // emit therefore leaves the memory alone, and the same `CONNECTED` can be offered again —
        // it used to be recorded and then suppressed as a duplicate, so the drive ended anyway.
        assertFalse(deduper.isDuplicate(recovery))
        assertFalse(deduper.isDuplicate(recovery))

        deduper.record(recovery)
        assertTrue(deduper.isDuplicate(recovery))
    }

    @Test
    fun clearForgetsTheLastObservation() {
        val deduper = CarLinkEventDeduper()
        deduper.record(event())
        deduper.clear()

        assertFalse(deduper.isDuplicate(event()))
    }
}
