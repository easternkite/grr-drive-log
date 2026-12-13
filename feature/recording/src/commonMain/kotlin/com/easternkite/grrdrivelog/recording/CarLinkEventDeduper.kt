package com.easternkite.grrdrivelog.recording

/**
 * Remembers the last observation that reached the stream, so the same one is not published twice.
 *
 * The order of the two calls is the point. The publisher used to advance its remembered state
 * **before** handing the event to a flow whose buffer suspends, so an event the buffer refused was
 * lost and, because the remembered state already matched it, every later attempt to publish the same
 * status was suppressed as a duplicate. A recovery `CONNECTED` dropped at a full buffer therefore
 * left the app on `DISCONNECTED` with the two-minute stop still counting down. [record] is called only
 * after the event is on the stream, and [isDuplicate] never hides an event that was not delivered.
 */
public class CarLinkEventDeduper {
    private var last: CarLinkEvent? = null

    /** True when [event] repeats the observation that was last delivered. */
    public fun isDuplicate(event: CarLinkEvent): Boolean {
        val previous = last ?: return false
        return previous.status == event.status &&
            previous.source == event.source &&
            previous.deviceName == event.deviceName &&
            previous.deviceAddress == event.deviceAddress &&
            // A weak signal becoming a confirmed one is news even when the status does not move.
            previous.confidence == event.confidence
    }

    /** Remembers [event] as delivered. Call it only once the event reached the stream. */
    public fun record(event: CarLinkEvent) {
        last = event
    }

    /** Forgets the last observation; the next one is published even if it repeats it. */
    public fun clear() {
        last = null
    }
}
