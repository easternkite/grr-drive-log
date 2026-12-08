package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import com.easternkite.grrdrivelog.core.ObdTelemetry
import com.easternkite.grrdrivelog.core.SyncAnchorKind
import com.easternkite.grrdrivelog.core.UdsProbeQuery
import com.easternkite.grrdrivelog.core.UdsProbeResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.TestScope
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
 * The pre-drive brake mark as the session sees it: the poll loop feeds the brake answer to the
 * detector, and the release instant lands in the saved log as `SessionMeta.syncAnchor`.
 *
 * The detector's own rules are covered by [BrakeAnchorDetectorTest]; what is replayed here is the
 * wiring — that a reading the adapter actually produced reaches the detector while a session records,
 * and that the anchor it reports is inside the session the file is written from.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriveSessionControllerBrakeAnchorTest {
    private class FakeGps : GpsPlugin {
        val source = MutableSharedFlow<GpsLocation>(extraBufferCapacity = 8)
        override val locationUpdates: Flow<GpsLocation> = source
    }

    private class FakeCarLink : CarLinkSource {
        override val events: Flow<CarLinkEvent> = MutableSharedFlow(extraBufferCapacity = 1)
    }

    private class Clock(var now: Long = 1_796_193_000_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    /** An adapter that answers `poll()` from a script, one reading per round. */
    private class FakeObd(
        private val clock: Clock,
        private val reading: (pollIndex: Int) -> ObdTelemetry,
    ) : ObdTelemetrySource {
        private val state = MutableStateFlow(
            ObdStatus(connection = ObdConnectionState.CONNECTED, deviceName = "Vgate"),
        )
        val polls: MutableList<Long> = mutableListOf()
        override val status: StateFlow<ObdStatus> = state

        override fun canScan(): Boolean = true
        override fun scan(): Flow<ObdAdapterDevice> = emptyFlow()
        override suspend fun connect(deviceId: String) {
            state.update { it.copy(connection = ObdConnectionState.CONNECTED) }
        }

        override suspend fun poll(): ObdTelemetry? {
            val index = polls.size
            polls += clock.now
            val telemetry = reading(index)
            state.update {
                it.copy(connection = ObdConnectionState.CONNECTED, telemetry = telemetry, readingAtMillis = clock.now)
            }
            return telemetry
        }

        override suspend fun probe(
            queries: List<UdsProbeQuery>,
            queryTimeoutMillis: Long,
            onResult: (UdsProbeResult) -> Unit,
        ): List<UdsProbeResult> = emptyList()

        override suspend fun disconnect() {
            state.update { it.copy(connection = ObdConnectionState.DISCONNECTED) }
        }
    }

    private inner class Fixture(
        private val testScope: TestScope,
        scope: CoroutineScope,
        private val reading: (Int) -> ObdTelemetry,
    ) {
        fun scriptAt(index: Int): ObdTelemetry = reading(index)
        val clock = Clock()
        val store: DriveLogStore = InMemoryDriveLogStore()
        val gps = FakeGps()
        val obd = FakeObd(clock, reading)
        val settings = RecorderSettings(
            minimumSampleIntervalMillis = 0L,
            discardShorterThanMillis = 0L,
            discardShorterThanMeters = 0.0,
            checkpointIntervalMillis = 600_000L,
            selectedObdAdapterAddress = "AA:BB:CC:DD:EE:FF",
            obdTelemetryEnabled = true,
            obdPollIntervalMillis = 80L,
        )
        val recorder = DriveRecorder(
            gps = gps,
            store = store,
            scope = scope,
            time = clock,
            settings = { settings },
            sessionIdFactory = { "session-anchor" },
            obdTelemetry = { obd.status.value.telemetry?.let { TimedObdTelemetry(it, obd.status.value.readingAtMillis) } },
        )
        val controller = DriveSessionController(
            recorder = recorder,
            carLink = FakeCarLink(),
            settingsStore = InMemoryRecorderSettingsStore(settings),
            store = store,
            scope = scope,
            time = clock,
            obd = obd,
        )

        /** Runs [rounds] poll rounds of the adapter at the configured 80 ms cadence. */
        fun polls(rounds: Int) {
            repeat(rounds) {
                clock.now += 80L
                testScope.advanceTimeBy(80L)
                testScope.runCurrent()
            }
        }
    }

    private val released = ObdTelemetry(brakePressed = false, brakePercent = 0.0, speedKph = 0.0, rpm = 700.0)
    private val pressed = ObdTelemetry(brakePressed = true, brakePercent = 96.0, speedKph = 0.0, rpm = 720.0)

    @Test
    fun aDeliberatePressAndReleaseBeforeDrivingIsStampedInTheSavedLog() = runTest {
        // Released, then held for half a second, then released again: the manual pre-drive mark.
        val fixture = Fixture(this, backgroundScope) { index -> if (index in 2..8) pressed else released }
        fixture.controller.start()
        runCurrent()
        assertTrue(fixture.controller.startManual())
        runCurrent()

        fixture.polls(rounds = 14)
        assertTrue(fixture.obd.polls.size >= 14, "the loop polled ${fixture.obd.polls.size} times")

        fixture.clock.now += 200L
        val finished = assertNotNull(fixture.controller.stopRecording())
        assertTrue(finished.saved)

        val saved = assertNotNull(fixture.store.read("session-anchor"))
        val anchor = assertNotNull(saved.session.syncAnchor, "no anchor in ${saved.session}")
        assertEquals(SyncAnchorKind.BRAKE_RELEASE, anchor.kind)
        // The mark must be the first released answer after the press, not the press itself.
        val index = fixture.obd.polls.indexOf(anchor.atMillis)
        assertTrue(index > 0, "the anchor is not at a poll instant: ${anchor.atMillis} in ${fixture.obd.polls}")
        assertEquals(false, fixture.scriptAt(index).brakePressed ?: true, "the anchor is the release, not the press")
        assertEquals(true, fixture.scriptAt(index - 1).brakePressed ?: false, "the press must precede the release")
        assertTrue(anchor.atMillis in saved.session.startedAtMillis..(saved.session.endedAtMillis ?: Long.MAX_VALUE))
    }

    @Test
    fun aTapTooShortToBeTheMarkStampsNothing() = runTest {
        val fixture = Fixture(this, backgroundScope) { index -> if (index == 4) pressed else released }
        fixture.controller.start()
        runCurrent()
        assertTrue(fixture.controller.startManual())
        runCurrent()

        fixture.polls(rounds = 14)
        fixture.clock.now += 200L
        fixture.controller.stopRecording()

        val saved = assertNotNull(fixture.store.read("session-anchor"))
        assertNull(saved.session.syncAnchor, "a one-round tap is not the mark: ${saved.session.syncAnchor}")
    }

    @Test
    fun aPressWhileTheCarIsMovingIsNotTheMark() = runTest {
        val fixture = Fixture(this, backgroundScope) { index -> if (index in 2..8) pressed else released }
        fixture.controller.start()
        runCurrent()
        assertTrue(fixture.controller.startManual())
        runCurrent()

        // The car is already rolling: the window closes on the first moving reading.
        fixture.gps.source.emit(
            GpsLocation(
                latitude = 37.5,
                longitude = 127.0,
                speedMetersPerSecond = 40.0 / 3.6,
                bearingDegrees = 90.0,
                altitudeMeters = 30.0,
                horizontalAccuracyMeters = 4.0,
                timestampMillis = fixture.clock.now,
            ),
        )
        runCurrent()
        fixture.polls(rounds = 14)

        fixture.clock.now += 200L
        fixture.controller.stopRecording()

        val saved = assertNotNull(fixture.store.read("session-anchor"))
        assertNull(saved.session.syncAnchor, "a brake press in traffic is not the mark: ${saved.session.syncAnchor}")
    }
}
