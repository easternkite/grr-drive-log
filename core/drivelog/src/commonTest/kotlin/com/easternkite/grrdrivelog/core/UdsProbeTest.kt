package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UdsProbeTest {
    @Test
    fun probePlanContainsTheExpectedReadOnlyQueries() {
        val expectedCommands = linkedMapOf(
            "7DF" to listOf("0100", "0120", "0140", "0111", "0149", "014A"),
            "7C6" to listOf("2101", "2102", "2103", "22B002", "22B003"),
            "7D1" to listOf("2101", "2102", "2103", "220101", "22C101", "22F400"),
            "7D0" to listOf("2101", "2102", "2103", "220101", "22C101", "22F400"),
            "7B3" to listOf("2101", "2102", "22F400"),
            "7B0" to listOf("2101", "2102", "22F400"),
            "7E0" to listOf("2101", "2102", "2103", "22F40C", "22F40D", "22F449"),
        )

        assertEquals(35, UdsProbePlan.queries.size)
        assertEquals(listOf("7DF", "7C6", "7D1", "7D0", "7B3", "7B0", "7E0"), UdsProbePlan.searchedHeaders)
        assertTrue(UdsProbePlan.queries.all { query ->
            query.command.startsWith("01") || query.command.startsWith("21") || query.command.startsWith("22")
        })
        assertTrue(UdsProbePlan.queries.all { it.header in UdsProbePlan.searchedHeaders })
        assertEquals(UdsProbePlan.searchedHeaders, UdsProbePlan.queries.map { it.header }.distinct())
        assertEquals(expectedCommands, UdsProbePlan.queries.groupBy({ it.header }, { it.command }))
    }

    @Test
    fun stepsKeepQueriesInPlanOrderAndRestoreThePollerStateAtTheEnd() {
        val steps = udsProbeSteps()
        val commands = steps.map(UdsProbeStep::command)

        assertEquals(listOf("ATH1", "ATS1", "ATSH 7DF", "ATAR"), commands.take(4))
        assertEquals(UdsProbePlan.queries, steps.mapNotNull(UdsProbeStep::query))
        UdsProbePlan.searchedHeaders.drop(1).forEach { header ->
            val firstQueryIndex = steps.indexOfFirst { it.query?.header == header }
            val switchIndex = commands.indexOf("ATSH $header")
            assertTrue(switchIndex in 0 until firstQueryIndex)
            val responder = assertNotNull(UdsProbeProtocol.responderHeader(header))
            assertEquals("ATCRA $responder", commands[switchIndex + 1])
        }
        assertEquals(
            listOf("ATSH 7DF", "ATCRA", "ATAR", "ATH0", "ATS0"),
            commands.takeLast(5),
        )
        // One pinned header at the start of the walk and the restoration at the end.
        assertEquals(2, commands.count { it == "ATSH 7DF" })
        val expectedStepCount = 4 + UdsProbePlan.queries.size +
            (UdsProbePlan.searchedHeaders.size - 1) * 2 + UdsProbeProtocol.restoreCommands.size
        assertEquals(expectedStepCount, steps.size)
        assertTrue(steps.all { step ->
            (step.query == null) == step.command.startsWith("AT")
        })
    }

    @Test
    fun receiveFiltersFollowTheResponderOfEachPhysicalHeader() {
        assertEquals("7CE", UdsProbeProtocol.responderHeader("7C6"))
        assertEquals("7D9", UdsProbeProtocol.responderHeader("7D1"))
        assertEquals("7D8", UdsProbeProtocol.responderHeader("7D0"))
        assertEquals("7BB", UdsProbeProtocol.responderHeader("7B3"))
        assertEquals("7B8", UdsProbeProtocol.responderHeader("7B0"))
        assertEquals("7E8", UdsProbeProtocol.responderHeader("7E0"))
        assertNull(UdsProbeProtocol.responderHeader("7DF"))
        assertNull(UdsProbeProtocol.responderHeader("7C"))
        assertEquals("ATCRA 7E8", UdsProbeProtocol.receiveFilterCommand("7E8"))
    }

    @Test
    fun expectedPositiveServiceAcceptsOnlySupportedModes() {
        assertEquals(0x41, UdsProbeProtocol.expectedPositiveService("0100"))
        assertEquals(0x61, UdsProbeProtocol.expectedPositiveService("21F4"))
        assertEquals(0x62, UdsProbeProtocol.expectedPositiveService("22B002"))
        assertNull(UdsProbeProtocol.expectedPositiveService("1001"))
        assertNull(UdsProbeProtocol.expectedPositiveService("G100"))
        assertNull(UdsProbeProtocol.expectedPositiveService("010"))
        assertNull(UdsProbeProtocol.expectedPositiveService("01ZZ"))
    }

    @Test
    fun parsesAStandardPositiveAnswerWithItsCanHeader() {
        val answer = UdsProbeProtocol.answer("0100\r7E8 06 41 00 BE 3E B8 13\r\r>", "0100")

        assertTrue(answer.isPositive)
        assertEquals("7E8", answer.respondentHeader)
        assertNull(answer.negativeResponseCode)
    }

    @Test
    fun parsesAHeaderedUdsPositiveAnswer() {
        val answer = UdsProbeProtocol.answer("7CE 05 62 F4 00 12 34", "22F400")

        assertTrue(answer.isPositive)
        assertEquals("7CE", answer.respondentHeader)
    }

    @Test
    fun parsesANegativeResponseCodeAfterTheEchoedService() {
        val answer = UdsProbeProtocol.answer("7CE 03 7F 22 31", "22F400")

        assertFalse(answer.isPositive)
        assertEquals("7CE", answer.respondentHeader)
        assertEquals(0x31, answer.negativeResponseCode)
    }

    @Test
    fun ignoresNoDataAndEmptyResponses() {
        assertEquals(UdsProbeAnswer(false, null, null), UdsProbeProtocol.answer("NO DATA", "0100"))
        assertEquals(UdsProbeAnswer(false, null, null), UdsProbeProtocol.answer("", "0100"))
    }

    @Test
    fun parsesAHeaderlessStandardPositiveAnswer() {
        val answer = UdsProbeProtocol.answer("41 0C 1A F8", "010C")

        assertTrue(answer.isPositive)
        assertNull(answer.respondentHeader)
    }

    @Test
    fun parsesASpacelessAnswerFromTheNormalPollingFormat() {
        // `ATS0`, which normal polling leaves set, prints the header and every byte without spaces.
        val answer = UdsProbeProtocol.answer("7E8064100BE3EB813", "0100")

        assertTrue(answer.isPositive)
        assertEquals("7E8", answer.respondentHeader)
        val negative = UdsProbeProtocol.answer("7CE037F2231", "22F400")
        assertFalse(negative.isPositive)
        assertEquals("7CE", negative.respondentHeader)
        assertEquals(0x31, negative.negativeResponseCode)
    }

    @Test
    fun ignoresFlowControlFrames() {
        val answer = UdsProbeProtocol.answer("7E8 30 00 00", "22F40C")

        assertFalse(answer.isPositive)
        assertNull(answer.negativeResponseCode)
    }

    @Test
    fun readsTheServiceFromAFirstFrameAndKeepsTheRespondentHeader() {
        val response = "7E8 10 14 62 F4 0C 01 02 03 04\r7E8 21 05 06 07 08 09 0A 0B 0C"
        val answer = UdsProbeProtocol.answer(response, "22F40C")

        assertTrue(answer.isPositive)
        assertEquals("7E8", answer.respondentHeader)
    }

    @Test
    fun rejectsAnAnswerForADifferentService() {
        val answer = UdsProbeProtocol.answer("41 0C 1A F8", "0100")

        assertFalse(answer.isPositive)
        assertNull(answer.negativeResponseCode)
    }

    @Test
    fun reportCodecRoundTripsPositiveAndNegativeResults() {
        val report = UdsProbeReport(
            createdAtMillis = 1_796_166_720_000L,
            adapterIdentity = "ELM327 v2.2",
            vehicleName = "Grandeur IG",
            results = listOf(
                UdsProbeResult("7DF", "0100", "7E8 06 41 00 BE 3E B8 13", true, 42L, "7E8"),
                UdsProbeResult("7C6", "22B002", "7CE 03 7F 22 31", false, 80L, "7CE", 0x31),
            ),
        )

        assertEquals(report, UdsProbeReportCodec.decode(UdsProbeReportCodec.encode(report)))
        assertEquals(1, report.answeredCount)
        assertEquals(listOf("7E8", "7CE"), report.respondedHeaders)
    }

    @Test
    fun reportCodecOmitsOptionalNullMetadataAndRoundTripsIt() {
        val report = UdsProbeReport(
            createdAtMillis = 1L,
            results = listOf(UdsProbeResult("7DF", "0100", "NO DATA", false, 1L)),
        )

        val encoded = UdsProbeReportCodec.encode(report)
        assertFalse("adapterIdentity" in encoded)
        assertFalse("vehicleName" in encoded)
        assertEquals(report, UdsProbeReportCodec.decode(encoded))
    }

    @Test
    fun respondedHeadersKeepTheProbeOrderAndDeduplicateControllers() {
        val report = UdsProbeReport(
            createdAtMillis = 1L,
            results = listOf(
                UdsProbeResult("7E0", "22F449", "", true, 1L, "7E8"),
                UdsProbeResult("7D1", "22F400", "", false, 1L, "7D1", 0x31),
                UdsProbeResult("7C6", "22B002", "", true, 1L, "7CE"),
            ),
        )

        assertEquals(listOf("7E8", "7D1", "7CE"), report.respondedHeaders)
    }

    @Test
    fun reportFileNameUsesTheUtcStamp() {
        assertEquals("uds-probe-20261201T231200.json", UdsProbeReportCodec.fileName(1_796_166_720_000L))
    }

    @Test
    fun reportCodecRejectsAnUnsupportedSchema() {
        assertFailsWith<IllegalArgumentException> {
            UdsProbeReportCodec.decode(
                """{"schemaVersion":2,"createdAtMillis":1,"results":[{"header":"7DF","command":"0100","rawResponse":"NO DATA","isPositiveResponse":false,"elapsedMs":1}]}""",
            )
        }
    }

    @Test
    fun reportCodecRejectsAnEmptyResultsList() {
        assertFailsWith<IllegalArgumentException> {
            UdsProbeReportCodec.decode("""{"createdAtMillis":1,"results":[]}""")
        }
    }
}
