package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DriveLogCodecTest {
    private fun log(vararg samples: DriveSample, endedAtMillis: Long? = null): DriveLog = DriveLog(
        session = SessionMeta(
            id = "20261202T063000-4f2a",
            startedAtMillis = 1_796_193_000_000L,
            endedAtMillis = endedAtMillis,
            vehicle = VehicleProfile(),
            trigger = TriggerInfo(TriggerKind.CAR_BLUETOOTH, deviceName = "GRANDEUR", deviceAddress = "AA:BB"),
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
}
