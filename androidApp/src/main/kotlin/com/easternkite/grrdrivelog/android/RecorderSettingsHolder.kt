package com.easternkite.grrdrivelog.android

import com.easternkite.grrdrivelog.recording.RecorderSettings
import com.easternkite.grrdrivelog.recording.SharedPreferencesSettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.core.annotation.Single

/** Holds the synchronously seeded settings used by cold-start Bluetooth events. */
@Single
public class RecorderSettingsHolder(store: SharedPreferencesSettingsStore) {
    // Seed before the controller coroutine starts so a cold Bluetooth event sees the saved car.
    private val state = MutableStateFlow(store.loadNow())

    public val current: RecorderSettings
        get() = state.value

    /** Updates the snapshot after the controller has loaded or changed settings. */
    public fun update(settings: RecorderSettings) {
        state.value = settings
    }
}
