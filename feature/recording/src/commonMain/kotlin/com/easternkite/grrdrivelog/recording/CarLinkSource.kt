package com.easternkite.grrdrivelog.recording

import kotlinx.coroutines.flow.Flow

/** Whether the phone currently has a hands-free link to a car head unit. */
public enum class CarLinkStatus {
    UNKNOWN,
    DISCONNECTED,
    CONNECTED,
}

/**
 * One car-link observation.
 *
 * [source] names where the observation came from (`headset`, `a2dp`, `acl`, `audio`, `obd`, `manual`)
 * so the UI can explain why a session started when two sources disagree, and [confidence] says whether
 * a positive is a confirmed link or only a weak signal (see [CarLinkConfidence]).
 */
public data class CarLinkEvent(
    public val status: CarLinkStatus,
    public val deviceName: String? = null,
    public val deviceAddress: String? = null,
    public val source: String? = null,
    public val atMillis: Long = 0L,
    /** How much the publisher trusts a positive [status]; [CarLinkConfidence.NONE] for a negative. */
    public val confidence: CarLinkConfidence = CarLinkConfidence.NONE,
    /**
     * The evidence that decided this event, when the publisher has one.
     *
     * [source] is a label for a human; this is the typed witness, and it is what a policy can act on. The
     * distinction that matters today is the adapter's own link ([CarWitness.OBD_LINK]): it proves the car
     * is here, not that a drive began, and [CarTriggerPolicy] must not start one from it.
     */
    public val witness: CarWitness? = null,
)

/** A Bluetooth device already paired with this phone, offered in the car picker. */
public data class BondedBluetoothDevice(
    public val name: String?,
    public val address: String,
)

/** Gives the UI the phone's paired devices and lets the car link re-read the link after a change. */
public interface CarBluetoothDeviceCatalog {
    public fun bondedDevices(): List<BondedBluetoothDevice>

    public fun canReadBondedDevices(): Boolean

    public fun onCarSelectionChanged()
}

/** A stream of car-link changes. Android implementation: BluetoothProfile broadcasts + BLE watch. */
public interface CarLinkSource {
    public val events: Flow<CarLinkEvent>

    /**
     * The OBD-II adapter answered with live data, or stopped answering.
     *
     * The adapter is an independent witness of the car: an ELM327 answering RPM is plugged into the
     * car, with the ignition on, inside Bluetooth range. A host that has no adapter to watch ignores
     * this; the Android source feeds it to its arbiter, so a platform whose Bluetooth profile query
     * never answers can still see the car through the adapter.
     */
    public fun onAdapterEvidence(answered: Boolean) {}

    /**
     * The saved OBD-II adapter's Bluetooth link came up, or went down.
     *
     * Weaker than [onAdapterEvidence] and stronger than silence. Answering means the car's ECU is talking
     * back; a link merely means the phone and the adapter inside the car are within range. That is still
     * the car being present — and on a phone whose profile query answers "nothing" and whose audio route
     * says nothing (Android Auto still connecting, radio playing), it is the only channel that answers at
     * all. 2026-12-13 14:54 sat on `연결 확인 중` with the adapter plainly connected because nothing fed
     * this fact anywhere; it is a witness now, and the policy refuses to auto-start from it alone.
     */
    public fun onAdapterLink(connected: Boolean) {}

    /**
     * Re-reads the platform's own link state, right now.
     *
     * Events are what the system reported, not what is true: a presence callback that fires late, a
     * single profile dropping while the other stays up, or a head unit that reconnects without a
     * broadcast all leave the last event wrong. Called just before a grace-window stop, this answers
     * whether the selected car is really connected, and `null` says the host cannot tell (a fake, or a
     * platform that refused the query), in which case the stop proceeds on the event.
     */
    public suspend fun confirmConnected(): Boolean? = null
}
