package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import com.easternkite.grrdrivelog.core.GearRange
import com.easternkite.grrdrivelog.core.GearSelector
import com.easternkite.grrdrivelog.core.ObdTelemetry
import com.easternkite.grrdrivelog.core.StopCause
import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

    private fun Double.roundToTenth(): Double = kotlin.math.round(this * 10.0) / 10.0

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
        speedMetersPerSecond: Double? = 40.0 / 3.6,
        accuracyMeters: Double? = 3.0,
    ) = GpsLocation(
        latitude = lat,
        longitude = lon,
        speedMetersPerSecond = speedMetersPerSecond,
        bearingDegrees = 90.0,
        altitudeMeters = 30.0,
        horizontalAccuracyMeters = accuracyMeters,
        timestampMillis = clock.now + offsetMillis,
    )

    private fun recorder(
        scope: CoroutineScope,
        gps: FakeGps,
        store: DriveLogStore,
        clock: Clock,
        settings: RecorderSettings,
        obd: () -> TimedObdTelemetry? = { null },
        markers: SessionMarkerStore = InMemorySessionMarkerStore(),
    ) = DriveRecorder(
        gps = gps,
        store = store,
        scope = scope,
        time = clock,
        settings = { settings },
        sessionIdFactory = { "session-1" },
        obdTelemetry = obd,
        markers = markers,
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
        gps.source.emit(location(clock, 1_000, lat = 37.5001))
        gps.source.emit(location(clock, 2_000, lat = 37.5002))
        runCurrent()

        val active = assertNotNull(recorder.snapshot.value.session)
        assertEquals(3, active.sampleCount)
        assertEquals(40.0, active.speedKph!!, absoluteTolerance = 0.001)
        assertTrue(active.distanceMeters > 20.0, "distance ${active.distanceMeters}")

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
    fun stampsTheLatestObdReadingIntoTheSample() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val reading = ObdTelemetry(
            rpm = 1726.0,
            speedKph = 41.0,
            throttlePct = 12.5,
            coolantTempC = 83.0,
            engineLoadPct = 30.0,
            gear = 4,
            gearSelector = GearSelector(GearRange.DRIVE, 4),
        )
        val recorder = recorder(
            backgroundScope,
            gps,
            store,
            clock,
            settings(),
            obd = { TimedObdTelemetry(reading, clock.now) },
        )
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        gps.source.emit(location(clock, 0))
        runCurrent()

        clock.now += 1_000
        recorder.stop()

        val sample = assertNotNull(store.read("session-1")).samples.single()
        assertEquals(1726.0, sample.rpm)
        assertEquals(41.0, sample.obdSpeedKph)
        assertEquals(12.5, sample.throttlePct)
        assertEquals(83.0, sample.coolantTempC)
        assertEquals(30.0, sample.engineLoadPct)
        assertEquals(4, sample.gear)
        // The selector keeps the lever position the `01A4` byte cannot express.
        assertEquals("D4", sample.gearSelector)
        assertNull(sample.gearManual)
        // The GPS speed stays the tracker's own value; the OBD speed is a separate field.
        assertEquals(40.0, sample.speedKph!!, absoluteTolerance = 0.001)
    }

    @Test
    fun stampsLiveUdsSteeringBrakeAndPedalReadingsIntoTheSample() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val reading = ObdTelemetry(
            steeringAngleDeg = -53.5,
            brakePressed = true,
            accelPedalPercent = 18.5,
        )
        val recorder = recorder(
            backgroundScope,
            gps,
            store,
            clock,
            settings(discardShorterThanMillis = 90_000L, discardShorterThanMeters = 500.0),
            obd = { TimedObdTelemetry(reading, clock.now) },
        )
        recorder.start(TriggerInfo(TriggerKind.CAR_BLUETOOTH, "GRANDEUR", "AA:BB"))
        runCurrent()

        gps.source.emit(location(clock, 0))
        runCurrent()

        // UDS-only telemetry still counts as OBD telemetry for the parked-session save rule.
        clock.now += 6_000
        val finished = assertNotNull(recorder.stop())
        assertTrue(finished.saved)

        val sample = assertNotNull(store.read("session-1")).samples.single()
        assertEquals(-53.5, sample.steeringAngleDeg)
        assertEquals(100.0, sample.brakePercent)
        assertEquals(18.5, sample.accelPedalPercent)
    }

    @Test
    fun unwrapsTornSteeringBytesBeforeTheyReachTheSample() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        var reading = ObdTelemetry(steeringAngleDeg = 1.6)
        val recorder = recorder(
            backgroundScope,
            gps,
            store,
            clock,
            settings(),
            obd = { TimedObdTelemetry(reading, clock.now) },
        )
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        // grr-drive-20261206T063354-c4a5 at ~64 km/h: one 256-count tier step above the true angle.
        listOf(1.6, 25.3, 25.3, 0.2).forEachIndexed { index, angle ->
            reading = ObdTelemetry(steeringAngleDeg = angle)
            gps.source.emit(location(clock, index * 1_000L, speedMetersPerSecond = 64.4 / 3.6))
            runCurrent()
        }

        clock.now += 4_000L
        recorder.stop()

        val saved = assertNotNull(store.read("session-1"))
        assertEquals(
            listOf(1.6, -0.3, -0.3, 0.2),
            saved.samples.map { assertNotNull(it.steeringAngleDeg).roundToTenth() },
        )
    }

    @Test
    fun holdsThroughAOneFrameSteeringMisread() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        var reading = ObdTelemetry(steeringAngleDeg = 0.3)
        val recorder = recorder(
            backgroundScope,
            gps,
            store,
            clock,
            settings(),
            obd = { TimedObdTelemetry(reading, clock.now) },
        )
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        // The same log at 78.6 km/h: +0.3° → -487.4° → -487.4° → -1.4°.
        listOf(0.3, -487.4, -487.4, -1.4).forEachIndexed { index, angle ->
            reading = ObdTelemetry(steeringAngleDeg = angle)
            gps.source.emit(location(clock, index * 1_000L, speedMetersPerSecond = 78.6 / 3.6))
            runCurrent()
        }

        clock.now += 4_000L
        recorder.stop()

        val saved = assertNotNull(store.read("session-1"))
        assertEquals(
            listOf(0.3, 0.3, 0.3, -1.4),
            saved.samples.map { assertNotNull(it.steeringAngleDeg).roundToTenth() },
        )
    }

    @Test
    fun keepsARealLowSpeedSteeringSwing() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        var reading = ObdTelemetry(steeringAngleDeg = -0.1)
        val recorder = recorder(
            backgroundScope,
            gps,
            store,
            clock,
            settings(),
            obd = { TimedObdTelemetry(reading, clock.now) },
        )
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        // Parking-speed turn in the same log: the wheel really does sweep hundreds of degrees.
        val angles = listOf(-0.1, -156.3, -411.4, -154.2)
        angles.forEachIndexed { index, angle ->
            reading = ObdTelemetry(steeringAngleDeg = angle)
            gps.source.emit(location(clock, index * 1_000L, speedMetersPerSecond = 6.0 / 3.6))
            runCurrent()
        }

        clock.now += 4_000L
        recorder.stop()

        val saved = assertNotNull(store.read("session-1"))
        assertEquals(angles, saved.samples.map { assertNotNull(it.steeringAngleDeg).roundToTenth() })
    }

    @Test
    fun finishesTheFinalSaveWhenTheCallerIsCancelled() = runTest {
        val gps = FakeGps()
        val store = GatedDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock, settings())
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        gps.source.emit(location(clock, 0))
        runCurrent()

        clock.now += 1_000L
        val call = launch { recorder.stop() }
        store.entered.await()

        // The service scope is cancelled while the log is being written, as in onDestroy().
        call.cancel()
        store.gate.complete(Unit)
        call.join()

        val saved = assertNotNull(store.savedLog, "the stop must write the log after its caller is cancelled")
        assertEquals(clock.now, saved.session.endedAtMillis)
        assertEquals(1, saved.samples.size)
        assertNull(recorder.snapshot.value.session)
    }

    @Test
    fun dropsAStaleObdReading() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(
            backgroundScope,
            gps,
            store,
            clock,
            settings(),
            obd = { TimedObdTelemetry(ObdTelemetry(rpm = 900.0), clock.now - 6_000L) },
        )
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        gps.source.emit(location(clock, 0))
        runCurrent()

        clock.now += 1_000
        recorder.stop()

        val sample = assertNotNull(store.read("session-1")).samples.single()
        assertNull(sample.rpm, "an adapter that stopped answering must not stamp old values")
        assertEquals(40.0, sample.speedKph!!, absoluteTolerance = 0.001)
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

    @Test
    fun dropsLowAccuracyFix() = runTest {
        val gps = FakeGps()
        val clock = Clock()
        val store = InMemoryDriveLogStore()
        val recorder = recorder(backgroundScope, gps, store, clock, RecorderSettings())
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        gps.source.emit(location(clock, 0, accuracyMeters = 3.0))
        // 250 m is beyond every accepted band, so the fix is still thrown away while moving.
        gps.source.emit(location(clock, 1_000, lat = 37.5001, accuracyMeters = 250.0))
        runCurrent()

        assertEquals(1, recorder.snapshot.value.session?.sampleCount)
        clock.now += 1_000
        recorder.stop()
    }

    @Test
    fun keepsACoarseFixWhileMovingAsAnApproximateAnchor() = runTest {
        val gps = FakeGps()
        val clock = Clock()
        val store = InMemoryDriveLogStore()
        val recorder = recorder(backgroundScope, gps, store, clock, RecorderSettings())
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        gps.source.emit(location(clock, 0, lat = 37.5000, accuracyMeters = 3.0))
        // A network fix under a tunnel at 40 km/h: coarse, but the route should not tear here.
        gps.source.emit(location(clock, 1_000, lat = 37.5010, accuracyMeters = 120.0))
        // The next precise fix measures its leg from the coarse anchor.
        gps.source.emit(location(clock, 2_000, lat = 37.5011, accuracyMeters = 3.0))
        runCurrent()

        val active = assertNotNull(recorder.snapshot.value.session)
        assertEquals(3, active.sampleCount)
        // The coarse leg (1.1 km in a second) never reaches the distance; the precise leg does.
        assertTrue(active.distanceMeters in 10.0..12.0, "distance ${active.distanceMeters}")

        clock.now += 2_000
        recorder.stop()
        val saved = assertNotNull(store.read("session-1"))
        assertEquals(listOf(null, true, null), saved.samples.map { it.approx })
        assertEquals(1, saved.diag?.gps?.approximateSamples)
    }

    @Test
    fun stampsTheStopCauseIntoTheHeader() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock, settings())
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()
        gps.source.emit(location(clock, 0))
        runCurrent()

        clock.now += 1_000
        recorder.stop(StopCause.BT_GRACE)

        val saved = assertNotNull(store.read("session-1"))
        assertEquals(StopCause.BT_GRACE, saved.session.stopCause)
        assertEquals(clock.now, saved.session.endedAtMillis)
        assertEquals(clock.now, saved.session.heartbeatAtMillis)
    }

    @Test
    fun writesTheMarkerHeartbeatAndClearsItOnStop() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val markers = InMemorySessionMarkerStore()
        val recorder = recorder(backgroundScope, gps, store, clock, settings(), markers = markers)
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        val marker = assertNotNull(markers.read(), "a started session must leave a marker behind")
        assertEquals("session-1", marker.id)
        assertEquals(clock.now, marker.startedAtMillis)

        clock.now += 6_000L
        advanceTimeBy(6_001L)
        runCurrent()
        assertEquals(clock.now, assertNotNull(markers.read()).heartbeatAtMillis)

        gps.source.emit(location(clock, 0))
        runCurrent()
        recorder.stop()

        assertNull(markers.read(), "a closed session must not leave a marker for the next launch")
    }

    @Test
    fun reRegistersTheLocationListenerAfterSilence() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock, settings())
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()
        gps.source.emit(location(clock, 0))
        runCurrent()

        // Nothing arrives for 35 s: the collection is torn down and started again.
        clock.now += 35_000L
        advanceTimeBy(35_001L)
        runCurrent()

        gps.source.emit(location(clock, 0, lat = 37.5100))
        runCurrent()
        assertEquals(2, recorder.snapshot.value.session?.sampleCount)

        recorder.stop()
        val saved = assertNotNull(store.read("session-1"))
        assertEquals(1, saved.diag?.gps?.noFixReacquireCount)
        assertEquals(1, saved.diag?.gps?.gapCount)
        assertEquals(35_000L, saved.diag?.gps?.gapMillis)
    }

    @Test
    fun doesNotCountAStationaryWaitAsAGpsGap() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock, settings())
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        // One fix a second while driving, then a 40 s red light: the receiver keeps answering once a
        // second, and every one of those fixes is a parked wobble the track does not keep.
        gps.source.emit(location(clock, 0))
        repeat(40) { second ->
            val index = second + 1
            gps.source.emit(
                location(
                    clock,
                    offsetMillis = index * 1_000L,
                    lat = if (index % 2 == 0) 37.50004 else 37.49996,
                    speedMetersPerSecond = 0.0,
                ),
            )
        }
        runCurrent()

        clock.now += 41_000L
        recorder.stop()

        val diag = assertNotNull(assertNotNull(store.read("session-1")).diag?.gps)
        // The wait is silence of the track, not of the receiver: v0.2.21 reported it as a 40 s hole.
        assertEquals(0, diag.gapCount, "a stationary car's fixes are not a GPS gap")
        assertEquals(0L, diag.gapMillis)
        assertEquals(40, diag.swallowedStationary, "the parked fixes are counted as parked, not as missing")
    }

    @Test
    fun countsRejectedFixesInTheDiagnostics() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock, settings())
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        gps.source.emit(location(clock, 0))
        gps.source.emit(location(clock, 1_000, lat = 37.5100, accuracyMeters = 250.0))
        gps.source.emit(location(clock, 2_000, lat = 37.5101))
        runCurrent()

        clock.now += 3_000
        recorder.stop()
        val diag = assertNotNull(assertNotNull(store.read("session-1")).diag)
        assertEquals(1, diag.gps.droppedLowAccuracy)
        assertEquals(1, diag.gps.droppedImplausibleJump)
    }

    @Test
    fun dropsFixWithoutAccuracy() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock, RecorderSettings())
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        gps.source.emit(location(clock, 0, accuracyMeters = null))
        runCurrent()

        assertEquals(0, recorder.snapshot.value.session?.sampleCount)
        assertEquals(GpsState.WAITING_FOR_FIX, recorder.snapshot.value.gpsState)
        clock.now += 1_000
        recorder.stop()
    }

    @Test
    fun dropsImplausibleJump() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock, settings())
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        gps.source.emit(location(clock, 0))
        gps.source.emit(location(clock, 1_000, lat = 37.5100))
        gps.source.emit(location(clock, 2_000, lat = 37.5001))
        runCurrent()

        assertEquals(2, recorder.snapshot.value.session?.sampleCount)
        clock.now += 2_000
        recorder.stop()
        val saved = assertNotNull(store.read("session-1"))
        assertEquals(listOf(0L, 2_000L), saved.samples.map { it.offsetMillis })
    }

    @Test
    fun replacesAnchorAfterRepeatedJumps() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock, settings())
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        gps.source.emit(location(clock, 0, lat = 37.5000))
        gps.source.emit(location(clock, 1_000, lat = 37.5100))
        gps.source.emit(location(clock, 2_000, lat = 37.5101))
        gps.source.emit(location(clock, 3_000, lat = 37.5102))
        gps.source.emit(location(clock, 4_000, lat = 37.5103))
        runCurrent()

        val active = assertNotNull(recorder.snapshot.value.session)
        assertEquals(2, active.sampleCount)
        assertEquals(0.0, active.distanceMeters)
        clock.now += 4_000
        recorder.stop()
        val saved = assertNotNull(store.read("session-1"))
        assertEquals(4_000L, saved.samples.last().offsetMillis)
    }

    @Test
    fun recoversAfterTunnelGap() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock, settings())
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        gps.source.emit(location(clock, 0))
        gps.source.emit(location(clock, 60_000, lat = 37.5180))
        runCurrent()

        val active = assertNotNull(recorder.snapshot.value.session)
        assertEquals(2, active.sampleCount)
        assertTrue(active.distanceMeters > 1_900.0, "distance ${active.distanceMeters}")
        clock.now += 60_000
        recorder.stop()
    }

    @Test
    fun stationaryJitterDoesNotInflateDistance() = runTest {
        val gps = FakeGps()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, InMemoryDriveLogStore(), clock, settings())
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        repeat(20) { index ->
            val latitude = if (index % 2 == 0) 37.500044 else 37.499956
            gps.source.emit(
                location(
                    clock,
                    offsetMillis = index * 1_000L,
                    lat = latitude,
                    speedMetersPerSecond = 0.0,
                ),
            )
        }
        runCurrent()

        val active = assertNotNull(recorder.snapshot.value.session)
        // Only the first fix anchors the session; the 19 wobbles never enter the track.
        assertEquals(1, active.sampleCount)
        assertTrue(active.distanceMeters < 0.001, "distance ${active.distanceMeters}")
        // The clock and the speed readout still follow the parked car.
        assertEquals(19_000L, active.durationMillis)
        assertEquals(0.0, active.speedKph)
        clock.now += 19_000
        recorder.stop()
    }

    @Test
    fun parkedSessionFromTheRealDriveLogKeepsOneAnchor() = runTest {
        val gps = FakeGps()
        val clock = Clock()
        val store = InMemoryDriveLogStore()
        val recorder = recorder(
            backgroundScope,
            gps,
            store,
            clock,
            settings(discardShorterThanMillis = 0L, discardShorterThanMeters = 0.0),
        )
        recorder.start(TriggerInfo(TriggerKind.CAR_BLUETOOTH, "GRANDEUR", "A8:B9:B3:0A:B9:F0"))
        runCurrent()

        // grr-drive-20261203T140251-57b4.json: two 36.9 m / 45.6 m start-up fixes, then parked jitter.
        gps.source.emit(location(clock, 37, lat = 37.4797879, lon = 126.9010305, speedMetersPerSecond = null, accuracyMeters = 36.93))
        gps.source.emit(location(clock, 2_624, lat = 37.4798403, lon = 126.9007405, speedMetersPerSecond = null, accuracyMeters = 45.60))
        gps.source.emit(location(clock, 12_393, lat = 37.4798181, lon = 126.9010086, speedMetersPerSecond = null, accuracyMeters = 17.52))
        gps.source.emit(location(clock, 22_044, lat = 37.4798460, lon = 126.9009927, speedMetersPerSecond = null, accuracyMeters = 18.93))
        runCurrent()

        val active = assertNotNull(recorder.snapshot.value.session)
        assertEquals(1, active.sampleCount)
        assertEquals(0.0, active.distanceMeters)
        assertEquals(22_044L, active.durationMillis)
        clock.now += 22_044
        recorder.stop()
        assertEquals(1, assertNotNull(store.read("session-1")).samples.size)
    }

    @Test
    fun obdZeroKeepsTheTrackStillWhileTheCarIsParked() = runTest {
        val gps = FakeGps()
        val clock = Clock()
        val store = InMemoryDriveLogStore()
        val reading = ObdTelemetry(rpm = 780.0, speedKph = 0.0)
        val recorder = recorder(
            backgroundScope,
            gps,
            store,
            clock,
            settings(),
            obd = { TimedObdTelemetry(reading, clock.now) },
        )
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        // The receiver alternates between two spots 44 m apart and claims 40 km/h; OBD says 0.
        gps.source.emit(location(clock, 0, lat = 37.5000))
        gps.source.emit(location(clock, 1_000, lat = 37.5004))
        gps.source.emit(location(clock, 2_000, lat = 37.5000))
        runCurrent()

        val active = assertNotNull(recorder.snapshot.value.session)
        assertEquals(1, active.sampleCount)
        assertEquals(0.0, active.distanceMeters)
        clock.now += 2_000
        recorder.stop()
        val saved = assertNotNull(store.read("session-1"))
        assertEquals(1, saved.samples.size)
        assertEquals(0.0, saved.samples.single().obdSpeedKph)
    }

    @Test
    fun keepsDrivingAwayOutOfTheParkingSpot() = runTest {
        val gps = FakeGps()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, InMemoryDriveLogStore(), clock, settings())
        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()

        gps.source.emit(location(clock, 0, speedMetersPerSecond = 0.0))
        gps.source.emit(location(clock, 10_000, lat = 37.50027, speedMetersPerSecond = 0.0))
        runCurrent()

        val active = assertNotNull(recorder.snapshot.value.session)
        assertEquals(2, active.sampleCount)
        assertTrue(active.distanceMeters > 25.0, "distance ${active.distanceMeters}")
        clock.now += 10_000
        recorder.stop()
    }

    @Test
    fun checkpointsAndGpsCollectionShareTheSampleListSafely() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val realScope = CoroutineScope(Dispatchers.Default)
        val recorder = recorder(realScope, gps, store, clock, settings(checkpointIntervalMillis = 1L))
        try {
            recorder.start(TriggerInfo(TriggerKind.MANUAL))
            // Four writers append fixes while the checkpoint loop copies the list every millisecond.
            (0 until 4).map { writer ->
                async(Dispatchers.Default) {
                    repeat(250) { index ->
                        val step = (writer * 250 + index).toLong()
                        gps.source.emit(location(clock, step * 10L, lat = 37.5000 + step * 0.000001))
                    }
                }
            }.awaitAll()
            withContext(Dispatchers.Default) { delay(100L) }

            val active = assertNotNull(recorder.snapshot.value.session)
            assertTrue(active.sampleCount > 0, "sampleCount ${active.sampleCount}")
            clock.now += 1_000L
            val finished = assertNotNull(recorder.stop())
            assertTrue(finished.stats.sampleCount >= active.sampleCount)
        } finally {
            realScope.cancel()
        }
    }

    @Test
    fun stopsWhileFixesAreStillArriving() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val realScope = CoroutineScope(Dispatchers.Default)
        val recorder = recorder(realScope, gps, store, clock, settings(checkpointIntervalMillis = 1L))
        try {
            recorder.start(TriggerInfo(TriggerKind.MANUAL))
            val writers = (0 until 4).map { writer ->
                async(Dispatchers.Default) {
                    repeat(250) { index ->
                        val step = (writer * 250 + index).toLong()
                        gps.source.emit(location(clock, step * 10L, lat = 37.5000 + step * 0.000001))
                    }
                }
            }
            withContext(Dispatchers.Default) { delay(20L) }
            clock.now += 1_000L
            val finished = assertNotNull(recorder.stop())
            writers.awaitAll()
            assertTrue(finished.saved)
            val saved = assertNotNull(store.read("session-1"))
            assertTrue(saved.samples.isNotEmpty(), "the stopped session still carries its fixes")
        } finally {
            realScope.cancel()
        }
    }
}
