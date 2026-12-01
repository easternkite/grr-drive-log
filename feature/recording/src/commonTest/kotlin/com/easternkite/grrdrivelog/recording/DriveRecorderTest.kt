package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import com.easternkite.grrdrivelog.core.TriggerInfo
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DriveRecorderTest {
    private class FakeGps : GpsPlugin {
        val source = MutableSharedFlow<GpsLocation>(extraBufferCapacity = 64)
        override val locationUpdates: Flow<GpsLocation> = source
    }

    private class Clock(var now: Long = 1_796_193_000_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    private fun settings(
        minimumSampleIntervalMillis: Long = 0L,
        discardShorterThanMillis: Long = 0L,
        discardShorterThanMeters: Double = 0.0,
        checkpointIntervalMillis: Long = 600_000L,
    ) = RecorderSettings(
        minimumSampleIntervalMillis = minimumSampleIntervalMillis,
        discardShorterThanMillis = discardShorterThanMillis,
        discardShorterThanMeters = discardShorterThanMeters,
        checkpointIntervalMillis = checkpointIntervalMillis,
        vehicleName = "Grandeur IG",
    )

    private fun location(
        clock: Clock,
        offsetMillis: Long,
        lat: Double = 37.5000,
        lon: Double = 127.0000,
        speedMetersPerSecond: Double = 20.0,
    ) = GpsLocation(
        latitude = lat,
        longitude = lon,
        speedMetersPerSecond = speedMetersPerSecond,
        bearingDegrees = 90.0,
        altitudeMeters = 30.0,
        horizontalAccuracyMeters = 3.0,
        timestampMillis = clock.now + offsetMillis,
    )

    private fun recorder(
        scope: CoroutineScope,
        gps: FakeGps,
        store: DriveLogStore,
        clock: Clock,
        settings: RecorderSettings,
    ) = DriveRecorder(
        gps = gps,
        store = store,
        scope = scope,
        time = clock,
        settings = { settings },
        sessionIdFactory = { "session-1" },
    )

    @Test
    fun recordsSamplesAndSavesSession() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock, settings())

        assertTrue(recorder.start(TriggerInfo(TriggerKind.CAR_BLUETOOTH, "GRANDEUR", "AA:BB")))
        runCurrent()

        gps.source.emit(location(clock, 0, lat = 37.5000))
        gps.source.emit(location(clock, 1_000, lat = 37.5010))
        gps.source.emit(location(clock, 2_000, lat = 37.5020))
        runCurrent()

        val active = assertNotNull(recorder.snapshot.value.session)
        assertEquals(3, active.sampleCount)
        assertEquals(20.0 * 3.6, active.speedKph!!, absoluteTolerance = 0.001)
        assertTrue(active.distanceMeters > 200.0, "distance ${active.distanceMeters}")

        clock.now += 2_000
        val finished = assertNotNull(recorder.stop())
        assertTrue(finished.saved)
        assertEquals(3, finished.stats.sampleCount)
        assertEquals(2_000L, finished.stats.durationMillis)

        val saved = assertNotNull(store.read("session-1"))
        assertEquals(TriggerKind.CAR_BLUETOOTH, saved.session.trigger.kind)
        assertEquals(clock.now, saved.session.endedAtMillis)
        assertNull(recorder.snapshot.value.session)
    }

    @Test
    fun dropsSamplesCloserThanMinimumInterval() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock, settings(minimumSampleIntervalMillis = 1_000L))
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        gps.source.emit(location(clock, 0))
        gps.source.emit(location(clock, 400))
        gps.source.emit(location(clock, 1_100))
        runCurrent()

        assertEquals(2, recorder.snapshot.value.session?.sampleCount)
        clock.now += 1_100
        recorder.stop()
    }

    @Test
    fun discardsShortAutomaticSession() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(
            this,
            gps,
            store,
            clock,
            settings(discardShorterThanMillis = 90_000L, discardShorterThanMeters = 500.0),
        )
        recorder.start(TriggerInfo(TriggerKind.CAR_BLUETOOTH, "GRANDEUR", null))
        runCurrent()
        gps.source.emit(location(clock, 0))
        runCurrent()

        clock.now += 5_000
        val finished = assertNotNull(recorder.stop())
        assertFalse(finished.saved)
        assertEquals(DiscardReason.TOO_SHORT, finished.discardReason)
        assertTrue(store.list().isEmpty())
        assertEquals(DiscardReason.TOO_SHORT, recorder.snapshot.value.lastDiscardReason)
    }

    @Test
    fun keepsShortManualSession() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(
            this,
            gps,
            store,
            clock,
            settings(discardShorterThanMillis = 90_000L, discardShorterThanMeters = 500.0),
        )
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()
        clock.now += 3_000
        val finished = assertNotNull(recorder.stop())
        assertTrue(finished.saved)
        assertEquals(1, store.list().size)
    }

    @Test
    fun checkpointWritesSessionBeforeStop() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock, settings(checkpointIntervalMillis = 10_000L))
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()
        gps.source.emit(location(clock, 0))
        runCurrent()

        advanceTimeBy(10_001L)
        runCurrent()
        val checkpoint = assertNotNull(store.read("session-1"))
        assertNull(checkpoint.session.endedAtMillis)
        assertEquals(1, checkpoint.samples.size)

        recorder.stop()
    }

    @Test
    fun secondStartIsRejectedWhileRecording() = runTest {
        val recorder = recorder(backgroundScope, FakeGps(), InMemoryDriveLogStore(), Clock(), settings())
        assertTrue(recorder.start(TriggerInfo(TriggerKind.MANUAL)))
        runCurrent()
        assertFalse(recorder.start(TriggerInfo(TriggerKind.MANUAL)))
        recorder.stop()
    }
}
