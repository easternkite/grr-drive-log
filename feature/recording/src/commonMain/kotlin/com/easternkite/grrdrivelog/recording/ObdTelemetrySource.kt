package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.ObdTelemetry
import com.easternkite.grrdrivelog.core.UdsProbePlan
import com.easternkite.grrdrivelog.core.UdsProbeQuery
import com.easternkite.grrdrivelog.core.UdsProbeResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** GATT layout of the ELM327-style BLE adapters this app talks to. */
public object Elm327Gatt {
    /** Vendor service every ELM327-compatible BLE adapter exposes. */
    public const val SERVICE_UUID: String = "0000fff0-0000-1000-8000-00805f9b34fb"

    /** Notify/read characteristic the adapter answers on. */
    public const val NOTIFY_CHARACTERISTIC_UUID: String = "0000fff1-0000-1000-8000-00805f9b34fb"

    /** Write characteristic commands go to. */
    public const val WRITE_CHARACTERISTIC_UUID: String = "0000fff2-0000-1000-8000-00805f9b34fb"

    /** Millisecond budget for the adapter's reset answer; it reboots before replying. */
    public const val RESET_TIMEOUT_MILLIS: Long = 3_000L

    /** Millisecond budget for one PID round when the car bus is silent. */
    public const val PID_TIMEOUT_MILLIS: Long = 900L

    /** Millisecond budget for one diagnostic query; a side controller may answer late. */
    public const val UDS_QUERY_TIMEOUT_MILLIS: Long = 1_200L
}

/** Whether an OBD-II adapter is ready to be polled. */
public enum class ObdConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR,
}

/** Why a Bluetooth OBD-II conversation could not be started or completed. */
public enum class ObdFailureReason {
    PLATFORM_NOT_INITIALIZED,
    PERMISSION_REQUIRED,
    BLUETOOTH_UNAVAILABLE,
    NO_DEVICE_SELECTED,
    CONNECTION_FAILED,
    NO_RESPONSE,
}

/** A typed failure from the OBD-II source; the controller turns it into a caption, never a crash. */
public class ObdException(
    public val reason: ObdFailureReason,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** A nearby BLE peripheral offered in the adapter picker. */
public data class ObdAdapterDevice(
    /** Platform identifier (the MAC address on Android), persisted as the selection. */
    public val id: String,
    public val name: String? = null,
    public val rssi: Int? = null,
    /** True when the advertisement lists the `0xFFF0` vendor service of an ELM327 adapter. */
    public val advertisesElm327Service: Boolean = false,
)

/** What the UI shows about the OBD-II link. */
public data class ObdStatus(
    public val connection: ObdConnectionState = ObdConnectionState.DISCONNECTED,
    public val deviceName: String? = null,
    public val adapterIdentity: String? = null,
    public val telemetry: ObdTelemetry? = null,
    public val message: String? = null,
    /** Wall-clock time of [telemetry]; the recorder drops a reading older than a few seconds. */
    public val readingAtMillis: Long = 0L,
) {
    public val isConnected: Boolean get() = connection == ObdConnectionState.CONNECTED
}

/** The latest reading together with when it arrived, so the recorder can drop a stale one. */
public data class TimedObdTelemetry(
    public val telemetry: ObdTelemetry,
    public val atMillis: Long,
)

/**
 * Reads standard OBD-II PIDs from a BLE ELM327 adapter.
 *
 * The interface is platform-neutral so the controller, the recorder and their host tests never see
 * Bluetooth. [connect] resets and configures the adapter, so a successful return means the link is
 * ready for [poll]. Failures surface as [ObdException]; the app treats telemetry as a bonus, so no
 * caller may let one end a recording.
 */
public interface ObdTelemetrySource {
    public val status: StateFlow<ObdStatus>

    /** True when the app holds the Bluetooth permissions a scan needs. */
    public fun canScan(): Boolean

    /** A cold stream of nearby BLE peripherals; cancelling collection stops the scan. */
    public fun scan(): Flow<ObdAdapterDevice>

    /** Connects to [deviceId] and runs the adapter's reset and setup sequence. */
    public suspend fun connect(deviceId: String)

    /** Runs one polling round. Returns `null` when the adapter answered none of the PIDs. */
    public suspend fun poll(): ObdTelemetry?

    /**
     * Tells the source whether the low-latency mode the virtual exhaust needs is wanted.
     *
     * While it is on, an implementation may stay on the engine controller and read only RPM and
     * throttle at the fastest cadence the adapter allows, refreshing steering, brake, pedal, speed
     * and load less often and repeating the last value of a signal it did not read this round. Safe
     * to call at any time; the default does nothing.
     */
    public fun setReactiveExhaustPolling(enabled: Boolean) {}

    /**
     * Runs the read-only diagnostic probe: headers on, one `ATSH <header>` per controller, the
     * plan's queries in order, then the restore commands. Polling must not run while this runs.
     * [onResult] receives every finished query so the UI can count progress, and
     * [queryTimeoutMillis] bounds how long one unanswered query holds the pass open.
     */
    public suspend fun probe(
        queries: List<UdsProbeQuery> = UdsProbePlan.queries,
        queryTimeoutMillis: Long = Elm327Gatt.UDS_QUERY_TIMEOUT_MILLIS,
        onResult: (UdsProbeResult) -> Unit = {},
    ): List<UdsProbeResult>

    /** Closes the link; safe to call when not connected. */
    public suspend fun disconnect()
}
