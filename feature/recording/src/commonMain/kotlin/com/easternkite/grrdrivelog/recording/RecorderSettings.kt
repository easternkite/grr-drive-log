package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.recording.exhaust.ExhaustPreset

/** User-facing recording preferences. Persisted by the app; read by the trigger policy on every event. */
public data class RecorderSettings(
    /** Start a session when the phone links to the car's Bluetooth. */
    public val autoStartOnCarBluetooth: Boolean = true,
    /** End the session when the car link drops, after [stopGraceMillis]. */
    public val autoStopOnCarDisconnect: Boolean = true,
    /**
     * Ignore a disconnect that reconnects within this window (fuel stop, phone call hand-off).
     *
     * A head unit drops the hands-free profile for more than 45 s in ordinary use — pulling into a
     * petrol station, a call handed back to the phone, a car wash — and a false disconnect ends the
     * drive silently. The grace window is therefore two minutes, and the link source re-reads the real
     * profile state inside it instead of trusting the one event that said `DISCONNECTED`.
     */
    public val stopGraceMillis: Long = 120_000L,
    /** Sessions shorter than this are not saved; the app treats them as a false trigger. */
    public val discardShorterThanMillis: Long = 90_000L,
    /** Sessions that moved less than this are not saved. */
    public val discardShorterThanMeters: Double = 500.0,
    /**
     * Keep an automatic session even when the car stood still, so a parked OBD or engine test can be
     * opened afterwards. Only [stationaryMinimumMillis] of recording is still required.
     */
    public val saveStationarySessions: Boolean = false,
    /** Shortest session kept by the stationary rules, in place of [discardShorterThanMillis]. */
    public val stationaryMinimumMillis: Long = 5_000L,
    /** How often an in-progress session is written to disk so a crash does not lose the drive. */
    public val checkpointIntervalMillis: Long = 15_000L,
    /** Bluetooth address of the paired device selected as the car, when one is selected. */
    public val selectedCarBluetoothAddress: String? = null,
    /** Bluetooth name of the paired device selected as the car, when one is selected. */
    public val selectedCarBluetoothName: String? = null,
    /** Name shown in the session list and written into the log header. */
    public val vehicleName: String = "Grandeur IG",
    /** Top-view marker asset the overlay rotates along the track. */
    public val markerAsset: String = "grandeur-ig-marker-black-v2.png",
    /** GPS samples closer together than this are dropped to keep files small. */
    public val minimumSampleIntervalMillis: Long = 500L,
    /** Fixes that report no horizontal accuracy, or one worse than this, are dropped. */
    public val maxAccuracyMeters: Double = 25.0,
    /**
     * Ceiling of the coarse band: a fix worse than [maxAccuracyMeters] but inside this is kept as an
     * approximate anchor while the car moves (a network fix under a tunnel), and dropped otherwise.
     */
    public val approxAccuracyMeters: Double = 200.0,
    /** The car must report at least this speed for a coarse fix to be kept as an approximation. */
    public val approxMinSpeedKph: Double = 10.0,
    /**
     * Silence longer than this while recording re-registers the location listener.
     *
     * The Weft location stream has no provider-status callbacks, so a provider that is restarted or
     * disabled mid-drive leaves a stream that will never emit again. Tearing the collection down and
     * starting it again is the only recovery the app can perform on its own.
     */
    public val noFixReacquireMillis: Long = 30_000L,
    /** How often the live session proves it is alive, in the header and in the crash marker. */
    public val heartbeatIntervalMillis: Long = 5_000L,
    /** Fixes below this speed can be stationary drift when they stay inside the drift radius. */
    public val stationarySpeedKph: Double = 1.8,
    /** A slow fix closer than this (or than its accuracy radius) while parked is not a movement. */
    public val stationaryDriftFloorMeters: Double = 15.0,
    /** A fix that implies a faster jump than this from the last kept fix is a spike and is dropped. */
    public val maxPlausibleSpeedKph: Double = 300.0,
    /** Jumps spanning a longer gap than this (tunnel, lost fix) are not spike-checked. */
    public val maxJumpCheckGapMillis: Long = 30_000L,
    /** Bluetooth address of the BLE OBD-II adapter, when one is selected. */
    public val selectedObdAdapterAddress: String? = null,
    /** Name of the selected OBD-II adapter, shown in the settings card. */
    public val selectedObdAdapterName: String? = null,
    /** Poll the selected adapter while recording and store RPM, throttle, coolant and load. */
    public val obdTelemetryEnabled: Boolean = true,
    /** Period of one OBD-II fast tick (steering, brake, pedal, RPM, speed), in milliseconds. */
    public val obdPollIntervalMillis: Long = 80L,
    /**
     * How often the recorder looks for a new adapter reading to put on the motion timeline.
     *
     * The timeline itself is one entry per reading, so this is only how often it checks; the adapter's
     * answer rate (5 Hz and up with the adaptive round) sets the entry cadence. A larger value trades
     * freshness of the recorded HUD channels for a little less work per second.
     */
    public val motionSampleIntervalMillis: Long = 60L,
    /** Play a virtual exhaust note that follows the live OBD-II RPM. */
    public val exhaustSoundEnabled: Boolean = false,
    /** Engine the virtual exhaust imitates. */
    public val exhaustPreset: ExhaustPreset = ExhaustPreset.DEFAULT,
    /** Playback volume of the virtual exhaust, 0..1. */
    public val exhaustVolume: Float = 0.75f,
    /**
     * Play the 1 kHz start slate beep when a session begins, and stamp it into the log so the
     * dash-camera video can be aligned with it. On by default: the alignment is the reason the field
     * exists, and the beep only sounds for 120 ms.
     */
    public val syncSlateEnabled: Boolean = true,
) {
    /** True when [deviceAddress]/[deviceName] is the car the user picked. No selection means no car. */
    public fun matchesCarBluetoothDevice(deviceAddress: String?, deviceName: String?): Boolean {
        val selectedAddress = selectedCarBluetoothAddress?.trim()?.takeIf { it.isNotEmpty() }
        if (selectedAddress != null) {
            val address = deviceAddress?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            return selectedAddress.equals(address, ignoreCase = true)
        }

        val selectedName = selectedCarBluetoothName?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val name = deviceName?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return selectedName.equals(name, ignoreCase = true)
    }

    /**
     * True when the stored car selection is a wireless Android Auto proxy, not the head unit.
     *
     * The bonded-device list holds the dongle the driver paired for wireless AA next to the head
     * unit, and the system's association chooser can hand back whatever was picked in it, so the
     * selection can point at the dongle. Automatic recording then follows the dongle's own link —
     * which the dongle drops right after the AA handshake — so the real drive is never seen and a
     * short session is opened and discarded on every connect.
     *
     * Nothing is refused on the strength of this: the settings row and the start notice say what the
     * selection will do, and the driver can pick the head unit instead.
     */
    public fun carSelectionIsWirelessProxy(): Boolean =
        WirelessCarProxyNames.looksLikeWirelessProxy(selectedCarBluetoothName)

    /** True when the user picked an OBD-II adapter, which is what enables telemetry at all. */
    public fun hasObdAdapterSelection(): Boolean =
        !selectedObdAdapterAddress?.trim().isNullOrEmpty() || !selectedObdAdapterName?.trim().isNullOrEmpty()
}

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
