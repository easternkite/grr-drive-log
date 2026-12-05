package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import com.easternkite.grrdrivelog.core.ObdTelemetry
import com.easternkite.grrdrivelog.core.UdsProbeQuery
import com.easternkite.grrdrivelog.core.UdsProbeResult
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustPreset
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustSynth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import run.thespot.weft.sensor.gps.GpsLocation
import run.thespot.weft.sensor.gps.GpsPlugin

@OptIn(ExperimentalCoroutinesApi::class)
class DriveSessionControllerExhaustTest {
    private class FakeGps : GpsPlugin {
        override val locationUpdates: Flow<GpsLocation> = MutableSharedFlow(extraBufferCapacity = 8)
    }

    private class FakeCarLink : CarLinkSource {
        override val events: Flow<CarLinkEvent> = MutableSharedFlow(replay = 1, extraBufferCapacity = 8)
    }

    private class FakeObd(private val clock: Clock) : ObdTelemetrySource {
        private val mutableStatus = MutableStateFlow(ObdStatus())
        override val status: StateFlow<ObdStatus> = mutableStatus.asStateFlow()

        override fun canScan(): Boolean = true

        override fun scan(): Flow<ObdAdapterDevice> = emptyFlow()

        override suspend fun connect(deviceId: String) {
            mutableStatus.value = ObdStatus(
                connection = ObdConnectionState.CONNECTED,
                deviceName = "ELM327 BLE",
                adapterIdentity = "ELM327 v2.2",
            )
        }

        override suspend fun poll(): ObdTelemetry? = mutableStatus.value.telemetry

        val reactiveCalls: MutableList<Boolean> = mutableListOf()

        override fun setReactiveExhaustPolling(enabled: Boolean) {
            reactiveCalls += enabled
        }

        override suspend fun probe(
            queries: List<UdsProbeQuery>,
            queryTimeoutMillis: Long,
            onResult: (UdsProbeResult) -> Unit,
        ): List<UdsProbeResult> = emptyList()

        override suspend fun disconnect() {
            mutableStatus.value = ObdStatus()
        }

        fun emitStatus(status: ObdStatus) {
            mutableStatus.value = status
        }

        fun emitConnectedReading(rpm: Double, throttlePct: Double?, atMillis: Long = clock.now) {
            mutableStatus.value = ObdStatus(
                connection = ObdConnectionState.CONNECTED,
                deviceName = "ELM327 BLE",
                adapterIdentity = "ELM327 v2.2",
                telemetry = ObdTelemetry(rpm = rpm, throttlePct = throttlePct),
                readingAtMillis = atMillis,
            )
        }
    }

    private class FakeExhaustSynth : ExhaustSynth {
        data class StartCall(val preset: ExhaustPreset, val volume: Float)
        data class TargetCall(val rpm: Double?, val throttlePct: Double?)

        private val mutablePlaying = MutableStateFlow(false)
        override val playing: StateFlow<Boolean> = mutablePlaying.asStateFlow()

        val startCalls = mutableListOf<StartCall>()
        val targetCalls = mutableListOf<TargetCall>()
        val sweepCalls = mutableListOf<StartCall>()
        var stopCalls: Int = 0
            private set
        var releaseCalls: Int = 0
            private set

        override fun updateTarget(rpm: Double?, throttlePct: Double?) {
            targetCalls += TargetCall(rpm, throttlePct)
        }

        override suspend fun start(preset: ExhaustPreset, volume: Float) {
            startCalls += StartCall(preset, volume)
            mutablePlaying.value = true
        }

        override fun stop() {
            stopCalls += 1
            mutablePlaying.value = false
        }

        override fun playTestSweep(preset: ExhaustPreset, volume: Float) {
            sweepCalls += StartCall(preset, volume)
            mutablePlaying.value = true
        }

        override fun release() {
            releaseCalls += 1
            mutablePlaying.value = false
        }

        fun finishSweep() {
            mutablePlaying.value = false
        }
    }

    private class Clock(var now: Long = 1_796_193_000_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    private inner class Fixture(
        scope: CoroutineScope,
        initialSettings: RecorderSettings = RecorderSettings(
            selectedObdAdapterAddress = "66:1E:21:22:09:E0",
            selectedObdAdapterName = "ELM327 BLE",
        ),
        val synth: FakeExhaustSynth? = FakeExhaustSynth(),
    ) {
        val clock = Clock()
        val obd = FakeObd(clock)
        val settingsStore = InMemoryRecorderSettingsStore(initialSettings)
        val store = InMemoryDriveLogStore()
        val recorder = DriveRecorder(
            gps = FakeGps(),
            store = store,
            scope = scope,
            time = clock,
            settings = { initialSettings },
            sessionIdFactory = { "session-exhaust" },
        )
        val controller = DriveSessionController(
            recorder = recorder,
            carLink = FakeCarLink(),
            settingsStore = settingsStore,
            store = store,
            scope = scope,
            time = clock,
            obd = obd,
            exhaustSynth = synth,
        )
    }

    @Test
    fun enablingPersistsAndStartsPlaybackOnceAdapterConnects() = runTest {
        val fixture = Fixture(backgroundScope)
        val synth = fixture.synth!!
        fixture.controller.start()
        runCurrent()

        fixture.controller.setExhaustSoundEnabled(true)
        runCurrent()

        assertTrue(fixture.settingsStore.load().exhaustSoundEnabled)
        assertTrue(fixture.controller.state.value.exhaust.enabled)
        assertEquals(0, synth.startCalls.size, "must not start while adapter is disconnected")
        assertFalse(fixture.controller.state.value.exhaust.playing)

        fixture.obd.emitStatus(ObdStatus(connection = ObdConnectionState.CONNECTED))
        runCurrent()

        assertEquals(1, synth.startCalls.size)
        assertEquals(ExhaustPreset.DEFAULT, synth.startCalls.single().preset)
        assertTrue(fixture.controller.state.value.exhaust.playing)
    }

    @Test
    fun freshTelemetryReadingIsForwardedAsTargetAndStaleReadingIsIgnored() = runTest {
        val fixture = Fixture(backgroundScope)
        val synth = fixture.synth!!
        fixture.controller.start()
        runCurrent()

        fixture.controller.setExhaustSoundEnabled(true)
        fixture.obd.emitConnectedReading(rpm = 2_850.0, throttlePct = 42.0)
        runCurrent()

        assertEquals(1, synth.startCalls.size)
        val lastTarget = synth.targetCalls.last()
        assertEquals(2_850.0, lastTarget.rpm)
        assertEquals(42.0, lastTarget.throttlePct)
        assertEquals(2_850.0, fixture.controller.state.value.exhaust.rpm)

        // Advance past the 5 s freshness window and emit a stale timestamp.
        fixture.clock.now += 10_000L
        fixture.obd.emitConnectedReading(rpm = 3_100.0, throttlePct = 55.0, atMillis = fixture.clock.now - 6_000L)
        runCurrent()

        val staleTarget = synth.targetCalls.last()
        assertNull(staleTarget.rpm)
        assertNull(staleTarget.throttlePct)
        assertNull(fixture.controller.state.value.exhaust.rpm)
    }

    @Test
    fun reactiveExhaustPollingFollowsPlaybackAndStopsForTheSimulator() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.controller.start()
        runCurrent()

        fixture.controller.setExhaustSoundEnabled(true)
        fixture.obd.emitConnectedReading(rpm = 2_400.0, throttlePct = 35.0)
        runCurrent()
        assertEquals(true, fixture.obd.reactiveCalls.last(), "playback should ask for the fast RPM cadence")

        fixture.controller.setExhaustSoundEnabled(false)
        runCurrent()
        assertEquals(false, fixture.obd.reactiveCalls.last(), "stopping playback should restore the normal round")

        fixture.controller.startSimulatorExhaust(ExhaustPreset.SUBARU_EJ25)
        runCurrent()
        assertEquals(false, fixture.obd.reactiveCalls.last(), "the simulator drives the synth itself")
    }

    @Test
    fun disablingStopsPlaybackAndClearsState() = runTest {
        val fixture = Fixture(backgroundScope)
        val synth = fixture.synth!!
        fixture.controller.start()
        runCurrent()

        fixture.controller.setExhaustSoundEnabled(true)
        fixture.obd.emitConnectedReading(rpm = 2_200.0, throttlePct = 30.0)
        runCurrent()
        assertTrue(fixture.controller.state.value.exhaust.playing)
        val stopsBefore = synth.stopCalls

        fixture.controller.setExhaustSoundEnabled(false)
        runCurrent()

        assertFalse(fixture.settingsStore.load().exhaustSoundEnabled)
        assertFalse(fixture.controller.state.value.exhaust.enabled)
        assertFalse(fixture.controller.state.value.exhaust.playing)
        assertFalse(fixture.controller.state.value.exhaust.testing)
        assertNull(fixture.controller.state.value.exhaust.rpm)
        assertTrue(synth.stopCalls > stopsBefore)
    }

    @Test
    fun selectingPresetPersistsAndRestartsPlaybackWhenPlaying() = runTest {
        val fixture = Fixture(backgroundScope)
        val synth = fixture.synth!!
        fixture.controller.start()
        runCurrent()

        fixture.controller.setExhaustSoundEnabled(true)
        fixture.obd.emitConnectedReading(rpm = 1_900.0, throttlePct = 20.0)
        runCurrent()
        assertEquals(1, synth.startCalls.size)
        val stopsBefore = synth.stopCalls

        fixture.controller.selectExhaustPreset(ExhaustPreset.V8_MUSCLE_620)
        runCurrent()

        assertEquals(ExhaustPreset.V8_MUSCLE_620, fixture.settingsStore.load().exhaustPreset)
        assertEquals(ExhaustPreset.V8_MUSCLE_620, fixture.controller.state.value.exhaust.preset)
        assertEquals(stopsBefore + 1, synth.stopCalls)
        assertEquals(2, synth.startCalls.size)
        assertEquals(ExhaustPreset.V8_MUSCLE_620, synth.startCalls.last().preset)
        assertTrue(fixture.controller.state.value.exhaust.playing)
    }

    @Test
    fun testSweepIsForwardedAndClearsTestingFlagWhenPlaybackEnds() = runTest {
        val fixture = Fixture(backgroundScope)
        val synth = fixture.synth!!
        fixture.controller.start()
        runCurrent()

        fixture.controller.setExhaustSoundEnabled(true)
        fixture.controller.selectExhaustPreset(ExhaustPreset.HONDA_B18C5)
        runCurrent()

        fixture.controller.playExhaustTestSweep()
        runCurrent()

        assertEquals(1, synth.sweepCalls.size)
        assertEquals(ExhaustPreset.HONDA_B18C5, synth.sweepCalls.single().preset)
        assertTrue(fixture.controller.state.value.exhaust.testing)
        assertTrue(fixture.controller.state.value.exhaust.playing)

        synth.finishSweep()
        runCurrent()

        assertFalse(fixture.controller.state.value.exhaust.testing)
        assertFalse(fixture.controller.state.value.exhaust.playing)
    }

    @Test
    fun nullSynthNeverThrowsAcrossAllExhaustActions() = runTest {
        val fixture = Fixture(backgroundScope, synth = null)
        fixture.controller.start()
        runCurrent()

        fixture.controller.setExhaustSoundEnabled(true)
        fixture.controller.selectExhaustPreset(ExhaustPreset.SUBARU_EJ25)
        fixture.obd.emitConnectedReading(rpm = 3_400.0, throttlePct = 60.0)
        fixture.controller.playExhaustTestSweep()
        fixture.controller.setExhaustSoundEnabled(false)
        runCurrent()

        assertEquals(ExhaustPreset.SUBARU_EJ25, fixture.controller.state.value.exhaust.preset)
        assertFalse(fixture.controller.state.value.exhaust.enabled)
        assertFalse(fixture.controller.state.value.exhaust.playing)
    }

    @Test
    fun simulatorStartPlaysAndForwardsTelemetryTargets() = runTest {
        val fixture = Fixture(backgroundScope)
        val synth = fixture.synth!!
        fixture.controller.start()
        runCurrent()

        fixture.controller.startSimulatorExhaust(ExhaustPreset.V8_MUSCLE_620)
        runCurrent()

        assertTrue(fixture.controller.state.value.exhaust.simulatorActive)
        assertTrue(fixture.controller.state.value.exhaust.playing)
        assertEquals(ExhaustPreset.V8_MUSCLE_620, fixture.controller.state.value.exhaust.preset)
        assertEquals(1, synth.startCalls.size)
        assertEquals(ExhaustPreset.V8_MUSCLE_620, synth.startCalls.single().preset)

        fixture.controller.updateSimulatorTelemetry(rpm = 2_000.0, throttlePercent = 40.0)
        runCurrent()

        assertEquals(2_000.0, synth.targetCalls.last().rpm)
        assertEquals(40.0, synth.targetCalls.last().throttlePct)
        assertEquals(2_000.0, fixture.controller.state.value.exhaust.rpm)
    }

    @Test
    fun simulatorStopEndsPlaybackAndRestoresObdState() = runTest {
        val fixture = Fixture(backgroundScope)
        val synth = fixture.synth!!
        fixture.controller.start()
        runCurrent()

        fixture.controller.startSimulatorExhaust(ExhaustPreset.HONDA_B18C5)
        runCurrent()
        assertTrue(fixture.controller.state.value.exhaust.playing)
        val stopsBefore = synth.stopCalls

        fixture.controller.stopSimulatorExhaust()
        runCurrent()

        assertFalse(fixture.controller.state.value.exhaust.simulatorActive)
        assertFalse(fixture.controller.state.value.exhaust.playing)
        assertNull(fixture.controller.state.value.exhaust.rpm)
        assertEquals(ExhaustPreset.DEFAULT, fixture.controller.state.value.exhaust.preset)
        assertTrue(synth.stopCalls > stopsBefore)
    }

    @Test
    fun obdStatusChangesDoNotStopActiveSimulatorPlayback() = runTest {
        val fixture = Fixture(backgroundScope)
        val synth = fixture.synth!!
        fixture.controller.start()
        runCurrent()

        fixture.controller.startSimulatorExhaust(ExhaustPreset.SUBARU_EJ25)
        fixture.controller.updateSimulatorTelemetry(rpm = 3_200.0, throttlePercent = 65.0)
        runCurrent()
        val stopsBefore = synth.stopCalls

        fixture.obd.emitConnectedReading(rpm = 900.0, throttlePct = 10.0)
        runCurrent()
        fixture.obd.emitStatus(ObdStatus(connection = ObdConnectionState.DISCONNECTED))
        runCurrent()
        fixture.obd.emitStatus(ObdStatus(connection = ObdConnectionState.ERROR, message = "dropped"))
        runCurrent()

        assertTrue(fixture.controller.state.value.exhaust.simulatorActive)
        assertTrue(fixture.controller.state.value.exhaust.playing)
        assertEquals(stopsBefore, synth.stopCalls)
        assertEquals(3_200.0, fixture.controller.state.value.exhaust.rpm)
    }

    @Test
    fun simulatorPresetSwitchRestartsActiveSynthOnNewPreset() = runTest {
        val fixture = Fixture(backgroundScope)
        val synth = fixture.synth!!
        fixture.controller.start()
        runCurrent()

        fixture.controller.startSimulatorExhaust(ExhaustPreset.BMW_M52B28)
        runCurrent()
        val stopsBefore = synth.stopCalls

        fixture.controller.selectSimulatorPreset(ExhaustPreset.V8_MUSCLE_620)
        runCurrent()

        assertEquals(ExhaustPreset.V8_MUSCLE_620, fixture.controller.state.value.exhaust.preset)
        assertEquals(stopsBefore + 1, synth.stopCalls)
        assertEquals(ExhaustPreset.V8_MUSCLE_620, synth.startCalls.last().preset)
        assertTrue(fixture.controller.state.value.exhaust.simulatorActive)
        assertTrue(fixture.controller.state.value.exhaust.playing)
    }
}
