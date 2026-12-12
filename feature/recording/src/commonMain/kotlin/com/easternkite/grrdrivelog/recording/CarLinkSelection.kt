package com.easternkite.grrdrivelog.recording

/**
 * Whether a device that appeared is the car the driver selected, decided from strings alone.
 *
 * A `CompanionDeviceManager` association outlives the car it was made for: the driver buys a new head
 * unit, or the chooser returned the wireless Android Auto dongle and the app adopted it as the
 * selection. The presence callback names the device that appeared, and a start for a device that is
 * not the selection is a foreground service and a "waiting for the car" notification for a car that
 * is not there. The platform side of that gate ([AndroidCarLinkSource.isSelectedCarAddress]) reads the
 * saved selection and delegates here, so the rule itself is testable without a Bluetooth adapter.
 *
 * A selection that only carries a name cannot be checked against an address and is let through: the
 * profile probe right after the callback decides what the link really is. The same is true of a
 * callback that names no address at all — that is the shape a presence callback arrives in.
 */
public object CarLinkSelection {
    /**
     * True when [deviceAddress] may be treated as the selected car.
     *
     * A missing or blank address on either side is a pass: a name-only selection is matched by the
     * profile probe, and an unnamed device cannot be refused for not naming itself. When both sides
     * carry a MAC the comparison ignores case and surrounding whitespace, because the same address is
     * written `AA:BB:…` by one API and `aa:bb:…` by another.
     */
    public fun isSelectedCarAddress(deviceAddress: String?, selectedAddress: String?): Boolean {
        val address = deviceAddress?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        val selected = selectedAddress?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        return selected.equals(address, ignoreCase = true)
    }
}
