package com.easternkite.grrdrivelog.overlay

import com.easternkite.grrdrivelog.core.GearSelector
import com.easternkite.grrdrivelog.core.MAX_GEAR
import kotlin.math.roundToInt

private const val EN_DASH: String = "\u2013"

/**
 * Formats speed in km/h as a rounded, zero-padded three-digit string (`"042"`, `"007"`, `"092"`).
 * Negative or non-finite values clamp to `"000"`.
 */
public fun formatSpeedKph(speedKph: Double): String {
    val value = if (speedKph.isFinite()) speedKph.coerceAtLeast(0.0).roundToInt() else 0
    return value.toString().padStart(3, '0')
}

/**
 * Formats engine speed with thousands commas (`"2,450"`, `"850"`), or an en dash (`"–"`) when
 * [rpm] is `null` or non-finite.
 */
public fun formatRpm(rpm: Double?): String {
    if (rpm == null || !rpm.isFinite()) return EN_DASH
    val digits = rpm.coerceAtLeast(0.0).roundToInt().toString()
    if (digits.length <= 3) return digits
    return buildString(digits.length + (digits.length - 1) / 3) {
        val firstGroup = digits.length % 3
        for (i in digits.indices) {
            if (i > 0 && (i - firstGroup) % 3 == 0) append(',')
            append(digits[i])
        }
    }
}

/**
 * Formats steering wheel angle in degrees (`"+124°"`, `"-8°"`, `"0°"`), or an en dash (`"–"`) when
 * [degrees] is `null` or non-finite.
 */
public fun formatSteeringDegrees(degrees: Double?): String {
    if (degrees == null || !degrees.isFinite()) return EN_DASH
    val rounded = degrees.roundToInt()
    return when {
        rounded > 0 -> "+$rounded°"
        rounded < 0 -> "$rounded°"
        else -> "0°"
    }
}

/**
 * Formats a percentage in `0..100` as a rounded integer (`"42"`), or an en dash (`"–"`) when
 * [value] is `null` or non-finite.
 */
public fun formatPercent(value: Double?): String {
    if (value == null || !value.isFinite()) return EN_DASH
    return value.coerceIn(0.0, 100.0).roundToInt().toString()
}

/**
 * Formats a transmission gear for the HUD: `0` (the `01A4` byte for neutral or park) as `"N"`, a
 * forward gear as its number (`"1"`–`"10"`), and an en dash (`"–"`) when [gear] is `null` or outside
 * the range a gearbox reports.
 */
public fun formatGear(gear: Int?): String = when {
    gear == null || gear < 0 || gear > MAX_GEAR -> EN_DASH
    gear == 0 -> "N"
    else -> gear.toString()
}

/**
 * Formats the HUD gear chip from a log sample: the selector label (`P`, `R`, `N`, `D3`, `M2`) when the
 * log carries one, otherwise the `01A4` gear through [formatGear], otherwise an en dash.
 *
 * A label the car cannot report (a hand-edited log, a newer writer) is ignored the same way an
 * out-of-range gear byte is: the chip shows what it can prove instead of copying the file.
 */
public fun formatGearSelector(selector: String?, gear: Int?): String {
    val parsed = GearSelector.fromLabel(selector)
    return parsed?.label ?: formatGear(gear)
}

/**
 * Formats a track distance for the HUD footer: two decimals of a kilometre at or above 1000 m
 * (`"1.24 km"`), whole metres below it (`"820 m"`), and an en dash for a missing value.
 */
public fun formatDistanceKm(meters: Double): String {
    if (!meters.isFinite() || meters < 0.0) return EN_DASH
    if (meters < 1_000.0) return "${meters.roundToInt()} m"
    val hundredths = (meters / 10.0).roundToInt()
    val whole = hundredths / 100
    val fraction = hundredths % 100
    return "$whole.${fraction.toString().padStart(2, '0')} km"
}

/**
 * Formats elapsed time in milliseconds as `"mm:ss"` under one hour and `"h:mm:ss"` at or above
 * one hour. Negative values clamp to `"00:00"`.
 */
public fun formatElapsed(elapsedMs: Long): String {
    val totalSeconds = elapsedMs.coerceAtLeast(0L) / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    val mm = minutes.toString().padStart(2, '0')
    val ss = seconds.toString().padStart(2, '0')
    return if (hours > 0L) "$hours:$mm:$ss" else "$mm:$ss"
}
