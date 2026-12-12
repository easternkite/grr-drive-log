package com.easternkite.grrdrivelog.recording

import android.content.Context

/**
 * Persists the retention agreement in the app's private SharedPreferences.
 *
 * It is a file of its own rather than a [RecorderSettings] field: this is not a preference the driver
 * tunes, and a settings file that grows a "we may delete your drives" flag invites a screen that
 * clears it. The stored value is the wall-clock instant of the agreement, so a later diagnostic can
 * tell when the first destructive pass was allowed.
 */
public class SharedPreferencesRetentionGuardStore(
    context: Context,
) : RetentionGuardStore {
    private val preferences = context.getSharedPreferences("retention-guard", Context.MODE_PRIVATE)

    override suspend fun acknowledgedAtMillis(): Long? =
        preferences.getLong(KEY_ACKNOWLEDGED_AT_MILLIS, 0L).takeIf { millis -> millis > 0L }

    override suspend fun acknowledge(atMillis: Long) {
        preferences.edit().putLong(KEY_ACKNOWLEDGED_AT_MILLIS, atMillis).apply()
    }

    private companion object {
        const val KEY_ACKNOWLEDGED_AT_MILLIS: String = "acknowledgedAtMillis"
    }
}
