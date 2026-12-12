package com.easternkite.grrdrivelog.recording

/**
 * Bluetooth names a wireless Android Auto proxy gives its own adapter.
 *
 * A proxy dongle (`aa-proxy-rs` on a Radxa Zero 3W, or an equivalent board) sits between the phone
 * and a wired head unit. It registers two Classic profiles — one for Android Auto and one fake
 * headset — so the phone treats the dongle as a hands-free device and reports `HEADSET`/`A2DP`
 * connection changes for it. None of those changes is the car: the head unit is a different device,
 * and a session opened from the dongle is a session opened for a car that is not there.
 *
 * The trigger's match is an exact MAC or name against the selected car, so the dongle only reaches
 * it when the driver picked the dongle in the bonded-device list — which is easy to do, because the
 * list shows it right next to the head unit, and the "기기 연결 허용" chooser can hand back whatever
 * was picked there and make it the selection.
 *
 * The names come from aa-proxy-rs v1.3.0: `src/bluetooth.rs` sets the adapter alias to
 * `aa-proxy-<cpu serial suffix>` (or plain `aa-proxy`), and the README's first-time steps tell the
 * driver to pair a device named `aa-proxy-*`. `AndroidAuto-*` is the name of a head-unit-side
 * dongle (`dongle_mode` only ever connects out to those), so it is recognised as well.
 */
public object WirelessCarProxyNames {
    /** Lowercase prefixes that a proxy adapter carries and a head unit does not. */
    private val prefixes: List<String> = listOf("aa-proxy", "androidauto")

    /**
     * True when [name] is a proxy adapter's own Bluetooth name.
     *
     * The match is the whole name or the name up to its `-` suffix, never a substring: a head unit
     * whose own name merely contains "AA" must not be flagged, because the settings row would then
     * warn about a car that is fine.
     */
    public fun looksLikeWirelessProxy(name: String?): Boolean {
        val candidate = name?.trim()?.lowercase() ?: return false
        if (candidate.isEmpty()) return false
        return prefixes.any { prefix -> candidate == prefix || candidate.startsWith("$prefix-") }
    }
}
