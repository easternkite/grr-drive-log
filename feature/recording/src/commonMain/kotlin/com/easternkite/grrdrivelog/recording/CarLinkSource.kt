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
 * [source] names where the observation came from (`headset`, `a2dp`, `ble`, `manual`) so the UI can
 * explain why a session started when two sources disagree.
 */
public data class CarLinkEvent(
    public val status: CarLinkStatus,
    public val deviceName: String? = null,
    public val deviceAddress: String? = null,
    public val source: String? = null,
    public val atMillis: Long = 0L,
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
