package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DriveLogCodecTest {
    private fun log(vararg samples: DriveSample, endedAtMillis: Long? = null, syncBeepAtMillis: Long? = null): DriveLog =
        DriveLog(
            session = SessionMeta(
                id = "20261202T063000-4f2a",
                startedAtMillis = 1_796_193_000_000L,
                endedAtMillis = endedAtMillis,
                vehicle = VehicleProfile(),
                trigger = TriggerInfo(TriggerKind.CAR_BLUETOOTH, deviceName = "GRANDEUR", deviceAddress = "AA:BB"),
                syncBeepAtMillis = syncBeepAtMillis,
            ),
            samples = samples.toList(),
        )

    private fun sample(offset: Long, kph: Double? = 42.0) = DriveSample(
        offsetMillis = offset,
        lat = 37.5665,
        lon = 126.9780,
        speedKph = kph,
        bearingDegrees = 183.5,
        altitudeMeters = 31.2,
        accuracyMeters = 4.0,
    )

    @Test
    fun roundTripKeepsSessionAndSamples() {
        val original = log(sample(0), sample(1_000), endedAtMillis = 1_796_193_002_000L)
        val decoded = DriveLogCodec.decode(DriveLogCodec.encode(original))
        assertEquals(original, decoded)
    }

    @Test
    fun encodingUsesShortKeysAndSkipsNulls() {
        val text = DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0)))
        assertTrue(text.contains("\"t\":0"))
        assertTrue(text.contains("\"lat\":37.5"))
        assertTrue(!text.contains("kph"), "a null speed must not be written: $text")
        assertTrue(!text.contains("null"), "nulls are omitted: $text")
    }

    @Test
    fun theSessionHeaderNamesTheAppThatWroteIt() {
        // The key used to be absent from every file: the field's default was never written and the app
        // never set it, so a shared log could not be tied to a build. The recorder stamps the version the
        // platform reports; a log built without one says so.
        val original = log(sample(0))
        assertTrue(!DriveLogCodec.encode(original).contains("appVersion"), "no version, no key")

        val versioned = original.copy(session = original.session.copy(appVersion = "0.2.25"))
        val text = DriveLogCodec.encode(versioned)
        assertTrue(text.contains("\"appVersion\":\"0.2.25\""), text)
        assertEquals("0.2.25", DriveLogCodec.decode(text).session.appVersion)
        assertEquals("unknown", DriveLogCodec.decode(DriveLogCodec.encode(original)).session.appVersion)
    }

    @Test
    fun aResumedSegmentMustNameTheSessionItContinues() {
        val original = log(sample(0))
        val resumed = original.copy(
            session = original.session.copy(
                trigger = TriggerInfo(TriggerKind.RESUME, resumedFrom = "session-0"),
            ),
        )
        val text = DriveLogCodec.encode(resumed)
        assertTrue(text.contains("\"resumedFrom\":\"session-0\""), text)
        assertEquals("session-0", DriveLogCodec.decode(text).session.trigger.resumedFrom)

        val unnamed = original.copy(session = original.session.copy(trigger = TriggerInfo(TriggerKind.RESUME)))
        assertEquals(
            DriveLogFormatException.Reason.INVALID_TRIGGER,
            assertFailsWith<DriveLogFormatException> { DriveLogCodec.encode(unnamed) }.reason,
        )

        val stray = original.copy(
            session = original.session.copy(trigger = TriggerInfo(TriggerKind.CAR_BLUETOOTH, resumedFrom = "session-0")),
        )
        assertEquals(
            DriveLogFormatException.Reason.INVALID_TRIGGER,
            assertFailsWith<DriveLogFormatException> { DriveLogCodec.encode(stray) }.reason,
        )
    }

    @Test
    fun rejectsUnsupportedSchema() {
        val text = DriveLogCodec.encode(log(sample(0))).replaceFirst("{", "{\"schemaVersion\":2,")
        val error = assertFailsWith<DriveLogFormatException> { DriveLogCodec.decode(text) }
        assertEquals(DriveLogFormatException.Reason.UNSUPPORTED_SCHEMA, error.reason)
    }

    @Test
    fun rejectsOutOfOrderSamples() {
        val error = assertFailsWith<DriveLogFormatException> { DriveLogCodec.encode(log(sample(5_000), sample(1_000))) }
        assertEquals(DriveLogFormatException.Reason.INVALID_SAMPLE_ORDER, error.reason)
    }

    @Test
    fun rejectsImpossibleCoordinates() {
        val error = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 91.0, 127.0)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_COORDINATE, error.reason)
    }

    @Test
    fun rejectsNegativeSpeedAndBearing360() {
        val speedError = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, speedKph = -1.0)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_SPEED, speedError.reason)

        val bearingError = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, bearingDegrees = 360.0)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_BEARING, bearingError.reason)
    }

    @Test
    fun rejectsBrokenJsonAndEmptyId() {
        val jsonError = assertFailsWith<DriveLogFormatException> { DriveLogCodec.decode("{\"nope\":true}") }
        assertEquals(DriveLogFormatException.Reason.INVALID_JSON, jsonError.reason)

        val idError = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(sample(0)).copy(session = log(sample(0)).session.copy(id = "")))
        }
        assertEquals(DriveLogFormatException.Reason.EMPTY_SESSION_ID, idError.reason)
    }

    @Test
    fun rejectsEndBeforeStart() {
        val error = assertFailsWith<DriveLogFormatException> { DriveLogCodec.encode(log(sample(0), endedAtMillis = 1L)) }
        assertEquals(DriveLogFormatException.Reason.INVALID_TIME_RANGE, error.reason)
    }

    @Test
    fun obdFieldsRoundTripUnderShortKeys() {
        val withTelemetry = DriveSample(
            offsetMillis = 0,
            lat = 37.5,
            lon = 127.0,
            speedKph = 42.0,
            rpm = 1726.0,
            obdSpeedKph = 41.0,
            throttlePct = 12.5,
            coolantTempC = 83.0,
            engineLoadPct = 30.0,
        )
        val text = DriveLogCodec.encode(log(withTelemetry))
        assertTrue(text.contains("\"rpm\":1726.0"))
        assertTrue(text.contains("\"okph\":41.0"))
        assertTrue(text.contains("\"thr\":12.5"))
        assertTrue(text.contains("\"clt\":83.0"))
        assertTrue(text.contains("\"load\":30.0"))
        assertEquals(withTelemetry, DriveLogCodec.decode(text).samples.single())
    }

    @Test
    fun aSampleWithoutTelemetryKeepsTheOldShape() {
        val text = DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0)))
        listOf("rpm", "okph", "thr", "clt", "load", "gear").forEach { key ->
            assertTrue(!text.contains("\"$key\""), "$key must stay absent without an adapter: $text")
        }
    }

    @Test
    fun gearRoundTripsUnderItsOwnKey() {
        val text = DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, gear = 3)))
        assertTrue(text.contains("\"gear\":3"), "gear is written as an integer: $text")
        assertEquals(3, DriveLogCodec.decode(text).samples.single().gear)
        val neutral = DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, gear = 0)))
        assertEquals(0, DriveLogCodec.decode(neutral).samples.single().gear)
    }

    @Test
    fun rejectsAGearOutsideTheOperatingRange() {
        val tooHigh = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, gear = MAX_GEAR + 1)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, tooHigh.reason)

        val negative = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, gear = -1)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, negative.reason)
    }

    @Test
    fun theSelectorLabelRoundTripsUnderItsOwnKeys() {
        val text = DriveLogCodec.encode(
            log(DriveSample(0, 37.5, 127.0, gearSelector = "D3", gearManual = null)),
        )
        assertTrue(text.contains("\"gsel\":\"D3\""), "the selector label is written as a string: $text")
        assertTrue(!text.contains("\"gman\""), "a non-manual gear writes no manual flag: $text")
        assertEquals("D3", DriveLogCodec.decode(text).samples.single().gearSelector)
        assertNull(DriveLogCodec.decode(text).samples.single().gearManual)

        val manual = DriveLogCodec.encode(
            log(DriveSample(0, 37.5, 127.0, gearSelector = "M2", gearManual = true)),
        )
        assertTrue(manual.contains("\"gman\":true"), "the manual gate is stamped: $manual")
        assertEquals("M2", DriveLogCodec.decode(manual).samples.single().gearSelector)
        assertEquals(true, DriveLogCodec.decode(manual).samples.single().gearManual)
    }

    @Test
    fun aSampleWithoutSelectorKeepsTheOldShape() {
        val text = DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0)))
        assertTrue(!text.contains("\"gsel\""), "gsel must stay absent without a selector: $text")
        assertTrue(!text.contains("\"gman\""), "gman must stay absent without a selector: $text")
    }

    @Test
    fun rejectsASelectorTheCarCannotReport() {
        listOf("X1", "D0", "D9", "M9", "d3").forEach { label ->
            val error = assertFailsWith<DriveLogFormatException> {
                DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, gearSelector = label)))
            }
            assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, error.reason, label)
        }
    }

    @Test
    fun rejectsAManualFlagThatDisagreesWithTheLabel() {
        val driveWithManual = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, gearSelector = "D3", gearManual = true)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, driveWithManual.reason)

        val manualWithoutFlag = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, gearSelector = "M3", gearManual = false)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, manualWithoutFlag.reason)

        val flagWithoutLabel = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, gearManual = true)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, flagWithoutLabel.reason)
    }

    @Test
    fun oldLogsWithoutTelemetryStillDecode() {
        val text = DriveLogCodec.encode(log(sample(0)))
        val decoded = DriveLogCodec.decode(text).samples.single()
        assertNull(decoded.rpm)
        assertNull(decoded.throttlePct)
        assertEquals(42.0, decoded.speedKph)
    }

    @Test
    fun rejectsOutOfRangeTelemetry() {
        val rpm = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, rpm = -1.0)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, rpm.reason)

        val coolant = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, coolantTempC = 400.0)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, coolant.reason)

        val throttle = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, throttlePct = 120.0)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, throttle.reason)

        val brake = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, brakePercent = 120.0)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, brake.reason)

        val accelPedal = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, accelPedalPercent = -1.0)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, accelPedal.reason)

        val steering = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, steeringAngleDeg = 721.0)))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, steering.reason)
    }

    @Test
    fun legacyV1JsonWithoutUdsFieldsDecodesWithNulls() {
        val legacyJson = """
            {
              "schemaVersion": 1,
              "session": {
                "id": "20261202T063000-4f2a",
                "startedAtMillis": 1796193000000,
                "endedAtMillis": 1796193001000
              },
              "samples": [
                {
                  "t": 0,
                  "lat": 37.5665,
                  "lon": 126.978,
                  "kph": 42.0,
                  "brg": 183.5,
                  "alt": 31.2,
                  "acc": 4.0,
                  "rpm": 1726.0,
                  "okph": 41.0,
                  "thr": 12.5,
                  "clt": 83.0,
                  "load": 30.0
                }
              ]
            }
        """.trimIndent()

        val decoded = DriveLogCodec.decode(legacyJson).samples.single()
        assertEquals(1726.0, decoded.rpm)
        assertEquals(30.0, decoded.engineLoadPct)
        assertNull(decoded.steeringAngleDeg)
        assertNull(decoded.brakePercent)
        assertNull(decoded.accelPedalPercent)
    }

    @Test
    fun udsFieldsRoundTripUnderShortKeys() {
        val withUds = DriveSample(
            offsetMillis = 0,
            lat = 37.5,
            lon = 127.0,
            speedKph = 48.0,
            steeringAngleDeg = -135.5,
            brakePercent = 22.0,
            accelPedalPercent = 41.5,
        )
        val text = DriveLogCodec.encode(log(withUds))
        assertTrue(text.contains("\"str\":-135.5"))
        assertTrue(text.contains("\"brk\":22.0"))
        assertTrue(text.contains("\"apd\":41.5"))
        assertEquals(withUds, DriveLogCodec.decode(text).samples.single())

        assertTrue(ObdTelemetry().isEmpty)
        assertTrue(!ObdTelemetry(steeringAngleDeg = 0.0).isEmpty)
        assertTrue(!ObdTelemetry(brakePercent = 10.0).isEmpty)
        assertTrue(!ObdTelemetry(brakePressed = true).isEmpty)
        assertTrue(!ObdTelemetry(accelPedalPercent = 5.0).isEmpty)
    }

    @Test
    fun loadTransferFieldsRoundTripAndStayOptional() {
        val withG = DriveSample(
            offsetMillis = 500,
            lat = 37.5,
            lon = 127.0,
            speedKph = 62.0,
            lateralG = 0.42,
            longitudinalG = -0.31,
        )
        val text = DriveLogCodec.encode(log(withG))
        assertTrue(text.contains("\"glat\":0.42"))
        assertTrue(text.contains("\"glon\":-0.31"))
        assertEquals(withG, DriveLogCodec.decode(text).samples.single())

        // A sample without the pair encodes exactly as it did before, so old logs stay readable.
        val plain = DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0)))
        assertTrue(!plain.contains("glat"))
        assertTrue(!plain.contains("glon"))

        assertThrowsFormatError { DriveLogCodec.encode(log(DriveSample(0, 37.5, 127.0, lateralG = 3.0))) }
    }

    private fun assertThrowsFormatError(block: () -> Unit) {
        try {
            block()
            error("expected DriveLogFormatException")
        } catch (error: DriveLogFormatException) {
            assertEquals(DriveLogFormatException.Reason.INVALID_TELEMETRY, error.reason)
        }
    }

    @Test
    fun storeListsNewestFirstAndDeletes() = kotlinx.coroutines.test.runTest {
        val store = InMemoryDriveLogStore()
        val older = log(sample(0)).let { it.copy(session = it.session.copy(id = "old", startedAtMillis = 1_000L)) }
        val newer = log(sample(0)).let { it.copy(session = it.session.copy(id = "new", startedAtMillis = 2_000L)) }
        store.save(older)
        store.save(newer)

        assertEquals(listOf("new", "old"), store.list().map { it.id })
        assertEquals(newer, store.read("new"))
        assertTrue(store.delete("old"))
        assertNull(store.read("old"))
    }

    @Test
    fun startSlateStampRoundTripsAndStaysOutOfTheOldShape() {
        val beeped = log(sample(0), endedAtMillis = 1_796_193_002_000L, syncBeepAtMillis = 1_796_193_000_018L)
        val text = DriveLogCodec.encode(beeped)
        assertTrue(text.contains("\"syncBeepAtMillis\":1796193000018"), text)
        assertEquals(beeped, DriveLogCodec.decode(text))

        // A session recorded with the slate off carries no key at all, so its bytes are the old ones.
        val plain = DriveLogCodec.encode(log(sample(0)))
        assertTrue(!plain.contains("syncBeepAtMillis"), plain)
    }

    @Test
    fun rejectsAStartSlateStampOutsideTheSessionWindow() {
        val beforeStart = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(log(sample(0), syncBeepAtMillis = 1_796_192_999_999L))
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TIME_RANGE, beforeStart.reason)

        val afterEnd = assertFailsWith<DriveLogFormatException> {
            DriveLogCodec.encode(
                log(sample(0), endedAtMillis = 1_796_193_002_000L, syncBeepAtMillis = 1_796_193_002_001L),
            )
        }
        assertEquals(DriveLogFormatException.Reason.INVALID_TIME_RANGE, afterEnd.reason)

        // A session still in progress has no upper bound, so the same stamp is accepted there.
        val running = log(sample(0), syncBeepAtMillis = 1_796_193_003_000L)
        assertEquals(1_796_193_003_000L, DriveLogCodec.decode(DriveLogCodec.encode(running)).session.syncBeepAtMillis)
    }

    @Test
    fun stopCauseAndHeartbeatRoundTripWithinTheWindow() {
        val closed = log(sample(0), endedAtMillis = 1_796_193_120_000L).let { log ->
            log.copy(session = log.session.copy(stopCause = StopCause.BT_GRACE, heartbeatAtMillis = 1_796_193_119_500L))
        }
        val text = DriveLogCodec.encode(closed)
        assertTrue(text.contains("\"stopCause\":\"bt_grace\""), text)
        assertTrue(text.contains("\"heartbeatAtMillis\":1796193119500"), text)
        assertEquals(closed, DriveLogCodec.decode(text))

        // A log written before the fields existed decodes with both absent.
        val plain = DriveLogCodec.decode(DriveLogCodec.encode(log(sample(0))))
        assertNull(plain.session.stopCause)
        assertNull(plain.session.heartbeatAtMillis)
    }

    @Test
    fun rejectsACauseWithoutAnEndAndAHeartbeatOutsideTheWindow() {
        val causeWithoutEnd = log(sample(0)).let { log ->
            log.copy(session = log.session.copy(stopCause = StopCause.MANUAL))
        }
        assertEquals(
            DriveLogFormatException.Reason.INVALID_TIME_RANGE,
            assertFailsWith<DriveLogFormatException> { DriveLogCodec.encode(causeWithoutEnd) }.reason,
        )

        val earlyHeartbeat = log(sample(0), endedAtMillis = 1_796_193_002_000L).let { log ->
            log.copy(session = log.session.copy(heartbeatAtMillis = 1_796_192_999_000L))
        }
        assertEquals(
            DriveLogFormatException.Reason.INVALID_TIME_RANGE,
            assertFailsWith<DriveLogFormatException> { DriveLogCodec.encode(earlyHeartbeat) }.reason,
        )

        val lateHeartbeat = log(sample(0), endedAtMillis = 1_796_193_002_000L).let { log ->
            log.copy(session = log.session.copy(heartbeatAtMillis = 1_796_193_002_001L))
        }
        assertEquals(
            DriveLogFormatException.Reason.INVALID_TIME_RANGE,
            assertFailsWith<DriveLogFormatException> { DriveLogCodec.encode(lateHeartbeat) }.reason,
        )
    }

    @Test
    fun aCoarseFixIsMarkedAndAnOrdinaryLogKeepsItsShape() {
        val coarse = log(sample(0).copy(approx = true))
        val text = DriveLogCodec.encode(coarse)
        assertTrue(text.contains("\"apx\":true"), text)
        assertTrue(DriveLogCodec.decode(text).samples.single().approx == true)

        val precise = DriveLogCodec.encode(log(sample(0)))
        assertTrue(!precise.contains("apx"), precise)
    }

    @Test
    fun diagnosticsRoundTripAndRejectNegativeCounters() {
        val diagnosed = log(sample(0), sample(30_000)).let { log ->
            log.copy(
                diag = DriveLogDiag(
                    gps = GpsDiag(
                        droppedLowAccuracy = 3,
                        droppedImplausibleJump = 1,
                        swallowedStationary = 12,
                        approximateSamples = 4,
                        gapCount = 1,
                        gapMillis = 28_000L,
                        noFixReacquireCount = 2,
                    ),
                ),
            )
        }
        val decoded = DriveLogCodec.decode(DriveLogCodec.encode(diagnosed))
        assertEquals(diagnosed.diag, decoded.diag)

        val negative = diagnosed.copy(diag = DriveLogDiag(gps = GpsDiag(gapMillis = -1L)))
        assertEquals(
            DriveLogFormatException.Reason.INVALID_DIAG,
            assertFailsWith<DriveLogFormatException> { DriveLogCodec.encode(negative) }.reason,
        )

        // A log without any rejected fix carries no diag block at all.
        assertNull(DriveLogCodec.decode(DriveLogCodec.encode(log(sample(0)))).diag)
    }
}
