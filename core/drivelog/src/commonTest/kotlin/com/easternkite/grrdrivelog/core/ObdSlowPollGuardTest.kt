package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ObdSlowPollGuardTest {
    private fun slowRequest(signal: ObdPollSignal): ObdPollRequest =
        ObdPollPlan.slow.single { request -> request.signal == signal }

    @Test
    fun anAnsweredQueryStaysOnEverySlowTick() {
        val guard = ObdSlowPollGuard()
        val gear = slowRequest(ObdPollSignal.GEAR)

        guard.observe(gear, ObdSlowPollOutcome.ANSWERED, atMillis = 0L)

        assertEquals(ObdPollPlan.slow, guard.requests(3_000L))
        assertEquals(0, guard.misses(ObdPollSignal.GEAR))
    }

    @Test
    fun oneMissSkipsTwoSlowTicksAndThenAsksAgain() {
        val guard = ObdSlowPollGuard()
        val gear = slowRequest(ObdPollSignal.GEAR)

        guard.observe(gear, ObdSlowPollOutcome.NO_DATA, atMillis = 0L)

        assertEquals(1, guard.misses(ObdPollSignal.GEAR))
        assertFalse(ObdPollSignal.GEAR in guard.requests(3_000L).map { it.signal })
        assertTrue(ObdPollSignal.GEAR in guard.requests(6_000L).map { it.signal })
        // The other housekeeping PIDs are untouched by one query's silence.
        assertEquals(
            ObdPollPlan.slow.filter { it.signal != ObdPollSignal.GEAR },
            guard.requests(3_000L),
        )
    }

    @Test
    fun repeatedMissesDoubleTheWaitUntilTheLimit() {
        val guard = ObdSlowPollGuard()
        val gear = slowRequest(ObdPollSignal.GEAR)

        // First miss: two slow ticks.
        guard.observe(gear, ObdSlowPollOutcome.NO_DATA, atMillis = 0L)
        assertFalse(guard.isDue(ObdPollSignal.GEAR, 3_000L))
        assertTrue(guard.isDue(ObdPollSignal.GEAR, 6_000L))

        // Second miss: four ticks.
        guard.observe(gear, ObdSlowPollOutcome.NO_DATA, atMillis = 6_000L)
        assertFalse(guard.isDue(ObdPollSignal.GEAR, 12_000L))
        assertTrue(guard.isDue(ObdPollSignal.GEAR, 18_000L))

        // Third miss: the one-a-minute limit.
        guard.observe(gear, ObdSlowPollOutcome.NO_DATA, atMillis = 18_000L)
        assertFalse(guard.isDue(ObdPollSignal.GEAR, 24_000L))
        assertFalse(guard.isDue(ObdPollSignal.GEAR, 72_000L))
        assertTrue(guard.isDue(ObdPollSignal.GEAR, 78_000L))
    }

    @Test
    fun aMissStaysAtTheLimitInsteadOfGrowingWithoutBound() {
        val guard = ObdSlowPollGuard()
        val gear = slowRequest(ObdPollSignal.GEAR)

        repeat(6) { round -> guard.observe(gear, ObdSlowPollOutcome.NO_DATA, atMillis = round * 60_000L) }

        assertFalse(guard.isDue(ObdPollSignal.GEAR, 359_999L))
        assertTrue(guard.isDue(ObdPollSignal.GEAR, 360_000L))
        assertEquals(6, guard.misses(ObdPollSignal.GEAR))
    }

    @Test
    fun anAnswerClearsTheBackoffImmediately() {
        val guard = ObdSlowPollGuard()
        val gear = slowRequest(ObdPollSignal.GEAR)

        repeat(3) { round -> guard.observe(gear, ObdSlowPollOutcome.NO_DATA, atMillis = round * 3_000L) }
        assertFalse(guard.isDue(ObdPollSignal.GEAR, 9_000L))

        guard.observe(gear, ObdSlowPollOutcome.ANSWERED, atMillis = 60_000L)

        assertTrue(guard.isDue(ObdPollSignal.GEAR, 63_000L))
        assertEquals(0, guard.misses(ObdPollSignal.GEAR))
    }

    @Test
    fun aRejectionTakesTheQueryOutUntilTheNextConnection() {
        val guard = ObdSlowPollGuard()
        val gear = slowRequest(ObdPollSignal.GEAR)

        guard.observe(gear, ObdSlowPollOutcome.REJECTED, atMillis = 0L)

        assertTrue(guard.isRejected(ObdPollSignal.GEAR))
        assertFalse(guard.isDue(ObdPollSignal.GEAR, 60 * 60_000L))
        // The rest of the slow plan still runs, in its own order.
        assertEquals(ObdPollPlan.slow.filter { it.signal != ObdPollSignal.GEAR }, guard.requests(3_000L))

        guard.reset()

        assertFalse(guard.isRejected(ObdPollSignal.GEAR))
        assertTrue(guard.isDue(ObdPollSignal.GEAR, 3_000L))
        assertEquals(ObdPollPlan.slow, guard.requests(3_000L))
    }

    @Test
    fun aResetForgetsEveryMissAndWait() {
        val guard = ObdSlowPollGuard()
        val gear = slowRequest(ObdPollSignal.GEAR)

        guard.observe(gear, ObdSlowPollOutcome.NO_DATA, atMillis = 0L)
        guard.reset()

        assertEquals(0, guard.misses(ObdPollSignal.GEAR))
        assertEquals(ObdPollPlan.slow, guard.requests(0L))
    }

    @Test
    fun aResponsePendingIsRetriedAfterTheBackoff() {
        val guard = ObdSlowPollGuard()
        val gear = slowRequest(ObdPollSignal.GEAR)

        // The TCM answers `7F 01 78`: "request received, answer still coming", not "I do not do this".
        val pending = ObdSlowPollOutcome.of("01A4", "7E1 03 7F 01 78", answered = false)
        assertEquals(ObdSlowPollOutcome.NO_DATA, pending, "0x78 must not freeze the query for the drive")

        guard.observe(gear, pending, atMillis = 0L)

        assertFalse(guard.isRejected(ObdPollSignal.GEAR))
        assertFalse(guard.isDue(ObdPollSignal.GEAR, 3_000L), "one slow tick is waited out")
        assertTrue(guard.isDue(ObdPollSignal.GEAR, 6_000L), "and the next round asks again")
        assertTrue(ObdPollSignal.GEAR in guard.requests(6_000L).map { request -> request.signal })
        assertEquals(ObdPollPlan.slow, guard.requests(60_000L), "a pending query never leaves the plan")

        // Every other temporary code the same car can answer next round stays on the retry path too.
        listOf("21", "22", "31", "33").forEach { code ->
            assertEquals(
                ObdSlowPollOutcome.NO_DATA,
                ObdSlowPollOutcome.of("01A4", "7E1 03 7F 01 $code", answered = false),
                "7F 01 $code must stay on the retry path",
            )
        }
        // "This service / sub-function does not exist" is permanent for this connection.
        listOf("11", "12").forEach { code ->
            assertEquals(
                ObdSlowPollOutcome.REJECTED,
                ObdSlowPollOutcome.of("01A4", "7E1 03 7F 01 $code", answered = false),
                "7F 01 $code is the controller saying the request is not implemented",
            )
        }
    }

    @Test
    fun theOutcomeSeparatesSilenceFromARejection() {
        assertEquals(ObdSlowPollOutcome.ANSWERED, ObdSlowPollOutcome.of("01A4", "41 A4 05", answered = true))
        assertEquals(ObdSlowPollOutcome.NO_DATA, ObdSlowPollOutcome.of("01A4", "NO DATA", answered = false))
        assertEquals(ObdSlowPollOutcome.NO_DATA, ObdSlowPollOutcome.of("01A4", null, answered = false))
        assertEquals(ObdSlowPollOutcome.NO_DATA, ObdSlowPollOutcome.of("01A4", "SEARCHING...", answered = false))
        assertEquals(
            ObdSlowPollOutcome.REJECTED,
            ObdSlowPollOutcome.of("01A4", "7E9 03 7F 01 12", answered = false),
        )
        // A positive frame whose payload did not decode is silence for the guard, not an answer.
        assertEquals(
            ObdSlowPollOutcome.NO_DATA,
            ObdSlowPollOutcome.of("01A4", "41 A4", answered = false),
        )
    }
}
