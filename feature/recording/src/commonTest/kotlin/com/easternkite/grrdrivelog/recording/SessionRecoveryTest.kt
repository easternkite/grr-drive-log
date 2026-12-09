package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogCodec
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import com.easternkite.grrdrivelog.core.SessionMeta
import com.easternkite.grrdrivelog.core.StopCause
import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import com.easternkite.grrdrivelog.core.VehicleProfile
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionRecoveryTest {
    private class Clock(var now: Long = 1_796_194_600_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    private val startedAt = 1_796_193_000_000L

    private fun log(
        id: String = "session-1",
        endedAtMillis: Long? = null,
        heartbeatAtMillis: Long? = null,
        trigger: TriggerKind = TriggerKind.MANUAL,
        samples: List<DriveSample> = listOf(
            DriveSample(offsetMillis = 0, lat = 37.5, lon = 127.0, speedKph = 40.0, accuracyMeters = 3.0),
            DriveSample(offsetMillis = 60_000, lat = 37.5009, lon = 127.0, speedKph = 40.0, accuracyMeters = 3.0),
        ),
    ): DriveLog = DriveLog(
        session = SessionMeta(
            id = id,
            startedAtMillis = startedAt,
            endedAtMillis = endedAtMillis,
            vehicle = VehicleProfile(),
            trigger = TriggerInfo(trigger),
            heartbeatAtMillis = heartbeatAtMillis,
        ),
        samples = samples,
    )

    private fun recovery(
        store: InMemoryDriveLogStore,
        markers: InMemorySessionMarkerStore,
        clock: Clock,
        settings: RecorderSettings = RecorderSettings(),
    ) = SessionRecovery(
        store = store,
        markers = markers,
        settings = { settings },
        time = clock,
    )

    @Test
    fun closesTheCheckpointAtTheLastHeartbeat() = runTest {
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        // The last 15 s checkpoint: no end time, and a heartbeat from the checkpoint instant.
        store.save(log(heartbeatAtMillis = startedAt + 690_000L))
        // The marker kept beating until 2 s later, which is when the process was killed.
        val markers = InMemorySessionMarkerStore(
            SessionMarker(id = "session-1", startedAtMillis = startedAt, heartbeatAtMillis = startedAt + 692_000L),
        )

        val recovered = assertNotNull(recovery(store, markers, clock).recover())

        assertEquals("session-1", recovered.id)
        assertEquals(startedAt + 692_000L, recovered.endedAtMillis)
        assertTrue(recovered.kept)
        assertNull(recovered.discardReason)
        val closed = assertNotNull(store.read("session-1"))
        assertEquals(StopCause.PROCESS_LOST, closed.session.stopCause)
        assertEquals(startedAt + 692_000L, closed.session.endedAtMillis)
        assertEquals(startedAt + 692_000L, closed.session.heartbeatAtMillis)
        // The promoted log has to satisfy the same codec the app and the overlay read it with.
        assertEquals(closed, DriveLogCodec.decode(DriveLogCodec.encode(closed)))
        assertNull(markers.read(), "the marker must not be reported again on the next launch")
    }

    @Test
    fun keepsALongAutomaticSession() = runTest {
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        store.save(
            log(
                trigger = TriggerKind.CAR_BLUETOOTH,
                heartbeatAtMillis = startedAt + 300_000L,
                samples = listOf(
                    DriveSample(offsetMillis = 0, lat = 37.5, lon = 127.0, speedKph = 40.0, accuracyMeters = 3.0),
                    DriveSample(offsetMillis = 300_000, lat = 37.52, lon = 127.0, speedKph = 40.0, accuracyMeters = 3.0),
                ),
            ),
        )
        val markers = InMemorySessionMarkerStore(
            SessionMarker("session-1", startedAt, startedAt + 300_000L),
        )

        val recovered = assertNotNull(recovery(store, markers, clock).recover())
        assertTrue(recovered.kept)
        assertEquals(StopCause.PROCESS_LOST, assertNotNull(store.read("session-1")).session.stopCause)
    }

    @Test
    fun discardsAShortAutomaticSessionLikeANormalStop() = runTest {
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        // A Bluetooth hand-off on a parked car: 10 s of one sample, no telemetry.
        store.save(
            log(
                trigger = TriggerKind.CAR_BLUETOOTH,
                heartbeatAtMillis = startedAt + 9_000L,
                samples = listOf(DriveSample(offsetMillis = 0, lat = 37.5, lon = 127.0, accuracyMeters = 3.0)),
            ),
        )
        val markers = InMemorySessionMarkerStore(SessionMarker("session-1", startedAt, startedAt + 9_000L))

        val recovered = assertNotNull(recovery(store, markers, clock).recover())

        assertFalse(recovered.kept)
        assertEquals(DiscardReason.TOO_SHORT, recovered.discardReason)
        assertNull(store.read("session-1"))
        assertNull(markers.read())
    }

    @Test
    fun clearsAMarkerWhoseLogWasNeverWritten() = runTest {
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val markers = InMemorySessionMarkerStore(SessionMarker("session-1", startedAt, startedAt + 3_000L))

        assertNull(recovery(store, markers, clock).recover())
        assertNull(markers.read())
    }

    @Test
    fun leavesAnAlreadyClosedLogAlone() = runTest {
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        val closed = log(endedAtMillis = startedAt + 120_000L, heartbeatAtMillis = startedAt + 120_000L)
        store.save(closed)
        val markers = InMemorySessionMarkerStore(SessionMarker("session-1", startedAt, startedAt + 119_000L))

        assertNull(recovery(store, markers, clock).recover())
        assertEquals(closed, store.read("session-1"))
        assertNull(markers.read())
    }

    @Test
    fun clampsAFutureHeartbeatToTheWallClock() = runTest {
        val store = InMemoryDriveLogStore()
        val clock = Clock(now = startedAt + 100_000L)
        store.save(log(heartbeatAtMillis = startedAt + 40_000L))
        // A phone clock that jumped back in time must not produce an end after the recovery instant.
        val markers = InMemorySessionMarkerStore(SessionMarker("session-1", startedAt, startedAt + 900_000L))

        val recovered = assertNotNull(recovery(store, markers, clock).recover())
        assertEquals(clock.now, recovered.endedAtMillis)
        assertEquals(clock.now, assertNotNull(store.read("session-1")).session.endedAtMillis)
    }
}
