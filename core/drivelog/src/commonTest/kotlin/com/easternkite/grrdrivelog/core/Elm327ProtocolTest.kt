package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Elm327ProtocolTest {
    // --- framing -------------------------------------------------------------------------------

    @Test
    fun framerWaitsForThePrompt() {
        val framer = Elm327ResponseFramer()
        assertTrue(framer.feed("ATZ\r\r\rELM327 v2.2\r").isEmpty())
        assertTrue(framer.hasPartialResponse)
        val responses = framer.feed("\r>")
        assertEquals(1, responses.size)
        assertEquals("ATZ\r\r\rELM327 v2.2\r\r", responses.single())
        assertFalse(framer.hasPartialResponse)
    }

    @Test
    fun framerSplitsResponsesThatArriveTogether() {
        val framer = Elm327ResponseFramer()
        val responses = framer.feed("41 0C 1A F8\r\r>41 0D 32\r\r>")
        assertEquals(2, responses.size)
        assertEquals("41 0C 1A F8\r\r", responses[0])
        assertEquals("41 0D 32\r\r", responses[1])
    }

    @Test
    fun framerKeepsTheBeginningOfTheNextResponse() {
        val framer = Elm327ResponseFramer()
        val responses = framer.feed("41 0C 1A F8\r\r>SEARCHING")
        assertEquals(1, responses.size)
        assertTrue(framer.hasPartialResponse)
        assertEquals(listOf("SEARCHING...\r\r"), framer.feed("...\r\r>"))
    }

    @Test
    fun resetDropsBufferedText() {
        val framer = Elm327ResponseFramer()
        framer.feed("41 0C")
        framer.reset()
        assertFalse(framer.hasPartialResponse)
        assertEquals(listOf("41 0D 32\r\r"), framer.feed("41 0D 32\r\r>"))
    }

    // --- payload lines --------------------------------------------------------------------------

    @Test
    fun payloadLinesDropEchoAndChatter() {
        val response = "ATZ\r\r\rELM327 v2.2\r\r"
        assertEquals(listOf("ELM327 v2.2"), Elm327Protocol.payloadLines(response, "ATZ"))

        val search = "010C\rSEARCHING...\r41 0C 1A F8\r\r"
        assertEquals(listOf("41 0C 1A F8"), Elm327Protocol.payloadLines(search, "010C"))
    }

    @Test
    fun payloadLinesKeepNoDataAndUnknownCommand() {
        assertEquals(listOf("NO DATA"), Elm327Protocol.payloadLines("0105\rNO DATA\r\r", "0105"))
        assertEquals(listOf("?"), Elm327Protocol.payloadLines("ATXYZ\r?\r\r", "ATXYZ"))
    }

    // --- pid decoding ---------------------------------------------------------------------------

    @Test
    fun decodesRpm() {
        // 0x1AF8 = 6904; /4 = 1726 rpm
        assertEquals(1726.0, Elm327Protocol.parsePid("41 0C 1A F8\r\r", "010C", ObdPid.ENGINE_RPM))
    }

    @Test
    fun decodesSpeed() {
        assertEquals(50.0, Elm327Protocol.parsePid("41 0D 32\r\r", "010D", ObdPid.VEHICLE_SPEED))
    }

    @Test
    fun decodesThrottleAsPercent() {
        val value = Elm327Protocol.parsePid("41 11 80\r\r", "0111", ObdPid.THROTTLE)
        assertNotNull(value)
        assertEquals(128 * 100.0 / 255.0, value, 0.001)
    }

    @Test
    fun decodesCoolantWithTheMinusFortyOffset() {
        assertEquals(83.0, Elm327Protocol.parsePid("41 05 7B\r\r", "0105", ObdPid.COOLANT_TEMP))
        assertEquals(-40.0, Elm327Protocol.parsePid("41 05 00\r\r", "0105", ObdPid.COOLANT_TEMP))
    }

    @Test
    fun decodesEngineLoadAsPercent() {
        val value = Elm327Protocol.parsePid("41 04 80\r\r", "0104", ObdPid.ENGINE_LOAD)
        assertNotNull(value)
        assertEquals(128 * 100.0 / 255.0, value, 0.001)
    }

    @Test
    fun decodedValuesMatchThePidEnum() {
        assertEquals(1726.0, ObdPid.ENGINE_RPM.decode(listOf(0x1A, 0xF8)))
        assertEquals(50.0, ObdPid.VEHICLE_SPEED.decode(listOf(0x32)))
        assertEquals(83.0, ObdPid.COOLANT_TEMP.decode(listOf(0x7B)))
        assertNull(ObdPid.ENGINE_RPM.decode(listOf(0x1A)))
        assertNull(ObdPid.VEHICLE_SPEED.decode(emptyList()))
    }

    @Test
    fun rejectsNegativeAndUnrelatedResponses() {
        assertNull(Elm327Protocol.parsePid("7F 01 12\r\r", "010C", ObdPid.ENGINE_RPM))
        assertNull(Elm327Protocol.parsePid("NO DATA\r\r", "010C", ObdPid.ENGINE_RPM))
        assertNull(Elm327Protocol.parsePid("?\r\r", "010C", ObdPid.ENGINE_RPM))
        // A speed answer must not be read as an rpm answer.
        assertNull(Elm327Protocol.parsePid("41 0D 32\r\r", "010C", ObdPid.ENGINE_RPM))
    }

    @Test
    fun readsTheFirstControllerThatAnswered() {
        val response = "41 0C 0F A0\r41 0C 1A F8\r\r"
        assertEquals(1000.0, Elm327Protocol.parsePid(response, "010C", ObdPid.ENGINE_RPM))
    }

    @Test
    fun toleratesMissingSpacesAndUpperLowerHex() {
        assertEquals(1726.0, Elm327Protocol.parsePid("410C1af8\r\r", "010C", ObdPid.ENGINE_RPM))
    }

    @Test
    fun decodesTheResponseCountHintFormUsedByTheReactiveRound() {
        // The reactive poll sends `010C1`/`01111`: the trailing digit only tells the adapter to stop
        // after one response, and the answer is the usual `41 <pid>` line.
        assertEquals(1726.0, Elm327Protocol.parsePid("41 0C 1A F8\r\r", "010C1", ObdPid.ENGINE_RPM))
        val throttle = Elm327Protocol.parsePid("41 11 80\r\r", "01111", ObdPid.THROTTLE)
        assertNotNull(throttle)
        assertEquals(128 * 100.0 / 255.0, throttle, 0.001)
        assertNull(Elm327Protocol.parsePid("NO DATA\r\r", "010C1", ObdPid.ENGINE_RPM))
    }

    // --- identification -------------------------------------------------------------------------

    @Test
    fun readsTheAdapterIdentity() {
        assertEquals(
            "ELM327 v2.2",
            Elm327Protocol.parseAdapterIdentity("ATZ\r\r\rELM327 v2.2\r\r"),
        )
        assertNull(Elm327Protocol.parseAdapterIdentity("ATZ\r\r\r?\r\r"))
    }

    // --- telemetry model ------------------------------------------------------------------------

    @Test
    fun telemetryStoresEachParameterInItsOwnField() {
        val telemetry = ObdTelemetry()
            .with(ObdPid.ENGINE_RPM, 1726.0)
            .with(ObdPid.COOLANT_TEMP, 83.0)
        assertEquals(1726.0, telemetry.rpm)
        assertEquals(83.0, telemetry.coolantTempC)
        assertNull(telemetry.speedKph)
        assertFalse(telemetry.isEmpty)
        assertTrue(ObdTelemetry().isEmpty)
    }
}
