package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.DriveStats
import com.easternkite.grrdrivelog.core.StopCause
import com.easternkite.grrdrivelog.core.stats

/** What a recovery pass did with the session a dead process left behind. */
public data class RecoveredSession(
    public val id: String,
    /** The instant the recovered log now ends at: the marker's last heartbeat. */
    public val endedAtMillis: Long,
    public val stats: DriveStats,
    /** False when the automatic-session rules discarded it, exactly as a normal stop would. */
    public val kept: Boolean,
    public val discardReason: DiscardReason?,
)

/**
 * Closes the drive a killed process left open.
 *
 * A process death (OEM power management, a crash, the task being swiped away) leaves the last
 * checkpoint on disk with no `endedAtMillis`, and the driver is told nothing: the file looks like a
 * drive that never ended, and the 12/09 log `47eb` is exactly that shape. The recorder writes a marker
 * beside the logs and refreshes its heartbeat every few seconds, so a later run can:
 *
 * 1. find the marker of the session that never closed,
 * 2. end that log at the heartbeat — the last instant the recorder proved it was alive, and therefore
 *    a bound on what the death cost that is tighter than the 15 s checkpoint,
 * 3. stamp `stopCause = PROCESS_LOST` so the next investigation reads the cause instead of deriving it,
 * 4. clear the marker.
 *
 * A session the automatic rules would have discarded (a Bluetooth hand-off on a parked car) is
 * discarded here too, so a recovered file list matches what a clean stop would have produced. A
 * session with no saved checkpoint yet (the process died inside the first checkpoint interval) has no
 * log to promote; its marker is simply cleared.
 */
public class SessionRecovery(
    private val store: DriveLogStore,
    private val markers: SessionMarkerStore,
    private val settings: () -> RecorderSettings,
    private val time: TimeSource,
) {
    /** Runs one recovery pass; `null` when no session was left open. */
    public suspend fun recover(): RecoveredSession? {
        val marker = markers.read() ?: return null
        val log = store.read(marker.id)
        if (log == null) {
            // The process died before the first checkpoint (or the file was removed by hand): there is
            // nothing to close, and keeping the marker would re-report the same session on every launch.
            markers.clear(marker.id)
            return null
        }
        if (log.session.endedAtMillis != null) {
            // A stop finished its write but died before clearing the marker.
            markers.clear(marker.id)
            return null
        }
        val now = time.nowMillis()
        val endedAt = maxOf(
            marker.heartbeatAtMillis,
            log.session.heartbeatAtMillis ?: log.session.startedAtMillis,
            log.session.startedAtMillis,
        ).coerceAtMost(now)
        val recovered = log.copy(
            session = log.session.copy(
                endedAtMillis = endedAt,
                stopCause = StopCause.PROCESS_LOST,
                heartbeatAtMillis = endedAt,
            ),
        )
        val stats = recovered.stats()
        val hasObdTelemetry = recovered.samples.any { sample ->
            sample.obdHold != true && (
                sample.rpm != null || sample.obdSpeedKph != null || sample.throttlePct != null ||
                    sample.coolantTempC != null || sample.engineLoadPct != null ||
                    sample.steeringAngleDeg != null || sample.brakePercent != null ||
                    sample.accelPedalPercent != null || sample.gear != null
                )
        }
        val reason = CarTriggerPolicy(settings)
            .discardReason(recovered.session.trigger.kind, stats, hasObdTelemetry)
        val kept = reason == null
        if (kept) {
            runCatching { store.save(recovered) }
        } else {
            runCatching { store.delete(marker.id) }
        }
        markers.clear(marker.id)
        return RecoveredSession(
            id = marker.id,
            endedAtMillis = endedAt,
            stats = stats,
            kept = kept,
            discardReason = reason,
        )
    }
}
