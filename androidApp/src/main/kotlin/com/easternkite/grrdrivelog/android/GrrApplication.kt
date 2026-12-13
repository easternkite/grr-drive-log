package com.easternkite.grrdrivelog.android

import android.app.Application
import android.os.Build
import android.util.Log
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.home.GrrHomeModule
import com.easternkite.grrdrivelog.recording.AndroidCarLinkSource
import com.easternkite.grrdrivelog.recording.CarLinkEvent
import com.easternkite.grrdrivelog.recording.CarLinkStatus
import com.easternkite.grrdrivelog.recording.ClassicLinkProfile
import com.easternkite.grrdrivelog.recording.DiagEventLog
import com.easternkite.grrdrivelog.recording.DriveSessionController
import com.easternkite.grrdrivelog.recording.SessionRecovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.koin.core.context.startKoin
import run.thespot.weft.bluetooth.initializeWeftBluetooth
import run.thespot.weft.core.Weft
import run.thespot.weft.navigation.WeftNavController
import run.thespot.weft.navigation.WeftNavEntry
import run.thespot.weft.sensor.gps.initializeWeftGps

/**
 * Composition root: starts Koin, then starts the car link and controller before any screen is needed.
 *
 * A Bluetooth broadcast can wake the process before any screen exists. Graph definitions live in
 * [GrrAppModule], and Koin owns the wiring while Compose reads plain state flows.
 */
class GrrApplication : Application() {
    private companion object {
        const val TAG: String = "GrrApplication"
    }

    public lateinit var koin: Koin
        private set
    lateinit var weft: Weft
        private set
    lateinit var navEntries: List<WeftNavEntry>
        private set
    lateinit var navController: WeftNavController
        private set
    lateinit var appScope: CoroutineScope
        private set
    lateinit var controller: DriveSessionController
        private set
    lateinit var carLinkSource: AndroidCarLinkSource
        private set
    lateinit var store: DriveLogStore
        private set
    lateinit var recovery: SessionRecovery
        private set

    /** The process black box the service, the adapter source and the recorder share. */
    lateinit var diagEvents: DiagEventLog
        private set

    /** True while an activity is visible, which is when a foreground service may be started freely. */
    @Volatile
    var appVisible: Boolean = false
        private set

    override fun onCreate() {
        super.onCreate()
        initializeWeftGps(this)
        initializeWeftBluetooth(this)

        koin = startKoin {
            modules(
                GrrAppModule(this@GrrApplication).module(),
            )
        }.koin
        weft = koin.get<Weft>()
        navEntries = koin.getAll<WeftNavEntry>()
        navController = koin.get<WeftNavController>()
        store = koin.get<DriveLogStore>()
        carLinkSource = koin.get<AndroidCarLinkSource>()
        controller = koin.get<DriveSessionController>()
        recovery = koin.get<SessionRecovery>()
        appScope = koin.get<CoroutineScope>()
        diagEvents = koin.get<DiagEventLog>()
        val settings = koin.get<RecorderSettingsHolder>()
        // The first line of every process: a log that shows it, and the version beside it, is a log that
        // can be put next to a release without asking which APK was installed.
        diagEvents.record("app:process_start", "sdk=${Build.VERSION.SDK_INT}")
        // A live activity outlives the process that posted it. 0.2.25 could leave one per session in the
        // shade (two of them plus the service's own was the 12/13 report), and this build does not post
        // one while the service is up — so anything still on its channel at start is a leftover.
        val swept = LiveActivityCleanup.cancelAll(this)
        if (swept > 0) diagEvents.record("live:sweep", "cancelled $swept")

        appScope.launch {
            controller.state.collect { state ->
                if (state.initialized) settings.update(state.settings)
                syncDriveService(state)
            }
        }
        appScope.launch {
            // Before the listeners come up: a killed process left its last checkpoint open, and the
            // marker says where the drive really stopped. Closing it first means the recovery pass can
            // never mistake a session that just started for the one the last process left behind.
            val recovered = runCatching { recovery.recover() }.getOrNull()
            if (recovered != null) {
                diagEvents.record(
                    "session:recovered",
                    "${recovered.id} kept=${recovered.kept} samples=${recovered.stats.sampleCount}",
                )
            }
            if (recovered != null && recovered.kept) {
                controller.postMessage("이전 주행 기록을 복구했습니다 · ${recovered.stats.sampleCount}개 지점")
                // The other half of closing a lost log: if the process died mid-drive, this launch waits for
                // the car link and starts a segment that continues that drive, instead of leaving the rest
                // of the trip unrecorded until someone opens the app (12/12 lost 2 h 12 min of 2 h 24 min).
                controller.offerResume(recovered)
            }
            // Then prune: a phone that records a commute every day would otherwise keep every track
            // forever. A pass reads file metadata only and never touches the session just recovered,
            // and the controller holds the first pass on an install that never agreed to one — the
            // directory that has just been pruned is the only copy of those drives.
            runCatching { controller.applyRetentionAtLaunch() }
            carLinkSource.start()
            controller.start()
        }
    }

    /** Records whether a screen is visible; the app may start its foreground service only then. */
    fun onAppVisibilityChanged(visible: Boolean) {
        appVisible = visible
        syncDriveService(controller.state.value)
    }

    /**
     * Starts the drive service when the exhaust or a session needs the process kept alive.
     *
     * The exhaust note used to live inside the activity: with the screen off the OBD loop stopped
     * polling and Android eventually froze the process, so the sound died. The service now holds the
     * `mediaPlayback` foreground type for it, which needs a start from a visible app on Android 12+.
     */
    private fun syncDriveService(state: com.easternkite.grrdrivelog.recording.ControllerState) {
        if (!appVisible) return
        val carLinked = state.carLink.status == CarLinkStatus.CONNECTED
        val wanted = state.recorder.isRecording || (state.exhaust.enabled && (carLinked || state.exhaust.playing))
        if (wanted && !DriveSessionService.isRunning) {
            DriveSessionService.start(this)
        }
    }

    /**
     * Called by the CompanionDeviceManager service when the associated car appears.
     *
     * This is the path that still wakes the app on Android 14+, where an implicit Bluetooth
     * broadcast no longer reaches a manifest receiver reliably and a background foreground-service
     * start is refused.
     *
     * Presence is not a connection: the callback also fires for a car that is merely nearby, and
     * filling both classic profiles from it (`accept(CONNECTED)`) made the app believe in a link it had
     * never seen and then miss the day it really went. The profiles are re-read instead, and a link
     * that is really up publishes `CONNECTED` from that answer, which is what starts the session (and
     * cancels a grace stop the same callback had scheduled).
     *
     * The callback names the device that appeared, and an association can outlast the car it was made
     * for (a new head unit, or the wireless Android Auto dongle the driver picked in the chooser).
     * Only the selected car may start the service: the order stays synchronous because the start has
     * to land inside the callback's allowed window, and the re-read below runs either way.
     */
    fun onCompanionDeviceAppeared(deviceAddress: String?) {
        // The callback's own fact is kept as evidence before the re-read: an appearance is what lets a
        // car whose profile query never answers be shown as `차량 신호 감지` instead of nothing, and it
        // keeps the arbiter from calling the car absent while the driver is standing next to it.
        carLinkSource.acceptPresence(appeared = true, deviceAddress = deviceAddress)
        if (carLinkSource.isSelectedCarAddress(deviceAddress)) {
            DriveSessionService.startFromCarLink(this)
        } else {
            Log.i(TAG, "presence for a device that is not the selected car: $deviceAddress")
        }
        appScope.launch {
            runCatching { carLinkSource.confirmConnected() }
        }
    }

    /** Called by the CompanionDeviceManager service when the associated car disappears. */
    fun onCompanionDeviceDisappeared(deviceAddress: String?) {
        // Advisory only: the callback also fires on a momentary presence loss, and freezing it into
        // DISCONNECTED is how a parked car ended a live drive. The evidence is recorded, then the link
        // source re-reads the profiles and only accepts the disconnect when they agree.
        carLinkSource.acceptPresence(appeared = false, deviceAddress = deviceAddress)
        appScope.launch {
            runCatching { carLinkSource.confirmDisconnected() }
        }
    }

    /**
     * Called by the manifest-declared [CarLinkReceiver] before any screen exists.
     *
     * [profile] says which classic profile the broadcast was about, and `null` means the whole link
     * (an ACL drop). Returns whether the observation was about the car the user selected, because only
     * that one may start the recording service.
     */
    fun onSystemCarEvent(
        connected: Boolean,
        deviceName: String?,
        deviceAddress: String?,
        profile: ClassicLinkProfile? = null,
    ): Boolean {
        // An ACL connect names no profile but is real evidence: it is the transport the head unit is
        // on, and on a phone whose profile query stays silent it is the only Bluetooth signal a drive
        // gets. It is kept apart from a profile broadcast so the arbiter can weigh it as what it is.
        if (connected && profile == null) {
            return carLinkSource.acceptAclConnected(deviceName, deviceAddress)
        }
        return carLinkSource.accept(
            CarLinkEvent(
                status = if (connected) CarLinkStatus.CONNECTED else CarLinkStatus.DISCONNECTED,
                deviceName = deviceName,
                deviceAddress = deviceAddress,
                source = when (profile) {
                    ClassicLinkProfile.HEADSET -> "headset"
                    ClassicLinkProfile.A2DP -> "a2dp"
                    null -> "acl"
                },
                atMillis = System.currentTimeMillis(),
            ),
            profile,
        )
    }

    /**
     * Called when the phone's Bluetooth is switched off.
     *
     * The adapter lives in the `:feature:recording` source, so the shell only forwards the fact; the
     * source clears the classic link and emits one disconnect, which is what schedules the stop.
     */
    fun onSystemBluetoothOff() {
        carLinkSource.acceptAdapterOff()
    }
}
