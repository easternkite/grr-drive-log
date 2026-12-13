package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLogRetention
import com.easternkite.grrdrivelog.core.DriveLogRetentionPlan
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.DriveLogSummary
import com.easternkite.grrdrivelog.core.StopCause
import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import com.easternkite.grrdrivelog.core.UdsDiff
import com.easternkite.grrdrivelog.core.UdsDiffProbePlan
import com.easternkite.grrdrivelog.core.UdsDiffReport
import com.easternkite.grrdrivelog.core.UdsDiffReportCodec
import com.easternkite.grrdrivelog.core.UdsProbePlan
import com.easternkite.grrdrivelog.core.UdsProbeReport
import com.easternkite.grrdrivelog.core.UdsProbeReportCodec
import com.easternkite.grrdrivelog.core.UdsProbeResult
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustPreset
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustSynth
import com.easternkite.grrdrivelog.recording.slate.SyncSlatePlayer
import run.thespot.weft.live.LiveActivityPlugin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the home screen renders. */
public data class ControllerState(
    public val recorder: RecorderSnapshot = RecorderSnapshot.Idle,
    public val carLink: CarLinkEvent = CarLinkEvent(CarLinkStatus.UNKNOWN),
    public val settings: RecorderSettings = RecorderSettings(),
    public val sessions: List<DriveLogSummary> = emptyList(),
    public val pendingStopAtMillis: Long? = null,
    public val message: String? = null,
    public val initialized: Boolean = false,
    public val carBluetoothDevices: List<BondedBluetoothDevice> = emptyList(),
    public val carBluetoothPermissionGranted: Boolean = true,
    /** Whether the OS can wake the app when the chosen car Bluetooth device appears. */
    public val carDevicePresence: CarDevicePresenceState = CarDevicePresenceState(),
    public val obd: ObdStatus = ObdStatus(),
    public val obdDevices: List<ObdAdapterDevice> = emptyList(),
    public val obdScanning: Boolean = false,
    public val obdPermissionGranted: Boolean = true,
    /** Whether Android may freeze or kill the app in the background, read by the host. */
    public val batteryOptimization: BatteryOptimizationState = BatteryOptimizationState(),
    public val udsProbe: UdsProbeState = UdsProbeState(),
    public val udsDiff: UdsDiffState = UdsDiffState(),
    /** Virtual exhaust (ASD) playback state for the home screen. */
    public val exhaust: ExhaustSoundState = ExhaustSoundState(),
    /** The session the last [DriveSessionController.stopRecording] ended, for the end notification. */
    public val lastFinished: FinishedSession? = null,
    /**
     * A retention pass the guard is holding because this install has never agreed to one.
     *
     * Nothing has been deleted while this is set: it is what the pass would delete. The home screen
     * shows it until the driver exports the logs or approves the pass.
     */
    public val retention: RetentionNotice? = null,
)

/**
 * A retention pass waiting for the driver's agreement, with the numbers it would cost.
 *
 * The policy is fixed by the release, so these numbers are the only thing the driver can be shown
 * before the pass runs; [pendingIds] is what the backup archive contains.
 */
public data class RetentionNotice(
    /** Sessions the pass would delete, oldest first. */
    public val pendingIds: List<String> = emptyList(),
    /** Bytes those sessions occupy together. */
    public val pendingBytes: Long = 0L,
    /** Count ceiling the pass reached. */
    public val maxFiles: Int = DriveLogRetention.DEFAULT_MAX_FILES,
    /** Byte ceiling the pass reached, in bytes. */
    public val maxTotalBytes: Long = DriveLogRetention.DEFAULT_MAX_TOTAL_BYTES,
    /** How many newest sessions the policy keeps whatever else it does. */
    public val keepNewest: Int = DriveLogRetention.DEFAULT_KEEP_NEWEST,
    /** Age past which a session is dropped even inside the ceilings, in millis. */
    public val maxAgeMillis: Long = DriveLogRetention.DEFAULT_MAX_AGE_MILLIS,
) {
    /** How many sessions the held pass would delete. */
    public val count: Int get() = pendingIds.size
}

/**
 * State of the OS-level device-presence subscription that wakes the app in the background.
 *
 * Android 14 restricts a manifest Bluetooth receiver and a background foreground-service start, so
 * the reliable path is a CompanionDeviceManager association: the system itself calls the app's
 * `CompanionDeviceService` when the associated car appears or disappears. [supported] is false below
 * API 31 (or when the platform refuses the manager), where only the Bluetooth broadcasts remain.
 */
public data class CarDevicePresenceState(
    public val supported: Boolean = false,
    /** The selected car device is associated with the app, so the OS will observe it. */
    public val associated: Boolean = false,
    /** The system's device chooser is being opened for the car; the row shows progress meanwhile. */
    public val requesting: Boolean = false,
    /** The association prompt or the observation request failed; [message] says why. */
    public val message: String? = null,
)

/**
 * Whether the OS is allowed to freeze the app in the background.
 *
 * The drive is recorded by a foreground service, and an OEM power manager (Samsung `잠자는 앱`, Xiaomi
 * `배터리 절약`) can still destroy that service mid-drive. The 12/09 log stopped 11 minutes in with no
 * wake lock held and no battery exemption granted, which is exactly what that looks like. [exempt] is
 * `null` until the host reads it, so a preview or a non-Android host shows no row.
 */
public data class BatteryOptimizationState(
    public val exempt: Boolean? = null,
    /**
     * Whether the app holds `ACCESS_BACKGROUND_LOCATION` (`항상 허용`).
     *
     * A location foreground service started from a Bluetooth broadcast needs it on Android 14+, and a
     * driver who granted `사용 중에만` sees an automatic start fail with no explanation. `null` until the
     * host reads it. It is shown beside the exemption because the two settings are what a driver is
     * usually told to check — and the 12/13 drive had both, so the row states them rather than blaming
     * them.
     */
    public val backgroundLocation: Boolean? = null,
)

/** What the home screen shows about the virtual exhaust. */
public data class ExhaustSoundState(
    public val enabled: Boolean = false,
    public val preset: ExhaustPreset = ExhaustPreset.DEFAULT,
    public val playing: Boolean = false,
    public val testing: Boolean = false,
    /** RPM the synth is currently following, for the caption under the row. */
    public val rpm: Double? = null,
    /** True while the HUD simulator owns virtual exhaust playback. */
    public val simulatorActive: Boolean = false,
)

/** Progress and the last shareable diagnostic report. */
public data class UdsProbeState(
    public val running: Boolean = false,
    public val completed: Int = 0,
    /** Queries the last report counted as positive answers. */
    public val answered: Int = 0,
    public val total: Int = UdsProbePlan.queries.size,
    public val reportJson: String? = null,
    public val reportFileName: String? = null,
) {
    public val hasReport: Boolean get() = reportJson != null
}

/** Which half of the two-step diff scan has been captured. */
public enum class UdsDiffPhase {
    /** Nothing captured yet. */
    IDLE,

    /** The resting pass is stored; the operated pass can run. */
    BASELINE_READY,

    /** Both passes ran and the byte changes below describe them. */
    COMPARED,
}

/** Progress of the two-step diff scan and the last comparison it produced. */
public data class UdsDiffState(
    public val running: Boolean = false,
    public val phase: UdsDiffPhase = UdsDiffPhase.IDLE,
    public val completed: Int = 0,
    public val total: Int = UdsDiffProbePlan.queries.size,
    /** Positive answers the resting pass captured. */
    public val baselineAnswered: Int = 0,
    public val baselineAtMillis: Long? = null,
    /** Queries both passes answered, whether or not their bytes moved. */
    public val compared: Int = 0,
    /** Queries the two passes could not compare: `NO DATA`, a `7F` rejection, or one pass only. */
    public val uncompared: Int = 0,
    /** Queries neither pass answered, i.e. identifiers this car does not expose (`01A4`). */
    public val unanswered: Int = 0,
    /** Payload bytes that moved between the two passes. */
    public val changedBytes: Int = 0,
    /** Queries whose answer changed at all. */
    public val changedEntries: Int = 0,
    public val reportJson: String? = null,
    public val reportFileName: String? = null,
) {
    public val hasBaseline: Boolean get() = phase != UdsDiffPhase.IDLE

    public val hasReport: Boolean get() = reportJson != null
}

/**
 * Single orchestration point between the car link, the trigger policy, and the recorder.
 *
 * The Android app creates one instance per process and forwards Bluetooth events and start/stop
 * commands here; Compose observes [state]. Nothing in this class touches Android, so the automatic
 * start/stop behaviour is covered by host tests with a fake car-link flow and store.
 */
public class DriveSessionController(
    private val recorder: DriveRecorder,
    private val carLink: CarLinkSource,
    private val settingsStore: RecorderSettingsStore,
    private val store: DriveLogStore,
    private val scope: CoroutineScope,
    private val time: TimeSource,
    private val carBluetooth: CarBluetoothDeviceCatalog? = null,
    private val liveActivity: LiveActivityPlugin? = null,
    private val obd: ObdTelemetrySource? = null,
    private val exhaustSynth: ExhaustSynth? = null,
    /** The start slate beep, or `null` on a host that cannot play one. */
    private val syncSlate: SyncSlatePlayer? = null,
    /**
     * Whether the first destructive retention pass has been agreed to.
     *
     * A host that cannot persist the answer (tests, previews) gets [NeverAcknowledgedRetentionGuard],
     * which keeps the pass held: deleting nothing is the only safe default for an unknown install.
     */
    private val retentionGuard: RetentionGuardStore = NeverAcknowledgedRetentionGuard,
    /**
     * The black box, so a link confirmed from the adapter can say so in the session's file.
     */
    private val diagEvents: DiagEventLog? = null,
    /**
     * Whether a foreground notification is already showing this recording's status.
     *
     * `null` means "ask the host" ([hostAvailable]), which is what Android does: the service must post a
     * notification, and it renders the same [DriveStatus], so the live activity would be a second copy of
     * one drive. A host with no foreground notification of its own passes `{ false }` and gets the live
     * activity; a test uses the same seam to exercise it without a service.
     */
    private val hostedByForegroundNotification: (() -> Boolean)? = null,
) {
    private val mutableState = MutableStateFlow(ControllerState())
    public val state: StateFlow<ControllerState> = mutableState.asStateFlow()
    private val livePresenter = DriveLiveActivityPresenter(
        liveActivity = liveActivity,
        time = time,
        vehicleName = { mutableState.value.settings.vehicleName },
        // The foreground service's notification is mandatory on Android and renders the same DriveStatus,
        // so a live activity beside it is a second copy of one drive's status (2026-12-13: three of them).
        hosted = { hostedByForegroundNotification?.invoke() ?: hostAvailable },
        recordDiag = { kind, detail -> diagEvents?.record(kind, detail) },
    )

    /** Last instant the car link was confirmed from adapter traffic; see [confirmCarLinkFromTelemetry]. */
    private var telemetryLinkConfirmedAtMillis: Long = 0L

    /** Last instant any car-link observation said the car was attached; the liveness floor. */
    private var lastCarLinkedAtMillis: Long = 0L

    /** Last instant the session saw the car move; a drive that stands still is ending. */
    private var lastMotionAtMillis: Long = 0L

    /** Distance at the previous motion tick, so a fix without a speed can still show movement. */
    private var lastDistanceMeters: Double = 0.0

    /** Last instant the adapter produced a reading; the stalled-drive stop counts from here. */
    private var lastFreshTelemetryAtMillis: Long = 0L

    private val ignitionPolicy: IgnitionStopPolicy = IgnitionStopPolicy()

    /** Watches for the deliberate pre-drive brake mark that ties the log to a video frame. */
    private val brakeAnchorDetector: BrakeAnchorDetector = BrakeAnchorDetector()
    private val obdConnectMutex: Mutex = Mutex()

    private var stopJob: Job? = null
    private var ignitionTickerJob: Job? = null
    private var obdScanJob: Job? = null
    private var obdLinkJob: Job? = null
    private var udsProbeJob: Job? = null
    private var udsDiffJob: Job? = null
    private var exhaustStartJob: Job? = null
    private var exhaustStarted = false
    private var obdLinkSuppressed = false
    private var obdFailureNoticeShown = false
    private var appInForeground = false
    /** True while the virtual exhaust follows live OBD-II readings, so the source may poll faster. */
    @Volatile
    private var exhaustReactivePolling = false
    /** Resting answers of the diff scan, kept in memory between the two taps. */
    private var udsDiffBaseline: List<UdsProbeResult>? = null
    private var udsDiffBaselineAtMillis: Long? = null
    private var started = false

    /**
     * True while a foreground host (the Android `DriveSessionService`) is standing and watching this
     * controller.
     *
     * The service is the only thing that keeps the process alive with the screen off, so a session that
     * starts without it is a ghost: it records for a few minutes and then the platform freezes the
     * process — the 12/12 drive lost two hours past its 736 s exactly that way. The rule is therefore
     * «no host, no session»: a start request waits for the host and is applied the moment the foreground
     * notification is up, and a host that never comes drops the request instead of recording unseen.
     *
     * It starts `true` because a host that has no service at all (the host JVM tests, a preview) has
     * nothing to wait for. The Android graph lowers it in `GrrAppModule` before anything can start, and
     * the service raises it only after `startForeground` succeeded.
     */
    @Volatile
    private var hostAvailable: Boolean = true

    /** A start this controller accepted but could not apply yet, because no host was standing. */
    private var pendingTrigger: PendingStart? = null

    /** The session a dead process left open, waiting for the car link to come back. */
    private var pendingResume: PendingResume? = null

    /** A start held until a foreground host stands; the message and beep are fixed at request time. */
    private data class PendingStart(
        val trigger: TriggerInfo,
        val message: String?,
        val playSlate: Boolean,
    )

    /** A lost session worth continuing, with how much of the drive the death cost. */
    private data class PendingResume(
        val sessionId: String,
        val lostMillis: Long,
    )

    /** Loads settings and stored sessions, then subscribes to the car link and recorder. */
    public fun start() {
        if (started) return
        started = true
        scope.launch {
            val loaded = runCatching { settingsStore.load() }.getOrElse { RecorderSettings() }
            val sessions = runCatching { store.list() }.getOrDefault(emptyList())
            mutableState.update {
                it.copy(
                    settings = loaded,
                    sessions = sessions,
                    initialized = true,
                    exhaust = it.exhaust.copy(
                        enabled = loaded.exhaustSoundEnabled,
                        preset = loaded.exhaustPreset,
                    ),
                )
            }
            launch {
                recorder.snapshot.collect { snapshot ->
                    mutableState.update { it.copy(recorder = snapshot) }
                    livePresenter.onRecorderSnapshot(snapshot)
                }
            }
            launch { carLink.events.collect { event -> onCarLink(event) } }
            obd?.let { source ->
                launch {
                    source.status.collect { status ->
                        mutableState.update { it.copy(obd = status) }
                        if (status.telemetry != null && status.readingAtMillis > lastFreshTelemetryAtMillis) {
                            lastFreshTelemetryAtMillis = status.readingAtMillis
                        }
                        applyExhaustSound()
                        checkIgnitionStop()
                        if (status.connection == ObdConnectionState.ERROR && obdLinkJob?.isActive != true) {
                            ensureObdLink(initialDelayMillis = OBD_RECONNECT_BACKOFF_MILLIS.first())
                        }
                    }
                }
            }
            exhaustSynth?.let { synth ->
                launch {
                    synth.playing.collect { isPlaying ->
                        if (!isPlaying) exhaustStarted = false
                        mutableState.update { current ->
                            current.copy(
                                exhaust = current.exhaust.copy(
                                    playing = isPlaying,
                                    testing = if (isPlaying) current.exhaust.testing else false,
                                ),
                            )
                        }
                    }
                }
            }
            applyExhaustSound()
            refreshCarBluetoothDevices()
            refreshObdPermission()
            ensureObdLink()
        }
    }

    /**
     * Tracks whether the app UI is visible so the saved OBD-II adapter can be connected and kept
     * alive without requiring the user to pick it again on every launch.
     */
    public fun setAppInForeground(foreground: Boolean) {
        appInForeground = foreground
        if (foreground) {
            ensureObdLink()
        } else if (!isObdLinkWanted()) {
            stopObdLink()
        }
    }

    /** Starts a session on the user's command, whatever the car link says. */
    public fun startManual(): Boolean {
        if (recorder.isRecording) return false
        // A drive the driver started by hand is the drive being recorded: a lost session from an earlier
        // process is not continued behind it.
        pendingResume = null
        val start = PendingStart(trigger = TriggerInfo(TriggerKind.MANUAL), message = null, playSlate = true)
        if (!hostAvailable) {
            pendingTrigger = start
            return true
        }
        return beginSession(start.trigger, start.message, start.playSlate)
    }

    /**
     * Told by the foreground host whether it is standing.
     *
     * `true` is sent once `startForeground` succeeded and is what releases a start request that arrived
     * while the service was still coming up (a Bluetooth broadcast wakes the process, the trigger runs
     * before the notification exists — with the old order that session had no host at all). `false` is
     * sent when the foreground start was refused and again from `onDestroy`: the held request is dropped,
     * because the driver has been told the automatic start failed and a drive that begins minutes later,
     * with no notification and no known start, is worse than one that never begins.
     */
    public fun setRecordingHost(available: Boolean) {
        hostAvailable = available
        val pending = pendingTrigger
        if (!available) {
            pendingTrigger = null
            return
        }
        if (pending == null || recorder.isRecording) return
        pendingTrigger = null
        beginSession(pending.trigger, pending.message, pending.playSlate)
    }

    /** True while a foreground host is standing; see [setRecordingHost]. */
    public val recordingHost: Boolean get() = hostAvailable

    /** True when a lost session is waiting to be continued; the wake-up receiver asks this. */
    public val hasPendingResume: Boolean get() = pendingResume != null

    /**
     * Remembers the session a dead process left open, so the next car-link contact continues it.
     *
     * The recorder's marker and [SessionRecovery] already close that log where its heartbeat stops; this
     * is the other half — a new segment that starts there, so the drive keeps being written down instead
     * of waiting for the driver to open the app (the 12/12 drive lost 2 h 12 min of 2 h 24 min that way).
     * It is only offered when the loss is real ([RESUME_MIN_LOST_MILLIS]: a live session or a restart a
     * few seconds after a stop is not a lost drive) and only kept as a wish: the segment starts when the
     * car link is connected again and the automatic-start setting allows it, exactly like any other
     * automatic start.
     */
    public fun offerResume(recovered: RecoveredSession?, nowMillis: Long = time.nowMillis()) {
        if (recovered == null || !recovered.kept) return
        if (recorder.isRecording) return
        val lost = (nowMillis - recovered.endedAtMillis).coerceAtLeast(0L)
        if (lost < RESUME_MIN_LOST_MILLIS) return
        pendingResume = PendingResume(sessionId = recovered.id, lostMillis = lost)
    }

    /**
     * Starts the session [trigger] describes and arms everything that follows a start.
     *
     * [playSlate] is false for a resumed segment: the start beep is a video sync point, and a second
     * beep in the middle of a drive would be a false one.
     */
    private fun beginSession(trigger: TriggerInfo, message: String?, playSlate: Boolean): Boolean {
        cancelPendingStop()
        if (!recorder.start(trigger)) return false
        ignitionPolicy.reset()
        brakeAnchorDetector.reset()
        // The liveness clock belongs to the session: a previous drive's last movement must not keep a
        // new parked session alive, nor its silence end one that just began.
        lastMotionAtMillis = 0L
        lastDistanceMeters = 0.0
        startIgnitionMonitor()
        restartObdLinkForRecording()
        if (playSlate) playStartSyncSlate()
        if (message != null) mutableState.update { it.copy(message = message) }
        return true
    }

    /** What the home screen says about a session [trigger] started. */
    private fun startMessageFor(trigger: TriggerInfo, lostMillis: Long? = null): String? = when (trigger.kind) {
        TriggerKind.MANUAL -> null
        TriggerKind.CAR_BLUETOOTH -> if (mutableState.value.settings.carSelectionIsWirelessProxy()) {
            WIRELESS_PROXY_START_MESSAGE
        } else {
            CAR_LINK_START_MESSAGE
        }

        TriggerKind.RESUME -> resumeMessage(lostMillis ?: 0L)
    }

    /** The notice for a continued drive: it says the recording broke and how much it did not capture. */
    private fun resumeMessage(lostMillis: Long): String =
        "기록이 끊겨 이어서 기록합니다 · 이전 구간 ${lostMillis.coerceAtLeast(0L) / 60_000L}분"

    /** Ends the active session now. */
    public suspend fun stopRecording(cause: StopCause = StopCause.MANUAL): FinishedSession? =
        stopRecordingInternal(overrideMessage = null, cause = cause)

    /**
     * The stop runs under [NonCancellable]. Every caller is either the screen, the disconnect grace
     * timer or a service that is about to be destroyed, and the final save must outlive a cancellation
     * of that caller's scope; the finished state and the adapter hand-back afterwards are part of the
     * same close-out.
     */
    private suspend fun stopRecordingInternal(
        overrideMessage: String?,
        cause: StopCause = StopCause.MANUAL,
    ): FinishedSession? = withContext(NonCancellable) { closeSession(overrideMessage, cause) }

    private suspend fun closeSession(overrideMessage: String?, cause: StopCause): FinishedSession? {
        cancelPendingStop()
        // A drive that just ended is not continued: whatever earlier process was lost, this session is
        // the record of the trip now.
        pendingResume = null
        stopIgnitionMonitor()
        ignitionPolicy.reset()
        // The probe owns the adapter link while it runs, and stopping releases that link.
        cancelUdsProbe()
        stopObdLink()
        val finished = recorder.stop(cause)
        if (finished != null) livePresenter.onFinished(finished)
        // Disconnecting hands the adapter back to other diagnostic apps on the phone, but the virtual
        // exhaust still needs live RPM with the screen off, so the link is re-evaluated afterwards.
        obd?.let { source -> runCatching { source.disconnect() } }
        applyExhaustSound()
        ensureObdLink()
        // A finished drive is the natural moment to prune: the directory has just changed, nothing is
        // being written to it any more, and the pass costs one directory listing.
        val retentionDeleted = retentionPass(time.nowMillis())
        val retentionClause = when {
            mutableState.value.retention != null -> "보관 정리 확인 필요"
            retentionDeleted != null && retentionDeleted > 0 -> "오래된 로그 ${retentionDeleted}개 정리"
            else -> null
        }
        refreshSessions()
        if (finished != null) {
            val savedMessage = when {
                finished.saved -> "주행 로그를 저장했습니다 · ${finished.stats.sampleCount}개 지점"
                finished.discardReason == DiscardReason.TOO_SHORT -> "너무 짧아 저장하지 않았습니다"
                finished.discardReason == DiscardReason.TOO_LITTLE_MOVEMENT -> "이동 거리가 짧아 저장하지 않았습니다"
                else -> null
            }
            // A close-out whose write did not reach the disk is not "saved"; saying so is the only
            // signal the driver gets, and it is true even when a cause message is overridden in.
            val saveFailed = !finished.saved && finished.discardReason == null
            mutableState.update {
                it.copy(
                    lastFinished = finished,
                    message = if (saveFailed) {
                        SAVE_FAILED_MESSAGE
                    } else {
                        overrideMessage ?: joinedMessages(savedMessage, retentionClause)
                    },
                )
            }
        }
        return finished
    }

    /**
     * The launch retention pass.
     *
     * It runs after recovery and before the car link, so a pass can never race the session the previous
     * process left open. What it adds over a bare [DriveLogStore.enforceRetention] is the guard: on an
     * install that has never agreed to the policy, a pass that would delete anything says so and deletes
     * nothing until [approveRetention].
     */
    public suspend fun applyRetentionAtLaunch() {
        val deleted = retentionPass(time.nowMillis())
        if (deleted != null && deleted > 0) {
            postMessage("보관 정책으로 오래된 로그 ${deleted}개를 정리했습니다")
        }
    }

    /**
     * Approves the held pass: records the agreement, then deletes what the policy no longer keeps.
     *
     * The agreement is written after the pass, not before, so a pass that fails to delete anything is
     * still remembered as agreed (the driver approved the policy, not a particular file count) while a
     * crash mid-pass leaves the next launch still held.
     */
    public suspend fun approveRetention() {
        val now = time.nowMillis()
        val deleted = runCatching { store.enforceRetention(now) }.getOrDefault(emptyList())
        runCatching { retentionGuard.acknowledge(now) }
        publishRetention(null)
        refreshSessions()
        postMessage(
            if (deleted.isEmpty()) {
                "보관 한도 안에 있어 정리할 로그가 없습니다"
            } else {
                "보관 정책으로 오래된 로그 ${deleted.size}개를 정리했습니다"
            },
        )
    }

    /** Hides the notice for this session; the sessions stay and the pass stays held. */
    public fun dismissRetentionNotice() {
        publishRetention(null)
    }

    /**
     * Writes the sessions the held pass would delete into a ZIP at [destinationPath], and returns how
     * many it wrote.
     *
     * With no held pass it archives every stored session, which is also the only whole-directory export
     * the app has: the sessions are excluded from cloud backup and device transfer, so this archive is
     * the driver's copy.
     */
    public suspend fun exportPendingRetention(destinationPath: String): Int =
        runCatching { store.exportArchive(destinationPath, mutableState.value.retention?.pendingIds) }
            .getOrDefault(0)

    /**
     * One retention pass behind the guard, returning how many sessions it deleted (`null` when the
     * directory is inside every ceiling or the pass is held).
     */
    private suspend fun retentionPass(nowMillis: Long): Int? {
        val plan = runCatching { store.pendingRetention(nowMillis) }.getOrNull() ?: return null
        if (plan.isEmpty) {
            publishRetention(null)
            return null
        }
        if (!retentionAgreed()) {
            publishRetention(plan.notice())
            return null
        }
        val deleted = runCatching { store.enforceRetention(nowMillis) }.getOrDefault(emptyList())
        publishRetention(null)
        return deleted.size
    }

    /** True once this install has agreed to a pass; an unreadable guard counts as not agreed. */
    private suspend fun retentionAgreed(): Boolean =
        runCatching { retentionGuard.acknowledgedAtMillis() }.getOrNull() != null

    private fun publishRetention(notice: RetentionNotice?) {
        if (mutableState.value.retention == notice) return
        mutableState.update { current -> current.copy(retention = notice) }
    }

    private fun DriveLogRetentionPlan.notice(): RetentionNotice = RetentionNotice(
        pendingIds = ids,
        pendingBytes = bytes,
        maxFiles = maxFiles,
        maxTotalBytes = maxTotalBytes,
        keepNewest = keepNewest,
        maxAgeMillis = maxAgeMillis,
    )

    /** Joins the parts of a snackbar message with the separator the rest of the app uses. */
    private fun joinedMessages(vararg parts: String?): String? =
        parts.filterNotNull().takeIf { kept -> kept.isNotEmpty() }?.joinToString(" · ")

    public suspend fun updateSettings(transform: (RecorderSettings) -> RecorderSettings) {
        val updated = transform(mutableState.value.settings)
        settingsStore.save(updated)
        mutableState.update { current ->
            current.copy(
                settings = updated,
                exhaust = current.exhaust.copy(
                    enabled = updated.exhaustSoundEnabled,
                    preset = updated.exhaustPreset,
                ),
            )
        }
        applyExhaustSound()
        ensureObdLink()
    }

    /** Enables or disables the real-time virtual exhaust synthesizer. */
    public suspend fun setExhaustSoundEnabled(enabled: Boolean) {
        updateSettings { it.copy(exhaustSoundEnabled = enabled) }
    }

    /** Enables or disables the start slate beep; the change applies from the next session. */
    public suspend fun setSyncSlateEnabled(enabled: Boolean) {
        updateSettings { it.copy(syncSlateEnabled = enabled) }
    }

    /**
     * Plays the start slate beep for the session that just started, then stamps it onto the log.
     *
     * Runs outside [DriveRecorder.start] and its lock: the beep is scheduled by the platform and the
     * GPS collector must never wait for audio. Every path that leaves no beep (no player, the setting
     * off, a refused platform call) simply leaves `SessionMeta.syncBeepAtMillis` absent, so the log
     * renders exactly as it did before this feature existed.
     */
    private fun playStartSyncSlate() {
        val slate = syncSlate ?: return
        if (!mutableState.value.settings.syncSlateEnabled) return
        val emitted = runCatching { slate.emit() }.getOrDefault(false)
        if (!emitted) return
        recorder.attachSyncBeep(time.nowMillis())
    }

    /** Persists the chosen engine preset and restarts playback on it if currently running. */
    public suspend fun selectExhaustPreset(preset: ExhaustPreset) {
        val synth = exhaustSynth
        val wasPlaying = synth?.playing?.value == true
        val wasTesting = mutableState.value.exhaust.testing
        updateSettings { it.copy(exhaustPreset = preset) }
        if (synth != null && wasPlaying) {
            exhaustStartJob?.cancel()
            exhaustStartJob = null
            if (wasTesting) {
                mutableState.update { current ->
                    current.copy(exhaust = current.exhaust.copy(testing = false))
                }
            }
            val volume = mutableState.value.settings.exhaustVolume
            val restarted = runCatching {
                synth.stop()
                synth.start(preset, volume)
            }.isSuccess
            exhaustStarted = restarted && synth.playing.value
            mutableState.update { current ->
                current.copy(exhaust = current.exhaust.copy(playing = synth.playing.value))
            }
        }
    }

    /** Plays the short demo RPM sweep on the currently selected engine preset. */
    public fun playExhaustTestSweep() {
        val synth = exhaustSynth ?: return
        val settings = mutableState.value.settings
        mutableState.update { current ->
            current.copy(exhaust = current.exhaust.copy(testing = true))
        }
        val result = runCatching {
            synth.playTestSweep(settings.exhaustPreset, settings.exhaustVolume)
        }
        if (result.isFailure) {
            mutableState.update { current ->
                current.copy(exhaust = current.exhaust.copy(testing = false, playing = synth.playing.value))
            }
        } else {
            mutableState.update { current ->
                current.copy(exhaust = current.exhaust.copy(playing = synth.playing.value))
            }
        }
    }

    /** Starts simulator-owned virtual exhaust playback on [preset], independent of OBD-II status. */
    public fun startSimulatorExhaust(preset: ExhaustPreset) {
        exhaustStartJob?.cancel()
        exhaustStartJob = null
        setExhaustReactivePolling(false)
        val synth = exhaustSynth
        val volume = mutableState.value.settings.exhaustVolume
        mutableState.update { current ->
            current.copy(
                exhaust = current.exhaust.copy(
                    simulatorActive = true,
                    preset = preset,
                    testing = false,
                ),
            )
        }
        if (synth == null) return
        exhaustStartJob = scope.launch {
            val startedOk = runCatching {
                synth.start(preset, volume)
            }.isSuccess
            if (!mutableState.value.exhaust.simulatorActive) {
                if (startedOk) runCatching { synth.stop() }
                return@launch
            }
            exhaustStarted = startedOk && synth.playing.value
            mutableState.update { current ->
                current.copy(
                    exhaust = current.exhaust.copy(
                        playing = synth.playing.value,
                        preset = preset,
                    ),
                )
            }
        }
    }

    /** Forwards simulator RPM and throttle targets to the synth while simulator playback is active. */
    public fun updateSimulatorTelemetry(rpm: Double?, throttlePercent: Double?) {
        if (!mutableState.value.exhaust.simulatorActive) return
        exhaustSynth?.let { synth ->
            runCatching { synth.updateTarget(rpm, throttlePercent) }
        }
        mutableState.update { current ->
            current.copy(exhaust = current.exhaust.copy(rpm = rpm))
        }
    }

    /** Switches the simulator's engine preset and restarts playback immediately when active. */
    public suspend fun selectSimulatorPreset(preset: ExhaustPreset) {
        mutableState.update { current ->
            current.copy(exhaust = current.exhaust.copy(preset = preset))
        }
        val synth = exhaustSynth ?: return
        if (!mutableState.value.exhaust.simulatorActive) return
        exhaustStartJob?.cancel()
        exhaustStartJob = null
        val volume = mutableState.value.settings.exhaustVolume
        val restarted = runCatching {
            synth.stop()
            synth.start(preset, volume)
        }.isSuccess
        if (!mutableState.value.exhaust.simulatorActive) {
            if (restarted) runCatching { synth.stop() }
            return
        }
        exhaustStarted = restarted && synth.playing.value
        mutableState.update { current ->
            current.copy(
                exhaust = current.exhaust.copy(
                    playing = synth.playing.value,
                    preset = preset,
                ),
            )
        }
    }

    /** Releases simulator ownership of virtual exhaust playback and restores OBD-driven ASD state. */
    public fun stopSimulatorExhaust() {
        if (!mutableState.value.exhaust.simulatorActive) return
        exhaustStartJob?.cancel()
        exhaustStartJob = null
        exhaustStarted = false
        mutableState.update { current ->
            current.copy(
                exhaust = current.exhaust.copy(
                    simulatorActive = false,
                    preset = current.settings.exhaustPreset,
                    playing = false,
                    rpm = null,
                ),
            )
        }
        exhaustSynth?.let { synth -> runCatching { synth.stop() } }
        applyExhaustSound()
    }

    /** Refreshes the paired-device picker state when a catalog is available. */
    public fun refreshCarBluetoothDevices() {
        val catalog = carBluetooth ?: return
        val devices = catalog.bondedDevices()
        val permissionGranted = catalog.canReadBondedDevices()
        mutableState.update {
            it.copy(
                carBluetoothDevices = devices,
                carBluetoothPermissionGranted = permissionGranted,
            )
        }
    }

    /** Persists the selected car device, then refreshes the platform link and picker state. */
    public suspend fun selectCarBluetoothDevice(device: BondedBluetoothDevice?) {
        updateSettings { current ->
            current.copy(
                selectedCarBluetoothAddress = device?.address,
                selectedCarBluetoothName = device?.name,
                autoStartOnCarBluetooth = if (device == null) current.autoStartOnCarBluetooth else true,
            )
        }
        carBluetooth?.onCarSelectionChanged()
        refreshCarBluetoothDevices()
    }

    /** Re-reads whether the app may scan for BLE peripherals. */
    public fun refreshObdPermission() {
        mutableState.update { it.copy(obdPermissionGranted = obd?.canScan() == true) }
    }

    /**
     * Publishes the CompanionDeviceManager state the Android host read, so the car section can ask
     * for the one-time device access that keeps automatic start/stop working in the background.
     */
    public fun updateCarDevicePresence(
        supported: Boolean,
        associated: Boolean,
        message: String? = null,
        requesting: Boolean = false,
    ) {
        mutableState.update {
            it.copy(
                carDevicePresence = CarDevicePresenceState(
                    supported = supported,
                    associated = associated,
                    requesting = requesting,
                    message = message,
                ),
            )
        }
    }

    /**
     * Collects nearby BLE peripherals for a few seconds. Every device is listed, because the
     * advertisement does not always name the vendor service; devices that do advertise `0xFFF0`
     * sort first and carry the picker's OBD badge.
     */
    public fun scanObdAdapters() {
        val source = obd ?: return
        if (!source.canScan()) {
            mutableState.update {
                it.copy(
                    obdPermissionGranted = false,
                    message = "블루투스 권한을 허용하면 OBD-II 어댑터를 찾을 수 있습니다",
                )
            }
            return
        }
        obdScanJob?.cancel()
        mutableState.update {
            it.copy(obdScanning = true, obdDevices = emptyList(), obdPermissionGranted = true)
        }
        obdScanJob = scope.launch {
            val found = linkedMapOf<String, ObdAdapterDevice>()
            try {
                withTimeoutOrNull(OBD_SCAN_DURATION_MILLIS) {
                    source.scan().collect { device ->
                        val known = found[device.id]
                        if (known == null || (device.rssi ?: Int.MIN_VALUE) >= (known.rssi ?: Int.MIN_VALUE)) {
                            found[device.id] = device
                        }
                        mutableState.update { it.copy(obdDevices = found.values.sortedWith(OBD_ADAPTER_ORDER)) }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.update { it.copy(message = "OBD-II 어댑터 검색에 실패했습니다") }
            } finally {
                mutableState.update { it.copy(obdScanning = false) }
            }
        }
    }

    /** Persists the picked adapter and connects to it; clearing the pick closes the link. */
    public suspend fun selectObdAdapter(device: ObdAdapterDevice?) {
        cancelUdsProbe()
        updateSettings { current ->
            current.copy(
                selectedObdAdapterAddress = device?.id,
                selectedObdAdapterName = device?.name,
                obdTelemetryEnabled = if (device == null) current.obdTelemetryEnabled else true,
            )
        }
        obdScanJob?.cancel()
        obdScanJob = null
        mutableState.update { it.copy(obdDevices = emptyList(), obdScanning = false) }
        if (device == null) {
            obdLinkSuppressed = true
            disconnectObdAdapter()
        } else {
            obdLinkSuppressed = false
            connectObdAdapter()
        }
    }

    /** Opens the selected adapter, configures it, and reads one round so the user sees it works. */
    public suspend fun connectObdAdapter() {
        val source = obd ?: return
        cancelUdsProbe()
        val address = mutableState.value.settings.selectedObdAdapterAddress?.takeIf { it.isNotBlank() }
        if (address == null) {
            mutableState.update { it.copy(message = "OBD-II 어댑터를 먼저 선택하세요") }
            return
        }
        obdLinkSuppressed = false
        obdFailureNoticeShown = false
        stopObdLink()
        try {
            obdConnectMutex.withLock {
                source.connect(address)
            }
            val reading = source.poll()
            val identity = source.status.value.adapterIdentity?.takeIf { it.isNotBlank() } ?: "ELM327"
            mutableState.update {
                it.copy(
                    obd = source.status.value,
                    message = if (reading == null) {
                        "$identity 연결됨 · 차량 응답 없음"
                    } else {
                        "$identity 연결됨 · 실시간 데이터 수신 중"
                    },
                )
            }
            applyExhaustSound()
            ensureObdLink()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            mutableState.update {
                it.copy(obd = source.status.value, message = "OBD-II 어댑터에 연결하지 못했습니다")
            }
            applyExhaustSound()
            ensureObdLink()
        }
    }

    /** Closes the adapter link and stops polling, so another diagnostic app can take it. */
    public suspend fun disconnectObdAdapter() {
        obdLinkSuppressed = true
        cancelUdsProbe()
        stopObdLink()
        val source = obd ?: return
        runCatching { source.disconnect() }
        mutableState.update { it.copy(obd = source.status.value) }
        applyExhaustSound()
    }

    /** Turns telemetry on or off; turning it off also releases the adapter. */
    public suspend fun setObdTelemetryEnabled(enabled: Boolean) {
        updateSettings { it.copy(obdTelemetryEnabled = enabled) }
        if (!enabled) {
            obdLinkSuppressed = true
            disconnectObdAdapter()
        } else {
            obdLinkSuppressed = false
            ensureObdLink()
        }
    }

    /** Runs a read-only ECU probe without changing the active recording. */
    public fun runUdsProbe() {
        val source = obd ?: return
        if (mutableState.value.udsProbe.running || udsProbeJob?.isActive == true) return
        udsProbeJob = scope.launch {
            if (mutableState.value.udsProbe.running) return@launch
            val previousProbe = mutableState.value.udsProbe
            var reportCreated = false
            var cancelled = false
            stopObdLink()
            try {
                val address = mutableState.value.settings.selectedObdAdapterAddress
                    ?.takeIf(String::isNotBlank)
                if (address == null) {
                    mutableState.update { it.copy(message = "OBD-II 어댑터를 먼저 선택하세요") }
                    return@launch
                }
                obdConnectMutex.withLock {
                    if (!source.status.value.isConnected) source.connect(address)
                }

                mutableState.update {
                    it.copy(
                        udsProbe = UdsProbeState(
                            running = true,
                            completed = 0,
                            total = UdsProbePlan.queries.size,
                        ),
                        message = "UDS 프로브를 시작합니다 · 읽기 전용 질의 ${UdsProbePlan.queries.size}건",
                    )
                }
                val results = source.probe(UdsProbePlan.queries) {
                    mutableState.update { current ->
                        current.copy(udsProbe = current.udsProbe.copy(completed = current.udsProbe.completed + 1))
                    }
                }
                val report = UdsProbeReport(
                    createdAtMillis = time.nowMillis(),
                    adapterIdentity = source.status.value.adapterIdentity,
                    vehicleName = mutableState.value.settings.vehicleName,
                    results = results,
                )
                val json = UdsProbeReportCodec.encode(report)
                mutableState.update {
                    it.copy(
                        udsProbe = UdsProbeState(
                            running = false,
                            completed = results.size,
                            answered = report.answeredCount,
                            total = results.size,
                            reportJson = json,
                            reportFileName = UdsProbeReportCodec.fileName(report.createdAtMillis),
                        ),
                        message = "UDS 프로브 완료 · 응답 ${report.answeredCount}건 / ${results.size}건",
                    )
                }
                reportCreated = true
            } catch (error: CancellationException) {
                cancelled = true
                throw error
            } catch (_: Exception) {
                mutableState.update {
                    it.copy(message = "UDS 프로브가 중단됐습니다 · OBD-II 연결을 확인하세요")
                }
            } finally {
                mutableState.update { current ->
                    current.copy(
                        udsProbe = if (reportCreated) current.udsProbe.copy(running = false)
                        else previousProbe.copy(running = false),
                    )
                }
                udsProbeJob = null
                if (!cancelled) ensureObdLink()
            }
        }
    }

    /**
     * First tap of the diff scan: records the resting answers of every controller in
     * [UdsDiffProbePlan] while the car stands still, and keeps them until the second tap.
     */
    public fun captureUdsDiffBaseline() {
        startUdsDiffScan(isBaseline = true)
    }

    /**
     * Second tap of the diff scan: records the answers again while the driver holds the steering
     * wheel, the brake and the accelerator, compares them with the resting pass, and publishes a
     * shareable report.
     */
    public fun captureUdsDiffAction() {
        startUdsDiffScan(isBaseline = false)
    }

    private fun startUdsDiffScan(isBaseline: Boolean) {
        val source = obd ?: return
        if (mutableState.value.udsDiff.running || udsDiffJob?.isActive == true) return
        if (!isBaseline && udsDiffBaseline == null) {
            mutableState.update { it.copy(message = "기준(정지)을 먼저 찍으세요") }
            return
        }
        udsDiffJob = scope.launch {
            val previous = mutableState.value.udsDiff
            var cancelled = false
            stopObdLink()
            try {
                val address = mutableState.value.settings.selectedObdAdapterAddress
                    ?.takeIf(String::isNotBlank)
                if (address == null) {
                    mutableState.update { it.copy(message = "OBD-II 어댑터를 먼저 선택하세요") }
                    return@launch
                }
                obdConnectMutex.withLock {
                    if (!source.status.value.isConnected) source.connect(address)
                }

                val total = UdsDiffProbePlan.queries.size
                mutableState.update {
                    it.copy(
                        udsDiff = previous.copy(running = true, completed = 0, total = total),
                        message = if (isBaseline) {
                            "기준(정지)을 찍는 중입니다 · 차를 세운 채 기다리세요"
                        } else {
                            "조작(핸들·페달)을 찍는 중입니다 · 그대로 잡고 계세요"
                        },
                    )
                }
                val results = source.probe(
                    queries = UdsDiffProbePlan.queries,
                    queryTimeoutMillis = UdsDiffProbePlan.QUERY_TIMEOUT_MILLIS,
                ) { result ->
                    mutableState.update { current ->
                        current.copy(udsDiff = current.udsDiff.copy(completed = current.udsDiff.completed + 1))
                    }
                }
                if (isBaseline) {
                    udsDiffBaseline = results
                    udsDiffBaselineAtMillis = time.nowMillis()
                    val answered = results.count(UdsProbeResult::isPositiveResponse)
                    mutableState.update {
                        it.copy(
                            udsDiff = UdsDiffState(
                                running = false,
                                phase = UdsDiffPhase.BASELINE_READY,
                                completed = results.size,
                                total = results.size,
                                baselineAnswered = answered,
                                baselineAtMillis = udsDiffBaselineAtMillis,
                            ),
                            message = "기준(정지)을 찍었습니다 · 핸들·페달을 잡은 뒤 2단계를 누르세요",
                        )
                    }
                } else {
                    val baseline = udsDiffBaseline
                    if (baseline == null) {
                        mutableState.update {
                            it.copy(udsDiff = previous.copy(running = false), message = "기준(정지)을 먼저 찍으세요")
                        }
                        return@launch
                    }
                    val createdAtMillis = time.nowMillis()
                    val report = UdsDiffReport(
                        createdAtMillis = createdAtMillis,
                        baselineAtMillis = udsDiffBaselineAtMillis,
                        adapterIdentity = source.status.value.adapterIdentity,
                        vehicleName = mutableState.value.settings.vehicleName,
                        entries = UdsDiff.compare(baseline, results),
                        uncompared = UdsDiff.uncompared(baseline, results),
                        baseline = baseline,
                        action = results,
                    )
                    val json = UdsDiffReportCodec.encode(report)
                    mutableState.update {
                        it.copy(
                            udsDiff = UdsDiffState(
                                running = false,
                                phase = UdsDiffPhase.COMPARED,
                                completed = results.size,
                                total = results.size,
                                baselineAtMillis = udsDiffBaselineAtMillis,
                                baselineAnswered = baseline.count(UdsProbeResult::isPositiveResponse),
                                compared = report.comparedCount,
                                uncompared = report.uncomparedCount,
                                unanswered = report.unansweredInBothPassesCount,
                                changedBytes = report.changedByteCount,
                                changedEntries = report.changedEntryCount,
                                reportJson = json,
                                reportFileName = UdsDiffReportCodec.fileName(createdAtMillis),
                            ),
                            message = buildString {
                                append("비교 스캔 완료 · 변경 바이트 ${report.changedByteCount}곳 / ${report.changedEntryCount}개 항목")
                                if (report.uncomparedCount > 0) {
                                    append(" · 미응답 ${report.uncomparedCount}건(양쪽 모두 ${report.unansweredInBothPassesCount}건)")
                                }
                            },
                        )
                    }
                }
            } catch (error: CancellationException) {
                cancelled = true
                throw error
            } catch (_: Exception) {
                mutableState.update {
                    it.copy(
                        udsDiff = previous.copy(running = false),
                        message = "비교 스캔이 중단됐습니다 · OBD-II 연결을 확인하세요",
                    )
                }
            } finally {
                mutableState.update { current -> current.copy(udsDiff = current.udsDiff.copy(running = false)) }
                udsDiffJob = null
                if (!cancelled) ensureObdLink()
            }
        }
    }

    public suspend fun refreshSessions() {
        mutableState.update { it.copy(sessions = store.list()) }
    }

    public suspend fun deleteSession(id: String): Boolean {
        val removed = store.delete(id)
        refreshSessions()
        return removed
    }

    /** Raw JSON for sharing, or `null` when the session is gone. */
    public suspend fun exportJson(id: String): String? = store.readRaw(id)

    public fun clearMessage() {
        mutableState.update { it.copy(message = null) }
    }

    private fun onCarLink(event: CarLinkEvent) {
        mutableState.update { it.copy(carLink = event) }
        if (event.status == CarLinkStatus.CONNECTED) {
            lastCarLinkedAtMillis = time.nowMillis()
        }
        when (val decision = CarTriggerPolicy { mutableState.value.settings }
            .onCarLink(event, recorder.isRecording, time.nowMillis())) {
            is TriggerDecision.StartSession -> {
                // A lost drive is continued before a fresh one is started: the car coming back after a
                // process death is the same drive, and the policy's own rule (auto-start on the car link)
                // has already said this link may start a session at all.
                val resume = pendingResume
                if (resume != null) {
                    pendingResume = null
                    val trigger = TriggerInfo(
                        kind = TriggerKind.RESUME,
                        deviceName = decision.deviceName,
                        deviceAddress = decision.deviceAddress,
                        resumedFrom = resume.sessionId,
                    )
                    val message = startMessageFor(trigger, resume.lostMillis)
                    if (hostAvailable) {
                        beginSession(trigger, message, playSlate = false)
                    } else {
                        pendingTrigger = PendingStart(trigger, message, playSlate = false)
                    }
                } else {
                    val trigger = TriggerInfo(decision.trigger, decision.deviceName, decision.deviceAddress)
                    val message = startMessageFor(trigger)
                    if (hostAvailable) {
                        beginSession(trigger, message, playSlate = true)
                    } else {
                        pendingTrigger = PendingStart(trigger, message, playSlate = true)
                    }
                }
            }

            is TriggerDecision.ScheduleStop -> {
                mutableState.update { it.copy(pendingStopAtMillis = decision.atMillis) }
                val delayMillis = (decision.atMillis - time.nowMillis()).coerceAtLeast(0L)
                stopJob?.cancel()
                stopJob = scope.launch {
                    delay(delayMillis)
                    if (!recorder.isRecording) return@launch
                    // The grace window is about to end. One event said DISCONNECTED, but the platform's
                    // presence callback and the profile broadcasts disagree often enough that a false
                    // disconnect used to end the drive silently; re-read the real link before closing.
                    val stillConnected = runCatching { carLink.confirmConnected() }.getOrNull()
                    val verdict = CarTriggerPolicy { mutableState.value.settings }
                        .onGraceElapsed(stillConnected)
                    if (verdict == TriggerDecision.CancelScheduledStop) {
                        cancelPendingStop()
                        mutableState.update {
                            it.copy(message = "차량 블루투스가 실제로는 연결되어 있어 종료를 취소했습니다")
                        }
                        return@launch
                    }
                    stopRecordingInternal(overrideMessage = CAR_LINK_STOP_MESSAGE, cause = StopCause.BT_GRACE)
                }
            }

            TriggerDecision.CancelScheduledStop -> {
                cancelPendingStop()
                mutableState.update { it.copy(message = "차량 블루투스가 다시 연결되어 종료를 취소했습니다") }
            }

            TriggerDecision.None -> Unit
        }
        ensureObdLink()
    }

    private fun isObdLinkWanted(): Boolean {
        if (obd == null) return false
        val state = mutableState.value
        val address = state.settings.selectedObdAdapterAddress?.takeIf(String::isNotBlank) ?: return false
        // The last clause is what makes 14:51 survivable: a foreground host stands (the companion callback
        // started the service), a car is selected, and the Bluetooth profiles have not answered either way
        // — Android Auto's usual state. Without polling the adapter here, the link could never be confirmed
        // from it, because the adapter was only polled once something else had already confirmed the car.
        return state.settings.obdTelemetryEnabled &&
            !obdLinkSuppressed &&
            (
                recorder.isRecording || appInForeground ||
                    state.carLink.status == CarLinkStatus.CONNECTED ||
                    (hostAvailable && state.carLink.status == CarLinkStatus.UNKNOWN &&
                        !state.settings.selectedCarBluetoothAddress.isNullOrBlank())
                )
    }

    /**
     * Starts or re-evaluates the single OBD-II link-maintenance loop. While wanted, the loop keeps
     * the saved adapter connected (with 5 s / 10 s / 15 s backoff on drops) and polls during active
     * recordings. Failures never interrupt recording.
     */
    private fun ensureObdLink(initialDelayMillis: Long = 0L) {
        if (!isObdLinkWanted()) {
            stopObdLink()
            return
        }
        if (obdLinkJob?.isActive == true) return
        obdLinkJob = scope.launch {
            runObdLinkLoop(initialDelayMillis)
        }
    }

    private fun restartObdLinkForRecording() {
        if (obdLinkJob?.isActive == true && obd?.status?.value?.isConnected == true) {
            stopObdLink()
        }
        ensureObdLink()
    }

    private fun stopObdLink() {
        obdLinkJob?.cancel()
        obdLinkJob = null
    }

    private suspend fun runObdLinkLoop(initialDelayMillis: Long) {
        val source = obd ?: return
        var attempt = 0
        var wasConnected = source.status.value.isConnected
        if (initialDelayMillis > 0L) {
            delay(initialDelayMillis)
        }
        while (isObdLinkWanted()) {
            if (mutableState.value.udsProbe.running || mutableState.value.udsDiff.running) {
                delay(PROBE_WAIT_MILLIS)
                continue
            }
            val address = mutableState.value.settings.selectedObdAdapterAddress
                ?.takeIf(String::isNotBlank) ?: break
            if (!source.status.value.isConnected) {
                if (wasConnected) {
                    wasConnected = false
                    attempt = 1
                    delay(reconnectBackoffMillis(attempt))
                    continue
                }
                try {
                    obdConnectMutex.withLock {
                        if (!source.status.value.isConnected && isObdLinkWanted()) {
                            source.connect(address)
                        }
                    }
                    wasConnected = source.status.value.isConnected
                    attempt = 0
                    obdFailureNoticeShown = false
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    wasConnected = false
                    attempt += 1
                    if (recorder.isRecording && !obdFailureNoticeShown) {
                        obdFailureNoticeShown = true
                        mutableState.update {
                            it.copy(
                                obd = source.status.value,
                                message = "OBD-II 데이터 수신이 중단됐습니다 · 주행 기록은 계속됩니다",
                            )
                        }
                    }
                    applyExhaustSound()
                    delay(reconnectBackoffMillis(attempt))
                    continue
                }
            }
            wasConnected = source.status.value.isConnected
            // The link itself is a witness, not only the data: a recording that has not started yet never
            // polls, so this is the one channel that answers while the driver sits in a car whose profile
            // query and audio route are both silent (2026-12-13 14:54: `연결 확인 중` with the adapter
            // connected). It refreshes the arbiter's TTL on every tick and publishes only on a change.
            carLink.onAdapterLink(wasConnected)
            // Polling used to depend on an active recording, so an enabled virtual exhaust went quiet
            // with the screen off even though the link stayed up. It now follows the reactive mode too.
            var pollStartedAtMillis = -1L
            if ((recorder.isRecording || exhaustReactivePolling) && wasConnected) {
                pollStartedAtMillis = time.nowMillis()
                try {
                    source.poll()
                    observeBrakeAnchor()
                    applyExhaustSound()
                    checkIgnitionStop()
                    confirmCarLinkFromTelemetry()
                    // The adapter is a witness in its own right: a platform whose profile query never
                    // answers can still be told the car is here by the adapter that just answered.
                    carLink.onAdapterEvidence(source.status.value.telemetry != null)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    wasConnected = false
                    attempt += 1
                    carLink.onAdapterEvidence(false)
                    carLink.onAdapterLink(false)
                    if (!obdFailureNoticeShown) {
                        obdFailureNoticeShown = true
                        mutableState.update {
                            it.copy(
                                obd = source.status.value,
                                message = "OBD-II 데이터 수신이 중단됐습니다 · 주행 기록은 계속됩니다",
                            )
                        }
                    }
                    applyExhaustSound()
                    delay(reconnectBackoffMillis(attempt))
                    continue
                }
                if (!source.status.value.isConnected) {
                    wasConnected = false
                    attempt = 1
                    carLink.onAdapterLink(false)
                    delay(reconnectBackoffMillis(attempt))
                    continue
                }
            }
            val interval = if (recorder.isRecording || exhaustReactivePolling) {
                if (exhaustReactivePolling) {
                    REACTIVE_EXHAUST_POLL_INTERVAL_MILLIS
                } else {
                    mutableState.value.settings.obdPollIntervalMillis
                        .coerceAtLeast(MIN_OBD_POLL_INTERVAL_MILLIS)
                }
            } else {
                IDLE_LINK_MAINTAIN_MILLIS
            }
            // The round itself is the first part of the period: a fast tick that took 120 ms of a
            // 100 ms period starts the next one immediately, and one that took 30 ms waits the rest.
            // Without this the period was a fixed sleep on top of the round, which is what held the
            // old poller at a round per second.
            val elapsedMillis = if (pollStartedAtMillis >= 0L) {
                (time.nowMillis() - pollStartedAtMillis).coerceAtLeast(0L)
            } else {
                0L
            }
            delay((interval - elapsedMillis).coerceAtLeast(0L))
        }
        // Leaving the loop drops the link (another app may take it, the screen went off): the arbiter must
        // not keep a witness of a link this app no longer holds.
        carLink.onAdapterLink(false)
        obdLinkJob = null
    }

    private fun reconnectBackoffMillis(attempt: Int): Long {
        val index = (attempt - 1).coerceIn(0, OBD_RECONNECT_BACKOFF_MILLIS.lastIndex)
        return OBD_RECONNECT_BACKOFF_MILLIS[index]
    }

    /**
     * Confirms the car link from the adapter when the Bluetooth profiles cannot.
     *
     * One UI 9 logs the car in Android Auto and the classic profiles stop answering the question this app
     * asks: `BluetoothHeadset`/`BluetoothA2dp.getConnectedDevices()` do not name the car, the companion
     * association is fine, and the source keeps publishing `UNKNOWN`. The badge stays on `연결 확인 중`,
     * the trigger policy never sees a `CONNECTED`, and an automatic start on 2026-12-13 14:51 sat on the
     * standby notification while the engine was running — the driver had to open the app and press start.
     *
     * The adapter is the second witness, and a better one than a profile: an ELM327 answering RPM is in
     * the car, with the ignition on, inside Bluetooth range. So when the link is `UNKNOWN` (not confirmed
     * either way), the adapter has a reading, and automatic start is on, this publishes the `CONNECTED` the
     * policy is waiting for. It does not do so when the profiles said `DISCONNECTED`: a real absence is not
     * overruled by a reading, or a parked car with the engine idling would restart a stopped drive.
     */
    private fun confirmCarLinkFromTelemetry() {
        val state = mutableState.value
        if (state.carLink.status != CarLinkStatus.UNKNOWN) return
        val settings = state.settings
        if (!settings.autoStartOnCarBluetooth) return
        val address = settings.selectedCarBluetoothAddress?.takeIf(String::isNotBlank) ?: return
        val status = obd?.status?.value ?: return
        if (!status.isConnected) return
        val reading = status.telemetry ?: return
        val now = time.nowMillis()
        if (now - status.readingAtMillis > TELEMETRY_LINK_FRESH_MILLIS) return
        if (reading.rpm == null && reading.speedKph == null) return
        if (now - telemetryLinkConfirmedAtMillis < TELEMETRY_LINK_CONFIRM_COOLDOWN_MILLIS) return
        telemetryLinkConfirmedAtMillis = now
        diagEvents?.record("carlink:obd_confirm", "profiles unknown; adapter answered")
        onCarLink(
            CarLinkEvent(
                status = CarLinkStatus.CONNECTED,
                deviceName = settings.selectedCarBluetoothName,
                deviceAddress = address,
                source = "obd",
                atMillis = now,
                confidence = CarLinkConfidence.CONFIRMED,
            ),
        )
    }

    private fun startIgnitionMonitor() {
        ignitionTickerJob?.cancel()
        ignitionTickerJob = scope.launch {
            while (recorder.isRecording) {
                delay(IGNITION_CHECK_INTERVAL_MILLIS)
                sampleMotion()
                checkIgnitionStop()
                checkStalledDrive()
            }
        }
    }

    /**
     * Records that the drive is still a drive: the car moved since the last tick.
     *
     * This is the third kind of evidence the liveness rule counts. Without it, a session with no
     * adapter and a car link the platform refuses to confirm had nothing that could prove it was worth
     * recording — and, more importantly, nothing that could prove the car had stopped, so the session
     * outlived the ignition (2026-12-13 14:58). Speed is the reading to prefer; the distance delta is
     * the fallback for a fix that carries no speed.
     */
    private fun sampleMotion() {
        val session = recorder.snapshot.value.session ?: return
        val now = time.nowMillis()
        val speed = session.speedKph
        val moved = (speed != null && speed >= MOTION_MIN_SPEED_KPH) ||
            session.distanceMeters - lastDistanceMeters >= MOTION_MIN_DISTANCE_METERS
        lastDistanceMeters = session.distanceMeters
        if (moved) lastMotionAtMillis = now
    }

    /**
     * Ends an automatic session that has lost every sign of the car it was recording.
     *
     * [checkIgnitionStop] needs a fresh RPM, and it returns early when the adapter is not connected —
     * which is exactly the state after the engine is switched off: the ELM327 stops answering, the
     * car link is already down, and nothing ever ends the session. It also needs an adapter at all, so
     * a driver with no adapter had no ignition stop whatsoever. On 2026-12-13 14:58 the driver had
     * switched the engine off and the phone still showed `주행 기록 중`, with the app screen saying
     * `연결 확인 중`; both were telling the truth about different objects, and neither ended the drive.
     *
     * The rule is the one the driver already agreed to, said in terms of evidence instead of events: an
     * automatic session is justified only while something still says the car is there — a confirmed car
     * link, a fresh adapter reading, or the drive moving. When all three have been silent for
     * [STALLED_DRIVE_STOP_MILLIS], the drive is over. A manual session is never ended this way: the
     * driver pressed the button, and only the engine going quiet or the driver's own stop ends it.
     *
     * The anchor is the last evidence, and a session that never had any is measured from its own start,
     * so a false trigger cannot hold a foreground service, a wake lock and a notification for the rest
     * of the day.
     */
    private fun checkStalledDrive() {
        if (!recorder.isRecording) return
        val state = mutableState.value
        if (!state.settings.autoStopOnCarDisconnect) return
        if (state.carLink.status == CarLinkStatus.CONNECTED) return
        val session = state.recorder.session ?: return
        if (session.trigger.kind == TriggerKind.MANUAL) return
        val now = time.nowMillis()
        val lastEvidence = maxOf(lastFreshTelemetryAtMillis, lastMotionAtMillis, lastCarLinkedAtMillis)
        val anchor = if (lastEvidence > 0L) lastEvidence else session.startedAtMillis
        if (now - anchor < STALLED_DRIVE_STOP_MILLIS) return
        diagEvents?.record(
            "drive:silence_stop",
            "link=${state.carLink.status} lastEvidence=${if (lastEvidence > 0L) "${(now - lastEvidence) / 1000}s ago" else "never"}",
        )
        scope.launch {
            if (recorder.isRecording) {
                stopRecordingInternal(overrideMessage = STALLED_DRIVE_STOP_MESSAGE, cause = StopCause.IGNITION)
            }
        }
    }

    private fun stopIgnitionMonitor() {
        ignitionTickerJob?.cancel()
        ignitionTickerJob = null
    }

    /**
     * Feeds the newest brake reading to [brakeAnchorDetector], and stamps the anchor it reports.
     *
     * Only a reading the adapter just produced counts, and only while a session records; the detector
     * itself limits the window to the minutes before the drive and to a stationary car, so a brake
     * press in traffic can never become an anchor.
     */
    private fun observeBrakeAnchor() {
        if (!recorder.isRecording) return
        val session = recorder.snapshot.value.session ?: return
        val status = obd?.status?.value ?: return
        val telemetry = status.telemetry ?: return
        if (!status.isConnected || status.readingAtMillis <= 0L) return
        val now = time.nowMillis()
        if (now - status.readingAtMillis > ANCHOR_READING_MAX_AGE_MILLIS) return
        if (telemetry.brakePressed == null && telemetry.brakePercent == null) return
        val anchor = brakeAnchorDetector.observe(
            brakePressed = telemetry.brakePressed,
            brakePercent = telemetry.brakePercent,
            speedKph = session.speedKph,
            atMillis = status.readingAtMillis,
            startedAtMillis = session.startedAtMillis,
        ) ?: return
        recorder.attachSyncAnchor(anchor)
    }

    private fun checkIgnitionStop() {
        if (!recorder.isRecording) return
        if (!mutableState.value.settings.autoStopOnCarDisconnect) return
        val status = obd?.status?.value ?: return
        val now = time.nowMillis()
        val fresh = status.isConnected &&
            status.telemetry != null &&
            now - status.readingAtMillis <= EXHAUST_READING_MAX_AGE_MILLIS
        val rpm = if (fresh) status.telemetry.rpm else null
        if (ignitionPolicy.observe(rpm, now) == IgnitionStopDecision.STOP) {
            scope.launch {
                if (recorder.isRecording) {
                    stopRecordingInternal(overrideMessage = IGNITION_OFF_STOP_MESSAGE, cause = StopCause.IGNITION)
                }
            }
        }
    }

    /**
     * Publishes whether Android may freeze the app, read by the Android host on resume.
     *
     * The host is the only side that can ask the platform, and the answer changes outside the app (the
     * driver grants the exemption in system settings), so it is pushed in rather than polled here.
     */
    public fun updateBatteryOptimizationExemption(exempt: Boolean?, backgroundLocation: Boolean? = null) {
        mutableState.update {
            it.copy(
                batteryOptimization = BatteryOptimizationState(
                    exempt = exempt,
                    backgroundLocation = backgroundLocation,
                ),
            )
        }
    }

    /** Shows [message] on the home screen snackbar; used by close-out work that runs outside the UI. */
    public fun postMessage(message: String) {
        mutableState.update { it.copy(message = message) }
    }

    /**
     * Stops a running probe before the adapter link is opened, closed or released. The probe must not
     * resume polling on its way out: every caller here is about to own the link itself.
     */
    private fun cancelUdsProbe() {
        udsDiffJob?.cancel()
        udsDiffJob = null
        mutableState.update { it.copy(udsDiff = it.udsDiff.copy(running = false)) }
        val job = udsProbeJob ?: return
        udsProbeJob = null
        job.cancel()
        mutableState.update { it.copy(udsProbe = it.udsProbe.copy(running = false)) }
    }

    private fun cancelPendingStop() {
        stopJob?.cancel()
        stopJob = null
        mutableState.update { it.copy(pendingStopAtMillis = null) }
    }

    /**
     * Synchronizes [exhaustSynth] playback and target RPM/throttle with the current settings and
     * OBD-II link state. Synth failures are swallowed so audio never interrupts a recording.
     */
    private fun applyExhaustSound() {
        if (mutableState.value.exhaust.simulatorActive) {
            setExhaustReactivePolling(false)
            return
        }
        val settings = mutableState.value.settings
        val status = obd?.status?.value
        val fresh = status != null &&
            status.telemetry != null &&
            time.nowMillis() - status.readingAtMillis <= EXHAUST_READING_MAX_AGE_MILLIS
        val active = settings.exhaustSoundEnabled && (fresh || status?.isConnected == true)
        setExhaustReactivePolling(active)
        val synth = exhaustSynth

        if (!active) {
            // Keep an in-progress test sweep alive while the feature remains enabled.
            if (settings.exhaustSoundEnabled && mutableState.value.exhaust.testing && synth?.playing?.value == true) {
                return
            }
            exhaustStartJob?.cancel()
            exhaustStartJob = null
            exhaustStarted = false
            synth?.let { runCatching { it.stop() } }
            mutableState.update { current ->
                current.copy(
                    exhaust = current.exhaust.copy(
                        playing = false,
                        testing = false,
                        rpm = null,
                    ),
                )
            }
            return
        }

        if (synth == null) {
            mutableState.update { current ->
                current.copy(
                    exhaust = current.exhaust.copy(
                        playing = false,
                        rpm = if (fresh) status.telemetry.rpm else null,
                    ),
                )
            }
            return
        }

        if (!exhaustStarted && exhaustStartJob?.isActive != true) {
            exhaustStarted = true
            exhaustStartJob = scope.launch {
                val startedOk = runCatching {
                    synth.start(settings.exhaustPreset, settings.exhaustVolume)
                }.isSuccess
                if (!startedOk) {
                    exhaustStarted = false
                }
                mutableState.update { current ->
                    current.copy(exhaust = current.exhaust.copy(playing = synth.playing.value))
                }
            }
        }

        val rpm = if (fresh) status.telemetry.rpm else null
        val throttle = if (fresh) status.telemetry.throttlePct else null
        runCatching { synth.updateTarget(rpm, throttle) }
        mutableState.update { current ->
            current.copy(
                exhaust = current.exhaust.copy(
                    playing = synth.playing.value,
                    rpm = rpm,
                ),
            )
        }
    }

    /**
     * Keeps the OBD-II source in its low-latency mode exactly while the virtual exhaust is driven by
     * live readings, so RPM reaches the synth at a few Hz instead of once per full round.
     */
    private fun setExhaustReactivePolling(enabled: Boolean) {
        if (exhaustReactivePolling == enabled) return
        exhaustReactivePolling = enabled
        obd?.let { source -> runCatching { source.setReactiveExhaustPolling(enabled) } }
    }

    private companion object {
        /** How long the adapter picker listens before it stops the scan by itself. */
        const val OBD_SCAN_DURATION_MILLIS: Long = 12_000L

        /**
         * The floor of the fast tick period. Five queries over three header groups reach the adapter
         * in roughly 150–300 ms on BLE, so a shorter period only means the loop starts the next round
         * as soon as this one returns.
         */
        const val MIN_OBD_POLL_INTERVAL_MILLIS: Long = 50L

        /**
         * Pause between reactive rounds. The round itself takes a few hundred milliseconds on BLE,
         * so the loop starts the next one right away and the adapter paces the cadence.
         */
        const val REACTIVE_EXHAUST_POLL_INTERVAL_MILLIS: Long = 0L

        /** Cadence for keeping an idle adapter link alive while foregrounded or linked to the car. */
        const val IDLE_LINK_MAINTAIN_MILLIS: Long = 2_000L

        /** Backoff ladder before retrying a dropped or unreachable OBD-II adapter link. */
        val OBD_RECONNECT_BACKOFF_MILLIS: List<Long> = listOf(5_000L, 10_000L, 15_000L)

        /**
         * How fresh an adapter reading must be to stand in for the Bluetooth profile as proof of the car.
         *
         * Three times the live poll period: a reading from the engine bay is only evidence while the adapter
         * is still answering, and a stale one is a link that died with the ignition.
         */
        const val TELEMETRY_LINK_FRESH_MILLIS: Long = 10_000L

        /**
         * How often the adapter may publish the car link on its own.
         *
         * The confirmation runs from the poll loop, which is a few times a second; the policy only needs the
         * transition once, and a per-round event would flood the black box and re-arm a stop countdown.
         */
        const val TELEMETRY_LINK_CONFIRM_COOLDOWN_MILLIS: Long = 30_000L

        /**
         * How long the adapter may produce nothing, with no car link, before the drive is ended.
         *
         * Five minutes: longer than a fuel stop with the engine off and the adapter asleep, shorter than the
         * rest of a commute spent recording a parked car.
         */
        const val STALLED_DRIVE_STOP_MILLIS: Long = 5L * 60L * 1_000L

        /** The message a stalled drive is stopped with, so the end notification explains itself. */
        const val STALLED_DRIVE_STOP_MESSAGE: String =
            "차량 신호가 모두 끊겨 주행 기록을 마쳤습니다"

        /** Speed that counts as movement for the liveness rule. */
        const val MOTION_MIN_SPEED_KPH: Double = 3.0

        /** Distance growth that counts as movement when the fix carries no speed. */
        const val MOTION_MIN_DISTANCE_METERS: Double = 5.0

        /** Wait step while a diagnostic probe owns the adapter link. */
        const val PROBE_WAIT_MILLIS: Long = 1_000L

        /** Periodic cadence for checking whether the engine has gone quiet after ignition off. */
        const val IGNITION_CHECK_INTERVAL_MILLIS: Long = 1_000L

        /** Status notice shown when the session ends automatically because the engine stopped. */
        const val IGNITION_OFF_STOP_MESSAGE: String = "시동이 꺼진 것으로 보여 기록을 종료했습니다"

        /** Shown when the final write did not reach the disk; the session marker is kept for recovery. */
        const val SAVE_FAILED_MESSAGE: String = "주행 로그 저장에 실패했습니다 · 이전 기록은 다음 실행에서 복구됩니다"

        /**
         * How much a session must have lost before a new segment continues it.
         *
         * A minute: less than that is a restart next to a stop (the app reopened after the service was
         * destroyed), and continuing it would split one drive into two files for no reason. More than
         * that is the freeze this release is about — the 12/12 drive stopped at 736 s and the next
         * contact with the car was never.
         */
        const val RESUME_MIN_LOST_MILLIS: Long = 60_000L

        /** Status notice shown when the car link opened the session. */
        const val CAR_LINK_START_MESSAGE: String = "차량 블루투스 연결로 기록을 시작했습니다"

        /**
         * Status notice shown when the session was opened by the wireless AA proxy instead of the car.
         *
         * It is said at the start, not in the settings only, because the moment the driver sees it is
         * the moment the recording is following the wrong device: the dongle drops its link after the
         * AA handshake, the grace window expires, and the session is thrown away as too short.
         */
        const val WIRELESS_PROXY_START_MESSAGE: String =
            "무선 안드로이드 오토 동글로 기록을 시작했습니다 · 차량 헤드유닛을 선택해야 주행이 기록됩니다"

        /** Status notice shown when the car link stayed down through the grace window. */
        const val CAR_LINK_STOP_MESSAGE: String = "차량 블루투스 연결이 끊겨 기록을 종료했습니다"

        /** Readings older than this are treated as stale so the exhaust falls back to idle. */
        const val EXHAUST_READING_MAX_AGE_MILLIS: Long = 5_000L

        /** A brake reading older than this cannot be the moment of the pre-drive mark. */
        const val ANCHOR_READING_MAX_AGE_MILLIS: Long = 1_500L

        /** Adapters that advertise the vendor service first, then the strongest signal. */
        val OBD_ADAPTER_ORDER: Comparator<ObdAdapterDevice> =
            compareByDescending<ObdAdapterDevice> { it.advertisesElm327Service }
                .thenByDescending { it.rssi ?: Int.MIN_VALUE }
                .thenBy { it.name ?: it.id }
    }
}
