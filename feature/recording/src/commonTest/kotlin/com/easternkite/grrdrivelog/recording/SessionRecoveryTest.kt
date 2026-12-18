package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogCodec
import com.easternkite.grrdrivelog.core.DriveLogStore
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
        store: DriveLogStore,
        markers: SessionMarkerStore,
        clock: Clock,
        settings: RecorderSettings = RecorderSettings(),
        isSessionLive: () -> Boolean = { false },
    ) = SessionRecovery(
        store = store,
        markers = markers,
        settings = { settings },
        time = clock,
        isSessionLive = isSessionLive,
    )

    /** A store whose write fails, as a full disk or a rejected encode does on the phone. */
    private class FailingSaveStore(
        private val delegate: InMemoryDriveLogStore = InMemoryDriveLogStore(),
    ) : DriveLogStore by delegate {
        override suspend fun save(log: DriveLog) {
            throw IllegalStateException("No space left on device")
        }

        // The recorder writes through the recovering entry point, so a store that cannot write has to fail
        // there too — otherwise `by delegate` would route the call to the working in-memory store.
        override suspend fun saveRecovering(log: DriveLog): com.easternkite.grrdrivelog.core.DriveLogWrite =
            throw IllegalStateException("No space left on device")
    }

    /**
     * The marker as the Android file store keeps it: raw JSON text.
     *
     * The file store decodes that text on every read, so a file the process died in the middle of
     * writing reads as no marker. This store runs the same codec over the same kind of payload, which
     * is what makes the truncated case below real.
     */
    private class JsonMarkerStore(private var payload: String?) : SessionMarkerStore {
        override suspend fun read(): SessionMarker? = payload?.let(SessionMarkerCodec::decode)

        override suspend fun write(marker: SessionMarker) {
            payload = SessionMarkerCodec.encode(marker)
        }

        override suspend fun touch(id: String, atMillis: Long) {
            val current = read() ?: return
            if (current.id != id) return
            payload = SessionMarkerCodec.encode(current.copy(heartbeatAtMillis = atMillis))
        }

        override suspend fun clear(id: String) {
            val current = read()
            if (current == null || current.id == id) payload = null
        }
    }

    @Test
    fun recoversMotionOnlyAutomaticSession() = runTest {
        val store = InMemoryDriveLogStore()
        val end = startedAt + 9_000L
        val motion = listOf(com.easternkite.grrdrivelog.core.MotionSample(100L, rpm = 900.0))
        store.save(
            log(trigger = TriggerKind.CAR_BLUETOOTH, heartbeatAtMillis = end, samples = emptyList())
                .copy(motion = motion),
        )
        val markers = InMemorySessionMarkerStore(SessionMarker("session-1", startedAt, end))
        assertTrue(assertNotNull(recovery(store, markers, Clock()).recover()).kept)
        assertEquals(motion, store.read("session-1")?.motion)
    }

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
    fun doesNotCloseASessionThatIsStillRecording() = runTest {
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        // A service restart inside a live process: the recorder is writing this checkpoint right now.
        val open = log(heartbeatAtMillis = startedAt + 690_000L)
        store.save(open)
        val markers = InMemorySessionMarkerStore(SessionMarker("session-1", startedAt, startedAt + 692_000L))

        val recovered = recovery(store, markers, clock, isSessionLive = { true }).recover()

        assertNull(recovered, "a live session is not a lost one, so the pass must report nothing")
        assertEquals(open, store.read("session-1"), "the checkpoint of a live session must not be closed")
        assertEquals(
            SessionMarker("session-1", startedAt, startedAt + 692_000L),
            markers.read(),
            "the marker is what protects the running session from the next launch",
        )
    }

    @Test
    fun keepsTheMarkerWhenTheCloseCannotBeSaved() = runTest {
        val backing = InMemoryDriveLogStore()
        backing.save(log(heartbeatAtMillis = startedAt + 690_000L))
        val markers = InMemorySessionMarkerStore(SessionMarker("session-1", startedAt, startedAt + 692_000L))

        val recovered = recovery(FailingSaveStore(backing), markers, Clock()).recover()

        // Never a kept session: an end time that did not reach the disk is not a recovered drive, and
        // the caller announces only what came back kept, so this has to read as nothing happened.
        assertNull(recovered)
        assertEquals("session-1", assertNotNull(markers.read()).id, "the marker must survive so the next launch retries")
        assertNull(
            assertNotNull(backing.read("session-1")).session.endedAtMillis,
            "the stored log is still open, exactly as the failed write left it",
        )
    }

    @Test
    fun promotesTheOpenLogWhenTheMarkerIsUnreadable() = runTest {
        val store = InMemoryDriveLogStore()
        val clock = Clock()
        // The last checkpoint, with the header heartbeat the checkpoint carried.
        store.save(log(heartbeatAtMillis = startedAt + 700_000L))
        // The process died while the marker was being rewritten: the JSON stops mid-field.
        val markers = JsonMarkerStore("{\"id\":\"session-1\",\"startedAtMillis\":$startedAt,\"heartbeatAtM")
        assertNull(markers.read(), "a truncated marker must read as no marker at all")

        val recovered = assertNotNull(
            recovery(store, markers, clock).recover(),
            "the open checkpoint is the evidence, even with no marker pointing at it",
        )

        assertEquals("session-1", recovered.id)
        assertEquals(startedAt + 700_000L, recovered.endedAtMillis, "the header heartbeat is the only instant left")
        assertTrue(recovered.kept)
        val closed = assertNotNull(store.read("session-1"))
        assertEquals(StopCause.PROCESS_LOST, closed.session.stopCause)
        assertEquals(startedAt + 700_000L, closed.session.endedAtMillis)
        assertEquals(startedAt + 700_000L, closed.session.heartbeatAtMillis)
        // The promoted log is now closed, so the next launch finds nothing to recover a second time.
        assertNull(recovery(store, markers, clock).recover())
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
