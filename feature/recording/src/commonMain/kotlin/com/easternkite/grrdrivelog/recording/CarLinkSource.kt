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

/** A stream of car-link changes. Android implementation: BluetoothProfile broadcasts + BLE watch. */
public interface CarLinkSource {
    public val events: Flow<CarLinkEvent>
}
