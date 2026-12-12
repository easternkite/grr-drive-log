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

    /** Fuel level, 0–100 %. Read on the slow tick only; a tank moves slower than a poll round. */
    FUEL_LEVEL("012F", 0x2F),

    /** Transmission actual gear, 1–10 (`0` is neutral or park). Read on the slow tick only. */
    GEAR("01A4", 0xA4),
    ;

    /**
     * Turns the data bytes that follow `41 <pid>` into the physical value, or `null` when the
     * response does not carry enough bytes.
     */
    public fun decode(dataBytes: List<Int>): Double? = when (this) {
        ENGINE_LOAD, THROTTLE, FUEL_LEVEL -> dataBytes.firstOrNull()?.let { byte -> byte * 100.0 / 255.0 }
        COOLANT_TEMP -> dataBytes.firstOrNull()?.let { byte -> (byte - 40).toDouble() }
        // A byte above the gearbox's tenth forward gear is a torn or non-conforming answer, not a gear.
        GEAR -> dataBytes.firstOrNull()?.takeIf { byte -> byte in 0..MAX_GEAR }?.toDouble()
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
    /** Fuel level, 0–100 %, from the slow tick. */
    public val fuelLevelPct: Double? = null,
    /** Transmission actual gear (`0` neutral or park, `1`–[MAX_GEAR] forward), from the slow tick. */
    public val gear: Int? = null,
    /**
     * Selector position and gear from the transmission block (`7E1` `2201A0`), slow tick: `P`, `R`,
     * `N`, `D1`–`D8` or `M1`–`M8`. More specific than [gear], which cannot tell park from neutral
     * or the manual gate from the automatic one.
     */
    public val gearSelector: GearSelector? = null,
) {
    /** True when the adapter answered none of the polled PIDs or UDS readings. */
    public val isEmpty: Boolean
        get() = rpm == null && speedKph == null && throttlePct == null &&
            coolantTempC == null && engineLoadPct == null &&
            steeringAngleDeg == null && brakePercent == null &&
            accelPedalPercent == null && brakePressed == null &&
            fuelLevelPct == null && gear == null && gearSelector == null

    /**
     * Returns this reading with every value [other] carries, so a poll round that read only some
     * signals refreshes those and leaves the rest of the last round in place.
     */
    public fun merge(other: ObdTelemetry): ObdTelemetry = copy(
        rpm = other.rpm ?: rpm,
        speedKph = other.speedKph ?: speedKph,
        throttlePct = other.throttlePct ?: throttlePct,
        coolantTempC = other.coolantTempC ?: coolantTempC,
        engineLoadPct = other.engineLoadPct ?: engineLoadPct,
        steeringAngleDeg = other.steeringAngleDeg ?: steeringAngleDeg,
        brakePercent = other.brakePercent ?: brakePercent,
        accelPedalPercent = other.accelPedalPercent ?: accelPedalPercent,
        brakePressed = other.brakePressed ?: brakePressed,
        fuelLevelPct = other.fuelLevelPct ?: fuelLevelPct,
        gear = other.gear ?: gear,
        gearSelector = other.gearSelector ?: gearSelector,
    )

    /** Returns this reading with [value] stored for [pid], leaving the other parameters as they are. */
    public fun with(pid: ObdPid, value: Double): ObdTelemetry = when (pid) {
        ObdPid.ENGINE_LOAD -> copy(engineLoadPct = value)
        ObdPid.COOLANT_TEMP -> copy(coolantTempC = value)
        ObdPid.ENGINE_RPM -> copy(rpm = value)
        ObdPid.VEHICLE_SPEED -> copy(speedKph = value)
        ObdPid.THROTTLE -> copy(throttlePct = value)
        ObdPid.FUEL_LEVEL -> copy(fuelLevelPct = value)
        ObdPid.GEAR -> copy(gear = value.toInt())
    }
}
