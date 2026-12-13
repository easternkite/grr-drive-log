package com.easternkite.grrdrivelog.android

import android.app.NotificationManager
import android.content.Context
import android.util.Log

/**
 * Removes live-activity notifications this app left behind in a previous run.
 *
 * A live activity is an ordinary notification as far as the platform is concerned: it survives the process
 * that posted it. The presenter that posted one is configured to end what it shows, but it cannot end what
 * it does not remember — and on 2026-12-13 the shade kept two `주행 기록 중 · Grandeur IG` notifications
 * from sessions that had already finished, beside the foreground service's own. The presenter also no
 * longer posts a live activity while the service hosts the status, so every leftover is now stale by
 * definition.
 *
 * The sweep is keyed on the app's own channel rather than on an id list: the channel is the app's promise
 * about what those notifications are, and a stale id from two releases ago is exactly the one no in-memory
 * list would name. It runs once at process start, before any recording can start.
 */
internal object LiveActivityCleanup {
    /** The channel [GrrAppModule.liveActivityPlatform] posts its activities on. */
    const val CHANNEL_ID: String = "grr_drive_live"

    /**
     * Cancels every active notification on [CHANNEL_ID] and returns how many it removed.
     *
     * Called from the application's start, where it is a migration for the notifications a previous
     * version left in the shade; the value is logged for the record and never blocks startup.
     */
    fun cancelAll(context: Context): Int {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return 0
        var cancelled = 0
        val active = runCatching { manager.activeNotifications }.getOrNull().orEmpty()
        for (entry in active) {
            if (entry.notification.channelId != CHANNEL_ID) continue
            val removed = runCatching { manager.cancel(entry.tag, entry.id) }.isSuccess
            if (removed) cancelled += 1
        }
        if (cancelled > 0) Log.i("LiveActivityCleanup", "cancelled $cancelled stale live activity notification(s)")
        return cancelled
    }
}
