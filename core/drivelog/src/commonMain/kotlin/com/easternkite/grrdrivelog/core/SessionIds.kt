package com.easternkite.grrdrivelog.core

import kotlin.random.Random

/**
 * Stable, sortable session id: `20261202T063000-4f2a`.
 *
 * The timestamp prefix keeps the on-disk files and the JSON list in chronological order, and the
 * random suffix keeps two sessions started in the same second apart. The stamp is UTC so a log keeps
 * its identity when it is opened on a PC in another time zone.
 */
public fun newSessionId(startedAtMillis: Long, random: Random = Random.Default): String {
    val stamp = utcStamp(startedAtMillis)
    val suffix = random.nextInt(0x10000).toString(16).padStart(4, '0')
    return "$stamp-$suffix"
}

/** Formats [epochMillis] as `yyyyMMdd'T'HHmmss` in UTC. */
public fun utcStamp(epochMillis: Long): String {
    val seconds = epochMillis.floorDiv(1000L)
    val days = seconds.floorDiv(86_400L)
    val secondsOfDay = seconds.mod(86_400L)
    val (year, month, day) = civilFromDays(days)
    val hour = secondsOfDay / 3600L
    val minute = (secondsOfDay % 3600L) / 60L
    val second = secondsOfDay % 60L
    return buildString {
        append(year.toString().padStart(4, '0'))
        append(month.toString().padStart(2, '0'))
        append(day.toString().padStart(2, '0'))
        append('T')
        append(hour.toString().padStart(2, '0'))
        append(minute.toString().padStart(2, '0'))
        append(second.toString().padStart(2, '0'))
    }
}

/** Days since 1970-01-01 to a proleptic Gregorian civil date (Howard Hinnant's algorithm). */
public fun civilFromDays(daysSinceEpoch: Long): Triple<Long, Long, Long> {
    val z = daysSinceEpoch + 719_468
    val era = (if (z >= 0) z else z - 146_096) / 146_097
    val dayOfEra = z - era * 146_097
    val yearOfEra = (dayOfEra - dayOfEra / 1460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
    val year = yearOfEra + era * 400
    val dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
    val mp = (5 * dayOfYear + 2) / 153
    val day = dayOfYear - (153 * mp + 2) / 5 + 1
    val month = if (mp < 10) mp + 3 else mp - 9
    return Triple(if (month <= 2) year + 1 else year, month, day)
}
