package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import com.easternkite.grrdrivelog.core.ObdTelemetry
import com.easternkite.grrdrivelog.core.SyncAnchor
import com.easternkite.grrdrivelog.core.SyncAnchorKind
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The recorder's part of the two sampling improvements: the high-rate motion timeline and the
 * stationary dropout hold that keeps a stopped car from being interpolated back into motion.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriveRecorderMotionTest {
    private class FakeGps : GpsPlugin {
        val source = MutableSharedFlow<GpsLocation>(extraBufferCapacity = 64)
        override val locationUpdates: Flow<GpsLocation> = source
    }

    private class Clock(var now: Long = 1_796_193_000_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    private fun settings() = RecorderSettings(
        minimumSampleIntervalMillis = 0L,
        discardShorterThanMillis = 0L,
        discardShorterThanMeters = 0.0,
        checkpointIntervalMillis = 600_000L,
        motionSampleIntervalMillis = 50L,
    )

    private fun location(
        clock: Clock,
        offsetMillis: Long,
        lat: Double = 37.5000,
        speedMetersPerSecond: Double? = 0.0,
    ) = GpsLocation(
        latitude = lat,
        longitude = 127.0000,
        speedMetersPerSecond = speedMetersPerSecond,
        bearingDegrees = 90.0,
        altitudeMeters = 30.0,
        horizontalAccuracyMeters = 4.0,
        timestampMillis = clock.now + offsetMillis,
    )

    private fun recorder(
        scope: CoroutineScope,
        gps: FakeGps,
        store: DriveLogStore,
        clock: Clock,
        obd: () -> TimedObdTelemetry?,
    ) = DriveRecorder(
        gps = gps,
        store = store,
        scope = scope,
        time = clock,
        settings = { settings() },
        sessionIdFactory = { "session-motion" },
        obdTelemetry = obd,
    )

    @Test
    fun theMotionTimelineFollowsTheAdapterRateNotTheGpsRate() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        var reading = ObdTelemetry(rpm = 800.0, speedKph = 0.0)
        var readingAt = clock.now
        val recorder = recorder(backgroundScope, gps, store, clock) { TimedObdTelemetry(reading, readingAt) }

        assertTrue(recorder.start(TriggerInfo(TriggerKind.MANUAL)))
        runCurrent()

        // The adapter answers three times inside one GPS second; the timeline keeps all three.
        for ((index, sample) in listOf(
            ObdTelemetry(rpm = 800.0, speedKph = 0.0) to 0L,
            ObdTelemetry(rpm = 1_200.0, speedKph = 8.0) to 200L,
            ObdTelemetry(rpm = 1_900.0, speedKph = 20.0) to 400L,
            ObdTelemetry(rpm = 2_500.0, speedKph = 34.0) to 700L,
        ).withIndex()) {
            clock.now += 200L
            readingAt = clock.now
            reading = sample.first
            advanceTimeBy(60L)
            runCurrent()
            assertTrue(recorder.isRecording, "session $index should still record")
        }
        gps.source.emit(location(clock, 0L, speedMetersPerSecond = 20.0 / 3.6))
        runCurrent()

        clock.now += 500L
        val finished = assertNotNull(recorder.stop())
        assertTrue(finished.saved)
        val saved = assertNotNull(store.read("session-motion"))
        assertEquals(4, saved.motion.size)
        assertEquals(listOf(200L, 400L, 600L, 800L), saved.motion.map { it.offsetMillis })
        assertEquals(2_500.0, saved.motion.last().rpm)
        assertEquals(1, saved.samples.size)
    }

    @Test
    fun aStationaryDropoutIsHeldAtZeroInsteadOfLeftAsAGap() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        var reading = ObdTelemetry(rpm = 620.0, speedKph = 0.0, accelPedalPercent = 3.0)
        var readingAt = clock.now
        val recorder = recorder(backgroundScope, gps, store, clock) { TimedObdTelemetry(reading, readingAt) }

        assertTrue(recorder.start(TriggerInfo(TriggerKind.MANUAL)))
        runCurrent()
        clock.now += 100L
        readingAt = clock.now
        advanceTimeBy(60L)
        runCurrent()

        gps.source.emit(location(clock, 0L))
        runCurrent()

        // The adapter goes silent while the car stands still.
        clock.now += 3_000L
        advanceTimeBy(60L)
        runCurrent()
        clock.now += 1_100L
        advanceTimeBy(60L)
        runCurrent()

        clock.now += 200L
        val finished = assertNotNull(recorder.stop())
        assertTrue(finished.saved)
        val motion = assertNotNull(store.read("session-motion")).motion
        val holds = motion.filter { it.obdHold == true }
        assertEquals(2, holds.size, "two holds over three seconds: ${motion.map { it.obdHold }}")
        assertEquals(620.0, holds.first().rpm)
        assertEquals(0.0, holds.first().obdSpeedKph)
        assertEquals(0.0, holds.first().accelPedalPercent)
    }

    @Test
    fun aDropoutOnTheMoveIsNotTurnedIntoAStationaryHold() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        var reading = ObdTelemetry(rpm = 2_400.0, speedKph = 70.0)
        var readingAt = clock.now
        val recorder = recorder(backgroundScope, gps, store, clock) { TimedObdTelemetry(reading, readingAt) }

        assertTrue(recorder.start(TriggerInfo(TriggerKind.MANUAL)))
        runCurrent()
        clock.now += 100L
        readingAt = clock.now
        advanceTimeBy(60L)
        runCurrent()
        gps.source.emit(location(clock, 0L, speedMetersPerSecond = 70.0 / 3.6))
        runCurrent()

        clock.now += 4_000L
        advanceTimeBy(60L)
        runCurrent()

        clock.now += 200L
        recorder.stop()
        val motion = assertNotNull(store.read("session-motion")).motion
        assertTrue(motion.none { it.obdHold == true }, "no hold for a moving dropout: $motion")
    }

    @Test
    fun aStoppedCarWithSilentAdapterStampsAHoldSample() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        var reading = ObdTelemetry(rpm = 660.0, speedKph = 0.0, accelPedalPercent = 2.0, steeringAngleDeg = 1.0)
        var readingAt = clock.now
        val recorder = recorder(backgroundScope, gps, store, clock) { TimedObdTelemetry(reading, readingAt) }

        assertTrue(recorder.start(TriggerInfo(TriggerKind.MANUAL)))
        runCurrent()
        // One motion tick with the stationary reading, so the hold has an idle RPM to repeat.
        advanceTimeBy(60L)
        runCurrent()
        gps.source.emit(location(clock, 0L))
        runCurrent()

        // The adapter has been silent for six seconds; the receiver still reports a slow fix that is
        // far enough from the last point to be recorded, so the sample is written with a hold.
        clock.now += 6_000L
        gps.source.emit(
            location(
                clock,
                offsetMillis = 0L,
                lat = 37.500180,
                speedMetersPerSecond = 1.0 / 3.6,
            ),
        )
        runCurrent()

        clock.now += 200L
        recorder.stop()
        val samples = assertNotNull(store.read("session-motion")).samples
        val held = assertNotNull(samples.lastOrNull { it.obdHold == true }, "no hold sample: $samples")
        assertEquals(660.0, held.rpm)
        assertEquals(0.0, held.obdSpeedKph)
        assertEquals(0.0, held.accelPedalPercent)
    }

    @Test
    fun theBrakeReleaseAnchorIsStampedOnceAndOnlyInsideTheSession() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock) { null }

        assertTrue(recorder.start(TriggerInfo(TriggerKind.MANUAL)))
        runCurrent()
        gps.source.emit(location(clock, 0L))
        runCurrent()

        assertFalse(
            recorder.attachSyncAnchor(SyncAnchor(SyncAnchorKind.BRAKE_RELEASE, clock.now - 1L)),
            "an anchor before the start is refused",
        )
        val anchor = SyncAnchor(SyncAnchorKind.BRAKE_RELEASE, clock.now + 500L)
        assertTrue(recorder.attachSyncAnchor(anchor))
        assertFalse(recorder.attachSyncAnchor(anchor), "one anchor per session")

        clock.now += 2_000L
        recorder.stop()
        val saved = assertNotNull(store.read("session-motion"))
        assertEquals(anchor, saved.session.syncAnchor)
    }

    @Test
    fun aLogWithoutAnAdapterKeepsTheOldShape() = runTest {
        val gps = FakeGps()
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val recorder = recorder(backgroundScope, gps, store, clock) { null }

        recorder.start(TriggerInfo(TriggerKind.MANUAL))
        runCurrent()
        gps.source.emit(location(clock, 0L, speedMetersPerSecond = 30.0 / 3.6))
        runCurrent()
        clock.now += 1_000L
        recorder.stop()

        val saved = assertNotNull(store.read("session-motion"))
        assertTrue(saved.motion.isEmpty())
        assertNull(saved.samples.single().obdHold)
        assertNull(saved.session.syncAnchor)
    }
}
