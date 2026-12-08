package com.easternkite.grrdrivelog.recording

import android.content.Context
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustPreset

/** Persists [RecorderSettings] in the app's private SharedPreferences. */
public class SharedPreferencesSettingsStore(
    context: Context,
) : RecorderSettingsStore {
    private val preferences = context.getSharedPreferences("recorder-settings", Context.MODE_PRIVATE)
    private val defaults = RecorderSettings()

    /**
     * Reads the settings synchronously.
     *
     * The composition root seeds the car-link selection with this before Koin starts, because a
     * Bluetooth broadcast can wake the process and be delivered before the controller's coroutine has
     * loaded the settings; an unseeded selection would drop that first event.
     */
    public fun loadNow(): RecorderSettings = preferences.let { prefs ->
        RecorderSettings(
            autoStartOnCarBluetooth = prefs.getBoolean("autoStart", defaults.autoStartOnCarBluetooth),
            autoStopOnCarDisconnect = prefs.getBoolean("autoStop", defaults.autoStopOnCarDisconnect),
            stopGraceMillis = prefs.getLong("stopGraceMillis", defaults.stopGraceMillis),
            discardShorterThanMillis = prefs.getLong("discardShorterThanMillis", defaults.discardShorterThanMillis),
            discardShorterThanMeters = prefs.getFloat("discardShorterThanMeters", defaults.discardShorterThanMeters.toFloat()).toDouble(),
            saveStationarySessions = prefs.getBoolean("saveStationarySessions", defaults.saveStationarySessions),
            stationaryMinimumMillis = prefs.getLong("stationaryMinimumMillis", defaults.stationaryMinimumMillis),
            checkpointIntervalMillis = prefs.getLong("checkpointIntervalMillis", defaults.checkpointIntervalMillis),
            selectedCarBluetoothAddress = prefs.getString(
                "selectedCarBluetoothAddress",
                defaults.selectedCarBluetoothAddress,
            ),
            selectedCarBluetoothName = prefs.getString(
                "selectedCarBluetoothName",
                defaults.selectedCarBluetoothName,
            ),
            vehicleName = prefs.getString("vehicleName", defaults.vehicleName) ?: defaults.vehicleName,
            markerAsset = prefs.getString("markerAsset", defaults.markerAsset) ?: defaults.markerAsset,
            minimumSampleIntervalMillis = prefs.getLong("minimumSampleIntervalMillis", defaults.minimumSampleIntervalMillis),
            // The v0.2.4 key saved the old 50 m ceiling; a fix that coarse is what v0.2.5 drops, so
            // the new key starts from the 25 m default instead of inheriting it.
            maxAccuracyMeters = prefs.getFloat("maxAccuracyMetersV2", defaults.maxAccuracyMeters.toFloat()).toDouble(),
            stationarySpeedKph = prefs.getFloat("stationarySpeedKph", defaults.stationarySpeedKph.toFloat()).toDouble(),
            stationaryDriftFloorMeters = prefs.getFloat(
                "stationaryDriftFloorMeters",
                defaults.stationaryDriftFloorMeters.toFloat(),
            ).toDouble(),
            maxPlausibleSpeedKph = prefs.getFloat("maxPlausibleSpeedKph", defaults.maxPlausibleSpeedKph.toFloat()).toDouble(),
            maxJumpCheckGapMillis = prefs.getLong("maxJumpCheckGapMillis", defaults.maxJumpCheckGapMillis),
            selectedObdAdapterAddress = prefs.getString(
                "selectedObdAdapterAddress",
                defaults.selectedObdAdapterAddress,
            ),
            selectedObdAdapterName = prefs.getString(
                "selectedObdAdapterName",
                defaults.selectedObdAdapterName,
            ),
            obdTelemetryEnabled = prefs.getBoolean("obdTelemetryEnabled", defaults.obdTelemetryEnabled),
            // `V2`: 0.2.17 and earlier stored a 700 ms sleep between rounds under the old key; the
            // fast tick has a different meaning, so an upgraded install must not inherit that value.
            obdPollIntervalMillis = prefs.getLong("obdPollIntervalMillisV2", defaults.obdPollIntervalMillis),

            motionSampleIntervalMillis = prefs.getLong(
                "motionSampleIntervalMillis",
                defaults.motionSampleIntervalMillis,
            ),
            exhaustSoundEnabled = prefs.getBoolean("exhaustSoundEnabled", defaults.exhaustSoundEnabled),
            exhaustPreset = ExhaustPreset.fromId(prefs.getString("exhaustPreset", defaults.exhaustPreset.id)),
            exhaustVolume = prefs.getFloat("exhaustVolume", defaults.exhaustVolume),
            syncSlateEnabled = prefs.getBoolean("syncSlateEnabled", defaults.syncSlateEnabled),
        )
    }

    override suspend fun load(): RecorderSettings = loadNow()

    override suspend fun save(settings: RecorderSettings) {
        preferences.edit()
            .putBoolean("autoStart", settings.autoStartOnCarBluetooth)
            .putBoolean("autoStop", settings.autoStopOnCarDisconnect)
            .putLong("stopGraceMillis", settings.stopGraceMillis)
            .putLong("discardShorterThanMillis", settings.discardShorterThanMillis)
            .putFloat("discardShorterThanMeters", settings.discardShorterThanMeters.toFloat())
            .putBoolean("saveStationarySessions", settings.saveStationarySessions)
            .putLong("stationaryMinimumMillis", settings.stationaryMinimumMillis)
            .putLong("checkpointIntervalMillis", settings.checkpointIntervalMillis)
            .putString("selectedCarBluetoothAddress", settings.selectedCarBluetoothAddress)
            .putString("selectedCarBluetoothName", settings.selectedCarBluetoothName)
            .putString("vehicleName", settings.vehicleName)
            .putString("markerAsset", settings.markerAsset)
            .putLong("minimumSampleIntervalMillis", settings.minimumSampleIntervalMillis)
            .putFloat("maxAccuracyMetersV2", settings.maxAccuracyMeters.toFloat())
            .putFloat("stationarySpeedKph", settings.stationarySpeedKph.toFloat())
            .putFloat("stationaryDriftFloorMeters", settings.stationaryDriftFloorMeters.toFloat())
            .putFloat("maxPlausibleSpeedKph", settings.maxPlausibleSpeedKph.toFloat())
            .putLong("maxJumpCheckGapMillis", settings.maxJumpCheckGapMillis)
            .putString("selectedObdAdapterAddress", settings.selectedObdAdapterAddress)
            .putString("selectedObdAdapterName", settings.selectedObdAdapterName)
            .putBoolean("obdTelemetryEnabled", settings.obdTelemetryEnabled)
            .putLong("obdPollIntervalMillisV2", settings.obdPollIntervalMillis)
            .putLong("motionSampleIntervalMillis", settings.motionSampleIntervalMillis)
            .putBoolean("exhaustSoundEnabled", settings.exhaustSoundEnabled)
            .putString("exhaustPreset", settings.exhaustPreset.id)
            .putFloat("exhaustVolume", settings.exhaustVolume)
            .putBoolean("syncSlateEnabled", settings.syncSlateEnabled)
            .apply()
    }
}
