package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLogRetentionPlan
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.DriveStats
import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import com.easternkite.grrdrivelog.core.ObdTelemetry
import com.easternkite.grrdrivelog.core.TriggerKind
import com.easternkite.grrdrivelog.core.UdsDiffProbePlan
import com.easternkite.grrdrivelog.core.UdsDiffReportCodec
import com.easternkite.grrdrivelog.core.UdsProbePlan
import com.easternkite.grrdrivelog.core.UdsProbeQuery
import com.easternkite.grrdrivelog.core.UdsProbeReportCodec
import com.easternkite.grrdrivelog.core.UdsProbeResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import run.thespot.weft.sensor.gps.GpsLocation
import run.thespot.weft.sensor.gps.GpsPlugin

@OptIn(ExperimentalCoroutinesApi::class)
class DriveSessionControllerTest {
    private class FakeGps : GpsPlugin {
        val source = MutableSharedFlow<GpsLocation>(extraBufferCapacity = 64)
        override val locationUpdates: Flow<GpsLocation> = source
    }

    private class FakeCarLink : CarLinkSource {
        val source = MutableSharedFlow<CarLinkEvent>(replay = 1, extraBufferCapacity = 8)
        override val events: Flow<CarLinkEvent> = source

        /** What a re-read of the real link answers; `null` is "this host cannot tell". */
        var confirmAnswer: Boolean? = null
        var confirmCalls: Int = 0
            private set

        override suspend fun confirmConnected(): Boolean? {
            confirmCalls += 1
            return confirmAnswer
        }
    }

    private class FakeCarBluetoothDeviceCatalog(
        var devices: List<BondedBluetoothDevice> = emptyList(),
        var permissionGranted: Boolean = true,
    ) : CarBluetoothDeviceCatalog {
        var selectionChangedCount: Int = 0
            private set

        override fun bondedDevices(): List<BondedBluetoothDevice> = devices

        override fun canReadBondedDevices(): Boolean = permissionGranted

        override fun onCarSelectionChanged() {
            selectionChangedCount += 1
        }
    }

    private class FakeObd(
        var permissionGranted: Boolean = true,
        var failure: Exception? = null,
        var pollFailure: Exception? = null,
        var probeFailure: Exception? = null,
        var probeGate: CompletableDeferred<Unit>? = null,
        var polledRpm: Double? = 1726.0,
        var clock: Clock? = null,
        var devices: List<ObdAdapterDevice> = listOf(
            ObdAdapterDevice(id = "0C:8B:FD:71:24:31", name = "OBDII", rssi = -81),
            ObdAdapterDevice(id = "66:1E:21:22:09:E0", name = "ELM327 BLE", rssi = -55, advertisesElm327Service = true),
        ),
    ) : ObdTelemetrySource {
        private val mutableStatus = MutableStateFlow(ObdStatus())
        override val status: StateFlow<ObdStatus> = mutableStatus.asStateFlow()
        var connectCalls: Int = 0
            private set
        var disconnectCalls: Int = 0
            private set
        var pollCalls: Int = 0
            private set
        var probeCalls: Int = 0
            private set
        var probedQueries: List<UdsProbeQuery> = emptyList()
            private set
        val probeResults: List<UdsProbeResult> = UdsProbePlan.queries.mapIndexed { index, query ->
            UdsProbeResult(
                header = query.header,
                command = query.command,
                rawResponse = if (index == 0) "7E8 06 41 00 BE 3E B8 13" else "NO DATA",
                isPositiveResponse = index == 0,
                elapsedMs = index.toLong(),
                respondentHeader = if (index == 0) "7E8" else null,
            )
        }
        var connectedId: String? = null
            private set

        override fun canScan(): Boolean = permissionGranted

        override fun scan(): Flow<ObdAdapterDevice> = flow { devices.forEach { emit(it) } }

        override suspend fun connect(deviceId: String) {
            connectCalls += 1
            failure?.let { throw it }
            connectedId = deviceId
            mutableStatus.value = ObdStatus(
                connection = ObdConnectionState.CONNECTED,
                deviceName = "ELM327 BLE",
                adapterIdentity = "ELM327 v2.2",
            )
        }

        override suspend fun poll(): ObdTelemetry? {
            pollCalls += 1
            pollFailure?.let { throw it }
            val rpm = polledRpm
            val reading = rpm?.let { ObdTelemetry(rpm = it, coolantTempC = 83.0) }
            val readingAt = if (reading != null) (clock?.now ?: 1_796_193_000_000L) else 0L
            mutableStatus.value = mutableStatus.value.copy(telemetry = reading, readingAtMillis = readingAt)
            return reading
        }

        fun dropLinkWithError() {
            connectedId = null
            mutableStatus.value = ObdStatus(
                connection = ObdConnectionState.ERROR,
                telemetry = null,
                message = "OBD-II 어댑터에 연결하지 못했습니다",
                readingAtMillis = 0L,
            )
        }

        override suspend fun probe(
            queries: List<UdsProbeQuery>,
            queryTimeoutMillis: Long,
            onResult: (UdsProbeResult) -> Unit,
        ): List<UdsProbeResult> {
            probeCalls += 1
            probedQueries = queries
            probeGate?.await()
            probeFailure?.let { throw it }
            probeResults.forEach(onResult)
            return probeResults
        }

        override suspend fun disconnect() {
            disconnectCalls += 1
            connectedId = null
            mutableStatus.value = ObdStatus()
        }
    }

    private class Clock(var now: Long = 1_796_193_000_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    private val settings = RecorderSettings(
        autoStartOnCarBluetooth = true,
        autoStopOnCarDisconnect = true,
        stopGraceMillis = 45_000L,
        discardShorterThanMillis = 0L,
        discardShorterThanMeters = 0.0,
        checkpointIntervalMillis = 600_000L,
        minimumSampleIntervalMillis = 0L,
        selectedCarBluetoothAddress = "AA:BB",
        selectedCarBluetoothName = "GRANDEUR",
    )

    private inner class Fixture(
        scope: CoroutineScope,
        carBluetooth: CarBluetoothDeviceCatalog? = null,
        recorderSettings: RecorderSettings = settings,
        val obd: FakeObd? = null,
        val store: DriveLogStore = InMemoryDriveLogStore(),
        val retentionGuard: RetentionGuardStore = NeverAcknowledgedRetentionGuard,
    ) {
        val gps = FakeGps()
        val carLink = FakeCarLink()
        val settingsStore = InMemoryRecorderSettingsStore(recorderSettings)
        val clock = Clock()
        val recorder = DriveRecorder(
            gps = gps,
            store = store,
            scope = scope,
            time = clock,
            settings = { recorderSettings },
            sessionIdFactory = { "session-1" },
        )
        val controller = DriveSessionController(
            recorder = recorder,
            carLink = carLink,
            settingsStore = settingsStore,
            store = store,
            scope = scope,
            time = clock,
            carBluetooth = carBluetooth,
            obd = obd,
            retentionGuard = retentionGuard,
        )
    }

    private fun location(clock: Clock, offsetMillis: Long, accuracyMeters: Double? = null) = GpsLocation(
        latitude = 37.5,
        longitude = 127.0,
        speedMetersPerSecond = 15.0,
        bearingDegrees = 0.0,
        horizontalAccuracyMeters = accuracyMeters,
        timestampMillis = clock.now + offsetMillis,
    )

    @Test
    fun selectingAnObdAdapterPersistsItAndConnects() = runTest {
        val obd = FakeObd()
        val fixture = Fixture(backgroundScope, obd = obd)
        fixture.controller.start()
        runCurrent()

        val device = ObdAdapterDevice(id = "66:1E:21:22:09:E0", name = "ELM327 BLE", rssi = -55, advertisesElm327Service = true)
        fixture.controller.selectObdAdapter(device)
        runCurrent()

        assertEquals("66:1E:21:22:09:E0", fixture.controller.state.value.settings.selectedObdAdapterAddress)
        assertEquals("ELM327 BLE", fixture.controller.state.value.settings.selectedObdAdapterName)
        assertEquals(1, obd.connectCalls)
        assertTrue(fixture.controller.state.value.obd.isConnected)
        assertNotNull(fixture.controller.state.value.message)
    }

    @Test
    fun scanListsElm327AdaptersFirst() = runTest {
        val obd = FakeObd()
        val fixture = Fixture(backgroundScope, obd = obd)
        fixture.controller.start()
        runCurrent()

        fixture.controller.scanObdAdapters()
        runCurrent()

        val devices = fixture.controller.state.value.obdDevices
        assertEquals(2, devices.size)
        assertTrue(devices.first().advertisesElm327Service, "the 0xFFF0 adapter sorts first")
        assertFalse(fixture.controller.state.value.obdScanning)
    }

    @Test
    fun theFastTickPeriodSetsTheRoundRateInsteadOfAnExtraSleep() = runTest {
        val obd = FakeObd()
        val fixture = Fixture(
            backgroundScope,
            recorderSettings = settings.copy(
                selectedObdAdapterAddress = "66:1E:21:22:09:E0",
                selectedObdAdapterName = "ELM327 BLE",
                obdPollIntervalMillis = 80L,
            ),
            obd = obd,
        )
        fixture.controller.start()
        runCurrent()
        fixture.controller.startManual()
        runCurrent()

        val callsBefore = obd.pollCalls
        advanceTimeBy(1_000L)
        runCurrent()
        val rounds = obd.pollCalls - callsBefore

        // 1000 ms / 80 ms = 12 rounds; a sleep added on top of the round would cap it far lower.
        assertTrue(rounds in 10..14, "an 80 ms period must give about twelve rounds a second: $rounds")

        fixture.clock.now += 120_000
        fixture.controller.stopRecording()
    }

    @Test
    fun aSlowerPollPeriodGivesFewerRounds() = runTest {
        val obd = FakeObd()
        val fixture = Fixture(
            backgroundScope,
            recorderSettings = settings.copy(
                selectedObdAdapterAddress = "66:1E:21:22:09:E0",
                selectedObdAdapterName = "ELM327 BLE",
                obdPollIntervalMillis = 400L,
            ),
            obd = obd,
        )
        fixture.controller.start()
        runCurrent()
        fixture.controller.startManual()
        runCurrent()

        val callsBefore = obd.pollCalls
        advanceTimeBy(1_000L)
        runCurrent()
        val rounds = obd.pollCalls - callsBefore

        assertTrue(rounds in 1..3, "a 400 ms period must give two or three rounds a second: $rounds")

        fixture.clock.now += 120_000
        fixture.controller.stopRecording()
    }

    @Test
    fun aSessionPollsTheAdapterAndStopReleasesIt() = runTest {
        val obd = FakeObd()
        val fixture = Fixture(
            backgroundScope,
            recorderSettings = settings.copy(
                selectedObdAdapterAddress = "66:1E:21:22:09:E0",
                selectedObdAdapterName = "ELM327 BLE",
                obdPollIntervalMillis = 300L,
            ),
            obd = obd,
        )
        fixture.controller.start()
        runCurrent()

        fixture.controller.startManual()
        runCurrent()
        advanceTimeBy(1_000L)
        runCurrent()

        assertNotNull(fixture.controller.state.value.recorder.session)
        assertEquals(1, obd.connectCalls)
        assertTrue(obd.pollCalls >= 2, "the adapter should be polled while recording: ${obd.pollCalls}")

        fixture.clock.now += 120_000
        fixture.controller.stopRecording()
        runCurrent()

        assertEquals(1, obd.disconnectCalls, "stopping hands the adapter back")
        assertNull(fixture.controller.state.value.recorder.session)
    }

    @Test
    fun anObdFailureLeavesTheRecordingRunning() = runTest {
        val obd = FakeObd(failure = IllegalStateException("adapter gone"))
        val fixture = Fixture(
            backgroundScope,
            recorderSettings = settings.copy(
                selectedObdAdapterAddress = "66:1E:21:22:09:E0",
                obdPollIntervalMillis = 300L,
            ),
            obd = obd,
        )
        fixture.controller.start()
        runCurrent()

        fixture.controller.startManual()
        runCurrent()
        // The retry that runs while the session is recording is what carries the notice (the first
        // connect attempt happened before the manual start), and the backoff ladder starts at 5 s.
        fixture.clock.now += 6_000L
        advanceTimeBy(6_000L)
        runCurrent()

        assertNotNull(fixture.controller.state.value.recorder.session, "telemetry must never end a drive")
        assertNotNull(fixture.controller.state.value.message)

        fixture.clock.now += 120_000
        fixture.controller.stopRecording()
    }

    @Test
    fun probePausesPollingAndResumesItAfterSavingTheReport() = runTest {
        val probeGate = CompletableDeferred<Unit>()
        val obd = FakeObd(probeGate = probeGate)
        val fixture = Fixture(
            backgroundScope,
            recorderSettings = settings.copy(
                selectedObdAdapterAddress = "66:1E:21:22:09:E0",
                selectedObdAdapterName = "ELM327 BLE",
                obdPollIntervalMillis = 300L,
            ),
            obd = obd,
        )
        fixture.controller.start()
        runCurrent()
        fixture.controller.startManual()
        runCurrent()
        advanceTimeBy(600L)
        runCurrent()
        val callsBeforeProbe = obd.pollCalls

        fixture.controller.runUdsProbe()
        runCurrent()

        assertTrue(fixture.controller.state.value.udsProbe.running)
        assertEquals(1, obd.probeCalls)
        val pausedCalls = obd.pollCalls
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(pausedCalls, obd.pollCalls)
        assertTrue(pausedCalls >= callsBeforeProbe)

        probeGate.complete(Unit)
        runCurrent()

        val probeState = fixture.controller.state.value.udsProbe
        assertFalse(probeState.running)
        assertEquals(UdsProbePlan.queries.size, probeState.completed)
        assertEquals(1, probeState.answered)
        assertEquals(UdsProbePlan.queries, obd.probedQueries)
        val report = UdsProbeReportCodec.decode(assertNotNull(probeState.reportJson))
        assertEquals(obd.probeResults, report.results)
        assertTrue(assertNotNull(probeState.reportFileName).matches(Regex("uds-probe-\\d{8}T\\d{6}\\.json")))
        assertNotNull(fixture.controller.state.value.recorder.session)

        val callsAfterProbe = obd.pollCalls
        advanceTimeBy(350L)
        runCurrent()
        assertTrue(obd.pollCalls > callsAfterProbe, "polling should resume while the session records")
        fixture.clock.now += 120_000L
        fixture.controller.stopRecording()
    }

    @Test
    fun twoStepDiffScanKeepsTheBaselineAndPublishesTheComparison() = runTest {
        val obd = FakeObd()
        val fixture = Fixture(
            backgroundScope,
            recorderSettings = settings.copy(selectedObdAdapterAddress = "66:1E:21:22:09:E0"),
            obd = obd,
        )
        fixture.controller.start()
        runCurrent()

        fixture.controller.captureUdsDiffAction()
        runCurrent()
        assertEquals(0, obd.probeCalls)
        assertTrue(assertNotNull(fixture.controller.state.value.message).contains("기준(정지)을 먼저"))

        fixture.controller.captureUdsDiffBaseline()
        runCurrent()

        val baseline = fixture.controller.state.value.udsDiff
        assertEquals(UdsDiffPhase.BASELINE_READY, baseline.phase)
        assertEquals(UdsDiffProbePlan.queries, obd.probedQueries)
        assertTrue(baseline.hasBaseline)
        assertFalse(baseline.hasReport)

        fixture.controller.captureUdsDiffAction()
        runCurrent()

        val compared = fixture.controller.state.value.udsDiff
        assertEquals(UdsDiffPhase.COMPARED, compared.phase)
        assertEquals(2, obd.probeCalls)
        val report = UdsDiffReportCodec.decode(assertNotNull(compared.reportJson))
        assertEquals(compared.changedBytes, report.changedByteCount)
        assertEquals(compared.compared, report.comparedCount)
        assertTrue(assertNotNull(compared.reportFileName).matches(Regex("uds-diff-\\d{8}T\\d{6}\\.json")))
    }

    @Test
    fun probeWithoutASelectedAdapterDoesNotCallTheSource() = runTest {
        val obd = FakeObd()
        val fixture = Fixture(backgroundScope, obd = obd)
        fixture.controller.start()
        runCurrent()

        fixture.controller.runUdsProbe()
        runCurrent()

        assertEquals(0, obd.probeCalls)
        assertTrue(assertNotNull(fixture.controller.state.value.message).contains("먼저 선택하세요"))
        assertFalse(fixture.controller.state.value.udsProbe.running)
    }

    @Test
    fun disconnectingDuringAProbeStopsItWithoutRestartingPolling() = runTest {
        val probeGate = CompletableDeferred<Unit>()
        val obd = FakeObd(probeGate = probeGate)
        val fixture = Fixture(
            backgroundScope,
            recorderSettings = settings.copy(selectedObdAdapterAddress = "66:1E:21:22:09:E0"),
            obd = obd,
        )
        fixture.controller.start()
        runCurrent()
        fixture.controller.startManual()
        runCurrent()

        fixture.controller.runUdsProbe()
        runCurrent()
        assertTrue(fixture.controller.state.value.udsProbe.running)

        fixture.controller.disconnectObdAdapter()
        runCurrent()

        assertFalse(fixture.controller.state.value.udsProbe.running)
        assertEquals(1, obd.disconnectCalls)
        val callsAfterDisconnect = obd.pollCalls
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(callsAfterDisconnect, obd.pollCalls, "a released adapter must not be polled again")
        fixture.clock.now += 120_000L
        fixture.controller.stopRecording()
    }

    @Test
    fun failedProbeKeepsThePreviousReportAndRecordingActive() = runTest {        val obd = FakeObd()
        val fixture = Fixture(
            backgroundScope,
            recorderSettings = settings.copy(selectedObdAdapterAddress = "66:1E:21:22:09:E0"),
            obd = obd,
        )
        fixture.controller.start()
        runCurrent()
        fixture.controller.startManual()
        runCurrent()

        fixture.controller.runUdsProbe()
        runCurrent()
        val previousReport = assertNotNull(fixture.controller.state.value.udsProbe.reportJson)
        obd.probeFailure = IllegalStateException("probe link lost")

        fixture.controller.runUdsProbe()
        runCurrent()

        assertFalse(fixture.controller.state.value.udsProbe.running)
        assertTrue(assertNotNull(fixture.controller.state.value.message).contains("UDS 프로브가 중단됐습니다"))
        assertEquals(previousReport, fixture.controller.state.value.udsProbe.reportJson)
        assertNotNull(fixture.controller.state.value.recorder.session)
        fixture.clock.now += 120_000L
        fixture.controller.stopRecording()
    }

    @Test
    fun carConnectionStartsSessionAutomatically() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        assertTrue(fixture.controller.state.value.initialized)

        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"))
        runCurrent()

        val session = assertNotNull(fixture.controller.state.value.recorder.session)
        assertEquals(TriggerKind.CAR_BLUETOOTH, session.trigger.kind)
        assertEquals(CarLinkStatus.CONNECTED, fixture.controller.state.value.carLink.status)

        fixture.clock.now += 120_000
        fixture.controller.stopRecording()
    }

    @Test
    fun aCarLinkStartWaitsForTheForegroundHost() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        // The service has not raised its foreground notification yet, so the gate is closed: no session may
        // exist without a host, because a session without one is the ghost the 12/12 drive froze in.
        fixture.controller.setRecordingHost(false)

        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"))
        runCurrent()
        assertNull(fixture.controller.state.value.recorder.session)

        // The host stands: the held request is applied, with the trigger that asked for it.
        fixture.controller.setRecordingHost(true)
        runCurrent()
        val session = assertNotNull(fixture.controller.state.value.recorder.session)
        assertEquals(TriggerKind.CAR_BLUETOOTH, session.trigger.kind)

        fixture.clock.now += 120_000
        fixture.controller.stopRecording()
    }

    @Test
    fun aHeldStartIsDroppedWhenTheHostNeverStands() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        fixture.controller.setRecordingHost(false)
        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"))
        runCurrent()
        // The foreground start was refused, and a host that appears later must not replay the request.
        fixture.controller.setRecordingHost(false)
        fixture.controller.setRecordingHost(true)
        runCurrent()
        assertNull(fixture.controller.state.value.recorder.session)
    }

    @Test
    fun aLostSessionIsContinuedWhenTheCarComesBack() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        fixture.controller.offerResume(
            RecoveredSession(
                id = "session-0",
                endedAtMillis = fixture.clock.now - 600_000L,
                stats = DriveStats.EMPTY,
                kept = true,
                discardReason = null,
            ),
        )

        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"))
        runCurrent()

        val session = assertNotNull(fixture.controller.state.value.recorder.session)
        assertEquals(TriggerKind.RESUME, session.trigger.kind)
        assertEquals("session-0", session.trigger.resumedFrom)

        fixture.clock.now += 120_000
        fixture.controller.stopRecording()
    }

    @Test
    fun aSessionLostSecondsAgoIsNotContinued() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        fixture.controller.offerResume(
            RecoveredSession(
                id = "session-0",
                endedAtMillis = fixture.clock.now - 5_000L,
                stats = DriveStats.EMPTY,
                kept = true,
                discardReason = null,
            ),
        )

        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"))
        runCurrent()

        // A stop five seconds ago is a restart beside a stop, not a lost drive: the link starts its own
        // automatic session and the two files stay separate.
        val session = assertNotNull(fixture.controller.state.value.recorder.session)
        assertEquals(TriggerKind.CAR_BLUETOOTH, session.trigger.kind)
        assertNull(session.trigger.resumedFrom)

        fixture.clock.now += 120_000
        fixture.controller.stopRecording()
    }

    @Test
    fun disconnectStopsAfterGraceAndSaves() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"))
        runCurrent()
        fixture.gps.source.emit(location(fixture.clock, 0))
        runCurrent()

        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.DISCONNECTED, "GRANDEUR", "AA:BB", "classic"))
        runCurrent()
        assertNotNull(fixture.controller.state.value.pendingStopAtMillis)

        fixture.clock.now += 120_000
        advanceTimeBy(45_001L)
        runCurrent()

        assertNull(fixture.controller.state.value.recorder.session)
        assertEquals(1, fixture.store.list().size)
        assertNotNull(fixture.controller.state.value.message)
    }

    @Test
    fun reconnectDuringGraceKeepsRecording() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"))
        runCurrent()

        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.DISCONNECTED, "GRANDEUR", "AA:BB", "classic"))
        runCurrent()
        advanceTimeBy(10_000L)
        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"))
        runCurrent()
        assertNull(fixture.controller.state.value.pendingStopAtMillis)

        advanceTimeBy(60_000L)
        runCurrent()
        assertNotNull(fixture.controller.state.value.recorder.session)

        fixture.controller.stopRecording()
    }

    @Test
    fun aLinkConfirmedAtTheEndOfTheGraceKeepsTheDrive() = runTest {
        // The 2-minute cutoff: one false DISCONNECTED scheduled the stop, and the re-read at the end of
        // the grace is the last chance to notice that the car never left.
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"))
        runCurrent()
        fixture.gps.source.emit(location(fixture.clock, 0))
        runCurrent()

        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.DISCONNECTED, "GRANDEUR", "AA:BB", "a2dp"))
        runCurrent()
        assertNotNull(fixture.controller.state.value.pendingStopAtMillis)

        fixture.carLink.confirmAnswer = true
        fixture.clock.now += 120_000
        advanceTimeBy(45_001L)
        runCurrent()

        assertEquals(1, fixture.carLink.confirmCalls)
        assertNull(fixture.controller.state.value.pendingStopAtMillis)
        assertNotNull(fixture.controller.state.value.recorder.session)
        assertNotNull(fixture.controller.state.value.message)

        fixture.controller.stopRecording()
    }

    @Test
    fun aRecheckThatCannotTellStillEndsTheGraceStop() = runTest {
        // A host with no answer (no adapter, no permission, a fake) must not keep a session alive for
        // ever: the event that scheduled the stop is all there is, and the stop proceeds on it.
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"))
        runCurrent()
        fixture.gps.source.emit(location(fixture.clock, 0))
        runCurrent()

        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.DISCONNECTED, "GRANDEUR", "AA:BB", "classic"))
        runCurrent()

        fixture.carLink.confirmAnswer = null
        fixture.clock.now += 120_000
        advanceTimeBy(45_001L)
        runCurrent()

        assertEquals(1, fixture.carLink.confirmCalls)
        assertNull(fixture.controller.state.value.recorder.session)
    }

    @Test
    fun aCancelledStopStillClosesTheSession() = runTest {
        val store = GatedDriveLogStore()
        val fixture = Fixture(backgroundScope, store = store)
        fixture.controller.start()
        runCurrent()
        assertTrue(fixture.controller.startManual())
        runCurrent()
        fixture.gps.source.emit(location(fixture.clock, 0))
        runCurrent()

        fixture.clock.now += 5_000
        val call = launch { fixture.controller.stopRecording() }
        store.entered.await()

        // The caller's scope dies while the log is being written; the close-out must still finish.
        call.cancel()
        store.gate.complete(Unit)
        call.join()

        runCurrent()
        assertNull(fixture.controller.state.value.recorder.session)
        val finished = assertNotNull(fixture.controller.state.value.lastFinished)
        assertTrue(finished.saved)
        val saved = assertNotNull(store.savedLog)
        assertEquals(fixture.clock.now, saved.session.endedAtMillis)
    }

    @Test
    fun manualStartAndStopWorkWithoutCarLink() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()

        assertTrue(fixture.controller.startManual())
        runCurrent()
        assertNotNull(fixture.controller.state.value.recorder.session)

        fixture.clock.now += 5_000
        val finished = assertNotNull(fixture.controller.stopRecording())
        runCurrent()
        assertTrue(finished.saved)
        assertNull(fixture.controller.state.value.recorder.session)
    }

    @Test
    fun settingsChangesArePersistedAndDisableAutoStart() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()

        fixture.controller.updateSettings { it.copy(autoStartOnCarBluetooth = false) }
        runCurrent()
        assertEquals(false, fixture.settingsStore.load().autoStartOnCarBluetooth)

        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"))
        runCurrent()
        assertNull(fixture.controller.state.value.recorder.session)
    }

    @Test
    fun carBluetoothCatalogRefreshesAndSelectionPersists() = runTest {
        val device = BondedBluetoothDevice(name = "My Car", address = "11:22:33")
        val catalog = FakeCarBluetoothDeviceCatalog(devices = listOf(device), permissionGranted = true)
        val fixture = Fixture(backgroundScope, catalog)
        fixture.controller.start()
        runCurrent()

        assertEquals(listOf(device), fixture.controller.state.value.carBluetoothDevices)
        assertEquals(true, fixture.controller.state.value.carBluetoothPermissionGranted)

        fixture.controller.updateSettings { it.copy(autoStartOnCarBluetooth = false) }
        fixture.controller.selectCarBluetoothDevice(device)
        assertEquals("11:22:33", fixture.settingsStore.load().selectedCarBluetoothAddress)
        assertEquals("My Car", fixture.settingsStore.load().selectedCarBluetoothName)
        assertEquals(true, fixture.settingsStore.load().autoStartOnCarBluetooth)
        assertEquals(1, catalog.selectionChangedCount)

        fixture.controller.updateSettings { it.copy(autoStartOnCarBluetooth = false) }
        fixture.controller.selectCarBluetoothDevice(null)
        val cleared = fixture.settingsStore.load()
        assertNull(cleared.selectedCarBluetoothAddress)
        assertNull(cleared.selectedCarBluetoothName)
        assertEquals(false, cleared.autoStartOnCarBluetooth)
        assertEquals(2, catalog.selectionChangedCount)
        assertEquals(listOf(device), fixture.controller.state.value.carBluetoothDevices)
    }

    @Test
    fun deleteRemovesStoredSession() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        fixture.controller.startManual()
        runCurrent()
        fixture.clock.now += 2_000
        fixture.controller.stopRecording()
        runCurrent()
        assertEquals(1, fixture.controller.state.value.sessions.size)

        assertTrue(fixture.controller.deleteSession("session-1"))
        assertEquals(0, fixture.controller.state.value.sessions.size)
        assertNull(fixture.controller.exportJson("session-1"))
    }

    @Test
    fun reconnectsAutomaticallyAfterLinkErrorDuringRecording() = runTest {
        val obd = FakeObd()
        val fixture = Fixture(
            backgroundScope,
            recorderSettings = settings.copy(
                selectedObdAdapterAddress = "66:1E:21:22:09:E0",
                selectedObdAdapterName = "ELM327 BLE",
                obdPollIntervalMillis = 300L,
            ),
            obd = obd,
        )
        obd.clock = fixture.clock
        fixture.controller.start()
        runCurrent()

        fixture.controller.startManual()
        runCurrent()
        assertEquals(1, obd.connectCalls)
        assertTrue(fixture.controller.state.value.obd.isConnected)

        obd.dropLinkWithError()
        runCurrent()
        assertFalse(fixture.controller.state.value.obd.isConnected)

        // Backoff is 5 s; must not reconnect immediately at 2 s.
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(1, obd.connectCalls)

        // After the 5 s backoff elapses (plus one 300 ms poll sleep), it reconnects automatically.
        advanceTimeBy(3_500L)
        runCurrent()
        assertEquals(2, obd.connectCalls)
        assertTrue(fixture.controller.state.value.obd.isConnected)

        fixture.clock.now += 120_000L
        fixture.controller.stopRecording()
    }

    @Test
    fun manualDisconnectSuppressesAutomaticReconnect() = runTest {
        val obd = FakeObd()
        val fixture = Fixture(
            backgroundScope,
            recorderSettings = settings.copy(
                selectedObdAdapterAddress = "66:1E:21:22:09:E0",
                selectedObdAdapterName = "ELM327 BLE",
                obdPollIntervalMillis = 300L,
            ),
            obd = obd,
        )
        obd.clock = fixture.clock
        fixture.controller.start()
        runCurrent()

        fixture.controller.setAppInForeground(true)
        runCurrent()
        assertEquals(1, obd.connectCalls)

        fixture.controller.disconnectObdAdapter()
        runCurrent()
        assertFalse(fixture.controller.state.value.obd.isConnected)

        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(1, obd.connectCalls, "manual disconnect must keep auto-reconnect suppressed")
    }

    @Test
    fun foregroundAppConnectsToSavedObdAdapterEvenWhenIdle() = runTest {
        val obd = FakeObd()
        val fixture = Fixture(
            backgroundScope,
            recorderSettings = settings.copy(
                selectedObdAdapterAddress = "66:1E:21:22:09:E0",
                selectedObdAdapterName = "ELM327 BLE",
            ),
            obd = obd,
        )
        // The app lowers the host gate before anything can start (GrrAppModule), and the adapter is only
        // polled while something is standing: a process with no foreground service does not hold the
        // adapter, which is what leaves it free for the driver's other diagnostic apps.
        fixture.controller.setRecordingHost(false)
        fixture.controller.start()
        runCurrent()
        assertEquals(0, obd.connectCalls)

        fixture.controller.setAppInForeground(true)
        runCurrent()

        assertEquals(1, obd.connectCalls)
        assertEquals("66:1E:21:22:09:E0", obd.connectedId)
        assertTrue(fixture.controller.state.value.obd.isConnected)
        assertNull(fixture.controller.state.value.recorder.session)
    }

    @Test
    fun ignitionOffStopsRecordingAfterQuietWindowWhileCarBluetoothStaysConnected() = runTest {
        val obd = FakeObd()
        val fixture = Fixture(
            backgroundScope,
            recorderSettings = settings.copy(
                selectedObdAdapterAddress = "66:1E:21:22:09:E0",
                selectedObdAdapterName = "ELM327 BLE",
                obdPollIntervalMillis = 1_000L,
            ),
            obd = obd,
        )
        obd.clock = fixture.clock
        fixture.controller.start()
        runCurrent()

        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"))
        runCurrent()
        assertNotNull(fixture.controller.state.value.recorder.session)

        // Engine runs above threshold, arming the ignition-off policy.
        obd.polledRpm = 1_500.0
        fixture.clock.now += 1_000L
        advanceTimeBy(1_000L)
        runCurrent()
        assertNotNull(fixture.controller.state.value.recorder.session)

        // Engine switches off (RPM = 0) while head-unit Bluetooth remains connected.
        // First quiet poll starts the 45 s timer.
        obd.polledRpm = 0.0
        fixture.clock.now += 1_000L
        advanceTimeBy(1_000L)
        runCurrent()

        repeat(44) {
            fixture.clock.now += 1_000L
            advanceTimeBy(1_000L)
            runCurrent()
        }
        assertNotNull(fixture.controller.state.value.recorder.session, "must wait the full 45 s")

        // Reaching 45 s after the first quiet reading stops the session automatically.
        fixture.clock.now += 1_000L
        advanceTimeBy(1_000L)
        runCurrent()

        assertNull(fixture.controller.state.value.recorder.session)
        assertEquals("시동이 꺼진 것으로 보여 기록을 종료했습니다", fixture.controller.state.value.message)
    }

    @Test
    fun engineRestartCancelsPendingIgnitionOffStop() = runTest {
        val obd = FakeObd()
        val fixture = Fixture(
            backgroundScope,
            recorderSettings = settings.copy(
                selectedObdAdapterAddress = "66:1E:21:22:09:E0",
                selectedObdAdapterName = "ELM327 BLE",
                obdPollIntervalMillis = 1_000L,
            ),
            obd = obd,
        )
        obd.clock = fixture.clock
        fixture.controller.start()
        runCurrent()

        fixture.controller.startManual()
        runCurrent()
        obd.polledRpm = 1_200.0
        fixture.clock.now += 1_000L
        advanceTimeBy(1_000L)
        runCurrent()

        // Engine goes quiet for 30 s, then restarts before the 45 s window completes.
        obd.polledRpm = 0.0
        repeat(30) {
            fixture.clock.now += 1_000L
            advanceTimeBy(1_000L)
            runCurrent()
        }
        assertNotNull(fixture.controller.state.value.recorder.session)

        obd.polledRpm = 820.0
        repeat(20) {
            fixture.clock.now += 1_000L
            advanceTimeBy(1_000L)
            runCurrent()
        }
        assertNotNull(fixture.controller.state.value.recorder.session, "restarted engine must keep recording")

        fixture.controller.stopRecording()
    }

    @Test
    fun theFirstRetentionPassIsHeldUntilTheDriverApprovesIt() = runTest {
        val guard = FakeRetentionGuard()
        val store = OverCeilingStore()
        val fixture = Fixture(backgroundScope, store = store, retentionGuard = guard)
        fixture.controller.start()
        runCurrent()

        fixture.controller.applyRetentionAtLaunch()

        // Nothing was deleted: the pass has never been agreed to on this install, and these sessions
        // have no other copy (`allowBackup="false"`).
        val notice = assertNotNull(fixture.controller.state.value.retention)
        assertEquals(listOf("s1", "s2"), notice.pendingIds)
        assertEquals(2_048L, notice.pendingBytes)
        assertEquals(0, store.enforced)
        assertNull(guard.acknowledged)

        fixture.controller.approveRetention()

        assertNull(fixture.controller.state.value.retention)
        assertEquals(1, store.enforced)
        assertEquals(1, guard.acknowledgeCalls)
        assertNotNull(fixture.controller.state.value.message)
    }

    @Test
    fun anInstallThatAlreadyAgreedPrunesOnTheLaunchPassAndSaysSo() = runTest {
        val guard = FakeRetentionGuard(acknowledged = 1_795_000_000_000L)
        val fixture = Fixture(backgroundScope, store = OverCeilingStore(), retentionGuard = guard)
        fixture.controller.start()
        runCurrent()

        fixture.controller.applyRetentionAtLaunch()

        assertNull(fixture.controller.state.value.retention)
        runCurrent()
        assertEquals("보관 정책으로 오래된 로그 2개를 정리했습니다", fixture.controller.state.value.message)
    }

    @Test
    fun dismissingTheNoticeKeepsTheSessionsAndTheHold() = runTest {
        val guard = FakeRetentionGuard()
        val store = OverCeilingStore()
        val fixture = Fixture(backgroundScope, store = store, retentionGuard = guard)
        fixture.controller.start()
        runCurrent()

        fixture.controller.applyRetentionAtLaunch()
        assertNotNull(fixture.controller.state.value.retention)

        fixture.controller.dismissRetentionNotice()
        fixture.controller.applyRetentionAtLaunch()

        // A dismissal is per session, not an agreement: the next pass holds the same plan again.
        assertNotNull(fixture.controller.state.value.retention)
        assertEquals(0, store.enforced)
        assertNull(guard.acknowledged)
    }

    @Test
    fun anAutomaticSessionEndsWhenTheCarAndTheAdapterBothGoSilent() = runTest {
        // 2026-12-13 14:58: the engine was off, the profile query had never answered, and the phone
        // still said `주행 기록 중`. Nothing the old code watched could end it — the grace window needs a
        // DISCONNECTED event, and the ignition stop needs a fresh RPM. The liveness rule ends it.
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "acl", confidence = CarLinkConfidence.CONFIRMED))
        runCurrent()
        fixture.gps.source.emit(location(fixture.clock, 0))
        runCurrent()
        assertNotNull(fixture.controller.state.value.recorder.session)

        // The link goes back to unknown (no broadcast, no profile answer) and nothing else reports.
        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.UNKNOWN, "GRANDEUR", "AA:BB", "watch"))
        runCurrent()

        repeat(300) {
            fixture.clock.now += 1_000L
            advanceTimeBy(1_000L)
            runCurrent()
        }

        assertNull(fixture.controller.state.value.recorder.session)
        assertEquals("차량 신호가 모두 끊겨 주행 기록을 마쳤습니다", fixture.controller.state.value.message)
    }

    @Test
    fun aConfirmedCarKeepsTheSessionPastTheSilenceWindow() = runTest {
        // The case the liveness rule must not break: the head unit stays linked on a motorway drive
        // with no adapter at all, so the only evidence is the link itself.
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"))
        runCurrent()

        repeat(360) {
            fixture.clock.now += 1_000L
            advanceTimeBy(1_000L)
            runCurrent()
        }

        assertNotNull(fixture.controller.state.value.recorder.session)
        fixture.controller.stopRecording()
    }

    @Test
    fun aDriveThatKeepsMovingIsNotEndedByASilentLink() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "acl", confidence = CarLinkConfidence.CONFIRMED))
        runCurrent()
        fixture.carLink.source.emit(CarLinkEvent(CarLinkStatus.UNKNOWN, "GRANDEUR", "AA:BB", "watch"))
        runCurrent()

        // Six minutes of a drive the platform will not confirm: GPS keeps reporting movement, and a fix
        // without an accuracy radius would be filtered out before the recorder ever saw it.
        repeat(72) { step ->
            fixture.gps.source.emit(location(fixture.clock, step * 5_000L, accuracyMeters = 4.0))
            repeat(5) {
                fixture.clock.now += 1_000L
                advanceTimeBy(1_000L)
                runCurrent()
            }
        }

        assertNotNull(fixture.controller.state.value.recorder.session)
        fixture.controller.stopRecording()
    }

    @Test
    fun aManualSessionIsNotEndedBySilence() = runTest {
        // The driver pressed start: only the engine going quiet or the driver's own stop ends it.
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()
        fixture.controller.startManual()
        runCurrent()
        assertNotNull(fixture.controller.state.value.recorder.session)

        repeat(360) {
            fixture.clock.now += 1_000L
            advanceTimeBy(1_000L)
            runCurrent()
        }

        assertNotNull(fixture.controller.state.value.recorder.session)
        fixture.controller.stopRecording()
    }

    /**
     * A store whose directory is always over the ceiling, so a pass always has something to delete.
     *
     * The in-memory store keeps everything by design, which is why the guard's cases cannot be written
     * against it: they need a pass that would really delete.
     */    private class OverCeilingStore(
        private val doomed: List<String> = listOf("s1", "s2"),
    ) : DriveLogStore by InMemoryDriveLogStore() {
        /** How many times a pass actually ran (the held case must leave this at zero). */
        var enforced: Int = 0
            private set

        override suspend fun pendingRetention(nowMillis: Long): DriveLogRetentionPlan =
            DriveLogRetentionPlan(ids = doomed, bytes = 2_048L)

        override suspend fun enforceRetention(nowMillis: Long): List<String> {
            enforced += 1
            return doomed
        }
    }

    private class FakeRetentionGuard(var acknowledged: Long? = null) : RetentionGuardStore {
        var acknowledgeCalls: Int = 0
            private set

        override suspend fun acknowledgedAtMillis(): Long? = acknowledged

        override suspend fun acknowledge(atMillis: Long) {
            acknowledgeCalls += 1
            acknowledged = atMillis
        }
    }
}
