package com.easternkite.grrdrivelog.recording

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WirelessCarProxyNamesTest {
    @Test
    fun aaProxyAdapterNamesAreRecognised() {
        assertTrue(WirelessCarProxyNames.looksLikeWirelessProxy("aa-proxy"))
        assertTrue(WirelessCarProxyNames.looksLikeWirelessProxy("aa-proxy-a3f7d2c9"))
        assertTrue(WirelessCarProxyNames.looksLikeWirelessProxy("  AA-Proxy-3W "))
    }

    @Test
    fun headUnitSideDongleNamesAreRecognised() {
        assertTrue(WirelessCarProxyNames.looksLikeWirelessProxy("AndroidAuto-0A1B2C"))
    }

    @Test
    fun headUnitNamesAreNotFlagged() {
        assertFalse(WirelessCarProxyNames.looksLikeWirelessProxy("GRANDEUR IG"))
        assertFalse(WirelessCarProxyNames.looksLikeWirelessProxy("IGAS.S5AMN.KR"))
        // A substring is not enough: an aftermarket panel is often called "Android Auto" while the
        // head unit itself is the device the app must accept.
        assertFalse(WirelessCarProxyNames.looksLikeWirelessProxy("My AndroidAuto radio"))
        assertFalse(WirelessCarProxyNames.looksLikeWirelessProxy("aaproxy"))
    }

    @Test
    fun blankNamesAreNotFlagged() {
        assertFalse(WirelessCarProxyNames.looksLikeWirelessProxy(null))
        assertFalse(WirelessCarProxyNames.looksLikeWirelessProxy(""))
        assertFalse(WirelessCarProxyNames.looksLikeWirelessProxy("   "))
    }

    @Test
    fun proxySelectionIsFlaggedButNotBlocked() {
        val settings = RecorderSettings(
            selectedCarBluetoothAddress = "AA:BB:CC:DD:EE:FF",
            selectedCarBluetoothName = "aa-proxy-a3f7",
        )

        assertTrue(settings.carSelectionIsWirelessProxy())
        // The selection still matches its own device: the flag informs the driver, it does not
        // silently replace a choice the driver made.
        assertTrue(settings.matchesCarBluetoothDevice("AA:BB:CC:DD:EE:FF", "aa-proxy-a3f7"))
    }

    @Test
    fun headUnitSelectionIsNotFlagged() {
        val settings = RecorderSettings(
            selectedCarBluetoothAddress = "11:22:33:44:55:66",
            selectedCarBluetoothName = "GRANDEUR IG",
        )

        assertFalse(settings.carSelectionIsWirelessProxy())
    }
}
