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
            "7DF" to listOf("0100", "0120", "0140", "0111", "0149", "014A", "01A4"),
            "7C6" to listOf("2101", "2102", "2103", "22B002", "22B003"),
            "7D1" to listOf("2101", "2102", "2103", "220101", "220104", "22C101", "22C102", "22C103", "22F400"),
            "7D4" to listOf("2101", "2102", "220101", "22C101", "22F010"),
            "7D0" to listOf("2101", "2102", "2103", "220101", "22C101", "22F400"),
            "7B3" to listOf("2101", "2102", "22F400"),
            "7B0" to listOf("2101", "2102", "22F400"),
            "7E0" to listOf("2101", "2102", "2103", "22E013", "22E001", "22E002", "22F40C", "22F40D", "22F449"),
            "7E1" to listOf(
                "01A4",
                "2201A0",
                "2101",
                "2102",
                "220101",
                "22C101",
                "22E001",
                "22E002",
                "22E003",
                "221101",
                "22F010",
            ),
        )

        assertEquals(58, UdsProbePlan.queries.size)
        assertEquals(
            listOf("7DF", "7C6", "7D1", "7D4", "7D0", "7B3", "7B0", "7E0", "7E1"),
            UdsProbePlan.searchedHeaders,
        )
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

    @Test
    fun diffPlanAsksOnlyTheSteeringBrakeAndPedalControllers() {
        assertEquals(
            linkedMapOf(
                "7DF" to listOf("0149", "014A", "01A4"),
                "7D1" to listOf("2101", "220101", "22C101", "220104", "22C102", "22C103"),
                "7D4" to listOf("2101", "2102", "220101", "22C101", "22F010"),
                "7A0" to listOf("22B008"),
                "730" to listOf("22F010"),
                "7E0" to listOf("22E013", "22E001", "22E002"),
                "7E1" to listOf(
                    "01A4",
                    "2201A0",
                    "2101",
                    "2102",
                    "220101",
                    "22C101",
                    "22E001",
                    "22E002",
                    "22E003",
                    "221101",
                    "22F010",
                ),
            ),
            UdsDiffProbePlan.queries.groupBy({ it.header }, { it.command }),
        )
        assertEquals(listOf("7DF", "7D1", "7D4", "7A0", "730", "7E0", "7E1"), UdsDiffProbePlan.searchedHeaders)
        assertEquals(
            UdsDiffProbePlan.searchedHeaders,
            UdsDiffProbePlan.queries.map { it.header }.distinct(),
        )
        assertEquals(30, UdsDiffProbePlan.queries.size)
        assertEquals("738", UdsProbeProtocol.responderHeader("730"))
        assertEquals("7D9", UdsProbeProtocol.responderHeader("7D1"))
        assertEquals("7DC", UdsProbeProtocol.responderHeader("7D4"))
        assertEquals("7A8", UdsProbeProtocol.responderHeader("7A0"))
        assertEquals("7E8", UdsProbeProtocol.responderHeader("7E0"))
        assertEquals("7E9", UdsProbeProtocol.responderHeader("7E1"))
    }

    @Test
    fun bothPlansAskTheTcmSelectorBlockOnceOnTheTransmission() {
        listOf(UdsProbePlan.queries, UdsDiffProbePlan.queries).forEach { queries ->
            val selector = queries.filter { query -> query.command == "2201A0" }
            assertEquals(1, selector.size)
            assertEquals("7E1", selector.single().header)
            assertEquals("7E9", UdsProbeProtocol.responderHeader(selector.single().header))
        }
        // `7A0 22B008` is the body controller's brake switch, not a steering identifier.
        assertEquals(
            "body controller identifier B008 (brake switch)",
            UdsDiffProbePlan.queries.single { query -> query.command == "22B008" }.description,
        )
    }

    @Test
    fun diffPlanStepsPinEachResponderAndRestoreThePoller() {
        val steps = udsProbeSteps(UdsDiffProbePlan.queries)
        val commands = steps.map(UdsProbeStep::command)

        assertEquals(listOf("ATH1", "ATS1", "ATSH 7DF", "ATAR"), commands.take(4))
        assertEquals("ATCRA 7D9", commands[commands.indexOf("ATSH 7D1") + 1])
        assertEquals("ATCRA 7DC", commands[commands.indexOf("ATSH 7D4") + 1])
        assertEquals("ATCRA 7A8", commands[commands.indexOf("ATSH 7A0") + 1])
        assertEquals("ATCRA 738", commands[commands.indexOf("ATSH 730") + 1])
        assertEquals("ATCRA 7E8", commands[commands.indexOf("ATSH 7E0") + 1])
        assertEquals("ATCRA 7E9", commands[commands.indexOf("ATSH 7E1") + 1])
        assertEquals(listOf("ATSH 7DF", "ATCRA", "ATAR", "ATH0", "ATS0"), commands.takeLast(5))
    }

    @Test
    fun payloadSkipsTheServiceAndTheIdentifierBytes() {
        val payload = assertNotNull(
            UdsProbeProtocol.positiveResponsePayload("7D9 05 62 C1 01 25 00", "22C101"),
        )
        assertEquals(listOf(0xC1, 0x01, 0x25, 0x00), payload)
        assertEquals(
            listOf(0x49, 0x25),
            assertNotNull(UdsProbeProtocol.positiveResponsePayload("7E8 03 41 49 25", "0149")),
        )
    }

    @Test
    fun payloadJoinsConsecutiveFrames() {
        val response = "7D9 10 0A 62 C1 01 11 22 33\r7D9 21 44 55 66 77 88 99"
        val payload = assertNotNull(UdsProbeProtocol.positiveResponsePayload(response, "22C101"))
        assertEquals(
            listOf(0xC1, 0x01, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88, 0x99),
            payload,
        )
    }

    @Test
    fun payloadIgnoresANegativeAnswer() {
        assertNull(UdsProbeProtocol.positiveResponsePayload("7D9 03 7F 22 31", "22C101"))
    }

    @Test
    fun compareReportsEveryPayloadByteThatMoved() {
        val baseline = listOf(
            UdsProbeResult("7D1", "22C101", "7D9 05 62 C1 01 25 00", true, 1L, "7D9"),
            UdsProbeResult("7DF", "0149", "7E8 03 41 49 25", true, 1L, "7E8"),
            UdsProbeResult("7D4", "2101", "NO DATA", false, 1L),
        )
        val action = listOf(
            UdsProbeResult("7D1", "22C101", "7D9 05 62 C1 01 2A 00", true, 1L, "7D9"),
            UdsProbeResult("7DF", "0149", "7E8 03 41 49 25", true, 1L, "7E8"),
            UdsProbeResult("7D4", "2101", "NO DATA", false, 1L),
        )

        val entries = UdsDiff.compare(baseline, action)

        assertEquals(2, entries.size)
        val abs = entries.first { it.command == "22C101" }
        assertEquals(listOf(UdsByteChange(index = 2, before = "25", after = "2A")), abs.changes)
        assertEquals("C1 01 25 00", abs.baselineHex)
        assertEquals("C1 01 2A 00", abs.actionHex)
        assertFalse(entries.first { it.command == "0149" }.hasChanges)
    }

    @Test
    fun diffReportCountsChangesAndRoundTripsThroughJson() {
        val baseline = listOf(UdsProbeResult("7D4", "22F010", "7DC 04 62 F0 10 00", true, 1L, "7DC"))
        val action = listOf(UdsProbeResult("7D4", "22F010", "7DC 04 62 F0 10 07", true, 1L, "7DC"))
        val report = UdsDiffReport(
            createdAtMillis = 1_796_166_720_000L,
            baselineAtMillis = 1_796_166_700_000L,
            entries = UdsDiff.compare(baseline, action),
            baseline = baseline,
            action = action,
        )

        assertEquals(1, report.changedByteCount)
        assertEquals(1, report.changedEntryCount)
        assertEquals(1, report.comparedCount)
        assertEquals("uds-diff-20261201T231200.json", UdsDiffReportCodec.fileName(report.createdAtMillis))
        val encoded = UdsDiffReportCodec.encode(report)
        assertTrue("\"schemaVersion\"" !in encoded)
        assertEquals(report, UdsDiffReportCodec.decode(encoded))
    }

    @Test
    fun uncomparedKeepsAnIdentifierNeitherPassAnswered() {
        val baseline = listOf(UdsProbeResult("7DF", "01A4", "NO DATA", false, 1L))
        val action = listOf(UdsProbeResult("7DF", "01A4", "NO DATA", false, 1L))

        assertTrue(UdsDiff.compare(baseline, action).isEmpty())
        val uncompared = UdsDiff.uncompared(baseline, action).single()
        assertEquals("7DF", uncompared.header)
        assertEquals("01A4", uncompared.command)
        assertEquals("transmission actual gear", uncompared.description)
        assertEquals("NO DATA", uncompared.baseline)
        assertEquals("NO DATA", uncompared.action)
        assertTrue(uncompared.unansweredInBothPasses)
        assertFalse(uncompared.answeredInOnePassOnly)
    }

    @Test
    fun uncomparedNamesANegativeAnswerAndAPassThatNeverAsked() {
        val baseline = listOf(
            UdsProbeResult("7E1", "01A4", "7E9 03 7F 01 12", false, 1L, "7E9", 0x12),
            UdsProbeResult("7D4", "22F010", "7DC 04 62 F0 10 00", true, 1L, "7DC"),
        )
        val action = listOf(UdsProbeResult("7D4", "22F010", "7DC 04 62 F0 10 07", true, 1L, "7DC"))

        val uncompared = UdsDiff.uncompared(baseline, action)
        assertEquals(1, uncompared.size)
        val tcm = uncompared.single()
        assertEquals("7E1", tcm.header)
        assertEquals("7F 01 12", tcm.baseline)
        assertEquals(UdsDiffNote.NOT_ASKED, tcm.action)
        assertTrue(tcm.unansweredInBothPasses)
        // The answered query is compared instead, so it is not listed here.
        assertEquals(1, UdsDiff.compare(baseline, action).size)
    }

    @Test
    fun uncomparedFlagsAQueryOnlyOnePassAnswered() {
        val baseline = listOf(UdsProbeResult("7E0", "22E001", "NO DATA", false, 1L))
        val action = listOf(UdsProbeResult("7E0", "22E001", "7E8 06 62 E0 01 0C 40 00", true, 1L, "7E8"))

        val uncompared = UdsDiff.uncompared(baseline, action).single()
        assertEquals(UdsDiffNote.ANSWERED, uncompared.action)
        assertEquals("NO DATA", uncompared.baseline)
        assertTrue(uncompared.answeredInOnePassOnly)
        assertFalse(uncompared.unansweredInBothPasses)
    }

    @Test
    fun uncomparedReportsATimeoutAndATruncatedRawLine() {
        val baseline = listOf(
            UdsProbeResult("7D1", "2101", "", false, 1L),
            UdsProbeResult("7B0", "2101", "SEARCHING...\r\r>", false, 1L),
        )
        val uncompared = UdsDiff.uncompared(baseline, emptyList())

        assertEquals(UdsDiffNote.TIMEOUT, uncompared.first { it.command == "2101" && it.header == "7D1" }.baseline)
        assertEquals("SEARCHING...", uncompared.first { it.header == "7B0" }.baseline)
        assertTrue(uncompared.all { it.action == UdsDiffNote.NOT_ASKED })
    }

    @Test
    fun diffReportCarriesUnansweredQueriesThroughJson() {
        val baseline = listOf(
            UdsProbeResult("7DF", "01A4", "NO DATA", false, 1L),
            UdsProbeResult("7E1", "2201A0", "7E9 05 62 01 A0 0B 01", true, 1L, "7E9"),
        )
        val action = listOf(
            UdsProbeResult("7DF", "01A4", "7E8 03 7F 01 12", false, 1L, "7E8", 0x12),
            UdsProbeResult("7E1", "2201A0", "7E9 05 62 01 A0 08 02", true, 1L, "7E9"),
        )
        val report = UdsDiffReport(
            createdAtMillis = 1L,
            entries = UdsDiff.compare(baseline, action),
            uncompared = UdsDiff.uncompared(baseline, action),
            baseline = baseline,
            action = action,
        )

        assertEquals(1, report.comparedCount)
        assertEquals(1, report.uncomparedCount)
        assertEquals(1, report.unansweredInBothPassesCount)
        val encoded = UdsDiffReportCodec.encode(report)
        assertTrue("\"uncompared\"" in encoded)
        assertEquals(report, UdsDiffReportCodec.decode(encoded))
    }

    @Test
    fun diffReportRejectsAnUnsupportedSchema() {
        assertFailsWith<IllegalArgumentException> {
            UdsDiffReportCodec.decode("""{"schemaVersion":9,"createdAtMillis":1,"entries":[]}""")
        }
    }
}
