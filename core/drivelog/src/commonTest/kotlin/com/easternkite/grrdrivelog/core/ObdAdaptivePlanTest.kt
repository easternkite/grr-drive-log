package com.easternkite.grrdrivelog.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ObdAdaptivePlanTest {
    private val header0 = "7DF"

    @Test
    fun theFirstRoundCarriesTheDriverSignalsBeforeTheSmoothOnes() {
        val planner = ObdAdaptivePlanner()

        val round = planner.round(nowMillis = 0L, header = header0, responder = null)

        val signals = round.map { it.signal }
        assertTrue(ObdPollSignal.BRAKE in signals, "brake ${signals}")
        assertTrue(ObdPollSignal.STEERING in signals, "steering ${signals}")
        assertEquals(ObdPollSignal.BRAKE, signals.first(), "brake leads the first round: ${signals}")
    }

    @Test
    fun aRoundNeverExceedsTheCommandBudget() {
        val planner = ObdAdaptivePlanner()

        val round = planner.round(nowMillis = 0L, header = header0, responder = null)

        val cost = ObdPollPlan.roundCommandCost(round, header0, null)
        assertTrue(cost <= ObdAdaptivePlanner.DEFAULT_COMMAND_BUDGET, "cost $cost for ${round.map { it.signal }}")
    }

    @Test
    fun aSilentSignalIsBackedOffAndAnAnswerRestoresIt() {
        val planner = ObdAdaptivePlanner()
        val pedal = assertNotNullSignal(ObdPollSignal.ACCEL_PEDAL)

        planner.observe(pedal, answered = false, atMillis = 0L)
        assertEquals(900L * 2, planner.effectiveTargetMillis(ObdPollSignal.ACCEL_PEDAL))

        repeat(ObdAdaptivePlanner.DEFAULT_BACKOFF_LIMIT + 3) { index ->
            planner.observe(pedal, answered = false, atMillis = index.toLong())
        }
        // The backoff is capped, so an unsupported PID cannot disappear from the plan for good.
        assertEquals(900L * (1 + ObdAdaptivePlanner.DEFAULT_BACKOFF_LIMIT), planner.effectiveTargetMillis(ObdPollSignal.ACCEL_PEDAL))

        planner.observe(pedal, answered = true, atMillis = 99L)
        assertEquals(900L, planner.effectiveTargetMillis(ObdPollSignal.ACCEL_PEDAL))
    }

    @Test
    fun anUnsupportedSignalStopsCrowdingOutTheBrake() {
        val planner = ObdAdaptivePlanner()
        val pedal = assertNotNullSignal(ObdPollSignal.ACCEL_PEDAL)
        val brake = assertNotNullSignal(ObdPollSignal.BRAKE)
        // The car never answers the pedal: back it off as three silent rounds would.
        repeat(4) { planner.observe(pedal, answered = false, atMillis = 0L) }

        val round = planner.round(nowMillis = 3_000L, header = header0, responder = null)

        assertTrue(brake in round, "brake should be read once the pedal backs off: ${round.map { it.signal }}")
    }

    @Test
    fun aFreshSignalIsSkippedWhenTheBudgetIsSpentOnOverdueOnes() {
        val planner = ObdAdaptivePlanner()
        // Everything was read just now except the brake, so the brake owns the round.
        ObdPollPlan.fast.forEach { request ->
            if (request.signal != ObdPollSignal.BRAKE) {
                planner.observe(request, answered = true, atMillis = 1_000L)
            }
        }

        val round = planner.round(nowMillis = 1_010L, header = header0, responder = null)

        assertEquals(listOf(ObdPollSignal.BRAKE), round.map { it.signal })
    }

    @Test
    fun aRoundAlwaysCarriesAQuery() {
        val planner = ObdAdaptivePlanner(budgetCommands = 1)

        val round = planner.round(nowMillis = 0L, header = "7E0", responder = "7E8")

        assertEquals(1, round.size)
    }

    @Test
    fun theCostModelCountsTheAddressCommandsTheAdapterReallySees() {
        val brake = assertNotNullSignal(ObdPollSignal.BRAKE)
        val speed = assertNotNullSignal(ObdPollSignal.SPEED)

        // Same header and responder: the query alone.
        assertEquals(1, ObdPollPlan.commandCost(brake, brake.header, brake.responder))
        // New header: `ATSH` and the filter.
        assertEquals(3, ObdPollPlan.commandCost(brake, "7E0", "7E8"))
        // Same header, other responder: only the filter.
        assertEquals(2, ObdPollPlan.commandCost(brake, brake.header, "000"))

        val round = listOf(brake, speed)
        assertEquals(6, ObdPollPlan.roundCommandCost(round))
    }

    private fun assertNotNullSignal(signal: ObdPollSignal): ObdPollRequest =
        ObdPollPlan.fastSignal(signal) ?: error("no request for $signal")
}
