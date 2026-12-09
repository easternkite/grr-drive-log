package com.easternkite.grrdrivelog.core

/**
 * How one slow-tick query ended, which decides how soon the same query is asked again.
 *
 * The three cases are kept apart on purpose: an answer is a value, a `NO DATA` is silence (an asleep
 * controller, a busy bus, a PID this car does not carry), and a `7F 11`/`7F 12` is the controller itself
 * saying the request is not implemented. Silence and a temporary rejection are worth retrying later; a
 * not-implemented rejection is not.
 */
public enum class ObdSlowPollOutcome {
    /** The answer decoded into a value. */
    ANSWERED,

    /** The adapter printed `NO DATA`, nothing, or `SEARCHING...` before the timeout. */
    NO_DATA,

    /**
     * A controller answered `7F <service> <nrc>` and will keep answering the same way for this
     * connection; `0x11` is serviceNotSupported and `0x12` subFunctionNotSupported.
     */
    REJECTED,
    ;

    public companion object {
        /**
         * Classifies one adapter answer to [command]. [answered] is what the decoder made of it, so a
         * positive frame whose payload did not decode counts as [NO_DATA] rather than as an answer.
         *
         * Only a "this service does not exist" rejection is permanent. Every other negative code can be
         * temporary — `0x78` responsePending (the controller asks for another read), `0x21` busyRepeat
         * Request, `0x22` conditionsNotCorrect, `0x33` securityAccessDenied — and freezing one of those
         * into [REJECTED] would drop a signal the car does answer for the rest of the drive.
         */
        public fun of(command: String, response: String?, answered: Boolean): ObdSlowPollOutcome {
            if (answered) return ANSWERED
            val negativeCode = response?.let { raw -> UdsProbeProtocol.answer(raw, command).negativeResponseCode }
            return if (negativeCode != null && negativeCode in PERMANENT_REJECTION_CODES) REJECTED else NO_DATA
        }

        /** Negative response codes that mean the request itself is not implemented on this controller. */
        private val PERMANENT_REJECTION_CODES: Set<Int> = setOf(0x11, 0x12)
    }
}

/**
 * Keeps the slow tick from re-asking a query that keeps going unanswered.
 *
 * The slow tick (every 3 s) used to send its five housekeeping PIDs unconditionally, and an ELM327
 * adapter that has no answer for one of them spends the full serial timeout before saying `NO DATA`.
 * On this car `01A4` is exactly that case — `7DF NO DATA`, `7E1 7F 01 12` — so one unsupported PID
 * cost a timeout every three seconds for the whole drive.
 *
 * The guard holds one query back at a time instead: after a miss it waits [retryDelayMillis], after
 * the next miss twice that, and from [unansweredLimit] consecutive misses on it asks at most once per
 * [backoffLimitMillis]. An answer puts the query straight back on the three-second cadence, so a
 * single missed round never costs a value for long. A controller that *rejects* the query because the
 * service does not exist (`7F 11`, `7F 12`) is not asked again until [reset] (a new connection) —
 * retrying a service the controller does not implement only wastes the round — while a negative answer
 * that can be temporary (`0x78` responsePending, `0x21` busy, `0x22` wrong conditions) stays on the
 * normal backoff so a signal the car does answer is not lost for the drive.
 *
 * The class is pure Kotlin and takes the time as an argument, so backoff is host-tested.
 */
public class ObdSlowPollGuard(
    private val retryDelayMillis: Long = DEFAULT_RETRY_DELAY_MILLIS,
    private val backoffLimitMillis: Long = DEFAULT_BACKOFF_LIMIT_MILLIS,
    private val unansweredLimit: Int = DEFAULT_UNANSWERED_LIMIT,
) {
    private val misses = mutableMapOf<ObdPollSignal, Int>()
    private val retryAtMillis = mutableMapOf<ObdPollSignal, Long>()
    private val rejected = mutableSetOf<ObdPollSignal>()

    /** Forgets every miss, wait and rejection, for example on a new connection or another car. */
    public fun reset() {
        misses.clear()
        retryAtMillis.clear()
        rejected.clear()
    }

    /**
     * The queries of [plan] that are due at [nowMillis], in plan order. A rejected query and one that
     * is still waiting out its backoff are left out; the rest are unchanged, so a slow round keeps its
     * fixed order and its `ATSH`/`ATCRA` grouping.
     */
    public fun requests(
        nowMillis: Long,
        plan: List<ObdPollRequest> = ObdPollPlan.slow,
    ): List<ObdPollRequest> = plan.filter { request -> isDue(request.signal, nowMillis) }

    /** Records what the round did with [request] and schedules the next attempt. */
    public fun observe(request: ObdPollRequest, outcome: ObdSlowPollOutcome, atMillis: Long) {
        val signal = request.signal
        when (outcome) {
            ObdSlowPollOutcome.ANSWERED -> {
                misses.remove(signal)
                retryAtMillis.remove(signal)
            }

            ObdSlowPollOutcome.REJECTED -> {
                misses.remove(signal)
                retryAtMillis.remove(signal)
                rejected += signal
            }

            ObdSlowPollOutcome.NO_DATA -> {
                val missed = (misses[signal] ?: 0) + 1
                misses[signal] = missed
                val delay = if (missed >= unansweredLimit) {
                    backoffLimitMillis
                } else {
                    (retryDelayMillis * missed).coerceAtMost(backoffLimitMillis)
                }
                retryAtMillis[signal] = atMillis + delay
            }
        }
    }

    /** Consecutive misses of [signal] since its last answer, for tests and diagnostics. */
    public fun misses(signal: ObdPollSignal): Int = misses[signal] ?: 0

    /** True when a controller rejected [signal], so it stays out of the plan until [reset]. */
    public fun isRejected(signal: ObdPollSignal): Boolean = signal in rejected

    /** True when [signal] is asked again at [nowMillis]. */
    public fun isDue(signal: ObdPollSignal, nowMillis: Long): Boolean {
        if (signal in rejected) return false
        val retryAt = retryAtMillis[signal] ?: return true
        return nowMillis >= retryAt
    }

    public companion object {
        /** First backoff of an unanswered query: two slow ticks (3 s cadence). */
        public const val DEFAULT_RETRY_DELAY_MILLIS: Long = 6_000L

        /** Longest backoff: a PID this car does not carry costs one timeout a minute, not one per tick. */
        public const val DEFAULT_BACKOFF_LIMIT_MILLIS: Long = 60_000L

        /** Consecutive misses before the backoff reaches its limit. */
        public const val DEFAULT_UNANSWERED_LIMIT: Int = 3
    }
}
