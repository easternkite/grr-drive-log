package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import com.easternkite.grrdrivelog.core.TriggerKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.CoroutineScope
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

@OptIn(ExperimentalCoroutinesApi::class)
class DriveSessionControllerTest {
    private class FakeGps : GpsPlugin {
        val source = MutableSharedFlow<GpsLocation>(extraBufferCapacity = 64)
        override val locationUpdates: Flow<GpsLocation> = source
    }

    private class FakeCarLink : CarLinkSource {
        val source = MutableSharedFlow<CarLinkEvent>(replay = 1, extraBufferCapacity = 8)
        override val events: Flow<CarLinkEvent> = source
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
    ) {
        val gps = FakeGps()
        val carLink = FakeCarLink()
        val store = InMemoryDriveLogStore()
        val settingsStore = InMemoryRecorderSettingsStore(settings)
        val clock = Clock()
        val recorder = DriveRecorder(
            gps = gps,
            store = store,
            scope = scope,
            time = clock,
            settings = { settings },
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
        )
    }

    private fun location(clock: Clock, offsetMillis: Long) = GpsLocation(
        latitude = 37.5,
        longitude = 127.0,
        speedMetersPerSecond = 15.0,
        bearingDegrees = 0.0,
        timestampMillis = clock.now + offsetMillis,
    )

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
}
