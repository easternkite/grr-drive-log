package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import com.easternkite.grrdrivelog.recording.slate.SyncSlatePlayer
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DriveSessionControllerSyncSlateTest {
    private class FakeGps : GpsPlugin {
        override val locationUpdates: Flow<GpsLocation> = MutableSharedFlow(extraBufferCapacity = 8)
    }

    private class FakeCarLink : CarLinkSource {
        val source = MutableSharedFlow<CarLinkEvent>(replay = 1, extraBufferCapacity = 8)
        override val events: Flow<CarLinkEvent> = source
    }

    private class Clock(var now: Long = 1_796_193_000_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    private class FakeSlate(
        private val clock: Clock,
        private val result: Boolean = true,
    ) : SyncSlatePlayer {
        /** The clock time of every beep the controller actually asked for. */
        val emittedAtMillis: MutableList<Long> = mutableListOf()
        var calls: Int = 0
            private set
        var onEmit: (() -> Unit)? = null

        override fun emit(): Boolean {
            calls += 1
            onEmit?.invoke()
            if (result) emittedAtMillis += clock.nowMillis()
            return result
        }
    }

    private inner class Fixture(
        scope: CoroutineScope,
        settings: RecorderSettings = RecorderSettings(syncSlateEnabled = true),
        slateResult: Boolean = true,
        withSlate: Boolean = true,
    ) {
        val clock = Clock()
        val store = InMemoryDriveLogStore()
        val carLink = FakeCarLink()
        val settingsStore = InMemoryRecorderSettingsStore(settings)
        val slate = FakeSlate(clock, slateResult)
        val recorder = DriveRecorder(
            gps = FakeGps(),
            store = store,
            scope = scope,
            time = clock,
            settings = { settings },
            sessionIdFactory = { "session-slate" },
        )
        val controller = DriveSessionController(
            recorder = recorder,
            carLink = carLink,
            settingsStore = settingsStore,
            store = store,
            scope = scope,
            time = clock,
            syncSlate = if (withSlate) slate else null,
        )
    }

    @Test
    fun aManualStartBeepsAfterTheSessionStartsAndStampsIt() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()

        var recordingAtEmit = false
        fixture.slate.onEmit = { recordingAtEmit = fixture.recorder.isRecording }

        assertTrue(fixture.controller.startManual())
        runCurrent()

        assertEquals(1, fixture.slate.calls)
        assertTrue(recordingAtEmit, "the beep belongs to the session, so it must follow the start")

        fixture.clock.now += 3_000L
        val finished = assertNotNull(fixture.controller.stopRecording())
        assertTrue(finished.saved)
        val saved = assertNotNull(fixture.store.read("session-slate"))
        assertEquals(fixture.slate.emittedAtMillis.single(), saved.session.syncBeepAtMillis)
    }

    @Test
    fun aCarLinkStartBeepsToo() = runTest {
        val fixture = Fixture(
            backgroundScope,
            settings = RecorderSettings(
                selectedCarBluetoothAddress = "AA:BB",
                selectedCarBluetoothName = "GRANDEUR",
            ),
        )
        fixture.controller.start()
        runCurrent()

        fixture.carLink.source.emit(
            CarLinkEvent(CarLinkStatus.CONNECTED, deviceName = "GRANDEUR", deviceAddress = "AA:BB"),
        )
        runCurrent()

        assertTrue(fixture.recorder.isRecording)
        assertEquals(1, fixture.slate.calls)

        // A second "already recording" event must not add a second beep to the same session.
        fixture.carLink.source.emit(
            CarLinkEvent(CarLinkStatus.CONNECTED, deviceName = "GRANDEUR", deviceAddress = "AA:BB"),
        )
        runCurrent()
        assertEquals(1, fixture.slate.calls)
    }

    @Test
    fun theSettingOffKeepsTheSlateAndTheKeyOutOfTheLog() = runTest {
        val fixture = Fixture(backgroundScope, settings = RecorderSettings(syncSlateEnabled = false))
        fixture.controller.start()
        runCurrent()

        assertTrue(fixture.controller.startManual())
        runCurrent()

        assertEquals(0, fixture.slate.calls)
        fixture.clock.now += 2_000L
        assertNotNull(fixture.controller.stopRecording())
        val saved = assertNotNull(fixture.store.read("session-slate"))
        assertNull(saved.session.syncBeepAtMillis)
    }

    @Test
    fun aRefusedPlatformCallStillRecordsTheSession() = runTest {
        val fixture = Fixture(backgroundScope, slateResult = false)
        fixture.controller.start()
        runCurrent()

        assertTrue(fixture.controller.startManual())
        runCurrent()

        assertEquals(1, fixture.slate.calls, "the request was made")
        assertTrue(fixture.recorder.isRecording, "a silent slate never blocks a recording")

        fixture.clock.now += 2_000L
        val finished = assertNotNull(fixture.controller.stopRecording())
        assertTrue(finished.saved)
        val saved = assertNotNull(fixture.store.read("session-slate"))
        assertNull(saved.session.syncBeepAtMillis, "only a beep that was accepted is stamped")
    }

    @Test
    fun aHostWithoutAPlayerBeepsNowhere() = runTest {
        val fixture = Fixture(backgroundScope, withSlate = false)
        fixture.controller.start()
        runCurrent()

        assertTrue(fixture.controller.startManual())
        runCurrent()
        fixture.clock.now += 2_000L
        assertNotNull(fixture.controller.stopRecording())

        val saved = assertNotNull(fixture.store.read("session-slate"))
        assertNull(saved.session.syncBeepAtMillis)
        assertEquals(0, fixture.slate.calls)
    }

    @Test
    fun theTogglePersistsAndAppliesFromTheNextSession() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()

        fixture.controller.setSyncSlateEnabled(false)
        runCurrent()

        assertFalse(fixture.settingsStore.load().syncSlateEnabled)
        assertFalse(fixture.controller.state.value.settings.syncSlateEnabled)
    }
}
