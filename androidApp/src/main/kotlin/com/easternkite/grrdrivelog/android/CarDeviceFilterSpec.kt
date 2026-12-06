package com.easternkite.grrdrivelog.android

/**
 * How the system's association chooser should narrow its list for the chosen car.
 *
 * The CompanionDeviceManager association is requested for one device, and a request without any
 * device filter either shows every Bluetooth device the phone can see or is refused outright, so
 * the selected car has to become part of the request. The address is the precise match (a bonded
 * car head unit keeps its Classic Bluetooth MAC); the name is the fallback for a selection the
 * picker only ever stored by name. This file has no Android imports on purpose, so the choice can
 * be unit-tested on the JVM.
 */
internal sealed interface CarDeviceFilterSpec {
    /** Match the device with this Classic Bluetooth MAC address. */
    data class Address(val mac: String) : CarDeviceFilterSpec

    /** Match devices whose name contains this text (regex-quoted). */
    data class NamePattern(val name: String) : CarDeviceFilterSpec

    /** No usable selection detail: let the chooser list every Bluetooth device. */
    data object AnyBluetooth : CarDeviceFilterSpec
}

/** `AA:BB:CC:DD:EE:FF`, the form `BluetoothDevice.getAddress()` returns. */
private val MAC_ADDRESS = Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$")

/**
 * Picks the narrowest filter the stored selection supports.
 *
 * The address is uppercased because `BluetoothDeviceFilter` compares it against the platform's
 * canonical form, while the app stores whatever the picker read.
 */
internal fun carDeviceFilterSpec(address: String?, name: String?): CarDeviceFilterSpec {
    val mac = address?.trim()?.takeIf { it.isNotEmpty() }
    if (mac != null && MAC_ADDRESS.matches(mac)) {
        return CarDeviceFilterSpec.Address(mac.uppercase())
    }
    val deviceName = name?.trim()?.takeIf { it.isNotEmpty() }
    if (deviceName != null) {
        return CarDeviceFilterSpec.NamePattern(deviceName)
    }
    return CarDeviceFilterSpec.AnyBluetooth
}
