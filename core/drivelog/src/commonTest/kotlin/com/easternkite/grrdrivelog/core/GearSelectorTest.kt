package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The transmission selector block (`7E1` `2201A0` → `7E9`) as the 2017 Grandeur IG answers it.
 *
 * Every pattern below is built from the byte layout the car reports: a 47-byte payload whose `01 A0`
 * echo occupies [0] and [1], the selector byte sits at [24], the range byte at [26] and the manual
 * bit in [27]. The framing tests wrap the same payload the three ways the adapter can print it, so a
 * match on one printer cannot hide a parser that only understands that printer.
 */
class GearSelectorTest {
    // --- the five patterns the car reports -------------------------------------------------------

    @Test
    fun decodesPark() {
        val selector = assertNotNull(HyundaiUdsTelemetry.gearSelector(answer(payload(selector = 0x00, range = 0xF0))))

        assertEquals(GearRange.PARK, selector.range)
        assertNull(selector.gear)
        assertFalse(selector.manual)
        assertEquals("P", selector.label)
    }

    @Test
    fun decodesNeutral() {
        val selector = assertNotNull(HyundaiUdsTelemetry.gearSelector(answer(payload(selector = 0x00, range = 0xF1))))

        assertEquals(GearRange.NEUTRAL, selector.range)
        assertNull(selector.gear)
        assertFalse(selector.manual)
        assertEquals("N", selector.label)
    }

    @Test
    fun decodesReverseIncludingTheRepeatedFourteenAtByte23() {
        val selector = assertNotNull(
            HyundaiUdsTelemetry.gearSelector(answer(payload(selector = 0x0E, range = 0xF1, previous = 0x0E))),
        )

        assertEquals(GearRange.REVERSE, selector.range)
        assertNull(selector.gear)
        assertFalse(selector.manual)
        assertEquals("R", selector.label)
    }

    @Test
    fun decodesEveryAutomaticGearFromD1ToD8() {
        for (gear in 1..MAX_SELECTOR_GEAR) {
            val selector = assertNotNull(
                HyundaiUdsTelemetry.gearSelector(answer(payload(selector = gear, range = 0xF1, previous = gear))),
                "D$gear should decode",
            )
            assertEquals(GearRange.DRIVE, selector.range, "D$gear range")
            assertEquals(gear, selector.gear, "D$gear number")
            assertFalse(selector.manual, "D$gear must not read as manual")
            assertEquals("D$gear", selector.label)
        }
    }

    @Test
    fun decodesEveryManualGearFromM1ToM8() {
        for (gear in 1..MAX_SELECTOR_GEAR) {
            val selector = assertNotNull(
                HyundaiUdsTelemetry.gearSelector(
                    answer(payload(selector = gear, range = 0xF1, mode = 0xC1, previous = gear)),
                ),
                "M$gear should decode",
            )
            assertEquals(GearRange.MANUAL, selector.range, "M$gear range")
            assertEquals(gear, selector.gear, "M$gear number")
            assertTrue(selector.manual, "M$gear must read as manual")
            assertEquals("M$gear", selector.label)
        }
    }

    // --- one payload, three framings -------------------------------------------------------------

    @Test
    fun decodesTheSameBlockFromEveryAdapterFraming() {
        val bytes = payload(selector = 0x03, range = 0xF1, previous = 0x03)
        val framings = mapOf(
            "headerless compact" to answer(bytes),
            "headerless spaced" to (listOf(0x62) + bytes).joinToString(" ") { hex(it) },
            "ELM indexed" to elmIndexedFrames(0x62, bytes),
            "headered ISO-TP" to isoTpFrames("7E9", 0x62, bytes),
            "spaceless ISO-TP" to isoTpFrames("7E9", 0x62, bytes, spaced = false),
        )
        framings.forEach { (name, raw) ->
            val selector = assertNotNull(HyundaiUdsTelemetry.gearSelector(raw), "failed for $name")
            assertEquals(GearSelector(GearRange.DRIVE, 3), selector, "failed for $name")
        }
    }

    @Test
    fun theManualBitIsIgnoredForParkAndReverse() {
        // The block keeps the mode byte non-zero in every position; only the gear bytes read it.
        assertEquals(
            GearSelector(GearRange.PARK),
            HyundaiUdsTelemetry.gearSelector(answer(payload(selector = 0x00, range = 0xF0, mode = 0xC1))),
        )
        assertEquals(
            GearSelector(GearRange.REVERSE),
            HyundaiUdsTelemetry.gearSelector(answer(payload(selector = 0x0E, range = 0xF1, mode = 0xC1, previous = 0x0E))),
        )
    }

    @Test
    fun aSelectorByteAboveTheGearboxIsNotAGear() {
        for (selector in listOf(0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0xFF)) {
            assertNull(
                HyundaiUdsTelemetry.gearSelector(answer(payload(selector = selector, range = 0xF1))),
                "selector 0x${selector.toString(16)} must not decode",
            )
        }
    }

    @Test
    fun aZeroSelectorWithoutAParkOrNeutralRangeIsUnknown() {
        for (range in listOf(0x00, 0xE0, 0xF2, 0xFF)) {
            assertNull(
                HyundaiUdsTelemetry.gearSelector(answer(payload(selector = 0x00, range = range))),
                "range 0x${range.toString(16)} must not decode",
            )
        }
    }

    @Test
    fun aPayloadThatStopsBeforeTheModeByteIsNotAGear() {
        // 24 bytes: the selector byte is there, the mode byte is not.
        assertNull(HyundaiUdsTelemetry.gearSelector(answer(payload(selector = 0x03, range = 0xF1).take(24))))
        assertNull(HyundaiUdsTelemetry.gearSelector(answer(payload(selector = 0x00, range = 0xF0).take(26))))
        assertNull(HyundaiUdsTelemetry.gearSelectorOf(emptyList()))
        assertNull(HyundaiUdsTelemetry.gearSelectorOf(listOf(0x01, 0xA0)))
    }

    @Test
    fun rejectsNoDataNegativeResponsesAndOtherIdentifiers() {
        val rejected = listOf(
            "NO DATA",
            "",
            "7E9 03 7F 22 31",
            "7E1 03 7F 22 22",
            "7E9 03 62 01 A1",
            "7E9 03 61 01 A0",
        )
        rejected.forEach { raw ->
            assertNull(HyundaiUdsTelemetry.gearSelector(raw), "selector should reject: $raw")
        }
    }

    @Test
    fun ignoresBytesAfterTheSelectorBlock() {
        val longer = payload(selector = 0x05, range = 0xF1).let { bytes -> bytes + List(13) { 0xFF } }
        assertEquals(
            GearSelector(GearRange.DRIVE, 5),
            HyundaiUdsTelemetry.gearSelector(answer(longer)),
        )
    }

    // --- labels -----------------------------------------------------------------------------------

    @Test
    fun readsLabelsBackAndRefusesOnesTheCarCannotReport() {
        assertEquals(GearSelector(GearRange.PARK), GearSelector.fromLabel("P"))
        assertEquals(GearSelector(GearRange.REVERSE), GearSelector.fromLabel("R"))
        assertEquals(GearSelector(GearRange.NEUTRAL), GearSelector.fromLabel("N"))
        assertEquals(GearSelector(GearRange.DRIVE, 1), GearSelector.fromLabel("D1"))
        assertEquals(GearSelector(GearRange.MANUAL, MAX_SELECTOR_GEAR), GearSelector.fromLabel("M8"))

        listOf(null, "", "X1", "D0", "D9", "M9", "D", "M", "d3", " D3", "D3 ", "DD").forEach { label ->
            assertNull(GearSelector.fromLabel(label), "$label must not parse")
        }
    }

    // --- helpers ----------------------------------------------------------------------------------

    /** A 47-byte `01A0` payload with the selector, range and mode bytes filled in. */
    private fun payload(
        selector: Int,
        range: Int,
        mode: Int = 0xC0,
        previous: Int = selector,
    ): List<Int> = MutableList(PAYLOAD_BYTES) { 0x00 }.also { bytes ->
        bytes[0] = 0x01
        bytes[1] = 0xA0
        bytes[23] = previous
        bytes[24] = selector
        bytes[26] = range
        bytes[27] = mode
    }

    /** The payload as one headerless `ATH0`/`ATS0` line: `62 01 A0 …`. */
    private fun answer(bytes: List<Int>): String = (listOf(0x62) + bytes).joinToString(separator = "") { hex(it) }

    /** ELM327's numbered multi-frame printing with headers off: `0:6201A0…`, `1:…`. */
    private fun elmIndexedFrames(service: Int, bytes: List<Int>): String {
        val data = listOf(service) + bytes
        return data.chunked(ELM_INDEXED_BYTES)
            .mapIndexed { index, chunk -> "$index:" + chunk.joinToString(separator = "") { hex(it) } }
            .joinToString(separator = "\r")
    }

    /** ISO-TP first and consecutive frames as an `ATH1` adapter prints them, each with its header. */
    private fun isoTpFrames(
        header: String,
        service: Int,
        bytes: List<Int>,
        spaced: Boolean = true,
    ): String {
        val data = listOf(service) + bytes
        val frames = ArrayList<List<Int>>()
        val firstLength = data.take(ISO_TP_FIRST_FRAME_BYTES)
        val length = data.size
        frames += listOf(0x10 or (length shr 8), length and 0xFF) + firstLength
        var sequence = 1
        data.drop(ISO_TP_FIRST_FRAME_BYTES)
            .chunked(ISO_TP_CONSECUTIVE_FRAME_BYTES)
            .forEach { chunk ->
                frames += listOf(0x20 or (sequence and 0x0F)) + chunk
                sequence += 1
            }
        return frames.joinToString(separator = "\r") { frame ->
            val body = if (spaced) {
                frame.joinToString(separator = " ") { hex(it) }
            } else {
                frame.joinToString(separator = "") { hex(it) }
            }
            "$header $body"
        }
    }

    private fun hex(value: Int): String = value.toString(16).uppercase().padStart(2, '0')

    private companion object {
        /** `01 A0` echo plus the 45 data bytes of the transmission block. */
        const val PAYLOAD_BYTES: Int = 47

        /** ELM327 prints seven data bytes per numbered line. */
        const val ELM_INDEXED_BYTES: Int = 7

        /** A first ISO-TP frame carries six payload bytes behind its two-byte length. */
        const val ISO_TP_FIRST_FRAME_BYTES: Int = 6

        /** A consecutive frame carries seven payload bytes behind its sequence byte. */
        const val ISO_TP_CONSECUTIVE_FRAME_BYTES: Int = 7
    }
}
