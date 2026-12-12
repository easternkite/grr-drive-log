package com.easternkite.grrdrivelog.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Replays the fast poll loop the way the car runs it, so the composition is judged by the signals
 * that actually reach the driver over a minute rather than by a single round in isolation.
 *
 * Every round is walked command by command on the clock: one command costs [commandMillis], an
 * answered query costs [answerMillis] more, and an unanswered one costs the serial timeout instead.
 * A single call to [ObdAdaptivePlanner.round] looks healthy even when a signal never makes it into a
 * round — the round it starts with spends the whole budget on the first three queries and the
 * starvation only shows up over the following seconds.
 *
 * The fixed five-signal round of v0.2.18 is replayed on the same clock, so every rate is read against
 * the round the adaptive planner replaced: eleven commands, measured 3.6–6.1 Hz on the car.
 */
class ObdAdaptivePlanReplayTest {
    private class Replay(
        private val planner: ObdAdaptivePlanner?,
        private val commandMillis: Long = 16L,
        private val answerMillis: Long = 8L,
        private val timeoutMillis: Long = 100L,
        private val silent: Set<ObdPollSignal> = emptySet(),
        private val slowTickEveryMillis: Long = Long.MAX_VALUE,
    ) {
        var header: String? = "7DF"
        var responder: String? = null
        val polled = LinkedHashMap<ObdPollSignal, Int>()
        val answered = LinkedHashMap<ObdPollSignal, Int>()
        val roundCosts = ArrayList<Int>()
        /** The fast rounds alone: the budget below is what keeps the HUD round short. */
        val fastRoundCosts = ArrayList<Int>()

        /** The housekeeping rounds alone, which carry one header group more than a fast round. */
        val slowRoundCosts = ArrayList<Int>()
        private var elapsed = 0L

        fun run(seconds: Int): Long {
            var now = 0L
            val end = seconds * 1000L
            var lastSlow = -slowTickEveryMillis
            while (now < end) {
                val slow = slowTickEveryMillis != Long.MAX_VALUE && now - lastSlow >= slowTickEveryMillis
                if (slow) lastSlow = now
                val requests = if (slow) ObdPollPlan.slow else planner?.round(now, header, responder) ?: ObdPollPlan.fast
                val cost = ObdPollPlan.roundCommandCost(requests, header, responder)
                roundCosts += cost
                if (slow) slowRoundCosts += cost else fastRoundCosts += cost
                var time = now
                var cursorHeader = header
                var cursorResponder = responder
                for (request in requests) {
                    if (cursorHeader != request.header) {
                        time += commandMillis
                        cursorHeader = request.header
                    }
                    if (cursorResponder != request.responder) {
                        time += commandMillis
                        cursorResponder = request.responder
                    }
                    time += commandMillis
                    val ok = request.signal !in silent
                    time += if (ok) answerMillis else timeoutMillis
                    if (!slow) planner?.observe(request, ok, time)
                    polled.merge(request.signal, 1, Int::plus)
                    if (ok) answered.merge(request.signal, 1, Int::plus)
                }
                header = cursorHeader
                responder = cursorResponder
                now = time + 20L
                elapsed = now
            }
            return now
        }

        fun ratePerSecond(signal: ObdPollSignal): Double = (answered[signal] ?: 0) / (elapsed / 1000.0)

        fun roundsPerSecond(): Double = roundCosts.size / (elapsed / 1000.0)

        fun report(): String = buildString {
            append("rounds=").append(roundCosts.size)
            append(" roundsPerSecond=").append(String.format("%.1f", roundsPerSecond()))
            append(" meanCost=").append(String.format("%.1f", roundCosts.average()))
            append(" answers=").append(answered.toSortedMap())
            append(" polls=").append(polled.toSortedMap())
        }
    }

    @Test
    fun everyFastSignalReachesTheDriverAtTheRoundRate() {
        val replay = Replay(ObdAdaptivePlanner())
        replay.run(seconds = 60)
        report("steady-state", replay)

        val rates = ObdPollPlan.fast.associate { it.signal to replay.ratePerSecond(it.signal) }
        val starved = rates.filterValues { it < 3.5 }
        assertTrue(starved.isEmpty(), "these channels are not refreshed with the round: $starved — ${replay.report()}")
    }

    @Test
    fun theAdaptiveRoundIsNotSlowerThanTheFixedFiveSignalRoundItReplaced() {
        val fixed = Replay(planner = null)
        fixed.run(seconds = 60)
        val adaptive = Replay(ObdAdaptivePlanner())
        adaptive.run(seconds = 60)
        report("fixed-v0.2.18", fixed)
        report("adaptive", adaptive)

        ObdPollPlan.fast.forEach { request ->
            val before = fixed.ratePerSecond(request.signal)
            val after = adaptive.ratePerSecond(request.signal)
            assertTrue(
                after >= before * 0.95,
                "${request.signal} fell from ${String.format("%.2f", before)}/s to ${String.format("%.2f", after)}/s — ${adaptive.report()}",
            )
        }
    }

    @Test
    fun aRoundStaysInsideTheCommandBudgetAndTheSlowTickStillFits() {
        val replay = Replay(ObdAdaptivePlanner(), slowTickEveryMillis = 3_000L)
        replay.run(seconds = 60)
        report("with-slow-tick", replay)

        assertTrue(
            replay.fastRoundCosts.all { it <= ObdAdaptivePlanner.DEFAULT_COMMAND_BUDGET },
            "a fast round exceeded the budget: ${replay.fastRoundCosts.max()} — ${replay.report()}",
        )
        // The slow tick now closes with the transmission block (`7E1` `2201A0`), which is a second
        // header group: one `ATSH`+`ATCRA` pair behind the four broadcast queries. That is the only
        // round allowed past the fast budget, and it runs once every three seconds.
        assertTrue(
            replay.slowRoundCosts.all { it <= SLOW_TICK_MAX_COMMANDS },
            "a slow round exceeded $SLOW_TICK_MAX_COMMANDS commands: ${replay.slowRoundCosts.max()} — ${replay.report()}",
        )
    }

    private companion object {
        /** Five housekeeping queries plus one `ATSH`/`ATCRA` pair for the transmission group. */
        const val SLOW_TICK_MAX_COMMANDS: Int = 10
    }

    @Test
    fun anUnsupportedPidStopsBeingPaidForEveryRound() {
        val replay = Replay(ObdAdaptivePlanner(), silent = setOf(ObdPollSignal.ACCEL_PEDAL))
        replay.run(seconds = 60)
        report("silent-pedal", replay)

        val pedalPolls = replay.polled[ObdPollSignal.ACCEL_PEDAL] ?: 0
        val brakePolls = replay.polled[ObdPollSignal.BRAKE] ?: 0
        // Backed off, not dropped: it is still tried occasionally, and it no longer crowds the round.
        assertTrue(pedalPolls < brakePolls / 2, "pedal still polled $pedalPolls vs brake $brakePolls — ${replay.report()}")
        assertEquals(0, replay.answered[ObdPollSignal.ACCEL_PEDAL] ?: 0, replay.report())
    }

    private fun report(name: String, replay: Replay) {
        val line = "$name ${replay.report()}"
        println(line)
        runCatching { File("build/obd-replay-$name.txt").apply { parentFile?.mkdirs() }.writeText(line) }
    }
}
