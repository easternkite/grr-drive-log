package com.easternkite.grrdrivelog.recording

import run.thespot.weft.sensor.gps.GpsLocation

/**
 * A second location request the recorder can run when the primary stream goes silent.
 *
 * The primary stream is the Weft GPS plugin, and everything it does is dispatched on the **main
 * thread**: it registers with `Looper.getMainLooper()` and its flow runs under `flowOn(Dispatchers.Main)`.
 * That is invisible while the main thread is healthy, and fatal when it is not — the 12/13 drive's fixes
 * stopped at 315 s together with the adapter's, while the recorder's own loops kept running, and every
 * re-registration the watchdog asked for was dispatched to the same stuck thread. A source whose
 * callbacks arrive on a thread of its own is the only thing the app can offer in that state.
 *
 * Implementations must be safe to [start] and [stop] repeatedly and must never throw out of [start]:
 * a fallback that fails is a line in the log, not a reason to end the session.
 */
public interface FallbackLocationSource {
    /** Registers the request; [onFix] is called from the source's own thread, [onFailure] when it cannot run. */
    public fun start(onFix: (GpsLocation) -> Unit, onFailure: (String) -> Unit)

    /** Removes the request and its thread' work; safe to call when nothing was started. */
    public fun stop()

    /** True while the request is registered. */
    public val isRunning: Boolean
}
