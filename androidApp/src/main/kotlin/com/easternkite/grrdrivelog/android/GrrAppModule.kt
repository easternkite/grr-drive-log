package com.easternkite.grrdrivelog.android

import com.easternkite.grrdrivelog.android.exhaust.AndroidExhaustSynth
import com.easternkite.grrdrivelog.android.slate.AndroidSyncSlatePlayer
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.home.GrrHomeModule
import com.easternkite.grrdrivelog.recording.AndroidCarLinkSource
import com.easternkite.grrdrivelog.recording.AndroidElm327TelemetrySource
import com.easternkite.grrdrivelog.recording.DiagEventLog
import com.easternkite.grrdrivelog.recording.DriveRecorder
import com.easternkite.grrdrivelog.recording.DriveSessionController
import com.easternkite.grrdrivelog.recording.FallbackLocationSource
import com.easternkite.grrdrivelog.recording.FileDriveLogStore
import com.easternkite.grrdrivelog.recording.FileSessionMarkerStore
import com.easternkite.grrdrivelog.recording.HandlerThreadLocationSource
import com.easternkite.grrdrivelog.recording.RecorderSettingsStore
import com.easternkite.grrdrivelog.recording.RetentionGuardStore
import com.easternkite.grrdrivelog.recording.SessionMarkerStore
import com.easternkite.grrdrivelog.recording.SessionRecovery
import com.easternkite.grrdrivelog.recording.TimedObdTelemetry
import com.easternkite.grrdrivelog.recording.SharedPreferencesRetentionGuardStore
import com.easternkite.grrdrivelog.recording.SharedPreferencesSettingsStore
import com.easternkite.grrdrivelog.recording.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import org.koin.core.annotation.ComponentScan
import org.koin.core.annotation.Configuration
import org.koin.core.annotation.Module
import org.koin.core.annotation.Single
import run.thespot.weft.bluetooth.BluetoothPlugin
import run.thespot.weft.bluetooth.koin.BluetoothWeftContribution
import run.thespot.weft.core.Weft
import run.thespot.weft.live.AndroidLiveActivityPlatform
import run.thespot.weft.live.LiveActivityPlatform
import run.thespot.weft.live.LiveActivityPlugin
import run.thespot.weft.live.koin.WeftLiveWeftContribution
import run.thespot.weft.sensor.gps.GpsPlugin
import run.thespot.weft.sensor.gps.koin.GpsWeftContribution

/**
 * Koin-annotated application graph; platform lifecycle startup remains in [GrrApplication].
 *
 * The module instance carries the process [GrrApplication] into the graph, and it includes
 * `:feature:home`'s module so the app graph knows the entries and navigator the feature defines.
 * Each contribution must have its own primary type because Koin keys definitions by primary type
 * and qualifier. Returning `WeftContribution` from several definitions made later definitions
 * replace earlier ones, dropping plugins and causing the v0.2.0 startup crash.
 */
@Module(includes = [GrrHomeModule::class])
@ComponentScan
@Configuration
public class GrrAppModule(private val application: GrrApplication) {
    /**
     * Publishes the process instance the module was created with, so every definition below can
     * inject [GrrApplication] without a hand-written Koin DSL module.
     */
    @Single
    public fun grrApplication(): GrrApplication = application

    @Single
    public fun liveActivityPlatform(app: GrrApplication): LiveActivityPlatform = AndroidLiveActivityPlatform(
        context = app,
        channelId = "grr_drive_live",
        channelName = "주행 기록 실시간 상태",
        smallIconResId = android.R.drawable.ic_menu_mylocation,
        requestPromotedOngoing = true,
    )

    // Each capability has a distinct Koin primary type; see the class KDoc for the startup failure.
    @Single
    public fun gpsContribution(): GpsWeftContribution = GpsWeftContribution()

    @Single
    public fun bluetoothContribution(): BluetoothWeftContribution = BluetoothWeftContribution()

    @Single
    public fun liveContribution(platform: LiveActivityPlatform): WeftLiveWeftContribution =
        WeftLiveWeftContribution(platform)

    @Single
    public fun designSystemContribution(): GrrDesignSystemContribution = GrrDesignSystemContribution()

    /** Builds the runtime from one injected instance of every capability the app installs. */
    @Single
    public fun weft(
        gps: GpsWeftContribution,
        bluetooth: BluetoothWeftContribution,
        live: WeftLiveWeftContribution,
        designSystem: GrrDesignSystemContribution,
    ): Weft = Weft(listOf(gps, bluetooth, live, designSystem))

    @Single
    public fun gpsPlugin(weft: Weft): GpsPlugin = weft.get(GpsPlugin::class)

    @Single
    public fun bluetoothPlugin(weft: Weft): BluetoothPlugin = weft.get(BluetoothPlugin::class)

    @Single
    public fun liveActivityPlugin(weft: Weft): LiveActivityPlugin = weft.get(LiveActivityPlugin::class)

    @Single
    public fun appScope(): CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, error ->
            android.util.Log.e("GrrAppScope", "background task failed", error)
        },
    )

    @Single
    public fun timeSource(): TimeSource = TimeSource { System.currentTimeMillis() }

    @Single
    public fun driveLogStore(app: GrrApplication): DriveLogStore = FileDriveLogStore(app)

    /** The crash marker a later process reads to close a drive that was killed mid-session. */
    @Single
    public fun sessionMarkerStore(app: GrrApplication): SessionMarkerStore = FileSessionMarkerStore(app)

    /**
     * The process-wide black box: the service, the adapter source and the recorder write into one buffer.
     *
     * It is one instance rather than one per owner because the lines that matter most happen before a
     * session exists — a refused foreground start, a memory trim — and a session that never starts still
     * leaves no file of its own to carry them.
     */
    @Single
    public fun diagEventLog(): DiagEventLog = DiagEventLog(clock = { System.currentTimeMillis() })

    /**
     * The location request that reports on a thread of its own.
     *
     * Injected into the recorder so a silent primary stream can be filled in from a source the main
     * thread's stall cannot reach; see [HandlerThreadLocationSource].
     */
    @Single
    public fun fallbackLocationSource(app: GrrApplication): FallbackLocationSource =
        HandlerThreadLocationSource(app)

    /** Closes a session a dead process left open; runs once per launch and on a sticky service restart. */
    @Single
    public fun sessionRecovery(
        app: GrrApplication,
        store: DriveLogStore,
        markers: SessionMarkerStore,
        settings: RecorderSettingsHolder,
        time: TimeSource,
    ): SessionRecovery = SessionRecovery(
        store = store,
        markers = markers,
        settings = { settings.current },
        time = time,
        // The platform's own record of how the previous process died, asked when a lost session is
        // closed; see AndroidExitReasons for why the app cannot know this any other way.
        exitReasons = { startedAtMillis, endedAtMillis ->
            AndroidExitReasons.between(app, startedAtMillis, endedAtMillis)
        },
        // Read lazily: the recovery singleton is built during the application's own start, and this
        // is only asked when a pass runs. A sticky service restart can happen in a process whose
        // recorder never stopped, and that session's checkpoint must not be closed under it. An
        // unreadable controller counts as live, so a pass never closes a session it cannot rule out.
        isSessionLive = {
            runCatching { app.controller.state.value.recorder.isRecording }.getOrDefault(true)
        },
    )

    /** Exposes the concrete store for synchronous seeding and the interface for the controller. */
    @Single
    public fun sharedPreferencesSettingsStore(app: GrrApplication): SharedPreferencesSettingsStore =
        SharedPreferencesSettingsStore(app)

    @Single
    public fun recorderSettingsStore(store: SharedPreferencesSettingsStore): RecorderSettingsStore = store

    /**
     * The one bit that holds the first retention pass until the driver agrees to it. It lives beside
     * the settings rather than inside them, because it is not a preference: no screen clears it.
     */
    @Single
    public fun retentionGuardStore(app: GrrApplication): RetentionGuardStore =
        SharedPreferencesRetentionGuardStore(app)

    @Single
    public fun obdTelemetrySource(
        app: GrrApplication,
        bluetooth: BluetoothPlugin,
        scope: CoroutineScope,
        diagEvents: DiagEventLog,
    ): AndroidElm327TelemetrySource = AndroidElm327TelemetrySource(
        context = app,
        bluetooth = bluetooth,
        scope = scope,
        onDiag = diagEvents::record,
    )

    @Single
    public fun driveRecorder(
        app: GrrApplication,
        gps: GpsPlugin,
        store: DriveLogStore,
        scope: CoroutineScope,
        time: TimeSource,
        settings: RecorderSettingsHolder,
        obd: AndroidElm327TelemetrySource,
        markers: SessionMarkerStore,
        diagEvents: DiagEventLog,
        fallbackLocations: FallbackLocationSource,
    ): DriveRecorder = DriveRecorder(
        gps = gps,
        store = store,
        scope = scope,
        time = time,
        settings = { settings.current },
        markers = markers,
        appVersion = { appVersionName(app) },
        obdTelemetry = {
            val status = obd.status.value
            status.telemetry?.let { telemetry -> TimedObdTelemetry(telemetry, status.readingAtMillis) }
        },
        diagEvents = diagEvents,
        fallbackLocations = fallbackLocations,
        // Both streams the recorder needs are delivered on the main thread; this is the only way to know
        // whether that thread is still running them. The recorder wraps it in a timeout.
        mainThreadProbe = { withContext(Dispatchers.Main) { true } },
    )

    /**
     * The version string the platform reports for this build, or `"unknown"`.
     *
     * Every session header carries it, so a shared log can be tied to a release without asking which APK
     * the driver had installed — the 12/12 log could not be, and its `appVersion` key was missing because
     * the app never set one.
     */
    private fun appVersionName(app: GrrApplication): String = runCatching {
        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        info.versionName
    }.getOrNull().orEmpty().ifBlank { "unknown" }

    @Single
    public fun carLinkSource(
        app: GrrApplication,
        bluetooth: BluetoothPlugin,
        scope: CoroutineScope,
        settings: RecorderSettingsHolder,
    ): AndroidCarLinkSource = AndroidCarLinkSource(
        context = app,
        bluetoothPlugin = bluetooth,
        scope = scope,
        selection = { settings.current },
    )

    @Single
    public fun exhaustSynth(
        app: GrrApplication,
        scope: CoroutineScope,
    ): AndroidExhaustSynth = AndroidExhaustSynth(app, scope)

    /** The start slate beep: the platform tone by default, `Engine.PCM` when a measurement asks for it. */
    @Single
    public fun syncSlatePlayer(): AndroidSyncSlatePlayer = AndroidSyncSlatePlayer()

    @Single
    public fun driveSessionController(
        recorder: DriveRecorder,
        carLink: AndroidCarLinkSource,
        settingsStore: RecorderSettingsStore,
        store: DriveLogStore,
        scope: CoroutineScope,
        time: TimeSource,
        liveActivity: LiveActivityPlugin,
        obd: AndroidElm327TelemetrySource,
        exhaustSynth: AndroidExhaustSynth,
        syncSlate: AndroidSyncSlatePlayer,
        retentionGuard: RetentionGuardStore,
        diagEvents: DiagEventLog,
    ): DriveSessionController = DriveSessionController(
        recorder = recorder,
        carLink = carLink,
        settingsStore = settingsStore,
        store = store,
        scope = scope,
        time = time,
        carBluetooth = carLink,
        liveActivity = liveActivity,
        obd = obd,
        exhaustSynth = exhaustSynth,
        syncSlate = syncSlate,
        retentionGuard = retentionGuard,
        diagEvents = diagEvents,
    ).also { controller ->
        // The graph is built before any foreground service exists, so the host gate starts closed: the first
        // start request (a car-link broadcast, the wake-up alarm, the start button) is held until
        // DriveSessionService has its notification up. A host that never builds a service keeps the default
        // (open) and is not affected.
        controller.setRecordingHost(false)
    }
}
