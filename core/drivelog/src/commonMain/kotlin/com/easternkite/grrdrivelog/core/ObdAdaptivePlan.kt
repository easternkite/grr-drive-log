package com.easternkite.grrdrivelog.core

/**
 * How often one driver signal should be refreshed, and how strongly its staleness weighs when the
 * round cannot hold everything.
 *
 * [targetIntervalMillis] is a request, not a promise: an ELM327 adapter answers one command at a
 * time, so the achievable rate is the command budget divided by the bus round trip, never the target.
 * [weight] breaks ties: brake and steering drive the HUD's most noticeable lag (a hard stop, a corner)
 * and are read before the smooth signals when two are equally overdue.
 */
public data class ObdSignalCadence(
    public val signal: ObdPollSignal,
    public val targetIntervalMillis: Long,
    public val weight: Int = 1,
)

/**
 * Builds each fast poll round from what is overdue instead of from a fixed five-query list.
 *
 * The adapter is a half-duplex serial terminal: one round of the v0.2.18 five-signal plan is eleven
 * commands (five queries plus three `ATSH`/`ATCRA` pairs), and eleven commands measure 3.6–6.1 Hz on
 * the car. That ceiling is a property of the link, so the only way to make the HUD fresher is to
 * spend the round where it is felt: the round is composed here, within a command budget, and every
 * signal's cadence is a target the plan approaches as closely as the budget allows.
 *
 * A signal that keeps going unanswered is backed off rather than paid for every round — an adapter
 * that does not expose `012F`, or a controller that is asleep, no longer costs the full serial timeout
 * in every round — and recovers its cadence as soon as one answer decodes.
 *
 * The planner is pure Kotlin and takes the time as an argument, so the composition and the backoff are
 * host-tested rather than tuned in a car.
 */
public class ObdAdaptivePlanner(
    cadences: List<ObdSignalCadence> = DEFAULT_CADENCES,
    private val budgetCommands: Int = DEFAULT_COMMAND_BUDGET,
    private val backoffLimit: Int = DEFAULT_BACKOFF_LIMIT,
) {
    private val cadences: List<ObdSignalCadence> = cadences
    private val lastReadAtMillis = mutableMapOf<ObdPollSignal, Long>()
    private val misses = mutableMapOf<ObdPollSignal, Int>()

    /** Restarts the history, for example on a new connection. */
    public fun reset() {
        lastReadAtMillis.clear()
        misses.clear()
    }

    /** The round that starts at [nowMillis], addressed from the adapter's current [header]/[responder]. */
    public fun round(nowMillis: Long, header: String?, responder: String?): List<ObdPollRequest> {
        val candidates = cadences
            .mapNotNull { cadence ->
                val request = ObdPollPlan.fastSignal(cadence.signal) ?: return@mapNotNull null
                val last = lastReadAtMillis[cadence.signal]
                // A signal never read in this session is maximally overdue, so a connection fills in
                // the whole plan on its first rounds instead of waiting a target interval per signal.
                val age = if (last == null) cadence.targetIntervalMillis * NEVER_READ_AGE_FACTOR else nowMillis - last
                val target = effectiveTargetMillis(cadence)
                val score = (age.toDouble() / target.toDouble()) * cadence.weight
                Candidate(cadence, request, score)
            }
            .sortedWith(
                compareByDescending<Candidate> { it.score }
                    .thenBy { it.request.signal.priority },
            )

        var cursorHeader = header
        var cursorResponder = responder
        var remaining = budgetCommands
        val chosen = ArrayList<ObdPollRequest>(candidates.size)
        candidates.forEach { candidate ->
            // A signal that is already fresh only rides along on a budget that would otherwise be
            // wasted; the whole point of the budget is to spend the round on what the driver waits for.
            if (candidate.score < 1.0 && chosen.isNotEmpty()) return@forEach
            val cost = ObdPollPlan.commandCost(candidate.request, cursorHeader, cursorResponder)
            if (cost > remaining) return@forEach
            chosen += candidate.request
            remaining -= cost
            cursorHeader = candidate.request.header
            cursorResponder = candidate.request.responder
        }
        if (chosen.isEmpty()) {
            // Nothing was due and the budget could not hold anything: read the most overdue signal so
            // a poll round always carries a query instead of spinning on an idle adapter.
            candidates.firstOrNull()?.let { chosen += it.request }
        }
        return chosen
    }

    /**
     * Records what a round did with one request: an answer restores the signal's cadence, a silent
     * one backs it off so an unsupported PID stops costing the round a serial timeout every time.
     */
    public fun observe(request: ObdPollRequest, answered: Boolean, atMillis: Long) {
        lastReadAtMillis[request.signal] = atMillis
        if (answered) {
            misses.remove(request.signal)
        } else {
            misses[request.signal] = (misses[request.signal] ?: 0) + 1
        }
    }

    /** The target interval of [signal] after its misses, for tests and for the budget report. */
    public fun effectiveTargetMillis(signal: ObdPollSignal): Long {
        val cadence = cadences.firstOrNull { it.signal == signal } ?: return 0L
        return effectiveTargetMillis(cadence)
    }

    private fun effectiveTargetMillis(cadence: ObdSignalCadence): Long {
        val miss = (misses[cadence.signal] ?: 0).coerceAtMost(backoffLimit)
        return cadence.targetIntervalMillis * (1 + miss)
    }

    private data class Candidate(
        val cadence: ObdSignalCadence,
        val request: ObdPollRequest,
        val score: Double,
    )

    public companion object {
        /**
         * Nine commands is the brake + steering + speed round: three queries, each on its own
         * controller, with the two address commands each one needs. Eleven was the five-signal round
         * of v0.2.18 and measured 3.6–6.1 Hz; the shorter round is what buys the extra refresh.
         */
        public const val DEFAULT_COMMAND_BUDGET: Int = 9

        /** A never-answered signal is read at most every tenth target after ten misses. */
        public const val DEFAULT_BACKOFF_LIMIT: Int = 8

        private const val NEVER_READ_AGE_FACTOR: Long = 2L

        /**
         * Brake and steering first, then speed: the three signals whose late arrival is visible in the
         * HUD, and the ones a hard stop or a corner is judged by. RPM and the pedal are smoother and
         * ride along when the round has room.
         */
        public val DEFAULT_CADENCES: List<ObdSignalCadence> = listOf(
            ObdSignalCadence(ObdPollSignal.BRAKE, targetIntervalMillis = 150L, weight = 3),
            ObdSignalCadence(ObdPollSignal.STEERING, targetIntervalMillis = 150L, weight = 3),
            ObdSignalCadence(ObdPollSignal.SPEED, targetIntervalMillis = 150L, weight = 2),
            ObdSignalCadence(ObdPollSignal.RPM, targetIntervalMillis = 300L, weight = 1),
            ObdSignalCadence(ObdPollSignal.ACCEL_PEDAL, targetIntervalMillis = 900L, weight = 1),
        )
    }
}

/** Tie-break order of the fast signals when two are equally overdue. */
internal val ObdPollSignal.priority: Int
    get() = when (this) {
        ObdPollSignal.BRAKE -> 0
        ObdPollSignal.STEERING -> 1
        ObdPollSignal.SPEED -> 2
        ObdPollSignal.RPM -> 3
        ObdPollSignal.ACCEL_PEDAL -> 4
        ObdPollSignal.COOLANT_TEMP,
        ObdPollSignal.FUEL_LEVEL,
        ObdPollSignal.GEAR,
        ObdPollSignal.ENGINE_LOAD,
        ObdPollSignal.THROTTLE,
        -> 5
    }

/**
 * Commands one request costs from the adapter's current address: the query itself, plus the `ATSH`
 * and `ATCRA` a controller change needs, or only the filter when just the responder moves.
 */
public fun ObdPollPlan.commandCost(
    request: ObdPollRequest,
    currentHeader: String?,
    currentResponder: String?,
): Int = when {
    currentHeader != request.header -> 3
    currentResponder != request.responder -> 2
    else -> 1
}

/** The cost of a whole round, used by the tests and by the source's telemetry reports. */
public fun ObdPollPlan.roundCommandCost(
    requests: List<ObdPollRequest>,
    currentHeader: String? = null,
    currentResponder: String? = null,
): Int {
    var header = currentHeader
    var responder = currentResponder
    var total = 0
    requests.forEach { request ->
        total += commandCost(request, header, responder)
        header = request.header
        responder = request.responder
    }
    return total
}
