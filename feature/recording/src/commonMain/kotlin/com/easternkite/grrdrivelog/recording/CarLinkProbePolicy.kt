package com.easternkite.grrdrivelog.recording

/** What one round of profile queries said about the selected car. */
public enum class CarLinkProbe {
    /** At least one profile answered that the car is connected. */
    CONNECTED,

    /** Every queried profile answered, and none of them is connected. */
    DISCONNECTED,

    /** No profile answered, so this round proves nothing. */
    UNKNOWN,
}

/**
 * Turns per-profile query answers into one verdict, and says whether asking again is worth it.
 *
 * A `getProfileProxy` round can end without an answer: the profile service can be down, or the
 * Bluetooth stack can be busy enough (a head unit that has just dropped a profile is a good example)
 * that the call does not land inside its timeout. The source used to read that silence as "not
 * connected", so one busy moment during the grace window — once at its end, or on any of the five-
 * second re-reads inside it — was enough to let a live drive end as `bt_grace`. Silence is
 * [CarLinkProbe.UNKNOWN] now, and [needsAnotherRound] spends a couple of cheap retries before the
 * caller treats the link as gone.
 */
public object CarLinkProbePolicy {
    /**
     * Collapses one round of answers.
     *
     * [answers] holds one entry per queried profile: `true` connected, `false` not connected, `null`
     * no answer. One connection is enough to keep the drive alive; a disconnect is claimed only when
     * every profile actually answered.
     */
    public fun verdict(answers: List<Boolean?>): CarLinkProbe =
        when {
            answers.any { it == true } -> CarLinkProbe.CONNECTED
            answers.isNotEmpty() && answers.all { it == false } -> CarLinkProbe.DISCONNECTED
            else -> CarLinkProbe.UNKNOWN
        }

    /** True while an unanswered [verdict] is worth repeating; [round] is zero-based. */
    public fun needsAnotherRound(verdict: CarLinkProbe, round: Int, rounds: Int): Boolean =
        verdict == CarLinkProbe.UNKNOWN && round + 1 < rounds

    /** The answer the `CarLinkSource.confirmConnected` contract expects: `null` when silence says nothing. */
    public fun toAnswer(verdict: CarLinkProbe): Boolean? = when (verdict) {
        CarLinkProbe.CONNECTED -> true
        CarLinkProbe.DISCONNECTED -> false
        CarLinkProbe.UNKNOWN -> null
    }
}
