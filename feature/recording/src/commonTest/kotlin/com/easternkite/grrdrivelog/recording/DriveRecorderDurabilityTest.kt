package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogCodec
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.DriveLogSummary
import com.easternkite.grrdrivelog.core.DriveLogWrite
import com.easternkite.grrdrivelog.core.ObdTelemetry
import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import com.easternkite.grrdrivelog.core.summary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import run.thespot.weft.sensor.gps.GpsLocation
import run.thespot.weft.sensor.gps.GpsPlugin
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The collector half of the 2026-12-13 loss, held as a regression.
 *
 * A two-hour drive kept only its 15:16:23 checkpoint because the first value the validator refused made
 * every later write fail, and the write path threw the refusal away. The recorder now repairs a value as it
 * arrives, keeps the sample order non-decreasing, and reports every write — and these tests drive each of
 * those through a store that validates exactly as the release does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriveRecorderDurabilityTest {
    private class FakeGps : GpsPlugin {
        val source = MutableSharedFlow<GpsLocation>(extraBufferCapacity = 64)
        override val locationUpdates: Flow<GpsLocation> = source
    }

    private class Clock(var now: Long = 1_796_193_000_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    /**
     * A store that writes what the app writes: the strict encoder, the repair ladder, and the disk that can
     * refuse. [failures] makes the next that many writes fail with an I/O error, which is the case the old
     * write path hid.
     */
    private class ValidatingStore(var failures: Int = 0) : DriveLogStore {
        val written: MutableList<DriveLog> = mutableListOf()
        val writes: MutableList<DriveLogWrite> = mutableListOf()
        var lastError: Throwable? = null

        override suspend fun list(): List<DriveLogSummary> = written.map { it.summary() }

        override suspend fun read(id: String): DriveLog? = written.lastOrNull { it.session.id == id }

        override suspend fun save(log: DriveLog) {
            failIfAsked()
            // Decoding what would be stored is the release's own contract check.
            written += DriveLogCodec.decode(DriveLogCodec.encode(log))
        }

        override suspend fun saveRecovering(log: DriveLog): DriveLogWrite {
            failIfAsked()
            return try {
                val encoded = DriveLogCodec.encodeForStorage(log)
                val write = DriveLogWrite(
                    repaired = encoded.repaired,
                    repairs = encoded.repairs,
                    samplesDropped = encoded.samplesDropped,
                    truncated = encoded.truncated,
                )
                writes += write
                written += DriveLogCodec.decode(encoded.text)
                write
            } catch (error: Throwable) {
                lastError = error
                throw error
            }
        }

        override suspend fun delete(id: String): Boolean = written.removeAll { it.session.id == id }

        private fun failIfAsked() {
            if (failures <= 0) return
            failures -= 1
            throw IOException("disk full")
        }
    }

    private fun settings() = RecorderSettings(
        minimumSampleIntervalMillis = 0L,
        checkpointIntervalMillis = 60_000L,
        noFixReacquireMillis = 600_000L,
        vehicleName = "Grandeur IG",
        // The discard policy is not what these tests are about: a short session must still be kept, and a
        // session that carries adapter telemetry is judged by the stationary floor instead.
        discardShorterThanMillis = 0L,
        discardShorterThanMeters = 0.0,
        stationaryMinimumMillis = 0L,
    )

    private fun location(
        clock: Clock,
        offsetMillis: Long,
        latitude: Double = 37.5,
        speedMetersPerSecond: Double = 40.0 / 3.6,
    ) = GpsLocation(
        latitude = latitude,
        longitude = 127.0,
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
        telemetry: (() -> TimedObdTelemetry?)? = null,
    ) = DriveRecorder(
        gps = gps,
        store = store,
        scope = scope,
        time = clock,
        settings = { settings() },
        sessionIdFactory = { "T060608-f6dc" },
        obdTelemetry = telemetry ?: { null },
    )

    private suspend fun kotlinx.coroutines.test.TestScope.startAndEmit(
        recorder: DriveRecorder,
        gps: FakeGps,
        clock: Clock,
        vararg offsets: Long,
    ) {
        assertTrue(recorder.start(TriggerInfo(TriggerKind.CAR_BLUETOOTH, "GRANDEUR", "AA:BB")))
        runCurrent()
        offsets.forEach { offset -> gps.source.emit(location(clock, offset)) }
        runCurrent()
    }

    @Test
    fun checkpointsAndKeepsMotionWithoutAnyGpsFix() = runTest {
        val store = ValidatingStore()
        val clock = Clock()
        val recorder = DriveRecorder(
            gps = FakeGps(), store = store, scope = backgroundScope, time = clock,
            settings = { RecorderSettings(checkpointIntervalMillis = 6_000L) },
            sessionIdFactory = { "T060608-f6dc" },
            obdTelemetry = { TimedObdTelemetry(telemetry = ObdTelemetry(rpm = 900.0), atMillis = clock.now) },
        )
        assertTrue(recorder.start(TriggerInfo(TriggerKind.CAR_BLUETOOTH, "GRANDEUR", "AA:BB")))
        runCurrent()
        clock.now += 6_100L
        advanceTimeBy(6_100L)
        assertTrue(store.written.first().motion.isNotEmpty())
        assertTrue(recorder.stop()!!.saved)
    }

    @Test
    fun recoversTransientFinalWriteAndClearsWarning() = runTest {
        val gps = FakeGps()
        val store = ValidatingStore(failures = 1)
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock)
        startAndEmit(recorder, gps, clock, 0L)
        assertTrue(recorder.stop()!!.saved)
        assertEquals(null, recorder.snapshot.value.lastSaveFailure)
        assertEquals(1, store.written.single().diag?.gps?.saveFailures)
    }

    @Test
    fun aFixWhoseClockStepsBackIsClampedAndTheDriveStillSaves() = runTest {
        val gps = FakeGps()
        val store = ValidatingStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock)

        startAndEmit(recorder, gps, clock, 0L, 5_000L, 4_000L, 9_000L)
        val finished = assertNotNull(recorder.stop())

        assertTrue(finished.saved, "the close-out must be stored: ${store.lastError}")
        val log = assertNotNull(store.read("T060608-f6dc"), "the drive must reach the store")
        val offsets = log.samples.map { it.offsetMillis }
        assertEquals(offsets.sorted(), offsets, "a file whose t steps back is refused by every reader")
        assertEquals(4, offsets.size, "the position is kept; only its instant is clamped")
        assertTrue((log.diag?.gps?.offsetRegressions ?: 0) >= 1, "the clock repair must be counted")
    }

    @Test
    fun aPedalBeyondOneHundredPercentIsClampedBeforeItCanBreakAWrite() = runTest {
        val gps = FakeGps()
        val store = ValidatingStore()
        val clock = Clock()
        val noisyReading = ObdTelemetry(rpm = 2_400.0, speedKph = 40.0, accelPedalPercent = 118.4)
        val recorder = recorder(backgroundScope, gps, store, clock) {
            TimedObdTelemetry(telemetry = noisyReading, atMillis = clock.now)
        }

        startAndEmit(recorder, gps, clock, 0L, 2_000L)
        val finished = assertNotNull(recorder.stop())

        assertTrue(finished.saved, "the close-out must be stored: ${store.lastError}")
        val log = assertNotNull(store.read("T060608-f6dc"))
        assertTrue(
            log.samples.all { sample -> sample.accelPedalPercent == null || sample.accelPedalPercent!! <= 100.0 },
            "a clamped sample must be inside the window: ${log.samples.map { it.accelPedalPercent }}",
        )
        assertTrue(
            log.samples.any { it.accelPedalPercent == 100.0 },
            "118 % is a fully pressed pedal: samples=${log.samples.map { it.accelPedalPercent }} " +
                "dropParked=${log.diag?.gps?.swallowedStationary} samples=${log.samples.size}",
        )
        assertTrue((log.diag?.gps?.sanitizedSamples ?: 0) >= 1, "the repair must be counted")
        assertTrue((log.diag?.gps?.clampedFields ?: 0) >= 1)
    }

    @Test
    fun aFailedCheckpointIsNamedInTheBlackBoxAndTheDriveIsStillStored() = runTest {
        val gps = FakeGps()
        // The first checkpoint fails, the close-out succeeds: exactly the drive whose middle is lost when a
        // failure is swallowed, and exactly the case that must now be visible.
        val store = ValidatingStore(failures = 1)
        val clock = Clock()
        val fastCheckpoint = settings().copy(checkpointIntervalMillis = 1_000L)
        val recordingRecorder = DriveRecorder(
            gps = gps,
            store = store,
            scope = backgroundScope,
            time = clock,
            settings = { fastCheckpoint },
            sessionIdFactory = { "T060608-f6dc" },
        )

        assertTrue(recordingRecorder.start(TriggerInfo(TriggerKind.CAR_BLUETOOTH, "GRANDEUR", "AA:BB")))
        runCurrent()
        gps.source.emit(location(clock, 0L))
        runCurrent()
        clock.now += 1_000L
        advanceTimeBy(1_000L)
        runCurrent()
        // One sample is enough for a checkpoint, and that checkpoint is the write that fails.
        gps.source.emit(location(clock, 2_000L))
        runCurrent()
        clock.now += 1_000L
        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue(recordingRecorder.stop()!!.saved)

        val log = assertNotNull(store.read("T060608-f6dc"))
        assertTrue((log.diag?.gps?.saveFailures ?: 0) >= 1, "a failed write must be counted in the file")
        assertTrue(
            log.diag?.events.orEmpty().any { it.kind == "save:checkpoint:failed" },
            "the black box must name the failure: ${log.diag?.events?.map { it.kind }}",
        )
        assertEquals(2, log.samples.size, "the close-out still writes every sample")
    }

    @Test
    fun theDiagEventLogNeverEmitsAnOffsetThatStepsBack() {
        val clock = object : TimeSource {
            var now: Long = 1_000_000L
            override fun nowMillis(): Long = now
        }
        val events = DiagEventLog(clock = clock)
        events.record("a")
        clock.now -= 3_000L
        events.record("b")
        clock.now -= 1_000L
        events.record("c")

        val offsets = events.snapshot(startedAtMillis = 1_000_000L).map { it.offsetMillis }

        assertEquals(offsets.sorted(), offsets)
        assertEquals(3, offsets.size)
    }
}
