package com.easternkite.grrdrivelog.android

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * The ten-minute wake-up that gets a recording going again after the platform stopped it.
 *
 * A foreground service with a wake lock is the app's whole defence while a drive records, and on
 * 2026-12-12 it was not enough: the process stopped at 736 s — three writers in the same 0.256 s — and
 * nothing recorded the remaining 2 h 12 min, because the only thing that could start it again was the
 * driver opening the app. The session can be kept alive only from inside the process, so the app buys an
 * outside wake-up: while a session is open, one alarm is armed for ten minutes out. When it fires the
 * process comes back, [GrrApplication] closes the log the dead process left open at its last heartbeat,
 * and [DriveSessionWakeReceiver] asks for the service — which, if the car is still linked, continues the
 * drive as a new segment. Worst case the drive loses ten minutes instead of the rest of the trip.
 *
 * It is one alarm at a time, replaced on every arm, cancelled when the session ends: no session, no
 * alarm, no wake-ups.
 *
 * Exact alarms are used when the platform allows them ([AlarmManager.canScheduleExactAlarms]); otherwise
 * the inexact `setAndAllowWhileIdle` is armed, which may arrive a few minutes late and is still bounded
 * by Doze's once-per-window allowance. The app does not declare `USE_EXACT_ALARM`: that permission is
 * for alarm-clock and calendar apps under Play policy, and this is neither.
 */
internal object DriveSessionAlarm {
    private const val TAG = "DriveSessionAlarm"

    /** How long a drive may go unrecorded if the process is stopped; see the class comment. */
    const val INTERVAL_MILLIS: Long = 10L * 60L * 1_000L

    /** One id for the one alarm, so a re-arm replaces the pending wake-up instead of adding another. */
    private const val REQUEST_CODE = 4024

    /**
     * Arms (or re-arms) the wake-up ten minutes from now; never throws.
     *
     * The exact-alarm call is only reached when the platform says it is allowed
     * ([AlarmManager.canScheduleExactAlarms]), so lint's `MissingPermission` note for it is suppressed rather
     * than answered with a permission the app does not want: `USE_EXACT_ALARM` is for alarm-clock apps under
     * Play policy, and declaring `SCHEDULE_EXACT_ALARM` would put a settings toggle in front of the driver
     * for a wake-up that has an inexact fallback. The suppression names `MissingPermission` because that is
     * the id lint reports for this call (`ScheduleExactAlarm` is not raised on this version).
     */
    @SuppressLint("MissingPermission")
    fun schedule(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val atMillis = System.currentTimeMillis() + INTERVAL_MILLIS
        val pending = pendingIntent(context)
        val armed = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !manager.canScheduleExactAlarms()) {
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
            } else {
                // An exact alarm is also what Android 12+ counts as a background foreground-service start
                // exemption, which is why the receiver can bring the service up without the app visible.
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pending)
            }
        }
        armed.onFailure { error -> Log.w(TAG, "wake-up not armed", error) }
    }

    /** Drops the wake-up; safe to call when none is armed. */
    fun cancel(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        runCatching { manager.cancel(pendingIntent(context)) }
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, DriveSessionWakeReceiver::class.java).setAction(DriveSessionWakeReceiver.ACTION_REARM),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
