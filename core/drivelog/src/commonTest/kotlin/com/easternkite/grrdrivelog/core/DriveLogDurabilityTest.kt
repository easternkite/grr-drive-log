package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The 2026-12-13 loss, held as a regression: a log the strict contract rejects must still be written.
 *
 * The drive kept its 15:16:23 checkpoint and lost two hours because `encode` refused the whole payload over
 * one value and the write path threw the refusal away. These tests take the same three defects that could
 * reach the file — a sample whose `t` steps back, a telemetry value outside its window, a diag line out of
 * order — and require that the *storage* path answers with a valid file that says what it repaired.
 */
class DriveLogDurabilityTest {
    private fun session(
        id: String = "T060608-f6dc",
        started: Long = 1_796_000_000_000L,
        ended: Long? = null,
    ) = SessionMeta(
        id = id,
        startedAtMillis = started,
        endedAtMillis = ended,
        trigger = TriggerInfo(TriggerKind.CAR_BLUETOOTH, "GRANDEUR", "AA:BB"),
    )

    private fun sample(
        offsetMillis: Long,
        speedKph: Double? = 40.0,
        accelPedalPercent: Double? = null,
        lat: Double = 37.5,
        lateralG: Double? = null,
    ) = DriveSample(
        offsetMillis = offsetMillis,
        lat = lat,
        lon = 127.0,
        speedKph = speedKph,
        accelPedalPercent = accelPedalPercent,
        lateralG = lateralG,
    )

    @Test
    fun aBackwardSampleIsRepairedAndTheFileStillDecodes() {
        val log = DriveLog(
            session = session(),
            samples = listOf(sample(0), sample(10_000), sample(9_500), sample(20_000)),
        )
        assertFailsWith(DriveLogFormatException::class) { DriveLogCodec.encode(log) }

        val encoding = DriveLogCodec.encodeForStorage(log)

        assertTrue(encoding.repaired, "a repaired payload must say so: ${encoding.repairs}")
        assertTrue(encoding.repairs.any { it.contains("t 9500") || it.contains("t 9") }, encoding.repairs.toString())
        val decoded = DriveLogCodec.decode(encoding.text)
        assertEquals(4, decoded.samples.size, "the position is kept; only its instant is clamped up")
        assertEquals(listOf(0L, 10_000L, 10_000L, 20_000L), decoded.samples.map { it.offsetMillis })
        assertFalse(encoding.truncated)
    }

    @Test
    fun aTelemetryValueOutsideItsWindowIsClampedRatherThanRefused() {
        val log = DriveLog(
            session = session(),
            samples = listOf(
                sample(0, accelPedalPercent = 118.4, lateralG = -3.2),
                sample(1_000, speedKph = -2.0),
            ),
        )
        assertFailsWith(DriveLogFormatException::class) { DriveLogCodec.encode(log) }

        val decoded = DriveLogCodec.decode(DriveLogCodec.encodeForStorage(log).text)

        assertEquals(100.0, decoded.samples[0].accelPedalPercent)
        assertEquals(DriveLogLimits.MAX_G * -1, decoded.samples[0].lateralG)
        assertEquals(0.0, decoded.samples[1].speedKph)
    }

    @Test
    fun aSampleWithoutAUsablePositionIsDroppedAndNamed() {
        val log = DriveLog(
            session = session(),
            samples = listOf(sample(0), sample(1_000, lat = Double.NaN), sample(2_000)),
        )

        val encoding = DriveLogCodec.encodeForStorage(log)

        assertEquals(1, encoding.samplesDropped)
        assertEquals(2, DriveLogCodec.decode(encoding.text).samples.size)
        assertTrue(encoding.repairs.any { it.contains("dropped") }, encoding.repairs.toString())
    }

    @Test
    fun aDiagEventThatStepsBackIsOrderedInsteadOfFailingEveryCheckpoint() {
        val log = DriveLog(
            session = session(),
            samples = listOf(sample(0)),
            diag = DriveLogDiag(
                events = listOf(
                    DiagEvent(offsetMillis = 5_000, atMillis = session().startedAtMillis + 5_000, kind = "gps:reacquire"),
                    // A wall clock corrected backwards: the line is real, its offset cannot step back.
                    DiagEvent(offsetMillis = 2_000, atMillis = session().startedAtMillis + 2_000, kind = "proc:freeze"),
                ),
            ),
        )
        assertFailsWith(DriveLogFormatException::class) { DriveLogCodec.encode(log) }

        val decoded = DriveLogCodec.decode(DriveLogCodec.encodeForStorage(log).text)

        val offsets = assertNotNull(decoded.diag).events.map { it.offsetMillis }
        assertEquals(listOf(5_000L, 5_000L), offsets)
    }

    @Test
    fun aHeaderThatCannotBeWrittenStillFails() {
        val log = DriveLog(session = session(id = ""), samples = listOf(sample(0)))

        // A blank id is not a body problem a repair can shorten away: there is no file name for it.
        assertFailsWith<Exception> { DriveLogCodec.encodeForStorage(log) }
    }

    @Test
    fun aCleanLogTakesTheStrictPathUnchanged() {
        val log = DriveLog(session = session(ended = 1_796_000_100_000L), samples = listOf(sample(0), sample(1_000)))

        val encoding = DriveLogCodec.encodeForStorage(log)

        assertEquals(DriveLogCodec.encode(log), encoding.text)
        assertTrue(encoding.repairs.isEmpty())
        assertFalse(encoding.truncated)
    }

    @Test
    fun aCleanLogIsNotTruncatedEvenWhenItCarriesDiagnostics() {
        val log = DriveLog(
            session = session(ended = 1_796_000_100_000L),
            samples = listOf(sample(0)),
            diag = DriveLogDiag(
                gps = GpsDiag(fixCount = 3, sampleGapCount = 0),
                events = listOf(DiagEvent(offsetMillis = 0, atMillis = session().startedAtMillis, kind = "session:start")),
            ),
        )

        val encoding = DriveLogCodec.encodeForStorage(log)

        assertFalse(encoding.truncated)
        assertEquals(encoding.text, DriveLogCodec.encode(log))
    }

    @Test
    fun theSanitizerKeepsAValidSampleByteIdentical() {
        val valid = sample(1_000, accelPedalPercent = 40.0, lateralG = 0.4)

        val sanitized = DriveSampleSanitizer.sanitize(valid)

        assertEquals(valid, sanitized.sample)
        assertEquals(0, sanitized.clampedFields)
        assertFalse(sanitized.changed)
        assertNull(sanitized.summary)
    }

    @Test
    fun theSanitizerNamesEveryValueItChanges() {
        val broken = sample(
            500,
            speedKph = Double.NaN,
            accelPedalPercent = 140.0,
            lateralG = 9.0,
        ).copy(gear = 12, gearSelector = "X9", gearManual = true, altitudeMeters = Double.NaN)

        val sanitized = DriveSampleSanitizer.sanitize(broken)

        val kept = assertNotNull(sanitized.sample)
        assertNull(kept.speedKph, "an infinite or NaN speed is absent, not zero")
        assertNull(kept.altitudeMeters)
        assertEquals(100.0, kept.accelPedalPercent)
        assertEquals(DriveLogLimits.MAX_G, kept.lateralG)
        assertEquals(DriveLogLimits.MAX_FORWARD_GEAR, kept.gear)
        assertNull(kept.gearSelector, "an unknown selector is dropped, not guessed")
        assertNull(kept.gearManual, "the manual flag only mirrors a label that exists")
        assertTrue(sanitized.clampedFields >= 6, "clamped ${sanitized.clampedFields}")
        assertNotNull(sanitized.summary)
    }

    @Test
    fun aMotionEntryIsBroughtInsideTheSameWindows() {
        val entry = MotionSample(
            offsetMillis = -5,
            rpm = 30_000.0,
            steeringAngleDeg = 900.0,
            accelPedalPercent = 120.0,
            lateralG = -4.0,
        )

        val sanitized = DriveSampleSanitizer.sanitize(entry)

        assertEquals(0L, sanitized.offsetMillis)
        assertEquals(DriveLogLimits.MAX_RPM, sanitized.rpm)
        assertEquals(DriveLogLimits.MAX_STEERING_DEG, sanitized.steeringAngleDeg)
        assertEquals(100.0, sanitized.accelPedalPercent)
        assertEquals(-DriveLogLimits.MAX_G, sanitized.lateralG)
    }

    @Test
    fun aNonFiniteAltitudeIsRepairedBecauseTheJsonEncoderRefusesIt() {
        // The validator never looked at `alt`/`acc`, so a NaN from a fused fix passed it — and then
        // kotlinx.serialization refused to write the payload at all (allowSpecialFloatingPointValues is
        // false by default). That is a fourth way the write could fail that the validator could not name.
        val log = DriveLog(
            session = session(),
            samples = listOf(
                sample(0).copy(altitudeMeters = Double.NaN, accuracyMeters = Double.POSITIVE_INFINITY),
            ),
        )
        assertFailsWith<Exception> { DriveLogCodec.encode(log) }

        val decoded = DriveLogCodec.decode(DriveLogCodec.encodeForStorage(log).text)

        assertNull(decoded.samples.single().altitudeMeters)
        assertNull(decoded.samples.single().accuracyMeters)
    }
}
