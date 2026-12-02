package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveStats
import kotlin.math.roundToLong
import run.thespot.weft.live.LiveActivity
import run.thespot.weft.live.LiveActivityPlugin
import run.thespot.weft.live.LiveActivityStatus

/** Sends the current recording state to Weft's platform-neutral live-activity capability. */
public class DriveLiveActivityPresenter(
    private val liveActivity: LiveActivityPlugin? = null,
    private val time: TimeSource,
    private val vehicleName: () -> String,
    private val minUpdateIntervalMillis: Long = 2_500L,
) {
    private var activeActivity: LiveActivity? = null
    private var lastUpdateAtMillis: Long? = null
    private val suppressedSessionIds: MutableSet<String> = mutableSetOf()

    /** Starts or refreshes the activity for an active recorder snapshot. */
    public suspend fun onRecorderSnapshot(snapshot: RecorderSnapshot) {
        try {
            val plugin = liveActivity ?: return
            val session = snapshot.session ?: return
            val activityId = "drive-${session.id}"
            val current = activeActivity

            if (current == null || current.id != activityId) {
                if (session.id in suppressedSessionIds) return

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
            val current = activeActivity
            if (current == null || current.id != activityId) return

            val terminal = current.copy(
                subtitle = if (finished.saved) {
                    "${formatDistance(finished.stats)} · 저장 완료"
                } else {
                    "저장하지 않고 종료"
                },
                status = if (finished.saved) LiveActivityStatus.Completed else LiveActivityStatus.Cancelled,
            )
            runCatching { plugin.end(terminal) }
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
