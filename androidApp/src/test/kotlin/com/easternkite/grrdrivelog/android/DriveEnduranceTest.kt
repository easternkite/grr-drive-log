package com.easternkite.grrdrivelog.android

import com.easternkite.grrdrivelog.core.*
import com.easternkite.grrdrivelog.recording.*
import java.io.File
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import run.thespot.weft.sensor.gps.GpsLocation
import run.thespot.weft.sensor.gps.GpsPlugin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class DriveEnduranceTest {
    @Test
    fun failedExportPreservesTheTailForRestart() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val disk = FileDriveLogStore(context)
        val id = "20261218T000000-55bb"
        val start = 1_797_552_000_000L
        val meta = SessionMeta(id = id, startedAtMillis = start, vehicle = VehicleProfile(),
            trigger = TriggerInfo(TriggerKind.MANUAL), heartbeatAtMillis = start + 15_000L)
        val first = MotionSample(100L, rpm = 1000.0)
        val last = MotionSample(16_000L, rpm = 1100.0)
        disk.appendChunk(DriveLog(session = meta, motion = listOf(first)), 0)
        val end = start + 17_000L
        val final = DriveLog(session = meta.copy(endedAtMillis = end, heartbeatAtMillis = end),
            motion = listOf(last))
        // Block the full-size temporary export while leaving the part directory writable.
        val blocker = File(context.filesDir, "drive-logs/$id.json.tmp")
        repeat(2) {
            check(blocker.mkdirs())
            check(runCatching { disk.finishChunks(final, 1) }.exceptionOrNull() is java.io.IOException)
        }
        val restarted = FileDriveLogStore(context)
        val markers = InMemorySessionMarkerStore(SessionMarker(id, start, end))
        val recovered = SessionRecovery(restarted, markers, { RecorderSettings() }, TimeSource { end }).recover()
        check(recovered?.kept == true)
        check(restarted.read(id)?.motion == listOf(first, last))
        check(!File(context.filesDir, "drive-logs/$id.parts").exists())
    }

    @Test
    fun retriesFullDiskWithoutLosingOrDuplicatingTheTail() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val disk = FileDriveLogStore(context)
        val id = "20261218T000000-55aa"
        var full = false
        val store = object : ChunkedDriveLogStore by disk {
            override suspend fun appendChunk(delta: DriveLog, index: Int): DriveLogWrite {
                if (full) throw java.io.IOException("ENOSPC: No space left on device")
                return runBlocking { disk.appendChunk(delta, index) }
            }
        }
        val gps = object : GpsPlugin {
            override val locationUpdates = MutableSharedFlow<GpsLocation>()
        }
        val clock = TimeSource { 1_797_552_000_000L + testScheduler.currentTime }
        val recorder = DriveRecorder(gps, store, backgroundScope, clock, { RecorderSettings() }, { id },
            { TimedObdTelemetry(ObdTelemetry(rpm = 950.0), clock.nowMillis()) })
        check(recorder.start(TriggerInfo(TriggerKind.MANUAL)))
        runCurrent()
        advanceTimeBy(15_001)
        val first = checkNotNull(runBlocking { disk.read(id) })
        full = true
        advanceTimeBy(15_000)
        check(recorder.snapshot.value.lastSaveFailure?.contains("ENOSPC") == true)
        check(first == runBlocking { FileDriveLogStore(context).read(id) })
        full = false
        advanceTimeBy(2_000)
        check(recorder.snapshot.value.lastSaveFailure == null)
        val expected = (60L..32_000L step 60L).toList()
        check(runBlocking { disk.read(id) }?.motion?.map { it.offsetMillis } == expected)
        check(recorder.stop()!!.saved)
        check(disk.read(id)?.motion?.map { it.offsetMillis } == expected)
    }

    @Test
    fun eightHours() = simulate(5)

    @Test
    fun exceedsFormerMotionCap() = simulate(15)

    private fun simulate(hz: Int) {
        assumeTrue(System.getenv("GRR_ENDURANCE") == "1")
        runTest(timeout = 45.minutes) {
            val context = RuntimeEnvironment.getApplication()
            val disk = FileDriveLogStore(context)
            val id = "20261218T000000-8abc"
            val file = File(context.filesDir, "drive-logs/$id.json")
            val out = File("build/endurance-$hz").apply { mkdirs() }
            val report = File(out, "results.txt").apply { writeText("") }
            var writes = 0
            var repairs = 0
            var failures = 0
            var bytes = 0L
            var maxMs = 0L
            val start = System.nanoTime()
            // Keep the virtual clock from outrunning the real IO dispatcher.
            val store = object : ChunkedDriveLogStore by disk {
                override suspend fun appendChunk(delta: DriveLog, index: Int) =
                    measure(File(file.parentFile, "$id.parts/$index.part")) { disk.appendChunk(delta, index) }

                override suspend fun finishChunks(log: DriveLog, count: Int) =
                    measure(file) { disk.finishChunks(log, count) }

                private fun measure(target: File, write: suspend () -> DriveLogWrite): DriveLogWrite {
                    val before = System.nanoTime()
                    val result = try {
                        runBlocking { write() }
                    } catch (error: Exception) {
                        failures++
                        throw error
                    }
                    writes++
                    if (result.repaired) repairs++
                    bytes += target.length()
                    maxMs = maxOf(maxMs, (System.nanoTime() - before) / 1_000_000)
                    if (writes % 120 == 0) report.appendText("writes=$writes bytes=$bytes elapsedSec=${(System.nanoTime()-start)/1e9}\n")
                    return result
                }
            }
            val gps = object : GpsPlugin {
                override val locationUpdates = MutableSharedFlow<GpsLocation>()
            }
            val epoch = 1_797_552_000_000L
            var reading: TimedObdTelemetry? = null
            val recorder = DriveRecorder(gps, store, backgroundScope, TimeSource { epoch + testScheduler.currentTime },
                { RecorderSettings() }, { id }, { reading })
            check(recorder.start(TriggerInfo(TriggerKind.CAR_BLUETOOTH, "GRANDEUR", "AA:BB")))
            runCurrent()
            val fixes = mutableListOf<Long>()
            val readings = mutableListOf<Long>()
            repeat(28_800 * hz) { tick ->
                val t = tick * 1000L / hz
                val sec = tick / hz
                val both = sec in 18000 until 18300
                if (!both && sec !in 10800 until 10980) {
                    readings += t
                    reading = TimedObdTelemetry(ObdTelemetry(rpm = 1500.0 + tick % 500, speedKph = 54.0,
                        steeringAngleDeg = (tick % 21 - 10).toDouble(), accelPedalPercent = 20.0, brakePercent = 0.0), epoch + t)
                } else reading = null
                if (tick % hz == 0 && !both && sec !in 3600 until 3720) {
                    fixes += t
                    gps.locationUpdates.emit(GpsLocation(latitude = 37.5, longitude = 126.0 + sec * 0.00017,
                        speedMetersPerSecond = 15.0, bearingDegrees = 90.0, altitudeMeters = 30.0,
                        horizontalAccuracyMeters = 3.0, timestampMillis = epoch + t))
                }
                runCurrent()
                advanceTimeBy((tick + 1) * 1000L / hz - t)
            }
            runCurrent()
            val finished = checkNotNull(recorder.stop())
            file.copyTo(File(out, "drive.json"), overwrite = true)
            val log = checkNotNull(runBlocking { disk.read(id) })
            val actual = log.samples.map { it.offsetMillis }
            val motion = log.motion.filter { it.obdHold != true }
            val offsets = motion.map { it.offsetMillis }
            fun compare(name: String, expected: List<Long>, got: List<Long>) {
                val unique = got.toSet()
                val missing = expected - unique
                report.appendText("$name sent=${expected.size} stored=${got.size} missing=${missing.size} first=${missing.take(5)} unexpected=${(unique - expected.toSet()).size} duplicates=${got.size-unique.size}\n")
            }
            compare("GPS", fixes, actual)
            compare("OBD", readings, offsets)
            val badRpm = motion.count { it.rpm != 1500.0 + ((it.offsetMillis * hz + 999) / 1000) % 500 }
            report.appendText("badRpm=$badRpm writes=$writes repairs=$repairs failures=$failures maxMs=$maxMs bytes=$bytes size=${file.length()} saved=${finished.saved} duration=${finished.stats.durationMillis}\n")
            check(finished.saved && actual == fixes && offsets == readings && badRpm == 0 && repairs == 0 && failures == 0)
        }
    }
}
