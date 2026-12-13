package com.easternkite.grrdrivelog.recording

/** What a poll round's silence means for the adapter link. */
public enum class ObdSilenceVerdict {
    /** The round produced a reading: the link is alive. */
    ALIVE,

    /** The round produced nothing, but not for long enough to call the link dead. */
    SILENT,

    /** The link has answered nothing for long enough that it must be torn down and re-opened. */
    LINK_LOST,
}

/**
 * Decides when a BLE adapter that keeps answering nothing is a dead link.
 *
 * A dropped link normally surfaces as an exception from a GATT write or as a closed notification
 * channel, and the controller's link loop reconnects on both. There is a third state that had no
 * handling at all: the socket and the GATT client stay "connected", every request times out, every
 * round returns `null`, and nothing ever throws — so the loop keeps polling a link that will never
 * answer again. The 12/13 drive's readings stopped at 315.687 s this way, with `isConnected` still true
 * and no exception in the trace.
 *
 * Both bounds are required: a handful of consecutive silent rounds *and* a silence long enough to be a
 * real one, so a car that is briefly busy on its buses is not torn down for it. The clock is the
 * caller's, so a test drives it deterministically.
 */
public class ObdSilenceGuard(
    private val linkLostAfterSilentRounds: Int = DEFAULT_SILENT_ROUNDS,
    private val linkLostAfterMillis: Long = DEFAULT_SILENT_MILLIS,
) {
    private var silentRounds: Int = 0
    private var firstSilentAtMillis: Long? = null

    /** Records one round's outcome and returns what the link's state means now. */
    public fun observe(answered: Boolean, atMillis: Long): ObdSilenceVerdict {
        if (answered) {
            reset()
            return ObdSilenceVerdict.ALIVE
        }
        silentRounds += 1
        val first = firstSilentAtMillis ?: atMillis.also { firstSilentAtMillis = it }
        val silentMillis = (atMillis - first).coerceAtLeast(0L)
        return if (silentRounds >= linkLostAfterSilentRounds && silentMillis >= linkLostAfterMillis) {
            ObdSilenceVerdict.LINK_LOST
        } else {
            ObdSilenceVerdict.SILENT
        }
    }

    /** Forgets the current stretch; called after the link is torn down or re-opened. */
    public fun reset() {
        silentRounds = 0
        firstSilentAtMillis = null
    }

    /** Rounds in a row that produced no reading. */
    public val consecutiveSilentRounds: Int
        get() = silentRounds

    /** How long the current silence has lasted, in milliseconds; `0` when a round answered. */
    public fun silentMillis(atMillis: Long): Long =
        firstSilentAtMillis?.let { first -> (atMillis - first).coerceAtLeast(0L) } ?: 0L

    private companion object {
        /** Six rounds is several seconds at the live cadence, and still short after a red light. */
        const val DEFAULT_SILENT_ROUNDS: Int = 6

        /** A car whose buses are asleep can time out a whole round; twenty seconds is not that. */
        const val DEFAULT_SILENT_MILLIS: Long = 20_000L
    }
}
