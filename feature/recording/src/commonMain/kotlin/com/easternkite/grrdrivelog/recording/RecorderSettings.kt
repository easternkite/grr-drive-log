package com.easternkite.grrdrivelog.recording

/** User-facing recording preferences. Persisted by the app; read by the trigger policy on every event. */
public data class RecorderSettings(
    /** Start a session when the phone links to the car's Bluetooth. */
    public val autoStartOnCarBluetooth: Boolean = true,
    /** End the session when the car link drops, after [stopGraceMillis]. */
    public val autoStopOnCarDisconnect: Boolean = true,
    /** Ignore a disconnect that reconnects within this window (fuel stop, phone call hand-off). */
    public val stopGraceMillis: Long = 45_000L,
    /** Sessions shorter than this are not saved; the app treats them as a false trigger. */
    public val discardShorterThanMillis: Long = 90_000L,
    /** Sessions that moved less than this are not saved. */
    public val discardShorterThanMeters: Double = 500.0,
    /** How often an in-progress session is written to disk so a crash does not lose the drive. */
    public val checkpointIntervalMillis: Long = 15_000L,
    /** Name shown in the session list and written into the log header. */
    public val vehicleName: String = "Grandeur IG",
    /** Top-view marker asset the overlay rotates along the track. */
    public val markerAsset: String = "grandeur-ig-marker-black-v2.png",
    /** GPS samples closer together than this are dropped to keep files small. */
    public val minimumSampleIntervalMillis: Long = 500L,
)

/** Reads and writes [RecorderSettings]; the Android implementation uses SharedPreferences. */
public interface RecorderSettingsStore {
    public suspend fun load(): RecorderSettings

    public suspend fun save(settings: RecorderSettings)
}

/** Settings store for tests and first launch. */
public class InMemoryRecorderSettingsStore(
    initial: RecorderSettings = RecorderSettings(),
) : RecorderSettingsStore {
    private var current: RecorderSettings = initial

    override suspend fun load(): RecorderSettings = current

    override suspend fun save(settings: RecorderSettings) {
        current = settings
    }
}
