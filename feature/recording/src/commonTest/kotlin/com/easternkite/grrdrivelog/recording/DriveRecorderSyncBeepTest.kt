package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import run.thespot.weft.sensor.gps.GpsLocation
import run.thespot.weft.sensor.gps.GpsPlugin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DriveRecorderSyncBeepTest {
    private class FakeGps : GpsPlugin {
        override val locationUpdates: Flow<GpsLocation> = MutableSharedFlow(extraBufferCapacity = 8)
    }

    private class Clock(var now: Long = 1_796_193_000_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    private fun recorder(scope: CoroutineScope, store: InMemoryDriveLogStore, clock: Clock) = DriveRecorder(
        gps = FakeGps(),
        store = store,
        scope = scope,
        time = clock,
        settings = { RecorderSettings(checkpointIntervalMillis = 600_000L) },
        sessionIdFactory = { "session-beep" },
    )

    @Test
    fun stampsTheRunningSessionOncePerSession() = runTest {
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, store, clock)

        assertFalse(recorder.attachSyncBeep(clock.now), "there is no session to stamp yet")

        assertTrue(recorder.start(TriggerInfo(TriggerKind.MANUAL)))
        runCurrent()
        clock.now += 18L
        assertTrue(recorder.attachSyncBeep(clock.now))
        assertFalse(recorder.attachSyncBeep(clock.now + 40L), "the first accepted stamp wins")

        clock.now += 2_000L
        assertNotNull(recorder.stop())
        val saved = assertNotNull(store.read("session-beep"))
        assertEquals(1_796_193_000_018L, saved.session.syncBeepAtMillis)
        assertEquals(1_796_193_000_000L, saved.session.startedAtMillis)
    }

    @Test
    fun clampsAStampBeforeTheStartUpToTheStart() = runTest {
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, store, clock)

        assertTrue(recorder.start(TriggerInfo(TriggerKind.MANUAL)))
        runCurrent()
        // The codec rejects a beep that precedes the session, so the recorder never writes one.
        assertTrue(recorder.attachSyncBeep(clock.now - 5_000L))

        clock.now += 2_000L
        assertNotNull(recorder.stop())
        val saved = assertNotNull(store.read("session-beep"))
        assertEquals(saved.session.startedAtMillis, saved.session.syncBeepAtMillis)
    }
}
