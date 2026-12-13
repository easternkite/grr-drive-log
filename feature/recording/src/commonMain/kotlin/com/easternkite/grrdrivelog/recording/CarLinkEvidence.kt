package com.easternkite.grrdrivelog.recording

/**
 * One independent channel that can say something about whether the selected car is attached.
 *
 * The app used to have one channel per idea and no place to compare them: the classic profiles fed
 * [CarLinkStatus], the companion callback fed a different branch, the adapter fed a third, and each
 * spoke only when its own event arrived. On a phone where the profile query never answers — the
 * GRANDEUR with Android Auto on One UI — every channel stayed silent and the app sat on
 * `연결 확인 중` with the engine running, which is the deadlock this type exists to end.
 *
 * The witnesses are deliberately of different quality:
 * - [HEADSET], [A2DP] — a classic profile connection broadcast or a profile query that named the car.
 * - [ACL] — the Bluetooth transport under both profiles came up. It does not say which profile, but
 *   it does say the phone and the head unit are talking.
 * - [AUDIO_ROUTE] — the phone's audio output is currently a Bluetooth or Android Auto device of the
 *   selected car. This one is read from `AudioManager`, not from the profile proxies, so it keeps
 *   answering on a platform whose `getConnectedDevices()` does not.
 * - [OBD] — the ELM327 answered with live data. An adapter answering from the car is in the car.
 * - [OBD_LINK] — the adapter's Bluetooth link is up. The adapter is plugged into this car's OBD port, so
 *   a link that stands says the phone is at the car even before anything is asked of the ECU; it does not
 *   say the ignition is on, which is why it is the one strong witness that may not start a drive.
 * - [PRESENCE] — the OS said the associated device appeared. It is a hint, not a link: the callback
 *   also fires for a car that is merely nearby, so it can raise `차량 신호 감지` but never on its own
 *   open a drive.
 */
public enum class CarWitness {
    HEADSET,
    A2DP,
    ACL,
    AUDIO_ROUTE,
    OBD,
    OBD_LINK,
    PRESENCE,
    ;

    /** The short name the event stream and the black box carry for this witness. */
    public val tag: String
        get() = when (this) {
            HEADSET -> "headset"
            A2DP -> "a2dp"
            ACL -> "acl"
            AUDIO_ROUTE -> "audio"
            OBD -> "obd"
            OBD_LINK -> "obd_link"
            PRESENCE -> "presence"
        }
}

/**
 * How much the app trusts the link it is reporting.
 *
 * [CONFIRMED] means a witness that cannot be a car merely standing next door said the car is attached
 * (a profile, the ACL, the audio route, or live adapter data). [PRESUMED] means only a weak signal is
 * alive — a BLE sighting or a presence callback — which is enough to show what the app is waiting on
 * and to keep a running session's state honest, but not enough to open a drive by itself.
 */
public enum class CarLinkConfidence {
    CONFIRMED,
    PRESUMED,
    NONE,
}

/**
 * The one answer the rest of the app reads: is the selected car attached, and how sure is the app.
 *
 * [LINKED] and [ABSENT] are claims; [PRESENT_UNCONFIRMED] and [AWAITING] are honest unknowns with
 * different amounts behind them. [AWAITING] is what the UI says `연결 확인 중` for, and [deciding]
 * names the witness that produced the answer, so a bug report can say *why*.
 */
public enum class CarLinkVerdict {
    /** A strong witness is alive: the car is attached. */
    LINKED,

    /** Only a weak witness is alive: something of the car is near, nothing proves a link. */
    PRESENT_UNCONFIRMED,

    /** A channel that had been reporting the car has said, recently, that it is gone. */
    ABSENT,

    /** No channel has said anything usable yet. */
    AWAITING,
}

/** The verdict plus the evidence behind it, so the UI and the black box can show the same reason. */
public data class CarLinkEvidence(
    public val verdict: CarLinkVerdict,
    public val deciding: CarWitness? = null,
    /** Witnesses whose observation is still inside its validity window. */
    public val fresh: List<CarWitness> = emptyList(),
) {
    /** The status the rest of the app speaks in, kept for compatibility with [CarLinkStatus]. */
    public val status: CarLinkStatus
        get() = when (verdict) {
            CarLinkVerdict.LINKED -> CarLinkStatus.CONNECTED
            CarLinkVerdict.ABSENT -> CarLinkStatus.DISCONNECTED
            CarLinkVerdict.PRESENT_UNCONFIRMED, CarLinkVerdict.AWAITING -> CarLinkStatus.UNKNOWN
        }

    public val confidence: CarLinkConfidence
        get() = when (verdict) {
            CarLinkVerdict.LINKED -> CarLinkConfidence.CONFIRMED
            CarLinkVerdict.PRESENT_UNCONFIRMED -> CarLinkConfidence.PRESUMED
            CarLinkVerdict.ABSENT, CarLinkVerdict.AWAITING -> CarLinkConfidence.NONE
        }
}

/**
 * Collapses every channel's latest observation into one [CarLinkVerdict].
 *
 * The rules are ordered so that a positive witness always beats silence, and silence always beats an
 * absence:
 *
 * 1. Any fresh strong positive ([CarWitness.HEADSET], [CarWitness.A2DP], [CarWitness.ACL],
 *    [CarWitness.AUDIO_ROUTE], [CarWitness.OBD]) → [CarLinkVerdict.LINKED]. This is what makes one
 *    channel that lies harmless: a profile query that answers "not connected" for a car Android Auto
 *    has plainly attached cannot outvote the ACL or the audio route that says otherwise.
 * 2. Otherwise a fresh presence callback → [CarLinkVerdict.PRESENT_UNCONFIRMED].
 * 3. Otherwise an explicit, recent absence (a profile state, an ACL drop) → [CarLinkVerdict.ABSENT].
 *    Silence is never an absence: a query that timed out is evidence of nothing, and reading it as a
 *    disconnect is what ended live drives at the grace mark. The audio route is deliberately not an
 *    absence witness: a driver whose media plays from the radio has the car attached with the phone's
 *    audio on its own speaker, and that must not end a drive.
 * 4. Otherwise [CarLinkVerdict.AWAITING].
 *
 * Positives of the event-driven witnesses (profiles, ACL) stay valid until their own channel says
 * otherwise, because Bluetooth broadcasts the loss. The polling witnesses (audio route, adapter, and
 * the presence callback) get a short validity window, since nothing will ever tell the app they are
 * stale.
 */
public class CarLinkArbiter(
    private val presenceTtlMillis: Long = PRESENCE_TTL_MILLIS,
    private val audioRouteTtlMillis: Long = AUDIO_ROUTE_TTL_MILLIS,
    private val obdTtlMillis: Long = OBD_TTL_MILLIS,
    private val obdLinkTtlMillis: Long = OBD_LINK_TTL_MILLIS,
    private val absenceTtlMillis: Long = ABSENCE_TTL_MILLIS,
    /** Per-profile state of the two classic links; see [ClassicCarLinkState]. */
    public val classic: ClassicCarLinkState = ClassicCarLinkState(),
) {
    private data class Signal(val connected: Boolean, val atMillis: Long)

    private val signals = mutableMapOf<CarWitness, Signal>()

    /** Replaces the observation of [witness]; the newest one wins. */
    public fun observe(witness: CarWitness, connected: Boolean, atMillis: Long) {
        val previous = signals[witness]
        if (previous != null && previous.atMillis > atMillis) return
        signals[witness] = Signal(connected, atMillis)
    }

    /** One classic profile connected or disconnected. */
    public fun onProfile(profile: ClassicLinkProfile, connected: Boolean, atMillis: Long) {
        if (connected) classic.onProfileConnected(profile) else classic.onProfileDisconnected(profile)
        observe(
            witness = if (profile == ClassicLinkProfile.HEADSET) CarWitness.HEADSET else CarWitness.A2DP,
            connected = connected,
            atMillis = atMillis,
        )
    }

    /** The ACL transport dropped: every profile went with it. */
    public fun onLinkDown(atMillis: Long) {
        classic.onLinkDown()
        observe(CarWitness.ACL, connected = false, atMillis = atMillis)
        observe(CarWitness.HEADSET, connected = false, atMillis = atMillis)
        observe(CarWitness.A2DP, connected = false, atMillis = atMillis)
    }

    /** The ACL transport came up for the selected car. */
    public fun onLinkUp(atMillis: Long) {
        observe(CarWitness.ACL, connected = true, atMillis = atMillis)
    }

    /**
     * One round of profile queries.
     *
     * A [CarLinkProbe.CONNECTED] round repairs the tracked profiles; a [CarLinkProbe.DISCONNECTED]
     * round is the only case in which the profiles may claim an absence, and it claims it for exactly
     * the profiles that answered. An [CarLinkProbe.UNKNOWN] round is evidence of nothing.
     */
    public fun onProbe(verdict: CarLinkProbe, connectedProfiles: Set<ClassicLinkProfile>, atMillis: Long) {
        when (verdict) {
            CarLinkProbe.CONNECTED -> {
                classic.onProbeResult(connectedProfiles)
                connectedProfiles.forEach { profile ->
                    observe(
                        witness = if (profile == ClassicLinkProfile.HEADSET) CarWitness.HEADSET else CarWitness.A2DP,
                        connected = true,
                        atMillis = atMillis,
                    )
                }
            }

            CarLinkProbe.DISCONNECTED -> {
                classic.onProbeAbsent(PROBED_PROFILES)
                PROBED_PROFILES.forEach { profile ->
                    observe(
                        witness = if (profile == ClassicLinkProfile.HEADSET) CarWitness.HEADSET else CarWitness.A2DP,
                        connected = false,
                        atMillis = atMillis,
                    )
                }
            }

            CarLinkProbe.UNKNOWN -> Unit
        }
    }

    /** A presence callback: the OS saw the associated device appear or disappear. */
    public fun onPresence(appeared: Boolean, atMillis: Long) {
        observe(CarWitness.PRESENCE, connected = appeared, atMillis = atMillis)
    }

    /** Whether the phone's audio is currently routed to the selected car; `null` when it cannot be read. */
    public fun onAudioRoute(routed: Boolean?, atMillis: Long) {
        if (routed == null) return
        observe(CarWitness.AUDIO_ROUTE, connected = routed, atMillis = atMillis)
    }

    /** Whether the OBD-II adapter answered with live data just now. */
    public fun onObd(answered: Boolean, atMillis: Long) {
        observe(CarWitness.OBD, connected = answered, atMillis = atMillis)
    }

    /** Whether the saved adapter's Bluetooth link to the car is up right now. */
    public fun onObdLink(connected: Boolean, atMillis: Long) {
        observe(CarWitness.OBD_LINK, connected = connected, atMillis = atMillis)
    }

    /** Forgets everything, e.g. when the driver picks a different car. */
    public fun reset() {
        signals.clear()
        classic.reset()
    }

    /** The verdict at [nowMillis], with the evidence behind it. */
    public fun evaluate(nowMillis: Long): CarLinkEvidence {
        val fresh = freshSignals(nowMillis)
        val strong = STRONG_ORDER.firstOrNull { witness -> fresh[witness]?.connected == true }
        if (strong != null) {
            return CarLinkEvidence(
                verdict = CarLinkVerdict.LINKED,
                deciding = strong,
                fresh = fresh.keys.toList(),
            )
        }
        if (fresh[CarWitness.PRESENCE]?.connected == true) {
            return CarLinkEvidence(
                verdict = CarLinkVerdict.PRESENT_UNCONFIRMED,
                deciding = CarWitness.PRESENCE,
                fresh = fresh.keys.toList(),
            )
        }
        val absent = ABSENCE_ORDER.firstOrNull { witness -> fresh[witness]?.connected == false }
        if (absent != null) {
            return CarLinkEvidence(
                verdict = CarLinkVerdict.ABSENT,
                deciding = absent,
                fresh = fresh.keys.toList(),
            )
        }
        return CarLinkEvidence(verdict = CarLinkVerdict.AWAITING, fresh = fresh.keys.toList())
    }

    /**
     * `true` while a strong witness is alive.
     *
     * The classic profiles are read from [classic] rather than from [signals]: a profile connect is
     * valid until its own disconnect, and a probe round that did not answer must not expire it.
     */
    public fun isLinked(nowMillis: Long): Boolean = evaluate(nowMillis).verdict == CarLinkVerdict.LINKED

    private fun freshSignals(nowMillis: Long): Map<CarWitness, Signal> {
        val fresh = mutableMapOf<CarWitness, Signal>()
        signals.forEach { (witness, signal) ->
            val age = nowMillis - signal.atMillis
            val valid = when (witness) {
                // Event-driven channels keep their last word until they say otherwise; only an old
                // absence stops counting, so one disconnect from a car sold months ago cannot keep
                // today's drive from starting.
                CarWitness.HEADSET, CarWitness.A2DP, CarWitness.ACL ->
                    signal.connected || age <= absenceTtlMillis
                CarWitness.PRESENCE -> age <= presenceTtlMillis
                CarWitness.AUDIO_ROUTE -> age <= audioRouteTtlMillis
                CarWitness.OBD -> age <= obdTtlMillis
                CarWitness.OBD_LINK -> age <= obdLinkTtlMillis
            }
            if (valid) fresh[witness] = signal
        }
        // The profile state is the durable record: a connect is valid until its own disconnect, and a
        // query round that never answered must not expire it.
        classic.connectedProfiles.forEach { profile ->
            val witness = if (profile == ClassicLinkProfile.HEADSET) CarWitness.HEADSET else CarWitness.A2DP
            fresh[witness] = Signal(connected = true, atMillis = nowMillis)
        }
        return fresh
    }

    private companion object {
        /** A presence callback is a hint about now, not about the next minute. */
        const val PRESENCE_TTL_MILLIS: Long = 45_000L

        /** The audio route is re-read every ten seconds; two rounds of slack. */
        const val AUDIO_ROUTE_TTL_MILLIS: Long = 20_000L

        /** One adapter round is 100–400 ms; fifteen seconds is a link that has stopped answering. */
        const val OBD_TTL_MILLIS: Long = 15_000L

        /** The adapter link is re-read on every loop tick (a second or two); twenty seconds is a drop. */
        const val OBD_LINK_TTL_MILLIS: Long = 20_000L

        /** How long an explicit absence stays an absence. */
        const val ABSENCE_TTL_MILLIS: Long = 600_000L

        /** Strong witnesses, strongest first; the first fresh one decides and names itself. */
        val STRONG_ORDER: List<CarWitness> = listOf(
            CarWitness.HEADSET,
            CarWitness.A2DP,
            CarWitness.ACL,
            CarWitness.AUDIO_ROUTE,
            CarWitness.OBD,
            CarWitness.OBD_LINK,
        )

        /** Channels whose "not connected" is an absence; silence from any of them is not. */
        val ABSENCE_ORDER: List<CarWitness> = listOf(
            CarWitness.HEADSET,
            CarWitness.A2DP,
            CarWitness.ACL,
        )

        val PROBED_PROFILES: Set<ClassicLinkProfile> =
            setOf(ClassicLinkProfile.HEADSET, ClassicLinkProfile.A2DP)
    }
}
