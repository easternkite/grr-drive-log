package com.easternkite.grrdrivelog.recording

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The presence gate that decides whether a car that appeared may start the recording service.
 *
 * `CompanionDeviceManager` can hold an association for a car that is no longer the driver's, so the
 * callback's device address is compared with the saved selection before anything starts. The rule is
 * a pure function ([CarLinkSelection.isSelectedCarAddress]) precisely so it can be pinned here: its
 * only caller needs a `Context` and a Bluetooth adapter, which is why the gate had no test at all.
 */
class CarLinkSelectionTest {
    @Test
    fun aPresenceForTheSelectedCarIsLetThrough() {
        assertTrue(
            CarLinkSelection.isSelectedCarAddress("AA:BB:CC:DD:EE:FF", "AA:BB:CC:DD:EE:FF"),
        )
    }

    @Test
    fun theComparisonIgnoresCaseAndPadding() {
        // Two Android APIs hand the same head unit back with different case, and the saved value is
        // whatever the chooser wrote.
        assertTrue(
            CarLinkSelection.isSelectedCarAddress("  aa:bb:cc:dd:ee:ff ", "AA:BB:CC:DD:EE:FF"),
        )
        assertTrue(
            CarLinkSelection.isSelectedCarAddress("AA:BB:CC:DD:EE:FF", "aa:bb:cc:dd:ee:ff"),
        )
    }

    @Test
    fun aPresenceForAnotherCarIsRefused() {
        // The old head unit, or the wireless Android Auto dongle the chooser offered: either way the
        // car the driver selected is not the device that appeared.
        assertFalse(
            CarLinkSelection.isSelectedCarAddress("11:22:33:44:55:66", "AA:BB:CC:DD:EE:FF"),
        )
    }

    @Test
    fun aNameOnlySelectionLetsAnyAddressThrough() {
        // Nothing to compare against: the selection carries no MAC, so the profile probe that runs
        // right after the callback is what decides whether a car is really there.
        assertTrue(CarLinkSelection.isSelectedCarAddress("11:22:33:44:55:66", null))
        assertTrue(CarLinkSelection.isSelectedCarAddress("11:22:33:44:55:66", "   "))
    }

    @Test
    fun anAddresslessCallbackIsLetThrough() {
        // A presence callback may name no device at all. Refusing it would leave a car that is really
        // there unable to start anything.
        assertTrue(CarLinkSelection.isSelectedCarAddress(null, "AA:BB:CC:DD:EE:FF"))
        assertTrue(CarLinkSelection.isSelectedCarAddress("", "AA:BB:CC:DD:EE:FF"))
        assertTrue(CarLinkSelection.isSelectedCarAddress("   ", "AA:BB:CC:DD:EE:FF"))
    }

    @Test
    fun aChangedSelectionRefusesTheAddressThatUsedToBeTheCar() {
        // The gate reads the saved selection on every callback, not once: after the driver picks a new
        // car in the same process, the previous MAC must stop starting the service.
        val previous = "AA:BB:CC:DD:EE:FF"
        val current = "11:22:33:44:55:66"

        assertTrue(CarLinkSelection.isSelectedCarAddress(previous, previous))
        assertFalse(CarLinkSelection.isSelectedCarAddress(previous, current))
        assertTrue(CarLinkSelection.isSelectedCarAddress(current, current))
    }
}
