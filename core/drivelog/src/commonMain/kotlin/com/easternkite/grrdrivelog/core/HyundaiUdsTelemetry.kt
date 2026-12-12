package com.easternkite.grrdrivelog.core

/**
 * Decodes Hyundai/Kia Grandeur IG live UDS and OBD-II pedal/chassis responses verified against
 * in-car captures on 2026-12-04.
 *
 * All byte indices below are offsets into the payload returned by [UdsProbeProtocol.payloadBytes]
 * (service byte removed, echoed identifier bytes retained):
 *
 * - **Steering angle** (`7D4` MDPS → `7DC`, command `220101`): bytes `[4, 5]` as a little-endian
 *   signed 16-bit integer scaled by `0.1°`.
 *   - Straight ahead capture: `01 01 8C 92 02 00 19 00 00 00 00 00 00 10 10 0E 01 00 00` →
 *     `0x0002` = `+0.2°`.
 *   - Left 1/4-turn capture: `01 01 8D 93 E9 FD 18 FF 70 31 00 00 00 10 10 0E 01 00 00` →
 *     `0xFDE9` = `-53.5°`.
 * - **Brake switch and analog brake pressure** (`7D1` ABS → `7D9`, command `22C101`): bit `0x04`
 *   of byte `[21]` is the pedal switch, and bytes `[34]`/`[35]` carry the hydraulic pressure, the
 *   primary channel followed one count behind by the secondary. Verified against four in-car
 *   comparison scans on 2026-12-06:
 *   - Released: `… FF 00 30 F4 00 00 00 00 FF 80 5F 07 EC 07 F3 00 00 FF …` → switch off, `00 00`.
 *     (The pressured pass of that same scan already had the switch at `0x34` while the pressure bytes
 *     were still `00 00`; the switch tells the pedal is touched, the pressure how hard.)
 *   - Light press: `… 34 F0 … 07 F1 07 F4 05 02 FF …` → switch on, `05 02` (5).
 *   - Medium press: `… 34 F4 … 07 F1 07 F5 21 1F FF …` → switch on, `21 1F` (33).
 *   - Hard press: `… 34 F4 … 07 EF 07 F2 2D 2B FF …` → switch on, `2D 2B` (45).
 *   One query therefore yields both the switch and a 0–100 % pressure, which removed the
 *   `7A0 22B008` brake poll and the header switch it cost every round.
 * - **Brake switch, body controller** (`7A0` BCM → `7A8`, command `22B008`): bit `0x10` of byte `[8]`
 *   (other bits carry unrelated body signals). No longer polled live; kept for probe reports.
 *   - Released capture: `B0 08 04 11 0C 40 00 88 00 00 AA AA` → `false`.
 *   - Pressed capture: `B0 08 04 11 0C 40 00 88 10 00 AA AA` → `true`.
 * - **Accelerator pedal** (`7E0` engine ECU → `7E8`, command `014A`): byte `[1]` (`[0]` is the
 *   echoed `0x4A` PID byte). Idle reads `0x25` (14.5%), pressed reads `0x2E` (18.0%), normalized
 *   over `[0x25, 0xFF]` into `0.0..100.0 %`.
 * - **Transmission selector and gear** (`7E1` TCM → `7E9`, command `2201A0`): a 47-byte block whose
 *   selector byte `[24]`, range byte `[26]` and mode byte `[27]` carry the lever position; see
 *   [gearSelectorOf]. The reference car reports `P` (`[24]=00`, `[26]=F0`), `N` (`[24]=00`,
 *   `[26]=F1`), `R` (`[23]=0E`, `[24]=0E`, `[26]=F1`) and `D1`–`D8`/`M1`–`M8` (`[24]=01..08`,
 *   `[26]=F1`, bit `0x01` of `[27]` selecting the manual gate).
 */
/**
 * One `7D1 22C101` brake answer: the pedal switch plus the analog hydraulic pressure.
 *
 * [pressureRaw] is the raw byte the ABS controller reports (45 at the hardest captured press) and
 * [pressurePercent] is that value normalized to `0..100 %`.
 */
public data class BrakeReading(
    public val pressed: Boolean,
    public val pressureRaw: Int,
    public val pressurePercent: Double,
)

public object HyundaiUdsTelemetry {
    public const val STEERING_HEADER: String = "7D4" // MDPS
    public const val STEERING_RESPONDER: String = "7DC"
    public const val STEERING_COMMAND: String = "220101"

    public const val BRAKE_HEADER: String = "7A0" // BCM
    public const val BRAKE_RESPONDER: String = "7A8"
    public const val BRAKE_COMMAND: String = "22B008"

    /** ABS block that answers the pedal switch and the analog brake line in one response. */
    public const val BRAKE_STATUS_HEADER: String = "7D1"
    public const val BRAKE_STATUS_RESPONDER: String = "7D9"
    public const val BRAKE_STATUS_COMMAND: String = "22C101"

    public const val PEDAL_HEADER: String = "7E0" // engine ECU
    public const val PEDAL_RESPONDER: String = "7E8"
    public const val PEDAL_COMMAND: String = "014A"

    /** Transmission control module that answers the selector block, and its response address. */
    public const val SELECTOR_HEADER: String = "7E1"
    public const val SELECTOR_RESPONDER: String = "7E9"
    public const val SELECTOR_COMMAND: String = "2201A0"

    /**
     * Decodes the steering wheel angle in degrees from a `220101` response (little-endian signed
     * int16 at payload indices 4..5, × 0.1°), or `null` if the response is negative or too short.
     */
    public fun steeringAngleDeg(rawResponse: String): Double? {
        val payload = UdsProbeProtocol.payloadBytes(rawResponse, STEERING_COMMAND) ?: return null
        if (payload.size <= STEERING_HIGH_BYTE_INDEX) return null
        val unsigned = (payload[STEERING_HIGH_BYTE_INDEX] shl 8) or payload[STEERING_LOW_BYTE_INDEX]
        val signed = if (unsigned >= SIGNED_16_SIGN_BIT) unsigned - SIGNED_16_MODULUS else unsigned
        return signed * STEERING_SCALE_DEG
    }

    /**
     * Decodes the brake pedal switch from a `22B008` response (bit `0x10` of payload index 8),
     * or `null` if the response is negative or shorter than 9 bytes.
     */
    public fun brakePressed(rawResponse: String): Boolean? {
        val payload = UdsProbeProtocol.payloadBytes(rawResponse, BRAKE_COMMAND) ?: return null
        val flags = payload.getOrNull(BRAKE_FLAGS_BYTE_INDEX) ?: return null
        return (flags and BRAKE_PRESSED_BIT_MASK) != 0
    }

    /**
     * Decodes the pedal switch and the analog brake pressure from a `7D1 22C101` response.
     *
     * The switch is bit `0x04` of payload index [BRAKE_SWITCH_BYTE_INDEX]; the pressure is
     * [BRAKE_PRESSURE_BYTE_INDEX] normalized against [BRAKE_PRESSURE_FULL_SCALE_RAW] (45, the
     * hardest press captured on the reference car) into `0.0..100.0 %`. The byte after it is the
     * same channel one sample behind, so reading it too would only add a count of lag. Returns
     * `null` for a negative response or a payload too short to hold the pressure byte.
     */
    public fun brakeReading(rawResponse: String): BrakeReading? {
        val payload = UdsProbeProtocol.payloadBytes(rawResponse, BRAKE_STATUS_COMMAND) ?: return null
        val switchByte = payload.getOrNull(BRAKE_SWITCH_BYTE_INDEX) ?: return null
        val primary = payload.getOrNull(BRAKE_PRESSURE_BYTE_INDEX) ?: return null
        return BrakeReading(
            pressed = (switchByte and BRAKE_SWITCH_BIT_MASK) != 0,
            pressureRaw = primary,
            pressurePercent = (primary * 100.0 / BRAKE_PRESSURE_FULL_SCALE_RAW).coerceIn(0.0, 100.0),
        )
    }

    /** Just the pedal switch from a `7D1 22C101` response, or `null` when it does not parse. */
    public fun brakeSwitchPressed(rawResponse: String): Boolean? = brakeReading(rawResponse)?.pressed

    /** Just the analog brake pressure (`0.0..100.0 %`) from a `7D1 22C101` response. */
    public fun brakePressurePercent(rawResponse: String): Double? = brakeReading(rawResponse)?.pressurePercent

    /**
     * Decodes the selector position and the current gear from a `7E1 2201A0` response, or `null`
     * when the answer is negative, too short, or carries a pattern the reference car never showed.
     */
    public fun gearSelector(rawResponse: String): GearSelector? {
        val payload = UdsProbeProtocol.payloadBytes(rawResponse, SELECTOR_COMMAND) ?: return null
        return gearSelectorOf(payload)
    }

    /**
     * Reads the selector out of an already assembled `2201A0` payload (`01 A0` echo retained, service
     * byte removed), or `null` when the bytes are short or do not match a known pattern.
     *
     * The rules are the ones the in-car captures of the 2017 Grandeur IG pin down:
     *
     * - `[24] == 0x0E` → `R` (the same value repeats at `[23]` when reverse is engaged)
     * - `[24]` in `0x01..0x08` → `D{n}`, or `M{n}` when bit `0x01` of `[27]` is set
     * - `[24] == 0x00 && [26] == 0xF0` → `P`
     * - `[24] == 0x00 && [26] == 0xF1` → `N`
     *
     * Anything else (`[24]` at `0x09..0x0D`, an unknown `[26]` under a zero selector byte, a payload
     * that stops before `[27]`) is left `null` rather than guessed at: a torn or non-conforming block
     * must not print a gear the car is not in.
     */
    public fun gearSelectorOf(payload: List<Int>): GearSelector? {
        if (payload.size <= SELECTOR_MODE_BYTE_INDEX) return null
        val selector = payload[SELECTOR_BYTE_INDEX]
        if (selector == REVERSE_SELECTOR_BYTE) return GearSelector(GearRange.REVERSE)
        if (selector in 1..MAX_SELECTOR_GEAR) {
            val manual = (payload[SELECTOR_MODE_BYTE_INDEX] and MANUAL_MODE_BIT_MASK) != 0
            return GearSelector(if (manual) GearRange.MANUAL else GearRange.DRIVE, selector)
        }
        if (selector != NEUTRAL_OR_PARK_SELECTOR_BYTE) return null
        return when (payload[SELECTOR_RANGE_BYTE_INDEX]) {
            PARK_RANGE_BYTE -> GearSelector(GearRange.PARK)
            NEUTRAL_RANGE_BYTE -> GearSelector(GearRange.NEUTRAL)
            else -> null
        }
    }

    /**
     * Decodes the raw accelerator pedal byte from a `014A` response (payload index 1, after the
     * echoed `0x4A` PID byte), or `null` if the response is negative or too short.
     */
    public fun acceleratorRaw(rawResponse: String): Int? {
        val payload = UdsProbeProtocol.payloadBytes(rawResponse, PEDAL_COMMAND) ?: return null
        return payload.getOrNull(PEDAL_RAW_BYTE_INDEX)
    }

    /**
     * Normalizes [acceleratorRaw] against the Grandeur IG resting offset (`0x25` → `0%`,
     * `0xFF` → `100%`), returning `null` if the response does not contain a valid `014A` answer.
     */
    public fun acceleratorPercent(rawResponse: String): Double? {
        val raw = acceleratorRaw(rawResponse) ?: return null
        return ((raw - PEDAL_IDLE_RAW).coerceAtLeast(0) * 100.0 / (PEDAL_MAX_RAW - PEDAL_IDLE_RAW))
            .coerceIn(0.0, 100.0)
    }

    private const val STEERING_LOW_BYTE_INDEX: Int = 4
    private const val STEERING_HIGH_BYTE_INDEX: Int = 5
    private const val STEERING_SCALE_DEG: Double = 0.1
    private const val SIGNED_16_SIGN_BIT: Int = 0x8000
    private const val SIGNED_16_MODULUS: Int = 0x10000

    private const val BRAKE_FLAGS_BYTE_INDEX: Int = 8
    private const val BRAKE_PRESSED_BIT_MASK: Int = 0x10

    private const val BRAKE_SWITCH_BYTE_INDEX: Int = 21
    private const val BRAKE_SWITCH_BIT_MASK: Int = 0x04
    private const val BRAKE_PRESSURE_BYTE_INDEX: Int = 34

    /** Raw count of the hardest brake press captured on 2026-12-06 (`2D 2B` ⇒ 45). */
    private const val BRAKE_PRESSURE_FULL_SCALE_RAW: Double = 45.0

    private const val SELECTOR_BYTE_INDEX: Int = 24
    private const val SELECTOR_RANGE_BYTE_INDEX: Int = 26
    private const val SELECTOR_MODE_BYTE_INDEX: Int = 27
    private const val REVERSE_SELECTOR_BYTE: Int = 0x0E
    private const val NEUTRAL_OR_PARK_SELECTOR_BYTE: Int = 0x00
    private const val PARK_RANGE_BYTE: Int = 0xF0
    private const val NEUTRAL_RANGE_BYTE: Int = 0xF1
    private const val MANUAL_MODE_BIT_MASK: Int = 0x01

    private const val PEDAL_RAW_BYTE_INDEX: Int = 1
    private const val PEDAL_IDLE_RAW: Int = 0x25
    private const val PEDAL_MAX_RAW: Int = 0xFF
}
