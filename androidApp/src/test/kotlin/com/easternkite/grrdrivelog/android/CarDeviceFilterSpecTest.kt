package com.easternkite.grrdrivelog.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The association request has to name the chosen car: a filterless request is what the platform
 * refused with "Must declare uses-feature …" before this hotfix, and with only a generic filter the
 * chooser lists every Bluetooth device instead of the car.
 */
class CarDeviceFilterSpecTest {
    @Test
    fun aStoredMacAddressBecomesAnAddressFilter() {
        assertEquals(
            CarDeviceFilterSpec.Address("AA:BB:CC:DD:EE:FF"),
            carDeviceFilterSpec("AA:BB:CC:DD:EE:FF", "GRANDEUR"),
        )
    }

    @Test
    fun theAddressIsTrimmedAndUppercased() {
        assertEquals(
            CarDeviceFilterSpec.Address("66:1E:21:22:09:E0"),
            carDeviceFilterSpec("  66:1e:21:22:09:e0 ", null),
        )
    }

    @Test
    fun aNameWithoutAUsableAddressBecomesANameFilter() {
        assertEquals(
            CarDeviceFilterSpec.NamePattern("GRANDEUR"),
            carDeviceFilterSpec("not-a-mac", " GRANDEUR "),
        )
        assertEquals(
            CarDeviceFilterSpec.NamePattern("GRANDEUR"),
            carDeviceFilterSpec(null, "GRANDEUR"),
        )
    }

    @Test
    fun anEmptySelectionFallsBackToAnyBluetoothDevice() {
        assertEquals(CarDeviceFilterSpec.AnyBluetooth, carDeviceFilterSpec(null, null))
        assertEquals(CarDeviceFilterSpec.AnyBluetooth, carDeviceFilterSpec("   ", "  "))
    }

    @Test
    fun aShortOrMalformedAddressIsNotTreatedAsOne() {
        assertEquals(
            CarDeviceFilterSpec.NamePattern("GRANDEUR"),
            carDeviceFilterSpec("AA:BB:CC:DD:EE", "GRANDEUR"),
        )
        assertEquals(
            CarDeviceFilterSpec.NamePattern("GRANDEUR"),
            carDeviceFilterSpec("AA:BB:CC:DD:EE:GG", "GRANDEUR"),
        )
    }

    @Test
    fun thePlatformsMissingFeatureRefusalIsExplainedInKorean() {
        val message = CarPresence.describeThrowable(
            IllegalStateException(
                "Must declare uses-feature android.software.companion_device_setup in manifest to use this API",
            ),
        )
        assertTrue(message, message.contains("기기 연결 기능을 선언하지 않아"))
    }
}
