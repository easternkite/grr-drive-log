package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.ExitDiag
import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import com.easternkite.grrdrivelog.core.SessionMeta
import com.easternkite.grrdrivelog.core.StopCause
import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The exit reason is the one fact about a process death the app can now state instead of guessing.
 *
 * The Android reader is a platform call and belongs to the host's tests; what is testable here is the
 * contract: a recovered session carries whatever the host reports for its window, and a host that
 * cannot report one writes nothing at all (an older platform, a JVM run).
 */
class SessionRecoveryExitTest {
    private class Clock(var now: Long = 1_796_194_600_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    private val startedAt = 1_796_193_000_000L

    private fun log(heartbeatAtMillis: Long) = DriveLog(
        session = SessionMeta(
            id = "session-1",
            startedAtMillis = startedAt,
            vehicle = com.easternkite.grrdrivelog.core.VehicleProfile(),
            trigger = TriggerInfo(TriggerKind.MANUAL),
            heartbeatAtMillis = heartbeatAtMillis,
        ),
        samples = listOf(
            DriveSample(offsetMillis = 0, lat = 37.5, lon = 127.0, speedKph = 40.0, accuracyMeters = 3.0),
            DriveSample(offsetMillis = 60_000, lat = 37.5009, lon = 127.0, speedKph = 40.0, accuracyMeters = 3.0),
        ),
    )

    private suspend fun recovered(
        store: DriveLogStore,
        clock: Clock,
        exitReasons: (Long, Long) -> ExitDiag? = { _, _ -> null },
    ): DriveLog {
        val markers = InMemorySessionMarkerStore(
            SessionMarker(id = "session-1", startedAtMillis = startedAt, heartbeatAtMillis = startedAt + 315_000L),
        )
        store.save(log(heartbeatAtMillis = startedAt + 300_000L))
        val recovery = SessionRecovery(
            store = store,
            markers = markers,
            settings = { RecorderSettings() },
            time = clock,
            exitReasons = exitReasons,
        )
        assertNotNull(recovery.recover())
        return assertNotNull(store.read("session-1"))
    }

    @Test
    fun thePlatformExitReasonLandsInTheRecoveredFile() = runTest {
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val exit = ExitDiag(
            reason = 3,
            reasonName = "LOW_MEMORY",
            timestampMillis = startedAt + 1_910_770L,
            pssKb = 240_000,
            rssKb = 310_000,
            description = "lmkd killed the process",
        )

        val recovered = recovered(store, clock) { _, _ -> exit }

        assertEquals(StopCause.PROCESS_LOST, recovered.session.stopCause)
        val stored = assertNotNull(recovered.diag?.exit)
        assertEquals("LOW_MEMORY", stored.reasonName)
        assertTrue(stored.killedByOs)
        assertEquals(240_000, stored.pssKb)
        assertEquals(startedAt + 315_000L, recovered.session.endedAtMillis)
        // The file has to survive its own codec: an exit block is additive within schema v1.
        assertNotNull(com.easternkite.grrdrivelog.core.DriveLogCodec.decode(
            com.easternkite.grrdrivelog.core.DriveLogCodec.encode(recovered),
        ).diag?.exit)
    }

    @Test
    fun aHostThatCannotReportAnExitWritesNoBlock() = runTest {
        val store = InMemoryDriveLogStore()
        val clock = Clock()

        val recovered = recovered(store, clock)

        assertNull(recovered.diag)
        assertEquals(StopCause.PROCESS_LOST, recovered.session.stopCause)
    }

    /** A platform exception inside the reader must not end the recovery pass. */
    @Test
    fun aFailingReaderLeavesTheSessionClosedWithoutAnExit() = runTest {
        val store = InMemoryDriveLogStore()
        val clock = Clock()

        val recovered = recovered(store, clock) { _, _ -> throw IllegalStateException("no history") }

        assertNull(recovered.diag?.exit)
        assertEquals(StopCause.PROCESS_LOST, recovered.session.stopCause)
    }
}
