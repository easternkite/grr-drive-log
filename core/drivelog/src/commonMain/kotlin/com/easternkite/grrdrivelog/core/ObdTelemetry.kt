package com.easternkite.grrdrivelog.core

/**
 * One standard OBD-II parameter-mode query (`01 <pid>`).
 *
 * The command text is what the app writes to the adapter; the adapter answers with a line of hex
 * bytes that [decode] turns into a physical value. Only the PIDs every petrol car from model year
 * 2001 answers are listed, because a missing answer must never interrupt a recording.
 */
public enum class ObdPid(
    /** ASCII command sent to the adapter, without the trailing carriage return. */
    public val command: String,
    /** PID byte the positive response echoes after the `41` mode byte. */
    public val pidByte: Int,
) {
    /** Calculated engine load, 0–100 %. */
    ENGINE_LOAD("0104", 0x04),

    /** Engine coolant temperature, °C. */
    COOLANT_TEMP("0105", 0x05),

    /** Engine speed, revolutions per minute. */
    ENGINE_RPM("010C", 0x0C),

    /** Vehicle speed reported by the engine controller, km/h. */
    VEHICLE_SPEED("010D", 0x0D),

    /** Throttle position, 0–100 %. */
    THROTTLE("0111", 0x11),
    ;

    /**
     * Turns the data bytes that follow `41 <pid>` into the physical value, or `null` when the
     * response does not carry enough bytes.
     */
    public fun decode(dataBytes: List<Int>): Double? = when (this) {
        ENGINE_LOAD, THROTTLE -> dataBytes.firstOrNull()?.let { byte -> byte * 100.0 / 255.0 }
        COOLANT_TEMP -> dataBytes.firstOrNull()?.let { byte -> (byte - 40).toDouble() }
        ENGINE_RPM ->
            if (dataBytes.size >= 2) {
                ((dataBytes[0] * 256) + dataBytes[1]) / 4.0
            } else {
                null
            }
        VEHICLE_SPEED -> dataBytes.firstOrNull()?.toDouble()
    }
}

/**
 * One reading of the standard OBD-II parameters and optional UDS chassis readings, as polled from
 * an ELM327-style adapter.
 *
 * Every field is optional because an adapter or a car may answer only some of the queries. The
 * recorder copies whatever is present into the sample and leaves the rest absent, so a log written
 * without an adapter stays byte-identical to the previous schema. [steeringAngleDeg],
 * [brakePercent], [brakePressed], and [accelPedalPercent] are filled from the live UDS telemetry
 * path rather than from a standard mode `01` PID, so [with] keeps only the five standard [ObdPid]
 * mappings.
 */
public data class ObdTelemetry(
    public val rpm: Double? = null,
    public val speedKph: Double? = null,
    public val throttlePct: Double? = null,
    public val coolantTempC: Double? = null,
    public val engineLoadPct: Double? = null,
    public val steeringAngleDeg: Double? = null,
    public val brakePercent: Double? = null,
    public val accelPedalPercent: Double? = null,
    public val brakePressed: Boolean? = null,
) {
    /** True when the adapter answered none of the polled PIDs or UDS readings. */
    public val isEmpty: Boolean
        get() = rpm == null && speedKph == null && throttlePct == null &&
            coolantTempC == null && engineLoadPct == null &&
            steeringAngleDeg == null && brakePercent == null &&
            accelPedalPercent == null && brakePressed == null

    /** Returns this reading with [value] stored for [pid], leaving the other parameters as they are. */
    public fun with(pid: ObdPid, value: Double): ObdTelemetry = when (pid) {
        ObdPid.ENGINE_LOAD -> copy(engineLoadPct = value)
        ObdPid.COOLANT_TEMP -> copy(coolantTempC = value)
        ObdPid.ENGINE_RPM -> copy(rpm = value)
        ObdPid.VEHICLE_SPEED -> copy(speedKph = value)
        ObdPid.THROTTLE -> copy(throttlePct = value)
    }
}
