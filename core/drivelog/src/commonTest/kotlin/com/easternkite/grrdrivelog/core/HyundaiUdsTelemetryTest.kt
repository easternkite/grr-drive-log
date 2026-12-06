package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HyundaiUdsTelemetryTest {
    @Test
    fun decodesStraightAheadSteeringCaptureAcrossFramingVariants() {
        val headerlessSpaced =
            "62 01 01 8C 92 02 00 19 00 00 00 00 00 00 10 10 0E 01 00 00"
        val headerlessCompact =
            "6201018C9202001900000000000010100E010000"
        val headeredMultiFrame =
            "7DC 10 14 62 01 01 8C 92 02\r7DC 21 00 19 00 00 00 00 00\r7DC 22 00 10 10 0E 01 00 00"
        val elmIndexedMultiFrame =
            "014\r0:6201018C9202\r1:00190000000000\r2:0010100E010000"

        listOf(headerlessSpaced, headerlessCompact, headeredMultiFrame, elmIndexedMultiFrame).forEach { raw ->
            val deg = assertNotNull(HyundaiUdsTelemetry.steeringAngleDeg(raw), "failed for: $raw")
            assertEquals(0.2, deg, absoluteTolerance = 1e-6)
        }
    }

    @Test
    fun decodesNegativeLeftQuarterTurnSteeringCapture() {
        val headerlessSpaced =
            "62 01 01 8D 93 E9 FD 18 FF 70 31 00 00 00 10 10 0E 01 00 00"
        val headerlessCompact =
            "6201018D93E9FD18FF703100000010100E010000"
        val headeredMultiFrame =
            "7DC 10 14 62 01 01 8D 93 E9\r7DC 21 FD 18 FF 70 31 00 00\r7DC 22 00 10 10 0E 01 00 00"
        val headeredCompactMultiFrame =
            "7DC10146201018D93E9\r7DC21FD18FF70310000\r7DC220010100E010000"

        listOf(headerlessSpaced, headerlessCompact, headeredMultiFrame, headeredCompactMultiFrame).forEach { raw ->
            val deg = assertNotNull(HyundaiUdsTelemetry.steeringAngleDeg(raw), "failed for: $raw")
            assertEquals(-53.5, deg, absoluteTolerance = 1e-6)
        }
    }

    @Test
    fun returnsNullWhenSteeringPayloadIsTooShort() {
        assertNull(HyundaiUdsTelemetry.steeringAngleDeg("62 01 01 8C 92 02"))
        assertNull(HyundaiUdsTelemetry.steeringAngleDeg("62 01 01 8C 92"))
    }

    @Test
    fun decodesBrakeSwitchReleasedAndPressed() {
        val releasedSpaced = "62 B0 08 04 11 0C 40 00 88 00 00 AA AA"
        val releasedHeadered = "7A8 10 0D 62 B0 08 04 11 0C\r7A8 21 40 00 88 00 00 AA AA"
        val pressedSpaced = "62 B0 08 04 11 0C 40 00 88 10 00 AA AA"
        val pressedCompact = "62B00804110C4000881000AAAA"
        val pressedElmIndexed = "00D\r0:62B00804110C\r1:4000881000AAAA"
        val otherBitsOnly = "62 B0 08 04 11 0C 40 00 88 EF 00 AA AA"

        assertEquals(false, HyundaiUdsTelemetry.brakePressed(releasedSpaced))
        assertEquals(false, HyundaiUdsTelemetry.brakePressed(releasedHeadered))
        assertEquals(false, HyundaiUdsTelemetry.brakePressed(otherBitsOnly))
        assertEquals(true, HyundaiUdsTelemetry.brakePressed(pressedSpaced))
        assertEquals(true, HyundaiUdsTelemetry.brakePressed(pressedCompact))
        assertEquals(true, HyundaiUdsTelemetry.brakePressed(pressedElmIndexed))
    }

    @Test
    fun returnsNullWhenBrakePayloadIsMissingIndexEight() {
        assertNull(HyundaiUdsTelemetry.brakePressed("62 B0 08 04 11 0C 40 00 88"))
        assertNull(HyundaiUdsTelemetry.brakePressed("7A8 06 62 B0 08 04 11 0C"))
    }

    @Test
    fun decodesAcceleratorPedalRawAndNormalizedPercent() {
        assertEquals(0x25, HyundaiUdsTelemetry.acceleratorRaw("41 4A 25"))
        assertEquals(0.0, assertNotNull(HyundaiUdsTelemetry.acceleratorPercent("41 4A 25")), absoluteTolerance = 1e-6)

        // Values below the idle offset clamp to 0%.
        assertEquals(0.0, assertNotNull(HyundaiUdsTelemetry.acceleratorPercent("41 4A 10")), absoluteTolerance = 1e-6)

        val expectedPressed = (0x2E - 0x25) * 100.0 / (0xFF - 0x25)
        assertEquals(0x2E, HyundaiUdsTelemetry.acceleratorRaw("41 4A 2E"))
        assertEquals(expectedPressed, assertNotNull(HyundaiUdsTelemetry.acceleratorPercent("41 4A 2E")), absoluteTolerance = 1e-6)
        assertEquals(expectedPressed, assertNotNull(HyundaiUdsTelemetry.acceleratorPercent("414A2E")), absoluteTolerance = 1e-6)
        assertEquals(expectedPressed, assertNotNull(HyundaiUdsTelemetry.acceleratorPercent("7E8 03 41 4A 2E")), absoluteTolerance = 1e-6)
        assertEquals(expectedPressed, assertNotNull(HyundaiUdsTelemetry.acceleratorPercent("7E803414A2E")), absoluteTolerance = 1e-6)

        // Full throttle (0xFF) maps to 100%.
        assertEquals(100.0, assertNotNull(HyundaiUdsTelemetry.acceleratorPercent("41 4A FF")), absoluteTolerance = 1e-6)
    }

    @Test
    fun rejectsNoDataNegativeResponsesAndMismatchedIdentifiers() {
        val rejected = listOf(
            "NO DATA",
            "",
            "7F 22 31",
            "7DC 03 7F 22 31",
            "7A8 03 7F 22 31",
            "7E8 03 7F 01 11",
            "41 0C 1A F8",
            "62 01 02 8C 92 02 00 19 00 00 00",
            "62 B0 09 04 11 0C 40 00 88 10 00 AA AA",
        )
        rejected.forEach { raw ->
            assertNull(HyundaiUdsTelemetry.steeringAngleDeg(raw), "steering should reject: $raw")
            assertNull(HyundaiUdsTelemetry.brakePressed(raw), "brake should reject: $raw")
            assertNull(HyundaiUdsTelemetry.acceleratorRaw(raw), "pedal raw should reject: $raw")
            assertNull(HyundaiUdsTelemetry.acceleratorPercent(raw), "pedal pct should reject: $raw")
        }
    }

    @Test
    fun payloadBytesIgnoresEchoAndSearchingLines() {
        val raw = "220101\rSEARCHING...\r7DC 10 14 62 01 01 8C 92 02\r7DC 21 00 19 00 00 00 00 00\rOK"
        val payload = assertNotNull(UdsProbeProtocol.payloadBytes(raw, "220101"))
        assertTrue(payload.size >= 6)
        assertEquals(0x01, payload[0])
        assertEquals(0x01, payload[1])
        assertEquals(0x02, payload[4])
        assertEquals(0x00, payload[5])
        assertFalse(ObdTelemetry(brakePressed = false).isEmpty)
    }

    // Real `7D1 22C101` answers captured in the car on 2026-12-06, one per pedal position.
    private val brakeReleasedCapture =
        "7D9 10 2A 62 C1 01 FB D7 F7\r7D9 21 80 0C D0 00 00 01 E5\r7D9 22 FF 00 00 00 00 FF 7E\r" +
            "7D9 23 FF 00 30 F4 00 00 00\r7D9 24 00 FF 80 5F 07 EC 07\r7D9 25 F3 00 00 FF FF FF FF\r" +
            "7D9 26 00 00 00 00 00 00"
    private val brakeHardCapture =
        "7D9 10 2A 62 C1 01 FB D7 F7\r7D9 21 80 0C C4 00 00 01 E5\r7D9 22 FF 00 00 00 00 FF 7E\r" +
            "7D9 23 FF 00 34 F4 00 00 00\r7D9 24 00 FF 80 5F 07 EF 07\r7D9 25 F2 2D 2B FF FF FF FF\r" +
            "7D9 26 FF 00 00 00 00 00 00"
    private val brakeLightCapture =
        "7D9 10 2A 62 C1 01 FB D7 F7\r7D9 21 80 0C 94 00 00 01 E4\r7D9 22 FF 00 00 00 00 FF 7F\r" +
            "7D9 23 FF 00 34 F0 00 00 00\r7D9 24 00 FF 80 5F 07 F1 07\r7D9 25 F4 05 02 FF FF FF FF\r" +
            "7D9 26 FF 00 00 00 00 00 00"
    private val brakeMediumCapture =
        "7D9 10 2A 62 C1 01 FB D7 F7\r7D9 21 80 0C 80 00 00 02 E4\r7D9 22 FF 00 00 00 00 FF 7E\r" +
            "7D9 23 FF 00 34 F4 00 00 00\r7D9 24 00 FF 80 5F 07 F1 07\r7D9 25 F5 21 1F FF FF FF FF\r" +
            "7D9 26 FF 00 00 00 00 00 00"

    @Test
    fun decodesTheAnalogBrakePressureFromThe20261206Captures() {
        val released = assertNotNull(HyundaiUdsTelemetry.brakeReading(brakeReleasedCapture))
        assertFalse(released.pressed)
        assertEquals(0, released.pressureRaw)
        assertEquals(0.0, released.pressurePercent, absoluteTolerance = 1e-6)

        val light = assertNotNull(HyundaiUdsTelemetry.brakeReading(brakeLightCapture))
        assertTrue(light.pressed)
        assertEquals(5, light.pressureRaw)
        assertEquals(5.0 * 100.0 / 45.0, light.pressurePercent, absoluteTolerance = 1e-6)

        val medium = assertNotNull(HyundaiUdsTelemetry.brakeReading(brakeMediumCapture))
        assertTrue(medium.pressed)
        assertEquals(33, medium.pressureRaw)

        val hard = assertNotNull(HyundaiUdsTelemetry.brakeReading(brakeHardCapture))
        assertTrue(hard.pressed)
        assertEquals(45, hard.pressureRaw)
        assertEquals(100.0, hard.pressurePercent, absoluteTolerance = 1e-6)
    }

    @Test
    fun brakeReadingRejectsNegativeAndShortAnswers() {
        assertNull(HyundaiUdsTelemetry.brakeReading("7D9 03 7F 22 31"))
        assertNull(HyundaiUdsTelemetry.brakeReading("NO DATA"))
        assertNull(HyundaiUdsTelemetry.brakeReading("7D9 05 62 C1 01 25 00"))
        assertNull(HyundaiUdsTelemetry.brakeSwitchPressed("7D9 03 7F 22 31"))
        assertNull(HyundaiUdsTelemetry.brakePressurePercent("NO DATA"))
    }
}
