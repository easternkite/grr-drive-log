package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLogRetentionPlan
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import run.thespot.weft.sensor.gps.GpsLocation
import run.thespot.weft.sensor.gps.GpsPlugin

/**
 * `DriveSessionController.exportPendingRetention`: what the driver's backup actually archives.
 *
 * The controller is the only caller that knows whether a retention pass is held: with a notice on
 * screen it must archive exactly the sessions the pass would delete, and with no notice it archives
 * everything (the app has no other whole-directory export). A failure has to read as "0 written"
 * rather than crash the stop that called it — a driver who taps backup while a drive ends must not
 * lose the drive to an exception in the backup.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RetentionExportTest {
    private class FakeGps : GpsPlugin {
        val source = MutableSharedFlow<GpsLocation>(extraBufferCapacity = 64)
        override val locationUpdates: Flow<GpsLocation> = source
    }

    private class FakeCarLink : CarLinkSource {
        override val events: Flow<CarLinkEvent> = MutableSharedFlow()
    }

    private class Clock(var now: Long = 1_796_947_200_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    /**
     * A store whose directory is always over the ceiling, so a pass always has something to delete,
     * and which records what the export was asked for.
     */
    private class RecordingStore(
        private val doomed: List<String> = listOf("s1", "s2"),
        private val written: Int = 2,
        private val failure: Exception? = null,
    ) : DriveLogStore by InMemoryDriveLogStore() {
        var exportIds: List<String>? = null
            private set
        var exportCalls: Int = 0
            private set
        var destination: String? = null
            private set
        var enforced: Int = 0
            private set

        override suspend fun pendingRetention(nowMillis: Long): DriveLogRetentionPlan =
            DriveLogRetentionPlan(ids = doomed, bytes = 2_048L)

        override suspend fun enforceRetention(nowMillis: Long): List<String> {
            enforced += 1
            return doomed
        }

        override suspend fun exportArchive(destinationPath: String, ids: List<String>?): Int {
            exportCalls += 1
            destination = destinationPath
            exportIds = ids
            failure?.let { throw it }
            return written
        }
    }

    private class Fixture(
        scope: CoroutineScope,
        val store: RecordingStore,
        val guard: RetentionGuardStore = NeverAcknowledgedRetentionGuard,
    ) {
        private val settings = RecorderSettings(autoStartOnCarBluetooth = true)
        private val clock = Clock()
        val controller = DriveSessionController(
            recorder = DriveRecorder(
                gps = FakeGps(),
                store = store,
                scope = scope,
                time = clock,
                settings = { settings },
                sessionIdFactory = { "session-1" },
            ),
            carLink = FakeCarLink(),
            settingsStore = InMemoryRecorderSettingsStore(settings),
            store = store,
            scope = scope,
            time = clock,
            retentionGuard = guard,
        )
    }

    private class AgreedGuard : RetentionGuardStore {
        override suspend fun acknowledgedAtMillis(): Long = 1_795_000_000_000L

        override suspend fun acknowledge(atMillis: Long) = Unit
    }

    @Test
    fun withoutAHeldPassItExportsEverything() = runTest {
        // No notice is on screen, so the controller has nothing to narrow the archive with: `null` is
        // the store's "every stored session".
        val store = RecordingStore()
        val fixture = Fixture(backgroundScope, store)

        val written = fixture.controller.exportPendingRetention("/tmp/all.zip")

        assertEquals(2, written)
        assertEquals(1, store.exportCalls)
        assertNull(store.exportIds)
        assertEquals("/tmp/all.zip", store.destination)
    }

    @Test
    fun aHeldPassExportsOnlyTheIdsItWouldDelete() = runTest {
        // The notice is on screen because a pass is held; the archive has to hold the drives that pass
        // would take, and nothing else — that is the whole point of offering it before the driver
        // agrees.
        val store = RecordingStore()
        val fixture = Fixture(backgroundScope, store)
        fixture.controller.start()
        runCurrent()

        fixture.controller.applyRetentionAtLaunch()
        val notice = assertNotNull(fixture.controller.state.value.retention)
        assertEquals(listOf("s1", "s2"), notice.pendingIds)
        assertEquals(0, store.enforced, "a held pass must delete nothing")

        val written = fixture.controller.exportPendingRetention("/tmp/held.zip")

        assertEquals(2, written)
        assertEquals(listOf("s1", "s2"), store.exportIds)
    }

    @Test
    fun aPassThatAlreadyRanLeavesNothingHeld() = runTest {
        // An install that agreed to the policy prunes at launch without a notice, so the next export
        // is the whole directory again — the held ids are gone, and archiving them would be an empty
        // file the driver would mistake for a backup.
        val store = RecordingStore()
        val fixture = Fixture(backgroundScope, store, guard = AgreedGuard())
        fixture.controller.start()
        runCurrent()

        fixture.controller.applyRetentionAtLaunch()
        assertNull(fixture.controller.state.value.retention)
        assertEquals(1, store.enforced)

        val written = fixture.controller.exportPendingRetention("/tmp/after.zip")

        assertEquals(2, written)
        assertNull(store.exportIds)
    }

    @Test
    fun aFailedArchiveReturnsZero() = runTest {
        // A full disk, a revoked scope or a permission the share target refused: the caller gets 0 and
        // the drive that just ended is still on disk.
        val store = RecordingStore(failure = IllegalStateException("no space left on device"))
        val fixture = Fixture(backgroundScope, store)

        val written = fixture.controller.exportPendingRetention("/tmp/broken.zip")

        assertEquals(0, written)
        assertEquals(1, store.exportCalls)
    }
}
