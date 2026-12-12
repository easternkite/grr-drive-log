package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLog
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
 *
 * Two guards keep the pass from doing harm, because it runs twice in one launch — once from the
 * application and once from a `START_STICKY` service restart:
 *
 * - [isSessionLive] stops it from closing a session a live recorder is still writing. The service can
 *   be recreated in a process whose recorder never stopped, and promoting the open checkpoint then
 *   would stamp an end time into a drive that is still running and clear the marker that protects it.
 * - A failed write keeps the marker. Reporting a close that never reached the disk would leave an open
 *   checkpoint that no marker points at again, so the next launch could no longer find it.
 *
 * A marker that was lost or is unreadable does not hide the checkpoint it guarded: the stored log with
 * no end time is promoted on its own, with the same close and the same rules.
 */
public class SessionRecovery(
    private val store: DriveLogStore,
    private val markers: SessionMarkerStore,
    private val settings: () -> RecorderSettings,
    private val time: TimeSource,
    /** True while this process is recording; a live session's checkpoint is not a lost one. */
    private val isSessionLive: () -> Boolean = { false },
) {
    /** Runs one recovery pass; `null` when no session was left open. */
    public suspend fun recover(): RecoveredSession? {
        if (isSessionLive()) return null
        val marker = markers.read()
        if (marker == null) {
            // No marker to point at the checkpoint — it was never written, or it was lost with the
            // process. The open log itself is still the evidence of a drive that never closed.
            val orphan = store.list()
                .filter { summary -> summary.endedAtMillis == null }
                .maxByOrNull { summary -> summary.startedAtMillis }
                ?: return null
            val log = store.read(orphan.id) ?: return null
            val promotion = promote(log, markerHeartbeat = null)
            return if (promotion.persisted) promotion.recovered else null
        }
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
        val promotion = promote(log, markerHeartbeat = marker.heartbeatAtMillis)
        if (!promotion.persisted) {
            // The close did not reach the disk. Keeping the marker is what lets the next launch retry
            // instead of leaving an open checkpoint that nothing points at.
            return null
        }
        markers.clear(marker.id)
        return promotion.recovered
    }

    /** The close the pass would write, and whether it reached the store. */
    private data class Promotion(
        val recovered: RecoveredSession,
        val persisted: Boolean,
    )

    /**
     * Closes [log] at the last heartbeat either copy knew, clamped to the wall clock, and applies the
     * automatic-session rules exactly as a normal stop would.
     */
    private suspend fun promote(log: DriveLog, markerHeartbeat: Long?): Promotion {
        val now = time.nowMillis()
        val startedAt = log.session.startedAtMillis
        val endedAt = maxOf(
            markerHeartbeat ?: startedAt,
            log.session.heartbeatAtMillis ?: startedAt,
            startedAt,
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
                    sample.accelPedalPercent != null || sample.gear != null || sample.gearSelector != null
                )
        }
        val reason = CarTriggerPolicy(settings)
            .discardReason(recovered.session.trigger.kind, stats, hasObdTelemetry)
        val kept = reason == null
        val persisted = if (kept) {
            runCatching { store.save(recovered) }.isSuccess
        } else {
            runCatching { store.delete(log.session.id) }.isSuccess
        }
        return Promotion(
            recovered = RecoveredSession(
                id = log.session.id,
                endedAtMillis = endedAt,
                stats = stats,
                kept = kept,
                discardReason = reason,
            ),
            persisted = persisted,
        )
    }
}
