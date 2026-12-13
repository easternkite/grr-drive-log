package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveStats
import kotlin.math.roundToLong
import run.thespot.weft.live.LiveActivity
import run.thespot.weft.live.LiveActivityPlugin
import run.thespot.weft.live.LiveActivityStatus

/**
 * Sends the current recording state to Weft's platform-neutral live-activity capability.
 *
 * A recording has **one** ongoing notification, and this class is only allowed to be it where the host has
 * no foreground service of its own. On Android `DriveSessionService` must post a foreground notification
 * anyway, and that notification already renders the same [DriveStatus] — so a live activity beside it is a
 * second notification saying the same sentence. On 2026-12-13 the phone ended up with three: the service's
 * `주행 기록 중`, and two `주행 기록 중 · Grandeur IG` activities left behind by earlier sessions. The
 * duplicates were a policy hole in two places:
 *
 * - a session that started while another activity was live **replaced** the tracked activity without
 *   ending it ([onRecorderSnapshot]), so the old notification stayed Active for good;
 * - [onFinished] only ended an activity it still tracked, so the one just replaced could never be ended.
 *
 * Both are closed here: a replacement ends its predecessor first, a finish ends the session's activity by
 * its own id whether or not it is the tracked one, and [hosted] keeps the live activity out of a recording
 * that already has a foreground notification. A host that does use live activities (no foreground service)
 * gets exactly one at a time.
 */
public class DriveLiveActivityPresenter(
    private val liveActivity: LiveActivityPlugin? = null,
    private val time: TimeSource,
    private val vehicleName: () -> String,
    private val minUpdateIntervalMillis: Long = 2_500L,
    /**
     * True while a foreground service is hosting the status.
     *
     * The service's notification is mandatory on Android, so while it stands this presenter stays silent
     * and ends anything it had posted — two notifications for one drive is what the driver reported.
     */
    private val hosted: () -> Boolean = { false },
    /** Where a failure goes when the platform refuses a post or an end; the black box, normally. */
    private val recordDiag: (String, String?) -> Unit = { _, _ -> },
) {
    private var activeActivity: LiveActivity? = null
    private var lastUpdateAtMillis: Long? = null
    private val suppressedSessionIds: MutableSet<String> = mutableSetOf()

    /** Starts or refreshes the activity for an active recorder snapshot. */
    public suspend fun onRecorderSnapshot(snapshot: RecorderSnapshot) {
        try {
            val plugin = liveActivity ?: return
            val session = snapshot.session ?: return
            if (hosted()) {
                // The foreground notification is this recording's one ongoing surface. Anything this
                // presenter posted earlier is a duplicate now and is ended, not merely forgotten.
                endTracked(plugin, reason = "hosted")
                return
            }
            val activityId = "drive-${session.id}"
            val current = activeActivity

            if (current == null || current.id != activityId) {
                if (session.id in suppressedSessionIds) return
                // A new session does not inherit the last one's notification: end it first, or the shade
                // keeps a drive that finished hours ago.
                if (current != null) endTracked(plugin, reason = "replaced")

                val activity = LiveActivity(
                    id = activityId,
                    title = "주행 기록 중 · ${safeVehicleName()}",
                    subtitle = "0.0 km · 대기 중",
                    status = LiveActivityStatus.Active,
                    startedAtEpochMillis = session.startedAtMillis,
                )
                if (runCatching { plugin.start(activity) }.isSuccess) {
                    activeActivity = activity
                    lastUpdateAtMillis = time.nowMillis()
                } else {
                    suppressedSessionIds += session.id
                    recordDiag("live:start_failed", activityId)
                }
                return
            }

            val now = time.nowMillis()
            val lastUpdate = lastUpdateAtMillis ?: now
            if (now - lastUpdate < minUpdateIntervalMillis) return

            val updated = current.copy(
                subtitle = "${formatDistance(session.distanceMeters)} · ${formatSpeed(session.speedKph)}",
            )
            runCatching { plugin.update(updated) }
            activeActivity = updated
            lastUpdateAtMillis = now
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Throwable) {
            // Live-activity failures must not escape into the recording lifecycle.
        }
    }

    /** Marks a posted activity as completed or cancelled after the recorder finishes. */
    public suspend fun onFinished(finished: FinishedSession) {
        val sessionId = finished.id
        val activityId = "drive-$sessionId"
        try {
            val plugin = liveActivity ?: return
            // Only an activity this presenter is showing is ended here: the predecessor of a replacement
            // was already ended when it was replaced, and a notification a previous process left behind is
            // removed by the host's channel sweep. Ending an id with no live notification would make the
            // platform throw `invalidState` on every ordinary stop.
            val tracked = activeActivity?.takeIf { it.id == activityId } ?: return
            val terminal = tracked.copy(
                subtitle = if (finished.saved) {
                    "${formatDistance(finished.stats)} · 저장 완료"
                } else {
                    "저장하지 않고 종료"
                },
                status = if (finished.saved) LiveActivityStatus.Completed else LiveActivityStatus.Cancelled,
            )
            // A completed activity is re-posted as "저장 완료", a discarded one is removed. A failed end is
            // reported rather than swallowed: a silent failure here is how the leftovers stayed.
            if (runCatching { plugin.end(terminal) }.isFailure) {
                recordDiag("live:end_failed", activityId)
            }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Throwable) {
            // Ending an activity is best-effort; it must never change the recorder result.
        } finally {
            if (activeActivity?.id == activityId) {
                activeActivity = null
                lastUpdateAtMillis = null
            }
            suppressedSessionIds -= sessionId
        }
    }

    /**
     * Ends whatever this presenter is showing, as cancelled.
     *
     * The platform refuses `end` for an activity whose notification is not active (`invalidState`), which is
     * the normal answer for a notification the user already dismissed — so the failure is reported to the
     * black box and not treated as a problem of its own.
     */
    private suspend fun endTracked(plugin: LiveActivityPlugin, reason: String) {
        val current = activeActivity ?: return
        val terminal = current.copy(status = LiveActivityStatus.Cancelled, subtitle = "기록하지 않고 종료")
        if (runCatching { plugin.end(terminal) }.isFailure) {
            recordDiag("live:end_failed", "${current.id} ($reason)")
        }
        activeActivity = null
        lastUpdateAtMillis = null
    }

    private fun safeVehicleName(): String {
        val limited = vehicleName().trim().ifBlank { "차량" }.take(24)
        val lastCode = limited.lastOrNull()?.code
        return if (lastCode != null && lastCode in 0xD800..0xDBFF) limited.dropLast(1) else limited
    }

    private fun formatDistance(stats: DriveStats): String = formatDistance(stats.distanceMeters)

    private fun formatDistance(distanceMeters: Double): String {
        val roundedMeters = distanceMeters.coerceAtLeast(0.0).roundToLong()
        val tenthsOfKilometre = roundedMeters / 100L +
            if (roundedMeters % 100L >= 50L) 1L else 0L
        return "${tenthsOfKilometre / 10L}.${tenthsOfKilometre % 10L} km"
    }

    private fun formatSpeed(speedKph: Double?): String =
        speedKph?.let { "${it.roundToLong()} km/h" } ?: "대기 중"
}
