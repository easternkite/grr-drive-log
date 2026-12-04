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
 * - **Brake switch** (`7A0` BCM → `7A8`, command `22B008`): bit `0x10` of byte `[8]` (other bits
 *   carry unrelated body signals).
 *   - Released capture: `B0 08 04 11 0C 40 00 88 00 00 AA AA` → `false`.
 *   - Pressed capture: `B0 08 04 11 0C 40 00 88 10 00 AA AA` → `true`.
 * - **Accelerator pedal** (`7E0` engine ECU → `7E8`, command `014A`): byte `[1]` (`[0]` is the
 *   echoed `0x4A` PID byte). Idle reads `0x25` (14.5%), pressed reads `0x2E` (18.0%), normalized
 *   over `[0x25, 0xFF]` into `0.0..100.0 %`.
 */
public object HyundaiUdsTelemetry {
    public const val STEERING_HEADER: String = "7D4" // MDPS
    public const val STEERING_RESPONDER: String = "7DC"
    public const val STEERING_COMMAND: String = "220101"

    public const val BRAKE_HEADER: String = "7A0" // BCM
    public const val BRAKE_RESPONDER: String = "7A8"
    public const val BRAKE_COMMAND: String = "22B008"

    public const val PEDAL_HEADER: String = "7E0" // engine ECU
    public const val PEDAL_RESPONDER: String = "7E8"
    public const val PEDAL_COMMAND: String = "014A"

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

    private const val PEDAL_RAW_BYTE_INDEX: Int = 1
    private const val PEDAL_IDLE_RAW: Int = 0x25
    private const val PEDAL_MAX_RAW: Int = 0xFF
}
