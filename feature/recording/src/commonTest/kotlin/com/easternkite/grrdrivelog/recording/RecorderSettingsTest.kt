package com.easternkite.grrdrivelog.recording

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecorderSettingsTest {
    @Test
    fun selectedCarDefaultsToNull() {
        val settings = RecorderSettings()

        assertEquals(null, settings.selectedCarBluetoothAddress)
        assertEquals(null, settings.selectedCarBluetoothName)
    }

    @Test
    fun addressSelectionTakesPrecedenceAndIgnoresCase() {
        val settings = RecorderSettings(
            selectedCarBluetoothAddress = "AA:BB",
            selectedCarBluetoothName = "GRANDEUR",
        )

        assertTrue(settings.matchesCarBluetoothDevice("aa:bb", "Other Name"))
        assertFalse(settings.matchesCarBluetoothDevice("AA:CC", "GRANDEUR"))
        assertFalse(settings.matchesCarBluetoothDevice(null, "GRANDEUR"))
    }

    @Test
    fun nameOnlySelectionMatchesIgnoringCase() {
        val settings = RecorderSettings(selectedCarBluetoothName = "Grandeur")

        assertTrue(settings.matchesCarBluetoothDevice("11:22", "gRaNdEuR"))
        assertFalse(settings.matchesCarBluetoothDevice("11:22", "Earbuds"))
    }

    @Test
    fun noSelectionNeverMatches() {
        assertFalse(RecorderSettings().matchesCarBluetoothDevice("AA:BB", "GRANDEUR"))
    }

    @Test
    fun inMemoryStoreRoundTripsSelectedAndClearedCar() = runTest {
        val store = InMemoryRecorderSettingsStore()
        val selected = RecorderSettings(
            selectedCarBluetoothAddress = "AA:BB",
            selectedCarBluetoothName = "GRANDEUR",
        )

        store.save(selected)
        assertEquals(selected, store.load())

        store.save(selected.copy(selectedCarBluetoothAddress = null, selectedCarBluetoothName = null))
        assertEquals(null, store.load().selectedCarBluetoothAddress)
        assertEquals(null, store.load().selectedCarBluetoothName)
    }
}
