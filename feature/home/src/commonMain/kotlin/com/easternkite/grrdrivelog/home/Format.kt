package com.easternkite.grrdrivelog.home

import com.easternkite.grrdrivelog.core.civilFromDays
import kotlin.math.roundToInt

/** `1:02:33` or `02:33` for a duration under an hour. */
public fun formatDuration(millis: Long): String {
    val totalSeconds = (millis.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) {
        "$hours:${minutes.pad()}:${seconds.pad()}"
    } else {
        "${minutes.pad()}:${seconds.pad()}"
    }
}

/** `12.3 km`, or `840 m` below one kilometre. */
public fun formatDistance(meters: Double): String =
    if (meters >= 1_000.0) {
        val kilometres = meters / 1_000.0
        val rounded = (kilometres * 10).roundToInt() / 10.0
        "${rounded} km"
    } else {
        "${meters.roundToInt()} m"
    }

/** Whole km/h; the HUD shows speed as a plain integer. */
public fun formatSpeed(kph: Double?): String = (kph ?: 0.0).coerceAtLeast(0.0).roundToInt().toString()

/** Zero-padded speed for the big readout: `042`. */
public fun formatSpeedReadout(kph: Double?): String = formatSpeed(kph).padStart(3, '0')

/** `12.4 MB` for a byte count, in the megabytes the retention policy counts in. */
public fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val mebibytes = safe / (1024.0 * 1024.0)
    return when {
        mebibytes >= 1.0 -> "${(mebibytes * 10).roundToInt() / 10.0} MB"
        safe >= 1024L -> "${safe / 1024L} KB"
        else -> "$safe B"
    }
}

/** `12/02 15:30` in the device's local time, using [offsetMillis] from UTC. */
public fun formatLocalStamp(epochMillis: Long, offsetMillis: Long): String {
    val local = epochMillis + offsetMillis
    val seconds = local.floorDiv(1000L)
    val days = seconds.floorDiv(86_400L)
    val secondsOfDay = seconds.mod(86_400L)
    val (_, month, day) = civilFromDays(days)
    val hour = secondsOfDay / 3600L
    val minute = (secondsOfDay % 3600L) / 60L
    return "${month.pad()}/${day.pad()} ${hour.pad()}:${minute.pad()}"
}

/** `2026.12.02 (수)` — weekday is computed from the day count, not the device locale. */
public fun formatSessionDate(epochMillis: Long, offsetMillis: Long): String {
    val local = epochMillis + offsetMillis
    val days = local.floorDiv(86_400_000L)
    val (year, month, day) = civilFromDays(days)
    val weekday = WEEKDAYS[days.mod(7L).toInt()]
    return "$year.${month.pad()}.${day.pad()} ($weekday)"
}

private val WEEKDAYS = listOf("목", "금", "토", "일", "월", "화", "수")

private fun Long.pad(): String = toString().padStart(2, '0')
