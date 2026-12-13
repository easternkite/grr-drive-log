package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import run.thespot.weft.sensor.gps.GpsLocation
import run.thespot.weft.sensor.gps.GpsPlugin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The half of the 12/13 investigation a unit test can hold: the recorder notices a main thread that
 * stopped answering, and it keeps recording from a source that is not that thread.
 *
 * The Android delivery threads cannot be simulated here, so the probe is injected: `false` is "the main
 * dispatcher never ran this", which is exactly what the watchdog sees on the phone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriveRecorderHealthTest {
    private class FakeGps : GpsPlugin {
        val source = MutableSharedFlow<GpsLocation>(extraBufferCapacity = 64)
        override val locationUpdates: Flow<GpsLocation> = source
    }

    private class Clock(var now: Long = 1_796_193_000_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    private class FakeFallback : FallbackLocationSource {
        var started = 0
        var stopped = 0
        var onFix: ((GpsLocation) -> Unit)? = null
        override val isRunning: Boolean get() = started > stopped

        override fun start(onFix: (GpsLocation) -> Unit, onFailure: (String) -> Unit) {
            started += 1
            this.onFix = onFix
        }

        override fun stop() {
            stopped += 1
            onFix = null
        }
    }

    private fun clockAdvance(clock: Clock, millis: Long) {
        clock.now += millis
    }

    private fun location(clock: Clock, offsetMillis: Long) = GpsLocation(
        latitude = 37.5000 + offsetMillis / 1_000_000.0,
        longitude = 127.0,
        speedMetersPerSecond = 40.0 / 3.6,
        bearingDegrees = 90.0,
        altitudeMeters = 30.0,
        horizontalAccuracyMeters = 3.0,
        timestampMillis = clock.now + offsetMillis,
    )

    private fun settings() = RecorderSettings(
        minimumSampleIntervalMillis = 0L,
        checkpointIntervalMillis = 600_000L,
        // A short re-acquisition window keeps the test independent of the production default.
        noFixReacquireMillis = 10_000L,
        vehicleName = "Grandeur IG",
        // These tests are about the watchdog, not the discard policy: an automatic session shorter than
        // the release's 90 s / 500 m would otherwise be deleted before it could be read back.
        discardShorterThanMillis = 0L,
        discardShorterThanMeters = 0.0,
    )

    private fun recorder(
        scope: CoroutineScope,
        gps: FakeGps,
        store: InMemoryDriveLogStore,
        clock: Clock,
        events: DiagEventLog,
        fallback: FallbackLocationSource? = null,
        probeAnswers: Boolean = true,
    ) = DriveRecorder(
        gps = gps,
        store = store,
        scope = scope,
        time = clock,
        settings = { settings() },
        sessionIdFactory = { "session-1" },
        diagEvents = events,
        fallbackLocations = fallback,
        mainThreadProbe = { probeAnswers },
    )

    @Test
    fun anUnansweredMainThreadIsCountedAndWrittenToTheLog() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val events = DiagEventLog(clock = clock)
        val recorder = recorder(backgroundScope, gps, store, clock, events, probeAnswers = false)

        assertTrue(recorder.start(TriggerInfo(TriggerKind.CAR_BLUETOOTH, "GRANDEUR", "AA:BB")))
        runCurrent()
        // Two ticks six seconds apart: the recorder records when the stall began and then measures it,
        // so a single jump to 12 s would leave `maxMillis` at zero.
        clockAdvance(clock, 6_000L)
        advanceTimeBy(6_000L)
        runCurrent()
        clockAdvance(clock, 6_000L)
        advanceTimeBy(6_000L)
        runCurrent()

        val finished = assertNotNull(recorder.stop())
        assertTrue(finished.saved)
        val log: DriveLog = assertNotNull(store.read("session-1"))
        val main = assertNotNull(log.diag?.mainThread, "a stalled main thread must reach the file")
        assertTrue(main.stalls >= 1, "stalls ${main.stalls}")
        assertTrue(main.maxMillis >= 5_000L, "max ${main.maxMillis}")
        assertNull(log.diag?.exit, "an exit reason belongs to a recovered session only")
        assertTrue(
            log.diag?.events.orEmpty().any { event -> event.kind == "main:stall" },
            "the black box must name the stall: ${log.diag?.events}",
        )
    }

    @Test
    fun aHealthyMainThreadWritesNoStallBlock() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val events = DiagEventLog(clock = clock)
        val recorder = recorder(backgroundScope, gps, store, clock, events)

        assertTrue(recorder.start(TriggerInfo(TriggerKind.CAR_BLUETOOTH, "GRANDEUR", "AA:BB")))
        runCurrent()
        gps.source.emit(location(clock, 0L))
        runCurrent()
        advanceTimeBy(12_000L)
        clockAdvance(clock, 12_000L)
        runCurrent()

        assertNotNull(recorder.stop())
        val log = assertNotNull(store.read("session-1"))
        assertNull(log.diag?.mainThread)
    }

    /**
     * The primary stream goes silent; the recorder's own request takes over and its fix is recorded like
     * any other, from a thread the stalled main thread cannot reach.
     */
    @Test
    fun aSilentPrimaryStreamIsFilledInByTheFallbackRequest() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val events = DiagEventLog(clock = clock)
        val fallback = FakeFallback()
        val recorder = recorder(backgroundScope, gps, store, clock, events, fallback = fallback)

        assertTrue(recorder.start(TriggerInfo(TriggerKind.CAR_BLUETOOTH, "GRANDEUR", "AA:BB")))
        runCurrent()

        // 50 s of silence on the primary stream: past FALLBACK_AFTER_MILLIS (45 s).
        // The clock moves first: the recorder reads `time.nowMillis()`, not the test dispatcher's
        // virtual time, and `advanceTimeBy` runs a task due at exactly the new instant before the
        // clock was moved past it — which left the 45 s fallback threshold one tick short.
        repeat(10) {
            clockAdvance(clock, 5_000L)
            advanceTimeBy(5_000L)
            runCurrent()
        }

        assertEquals(1, fallback.started, "the fallback request must start on its own")
        val emit = assertNotNull(fallback.onFix)
        emit(location(clock, 0L))
        runCurrent()

        // The next primary fix ends the fill-in.
        gps.source.emit(location(clock, 1_000L))
        runCurrent()
        clockAdvance(clock, 5_000L)
        advanceTimeBy(5_000L)
        runCurrent()

        assertTrue(fallback.stopped >= 1, "a returning primary fix must stop the fallback")
        assertNotNull(recorder.stop())
        val log = assertNotNull(store.read("session-1"))
        assertTrue((log.diag?.gps?.fallbackFixes ?: 0) >= 1, "fallback fixes ${log.diag?.gps}")
        assertTrue(
            log.diag?.events.orEmpty().any { event -> event.kind == "gps:fallback_start" },
            "the black box must name the fill-in",
        )
    }

    @Test
    fun theWatchdogStillReRegistersWhileTheFallbackRuns() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val events = DiagEventLog(clock = clock)
        val fallback = FakeFallback()
        val recorder = recorder(backgroundScope, gps, store, clock, events, fallback = fallback)

        assertTrue(recorder.start(TriggerInfo(TriggerKind.CAR_BLUETOOTH, "GRANDEUR", "AA:BB")))
        runCurrent()
        repeat(20) {
            clockAdvance(clock, 5_000L)
            advanceTimeBy(5_000L)
            runCurrent()
        }

        assertTrue(fallback.started >= 1)
        assertNotNull(recorder.stop())
        val log = assertNotNull(store.read("session-1"))
        assertTrue(
            (log.diag?.gps?.noFixReacquireCount ?: 0) >= 1,
            "a fallback fix must not stand the primary watchdog down: ${log.diag?.gps}",
        )
    }
}
