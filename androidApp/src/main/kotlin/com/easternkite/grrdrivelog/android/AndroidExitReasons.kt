package com.easternkite.grrdrivelog.android

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.easternkite.grrdrivelog.core.ExitDiag

/**
 * Reads the platform's own record of how the previous process died.
 *
 * Every process death in this app's history reads the same way in a log — `stopCause: process_lost`,
 * which is the app's own word for "the file never got its end time". Whether the OS killed it for
 * memory, the watchdog killed it for an ANR, the freezer ended it, or it took a signal was never
 * knowable from the app's side, because the app was not there to write it down.
 *
 * `ActivityManager.getHistoricalProcessExitReasons` (API 30+) is exactly that record, kept by the
 * system: reason, sub-reason, status, the platform's description, the reaping instant and the memory the
 * process held. [com.easternkite.grrdrivelog.recording.SessionRecovery] asks for it when it closes the
 * session a dead process left open, and the answer lands in `diag.exit` of the recovered file.
 *
 * The lookup is bounded to the session window on purpose: a phone keeps the last few exits, and the
 * newest one may belong to a process that never recorded anything. A record stamped inside
 * `[startedAtMillis, endedAtMillis + slack]` is the process that wrote this session; anything else is
 * somebody else's exit.
 */
internal object AndroidExitReasons {
    /**
     * The exit record of the process that wrote a session that ran between these instants, or `null`.
     *
     * Never throws: the caller is a recovery pass, and a platform refusal must leave the session closed
     * without an exit block rather than end the pass.
     */
    fun between(context: Context, startedAtMillis: Long, endedAtMillis: Long): ExitDiag? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val manager = context.getSystemService(ActivityManager::class.java) ?: return null
        val records = runCatching {
            manager.getHistoricalProcessExitReasons(context.packageName, 0, EXIT_HISTORY_DEPTH)
        }.getOrNull().orEmpty()
        val latest = endedAtMillis + EXIT_MATCH_SLACK_MILLIS
        val record = records
            .filter { info -> info.timestamp in startedAtMillis..latest }
            .maxByOrNull { info -> info.timestamp }
            ?: return null
        return ExitDiag(
            reason = record.reason,
            reasonName = reasonName(record.reason),
            subReason = subReasonOf(record),
            status = runCatching { record.status }.getOrNull(),
            description = record.description?.take(DESCRIPTION_LIMIT),
            timestampMillis = record.timestamp,
            pssKb = pssOf(record),
            rssKb = rssOf(record),
            importance = runCatching { record.importance }.getOrNull(),
        )
    }

    /**
     * `getSubReason()`, read reflectively.
     *
     * The method is public from API 35, but the platform SDK this app compiles against does not
     * declare it, so a direct call does not build. Reflection keeps the field without pinning the
     * build to an SDK that has the symbol: an older platform, or a stub that hides it, answers
     * `null`, which is exactly what "the platform reports no sub-reason" already means in the schema.
     */
    private fun subReasonOf(record: ApplicationExitInfo): Int? {
        if (Build.VERSION.SDK_INT < SUB_REASON_API) return null
        val value = runCatching {
            ApplicationExitInfo::class.java.getMethod("getSubReason").invoke(record) as? Int
        }.getOrNull()
        return value?.takeIf { it != NO_SUB_REASON }
    }

    /** `getPss()` is a `long` on the platform; the log stores kilobytes as an `Int`. */
    @Suppress("DEPRECATION")
    private fun pssOf(record: ApplicationExitInfo): Int? =
        runCatching { record.pss.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt() }.getOrNull()

    @Suppress("DEPRECATION")
    private fun rssOf(record: ApplicationExitInfo): Int? =
        runCatching { record.rss.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt() }.getOrNull()

    /** The platform constant's name, so a reader does not have to own Android's integer table. */
    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "PACKAGE_STATE_CHANGE"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "PACKAGE_UPDATED"
        else -> "UNKNOWN_$reason"
    }

    /** How many recent exits the platform keeps for us to look through. */
    private const val EXIT_HISTORY_DEPTH: Int = 8

    /**
     * How far past the session's end an exit may be stamped.
     *
     * The recovery pass runs in a *later* process, and the end instant it uses is the last heartbeat —
     * the last instant the dead process proved it was alive — so the reaping instant sits seconds to
     * minutes after it, never before it.
     */
    private const val EXIT_MATCH_SLACK_MILLIS: Long = 10L * 60L * 1_000L

    /** The platform's description is one line in a log; anything longer belongs in `dropbox`. */
    private const val DESCRIPTION_LIMIT: Int = 300

    /** `ApplicationExitInfo.getSubReason()` returns this when the platform has none to give. */
    private const val NO_SUB_REASON: Int = 0

    /** First platform version that has `getSubReason()`. */
    private const val SUB_REASON_API: Int = 35
}
