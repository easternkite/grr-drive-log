package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.InMemoryDriveLogStore
import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import run.thespot.weft.live.LiveActivity
import run.thespot.weft.live.LiveActivityAvailability
import run.thespot.weft.live.LiveActivityPlatform
import run.thespot.weft.live.LiveActivityPlugin
import run.thespot.weft.live.LiveActivityStatus
import run.thespot.weft.live.WeftLive
import run.thespot.weft.sensor.gps.GpsLocation
import run.thespot.weft.sensor.gps.GpsPlugin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DriveLiveActivityTest {
    private class FakeGps : GpsPlugin {
        val source = MutableSharedFlow<GpsLocation>(extraBufferCapacity = 64)
        override val locationUpdates: Flow<GpsLocation> = source
    }

    private class FakeCarLink : CarLinkSource {
        val source = MutableSharedFlow<CarLinkEvent>(replay = 1, extraBufferCapacity = 8)
        override val events: Flow<CarLinkEvent> = source
    }

    private class FakeLiveActivityPlatform(
        var availability: LiveActivityAvailability = LiveActivityAvailability.Available,
        var startFailure: Throwable? = null,
    ) : LiveActivityPlatform {
        val started: MutableList<LiveActivity> = mutableListOf()
        val updated: MutableList<LiveActivity> = mutableListOf()
        val ended: MutableList<LiveActivity> = mutableListOf()

        override fun availability(): LiveActivityAvailability = availability

        override suspend fun start(activity: LiveActivity) {
            started += activity
            startFailure?.let { throw it }
        }

        override suspend fun update(activity: LiveActivity) {
            updated += activity
        }

        override suspend fun end(activity: LiveActivity) {
            ended += activity
        }
    }

    private class Clock(var now: Long = 1_796_193_000_000L) : TimeSource {
        override fun nowMillis(): Long = now
    }

    private val defaultSettings = RecorderSettings(
        autoStartOnCarBluetooth = true,
        autoStopOnCarDisconnect = true,
        stopGraceMillis = 45_000L,
        discardShorterThanMillis = 0L,
        discardShorterThanMeters = 0.0,
        checkpointIntervalMillis = 600_000L,
        selectedCarBluetoothAddress = "AA:BB",
        selectedCarBluetoothName = "GRANDEUR",
        vehicleName = "Grandeur IG",
        minimumSampleIntervalMillis = 0L,
    )

    private inner class Fixture(
        scope: CoroutineScope,
        recorderSettings: RecorderSettings = defaultSettings,
        liveActivity: LiveActivityPlugin? = null,
        hosted: Boolean = false,
    ) {
        val gps = FakeGps()
        val carLink = FakeCarLink()
        val store = InMemoryDriveLogStore()
        val settingsStore = InMemoryRecorderSettingsStore(recorderSettings)
        val clock = Clock()
        val recorder = DriveRecorder(
            gps = gps,
            store = store,
            scope = scope,
            time = clock,
            settings = { recorderSettings },
            sessionIdFactory = { "session-1" },
        )
        val controller = DriveSessionController(
            recorder = recorder,
            carLink = carLink,
            settingsStore = settingsStore,
            store = store,
            scope = scope,
            time = clock,
            liveActivity = liveActivity,
            // This fixture has no foreground service unless a test says so: it is the host that gets a
            // live activity.
            hostedByForegroundNotification = { hosted },
        )
    }

    private fun plugin(fake: FakeLiveActivityPlatform): LiveActivityPlugin {
        val configured = fake
        return WeftLive.prepare { this.platform = configured }
    }

    private fun location(
        timestampMillis: Long,
        latitude: Double = 37.5000,
        speedMetersPerSecond: Double = 15.0,
    ) = GpsLocation(
        latitude = latitude,
        longitude = 127.0,
        speedMetersPerSecond = speedMetersPerSecond,
        bearingDegrees = 90.0,
        horizontalAccuracyMeters = 3.0,
        timestampMillis = timestampMillis,
    )

    @Test
    fun manualSessionStartsOneActivityWithTheSessionDetails() = runTest {
        val platform = FakeLiveActivityPlatform()
        val fixture = Fixture(backgroundScope, liveActivity = plugin(platform))
        fixture.controller.start()
        runCurrent()

        assertTrue(fixture.controller.startManual())
        runCurrent()

        val session = assertNotNull(fixture.controller.state.value.recorder.session)
        val activity = platform.started.single()
        assertEquals("drive-session-1", activity.id)
        assertTrue(activity.title.contains("주행 기록 중 ·"))
        assertTrue(activity.title.contains("Grandeur IG"))
        assertEquals("0.0 km · 대기 중", activity.subtitle)
        assertEquals(LiveActivityStatus.Active, activity.status)
        assertEquals(session.startedAtMillis, activity.startedAtEpochMillis)

        fixture.clock.now += 5_000L
        fixture.controller.stopRecording()
    }

    @Test
    fun gpsUpdatesCarryDistanceAndSpeedAndRespectTheThrottle() = runTest {
        val platform = FakeLiveActivityPlatform()
        val fixture = Fixture(backgroundScope, liveActivity = plugin(platform))
        fixture.controller.start()
        runCurrent()
        assertTrue(fixture.controller.startManual())
        runCurrent()
        val startedAt = assertNotNull(fixture.controller.state.value.recorder.session).startedAtMillis

        fixture.gps.source.emit(location(timestampMillis = startedAt))
        runCurrent()
        fixture.clock.now = startedAt + 120_000L
        fixture.gps.source.emit(location(timestampMillis = startedAt + 120_000L, latitude = 37.5120))
        runCurrent()

        assertEquals(1, platform.updated.size)
        assertEquals("1.3 km · 54 km/h", platform.updated.single().subtitle)

        fixture.clock.now += 1_000L
        fixture.gps.source.emit(location(timestampMillis = startedAt + 121_000L, latitude = 37.5121))
        runCurrent()
        assertEquals(1, platform.updated.size)

        fixture.clock.now += 5_000L
        fixture.controller.stopRecording()
    }

    @Test
    fun savedSessionEndsAsCompleted() = runTest {
        val platform = FakeLiveActivityPlatform()
        val fixture = Fixture(backgroundScope, liveActivity = plugin(platform))
        fixture.controller.start()
        runCurrent()
        assertTrue(fixture.controller.startManual())
        runCurrent()
        fixture.clock.now += 5_000L

        val finished = assertNotNull(fixture.controller.stopRecording())

        assertTrue(finished.saved)
        assertEquals(1, platform.ended.size)
        assertEquals(LiveActivityStatus.Completed, platform.ended.single().status)
        assertEquals("0.0 km · 저장 완료", platform.ended.single().subtitle)
    }

    @Test
    fun discardedAutomaticSessionEndsAsCancelled() = runTest {
        val platform = FakeLiveActivityPlatform()
        val discardSettings = defaultSettings.copy(discardShorterThanMillis = 60_000L)
        val fixture = Fixture(backgroundScope, discardSettings, plugin(platform))
        fixture.controller.start()
        runCurrent()
        fixture.carLink.source.emit(
            CarLinkEvent(CarLinkStatus.CONNECTED, "GRANDEUR", "AA:BB", "headset"),
        )
        runCurrent()
        assertEquals(TriggerKind.CAR_BLUETOOTH, fixture.controller.state.value.recorder.session?.trigger?.kind)
        fixture.clock.now += 5_000L

        val finished = assertNotNull(fixture.controller.stopRecording())

        assertEquals(false, finished.saved)
        assertEquals(1, platform.ended.size)
        assertEquals(LiveActivityStatus.Cancelled, platform.ended.single().status)
        assertEquals("저장하지 않고 종료", platform.ended.single().subtitle)
    }

    @Test
    fun missingPermissionDoesNotAffectRecordingOrAttemptUpdatesAndEnd() = runTest {
        val platform = FakeLiveActivityPlatform(availability = LiveActivityAvailability.PermissionRequired)
        val fixture = Fixture(backgroundScope, liveActivity = plugin(platform))
        fixture.controller.start()
        runCurrent()
        assertTrue(fixture.controller.startManual())
        runCurrent()
        val startedAt = assertNotNull(fixture.controller.state.value.recorder.session).startedAtMillis
        fixture.clock.now = startedAt + 5_000L
        fixture.gps.source.emit(location(timestampMillis = startedAt + 5_000L))
        runCurrent()

        val finished = assertNotNull(fixture.controller.stopRecording())

        assertTrue(finished.saved)
        assertEquals(1, fixture.store.list().size)
        assertTrue(platform.started.isEmpty())
        assertTrue(platform.updated.isEmpty())
        assertTrue(platform.ended.isEmpty())
    }

    @Test
    fun hostedRecordingKeepsOneNotificationAndPostsNoActivity() = runTest {
        val platform = FakeLiveActivityPlatform()
        val fixture = Fixture(backgroundScope, liveActivity = plugin(platform), hosted = true)
        fixture.controller.start()
        runCurrent()
        assertTrue(fixture.controller.startManual())
        runCurrent()
        val startedAt = assertNotNull(fixture.controller.state.value.recorder.session).startedAtMillis
        fixture.gps.source.emit(location(timestampMillis = startedAt))
        runCurrent()
        fixture.clock.now += 5_000L

        fixture.controller.stopRecording()
        runCurrent()

        // The foreground notification is this recording's one ongoing surface; a live activity beside it
        // was the second and third notification of the 12/13 report.
        assertTrue(platform.started.isEmpty())
        assertTrue(platform.updated.isEmpty())
        assertTrue(platform.ended.isEmpty())
    }

    @Test
    fun aNewSessionEndsTheActivityItReplaces() = runTest {
        val platform = FakeLiveActivityPlatform()
        val presenter = DriveLiveActivityPresenter(
            liveActivity = plugin(platform),
            time = Clock(),
            vehicleName = { "Grandeur IG" },
        )
        presenter.onRecorderSnapshot(snapshot("session-a"))
        presenter.onRecorderSnapshot(snapshot("session-b"))

        // The predecessor is taken down before the successor is posted, not merely forgotten: forgetting
        // it is what left two `주행 기록 중 · Grandeur IG` notifications in the shade on 12/13.
        assertEquals(listOf("drive-session-a"), platform.ended.map { it.id })
        assertEquals(LiveActivityStatus.Cancelled, platform.ended.single().status)
        assertEquals(listOf("drive-session-a", "drive-session-b"), platform.started.map { it.id })
    }

    @Test
    fun anUntrackedFinishPostsNothingRatherThanFailingEveryStop() = runTest {
        val platform = FakeLiveActivityPlatform()
        val presenter = DriveLiveActivityPresenter(
            liveActivity = plugin(platform),
            time = Clock(),
            vehicleName = { "Grandeur IG" },
        )
        presenter.onFinished(
            FinishedSession(id = "session-x", stats = com.easternkite.grrdrivelog.core.DriveStats.EMPTY, saved = true),
        )

        // Nothing was posted for this id in this process, so nothing is ended: the platform rejects an end
        // for a notification that is not active, and every ordinary stop would be reported as a failure.
        assertTrue(platform.ended.isEmpty())
    }

    private fun snapshot(id: String): RecorderSnapshot = RecorderSnapshot(
        session = ActiveSession(
            id = id,
            trigger = TriggerInfo(TriggerKind.MANUAL),
            startedAtMillis = Clock().now,
            sampleCount = 0,
            distanceMeters = 0.0,
            durationMillis = 0L,
            speedKph = null,
            bearingDegrees = null,
            latitude = null,
            longitude = null,
        ),
    )

    @Test
    fun failedStartIsSwallowedAndNotRetriedForEverySnapshot() = runTest {
        val platform = FakeLiveActivityPlatform(startFailure = IllegalStateException("platform unavailable"))
        val fixture = Fixture(backgroundScope, liveActivity = plugin(platform))
        fixture.controller.start()
        runCurrent()
        assertTrue(fixture.controller.startManual())
        runCurrent()
        val startedAt = assertNotNull(fixture.controller.state.value.recorder.session).startedAtMillis
        fixture.clock.now = startedAt + 5_000L
        fixture.gps.source.emit(location(timestampMillis = startedAt))
        fixture.gps.source.emit(location(timestampMillis = startedAt + 5_000L, latitude = 37.5001))
        runCurrent()

        val finished = assertNotNull(fixture.controller.stopRecording())

        assertTrue(finished.saved)
        assertEquals(1, platform.started.size)
        assertTrue(platform.updated.isEmpty())
        assertTrue(platform.ended.isEmpty())
        assertEquals(1, fixture.store.list().size)
    }
}
