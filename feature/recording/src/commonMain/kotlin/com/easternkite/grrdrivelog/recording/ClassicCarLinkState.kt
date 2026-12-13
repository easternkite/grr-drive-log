package com.easternkite.grrdrivelog.recording

/**
 * The two classic Bluetooth profiles a head unit uses.
 *
 * `HEADSET` is the hands-free link the phone keeps for calls and `A2DP` is the media link. A head unit
 * normally holds both at once, and either one drops on its own in ordinary use: switching the audio
 * source back to the radio takes `A2DP` down while calls stay on the car, and a call handed back to the
 * phone can take `HEADSET` down while media keeps playing.
 */
public enum class ClassicLinkProfile {
    HEADSET,
    A2DP,
}

/**
 * Which classic profiles the selected car is on, and whether the app has been told anything at all.
 *
 * This is the evidence itself, one entry per profile. Keeping a single boolean for both profiles made
 * one `A2DP` drop look like the car leaving — and, in the other direction, a presence callback that
 * names no profile appeared to connect both. Here a profile is connected only because its own
 * broadcast or its own proxy answer said so, and the car counts as gone only when its last profile
 * goes, or when the whole link drops at once ([onLinkDown]: the ACL disconnect, the adapter switching
 * off, an absence the profile query confirmed).
 */
public class ClassicCarLinkState {
    private val connected = mutableSetOf<ClassicLinkProfile>()

    /** True once any observation about the selected car arrived; before that the status is unknown. */
    public var observed: Boolean = false
        private set

    /** The profiles the car is connected on right now. */
    public val connectedProfiles: Set<ClassicLinkProfile>
        get() = connected.toSet()

    /** `true`/`false` once [observed], and `null` while nothing has been observed. */
    public val connectedOrNull: Boolean?
        get() = if (observed) connected.isNotEmpty() else null

    /** One profile (re)connected. The other profile is left exactly as it was. */
    public fun onProfileConnected(profile: ClassicLinkProfile) {
        observed = true
        connected += profile
    }

    /**
     * One profile dropped.
     *
     * The car is still linked while another profile is up. A head unit that hands media back to the
     * radio keeps its hands-free link, and that is not a disconnect; treating it as one started the
     * two-minute stop countdown in the middle of a drive.
     */
    public fun onProfileDisconnected(profile: ClassicLinkProfile) {
        observed = true
        connected -= profile
    }

    /** Every profile dropped at once: an ACL drop, the adapter off, or a confirmed absence. */
    public fun onLinkDown() {
        observed = true
        connected.clear()
    }

    /** Repairs the state from a profile query that found [profiles] connected. */
    public fun onProbeResult(profiles: Set<ClassicLinkProfile>) {
        if (profiles.isEmpty()) return
        observed = true
        connected += profiles
    }

    /**
     * Repairs the state from a query round in which [profiles] answered "not connected".
     *
     * A round that answered for every profile is the one case in which silence-free evidence of
     * absence exists, and the app used to drop it: the answer was turned into a `false` return value
     * and the tracked state kept whatever it had, so a car that never broadcast a disconnect stayed
     * linked in the app's mind. Only the profiles that actually answered are cleared, and [observed]
     * becomes true so the empty set is read as "gone" rather than "nothing heard yet".
     */
    public fun onProbeAbsent(profiles: Set<ClassicLinkProfile>) {
        observed = true
        connected -= profiles
    }

    /** Forgets everything, e.g. when the user picks a different car. */
    public fun reset() {
        observed = false
        connected.clear()
    }
}
