package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogDiag
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.DriveLogWrite
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.DriveSampleSanitizer
import com.easternkite.grrdrivelog.core.DriveStats
import com.easternkite.grrdrivelog.core.GForceEstimator
import com.easternkite.grrdrivelog.core.GPS_GAP_MIN_MILLIS
import com.easternkite.grrdrivelog.core.GPS_STALL_MIN_MILLIS
import com.easternkite.grrdrivelog.core.GpsDiag
import com.easternkite.grrdrivelog.core.MainThreadDiag
import com.easternkite.grrdrivelog.core.ObdTelemetry
import com.easternkite.grrdrivelog.core.SessionMeta
import com.easternkite.grrdrivelog.core.StopCause
import com.easternkite.grrdrivelog.core.SyncAnchor
import com.easternkite.grrdrivelog.core.TriggerInfo
import com.easternkite.grrdrivelog.core.TriggerKind
import com.easternkite.grrdrivelog.core.VehicleProfile
import com.easternkite.grrdrivelog.core.legDistanceMeters
import com.easternkite.grrdrivelog.core.newSessionId
import com.easternkite.grrdrivelog.core.stats
import run.thespot.weft.sensor.gps.GpsException
import run.thespot.weft.sensor.gps.GpsLocation
import run.thespot.weft.sensor.gps.GpsPlugin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock as withMutex
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

/** Where the GPS stream is in its lifecycle. */
public enum class GpsState {
    IDLE,
    WAITING_FOR_FIX,
    LIVE,
    PERMISSION_REQUIRED,
    UNAVAILABLE,
    ERROR,
}

/** A session that is being recorded. Values are updated as fixes arrive. */
public data class ActiveSession(
    public val id: String,
    public val trigger: TriggerInfo,
    public val startedAtMillis: Long,
    public val sampleCount: Int,
    public val distanceMeters: Double,
    public val durationMillis: Long,
    public val speedKph: Double?,
    public val bearingDegrees: Double?,
    public val latitude: Double?,
    public val longitude: Double?,
)

/** Everything the UI needs about recording, independent of the GPS provider. */
public data class RecorderSnapshot(
    public val session: ActiveSession? = null,
    public val gpsState: GpsState = GpsState.IDLE,
    public val gpsMessage: String? = null,
    public val lastDiscardReason: DiscardReason? = null,
    public val lastSavedId: String? = null,
    /**
     * The last write that did not reach the disk, as `phase: reason`, or `null` while writes are fine.
     *
     * A failed checkpoint used to be invisible: the write path read nothing back, so a session that was
     * silently not being written looked exactly like a healthy one until the driver went looking for the
     * file. This field is the host's copy of the last failure, so the card and the diagnostics screen can
     * say it while the drive is still running.
     */
    public val lastSaveFailure: String? = null,
    public val finished: FinishedSession? = null,
) {
    public val isRecording: Boolean get() = session != null

    public companion object {
        public val Idle: RecorderSnapshot = RecorderSnapshot()
    }
}

/** Result of ending a session. */
public data class FinishedSession(
    public val id: String,
    public val stats: DriveStats,
    public val saved: Boolean,
    public val discardReason: DiscardReason? = null,
)

/**
 * Owns one recording session at a time: subscribes to Weft's GPS stream, keeps the ordered sample
 * list, checkpoints it to [store], and writes the final log on stop.
 *
 * The recorder is not a Service. The Android app runs it inside a foreground service so a drive keeps
 * recording with the screen off; the JVM tests drive it with a fake scope and store.
 */
public class DriveRecorder(
    private val gps: GpsPlugin,
    private val store: DriveLogStore,
    private val scope: CoroutineScope,
    private val time: TimeSource,
    private val settings: () -> RecorderSettings,
    private val sessionIdFactory: (Long) -> String = { newSessionId(it) },
    /**
     * The newest OBD-II reading. Telemetry is optional decoration on a drive: a missing, stale or
     * failing adapter leaves the GPS sample untouched and the recording runs on.
     */
    private val obdTelemetry: () -> TimedObdTelemetry? = { null },
    /**
     * The crash marker a later process reads when this one is killed. Hosts inject the file-backed
     * store; a host that injects nothing keeps the marker in memory, which is all a test needs.
     */
    private val markers: SessionMarkerStore = InMemorySessionMarkerStore(),
    /**
     * The installed app version, stamped into every session header.
     *
     * It is asked once per session instead of being a constant so a host reads the version the platform
     * reports for the running build; a host that cannot tell gets [UNKNOWN_APP_VERSION], which is what
     * the header defaults to. A log that cannot name its build cost the 12/12 investigation a day: the
     * field was absent from the file because its default was never written and never set.
     */
    private val appVersion: () -> String = { UNKNOWN_APP_VERSION },
    /**
     * The process-wide black box the host, the service and the adapter source write into.
     *
     * `null` gives the recorder a private one on its own clock, which is what a test wants; the Android
     * host injects the shared instance so a foreground start that happens before the session opens still
     * lands in the session's file.
     */
    private val diagEvents: DiagEventLog? = null,
    /**
     * A location request the recorder may start when the primary stream goes silent.
     *
     * The primary stream delivers its fixes on the main thread; this one must not. `null` (a JVM test, a
     * host without location access) leaves the watchdog with its re-registration only.
     */
    private val fallbackLocations: FallbackLocationSource? = null,
    /**
     * A probe of the main thread, answering `true` when the main dispatcher ran the call.
     *
     * The default answers immediately, which is what a JVM run and a fake scope want; the Android host
     * passes `withContext(Dispatchers.Main) { true }`, and the watchdog wraps it in a timeout.
     */
    private val mainThreadProbe: suspend () -> Boolean = { true },
) {
    private val mutableSnapshot = MutableStateFlow(RecorderSnapshot.Idle)
    public val snapshot: StateFlow<RecorderSnapshot> = mutableSnapshot.asStateFlow()

    private val samples: MutableList<DriveSample> = mutableListOf()
    private val motion = MotionTimeline()
    private var committedChunks = 0
    private var committedFixes = 0
    private var committedObd = false
    private var current: SessionMeta? = null
    private var gpsJob: Job? = null
    private var checkpointJob: Job? = null
    private var motionJob: Job? = null
    private var heartbeatJob: Job? = null
    private var watchdogJob: Job? = null
    private var healthJob: Job? = null
    private var distanceMeters: Double = 0.0
    private var gpsSampleFilter: GpsSampleFilter? = null
    private val steeringFilter: SteeringAngleFilter = SteeringAngleFilter()
    private val gForces: GForceEstimator = GForceEstimator()
    private val lock = RecorderLock()
    /**
     * Serializes the two writers of one session file: the periodic checkpoint and the close-out.
     *
     * A checkpoint write is a blocking file write on `Dispatchers.IO`. Android freezes a whole process
     * mid-write (the 12/12 log stopped exactly on a checkpoint at 736 s and resumed two hours later),
     * so a checkpoint can come back to life after the close-out and put its older snapshot on top of
     * the finished log. The two writes now run one after the other, and the checkpoint re-checks the
     * session inside the lock before it writes.
     */
    private val writeMutex = Mutex()
    /** What the GPS pipeline rejected and where it stalled; copied into the log at every write. */
    private val diag: MutableGpsDiag = MutableGpsDiag()

    /** The last write that failed, kept so the state after a stop can still say it. */
    private var lastSaveFailure: String? = null

    /** The black box this recorder writes into; see [DiagEventLog]. */
    private val events: DiagEventLog = diagEvents ?: DiagEventLog(clock = time)

    /** True while the recorder's own location request is filling in for a silent primary stream. */
    private var fallbackRunning: Boolean = false

    /** When the fallback request was started, so a returning primary fix can end it. */
    private var fallbackStartedAtMillis: Long = 0L

    /** True once the primary stream ended on its own; the watchdog cannot revive it, the fallback can. */
    private var primaryStreamDown: Boolean = false

    /**
     * Last instant the **primary** stream delivered a fix, accepted or not: a fix proves that stream is
     * alive.
     *
     * The fix the recorder's own fallback request delivers does not move this clock — it is the primary
     * stream the watchdog re-registers and the fallback fills in for, and letting the fallback reset it
     * would stop the watchdog from ever trying the real source again.
     */
    private var lastPrimaryFixAtMillis: Long = 0L

    /**
     * When the location listener was last torn down and re-registered.
     *
     * It is a clock of its own on purpose: re-registering is an attempt to get fixes again, not a fix,
     * and it used to move [lastPrimaryFixAtMillis] forward. That made a silently dead stream look
     * alive forever — the watchdog re-armed every window, the fill-in request waited for a silence
     * that never added up to [FALLBACK_AFTER_MILLIS], and a drive with a dead provider recorded nothing
     * for its whole length.
     */
    private var lastReacquireAtMillis: Long = 0L

    /** Last instant the adapter produced a reading; silence here is what [healthWatchdogLoop] counts. */
    private var lastObdAtMillis: Long = 0L

    /** Start of the adapter silence in progress, `0` while the adapter is answering. */
    private var obdSilentSinceMillis: Long = 0L

    /**
     * Offset of the last fix the stream delivered, in the session clock.
     *
     * Holes are measured here and not on the kept samples: a traffic light holds every fix out of the
     * track, so the kept list jumps from the stop to the next movement and used to report the wait as
     * a GPS hole. A fix that arrives proves the receiver is alive even when the fix itself is dropped.
     */
    private var lastFixOffsetMillis: Long? = null

    /** Set under [lock] at the start of [stop] so no fix can enter a log that is already being written. */
    private var stopping: Boolean = false

    /** True once the adapter has answered in this session; a hold needs a reading to hold. */
    private var sawObdReading: Boolean = false

    /**
     * Writes one line into the black box; used by the host (foreground start, memory trim), the adapter
     * source (connect, loss) and the watchdog. Safe from any thread and when no session is recording.
     */
    public fun recordEvent(kind: String, detail: String? = null) {
        events.record(kind, detail)
    }

    /**
     * Writes one checkpoint now, without ending the session.
     *
     * The close-out and the 15 s checkpoint are the only writers, so a process that is about to be
     * stopped from outside (a reboot, a system update, the driver swiping the task away) leaves whatever
     * the last checkpoint had. This asks for one immediately, with the black box as it stands, so the
     * reason the host wrote just before it can still reach the file.
     */
    public suspend fun checkpointNow() {
        checkpoint(force = true)
    }

    // Take snapshots in write order so a queued older snapshot cannot win.
    private suspend fun checkpoint(force: Boolean): Boolean {
        val id = lock.withLock { current?.id } ?: return true
        return writeMutex.withMutex {
            val log = lock.withLock {
                val meta = current
                if (meta == null || meta.id != id || stopping) null
                else if (!force && samples.isEmpty() && motion.lastEntryOffset() == null) null
                else buildLog(meta)
            }
            log == null || writeSession(log, "checkpoint")
        }
    }

    /**
     * Writes one log and keeps the outcome, whatever it was.
     *
     * The three write sites here used to read `runCatching { store.save(log) }` and throw the result away.
     * A payload the encoder rejected therefore failed at 15 s intervals for two hours with no line in the
     * black box, no counter in the state, and no message to the driver — the 2026-12-13 drive was found
     * missing only when its file was opened. A write is now a reported event: a repair is counted and
     * named, a failure is counted, named, and put where the next checkpoint's header will carry it.
     *
     * The store applies the repair ladder ([com.easternkite.grrdrivelog.core.DriveLogCodec.encodeForStorage]),
     * so a format failure that reaches here means even the header could not be written — a real failure, not
     * a value this build could have fixed.
     */
    private suspend fun writeSession(log: DriveLog, phase: String): Boolean = try {
        val write = when {
            store !is ChunkedDriveLogStore -> store.saveRecovering(log)
            phase == "final" -> store.finishChunks(log, committedChunks)
            else -> {
                val delta = log.copy(samples = log.samples.subList(committedFixes, log.samples.size))
                val result = store.appendChunk(delta, committedChunks)
                lock.withLock {
                    // A concurrent stop already holds the complete unacknowledged tail.
                    if (!stopping) {
                        committedChunks++
                        committedFixes = log.samples.size
                        committedObd = committedObd || delta.hasMeasuredObd()
                        motion.acknowledge(delta.motion.size)
                    }
                }
                result
            }
        }
        if (lastSaveFailure != null) {
            lastSaveFailure = null
            mutableSnapshot.update { it.copy(lastSaveFailure = null) }
        }
        if (write.repaired) {
            diag.repairedWrites += 1
            diag.truncatedSamples += write.samplesDropped
            events.record("save:$phase:repaired", write.summary)
        }
        true
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (error: Exception) {
        diag.saveFailures += 1
        val detail = error.message ?: error::class.simpleName ?: "unknown"
        events.record("save:$phase:failed", detail)
        lastSaveFailure = "$phase: $detail"
        mutableSnapshot.update { it.copy(lastSaveFailure = lastSaveFailure) }
        false
    }

    /** Starts a new session unless one is already running. */
    public fun start(trigger: TriggerInfo): Boolean = lock.withLock {
        if (current != null) return@withLock false
        val now = time.nowMillis()
        val id = sessionIdFactory(now)
        val config = settings()
        gpsSampleFilter = GpsSampleFilter(
            maxAccuracyMeters = config.maxAccuracyMeters,
            maxPlausibleSpeedKph = config.maxPlausibleSpeedKph,
            maxJumpCheckGapMillis = config.maxJumpCheckGapMillis,
            stationarySpeedKph = config.stationarySpeedKph,
            stationaryDriftFloorMeters = config.stationaryDriftFloorMeters,
            approxAccuracyMeters = config.approxAccuracyMeters,
            approxMinSpeedKph = config.approxMinSpeedKph,
        ).also { it.reset() }
        current = SessionMeta(
            id = id,
            startedAtMillis = now,
            vehicle = VehicleProfile(name = config.vehicleName, markerAsset = config.markerAsset),
            trigger = trigger,
            appVersion = runCatching { appVersion() }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: UNKNOWN_APP_VERSION,
            heartbeatAtMillis = now,
        )
        samples.clear()
        motion.reset()
        distanceMeters = 0.0
        steeringFilter.reset()
        gForces.reset()
        committedChunks = 0
        committedFixes = 0
        committedObd = false
        diag.reset()
        lastSaveFailure = null
        lastPrimaryFixAtMillis = now
        lastReacquireAtMillis = 0L
        lastObdAtMillis = 0L
        obdSilentSinceMillis = 0L
        lastFixOffsetMillis = null
        stopping = false
        sawObdReading = false
        fallbackRunning = false
        fallbackStartedAtMillis = 0L
        primaryStreamDown = false
        mutableSnapshot.value = RecorderSnapshot(
            session = ActiveSession(
                id = id,
                trigger = trigger,
                startedAtMillis = now,
                sampleCount = 0,
                distanceMeters = 0.0,
                durationMillis = 0L,
                speedKph = null,
                bearingDegrees = null,
                latitude = null,
                longitude = null,
            ),
            gpsState = GpsState.WAITING_FOR_FIX,
        )
        gpsJob = scope.launch { collectLocations() }
        checkpointJob = scope.launch { checkpointLoop() }
        motionJob = scope.launch { collectMotion() }
        heartbeatJob = scope.launch { heartbeatLoop(id) }
        watchdogJob = scope.launch { gpsWatchdogLoop() }
        healthJob = scope.launch { healthWatchdogLoop() }
        events.record("session:start", "trigger=${trigger.kind.name} fallback=${fallbackLocations != null}")
        // Written from the coroutine, not under the lock: start() is called on the UI thread and the file
        // write is the only part of a start that may touch the disk.
        scope.launch {
            runCatching { markers.write(SessionMarker(id = id, startedAtMillis = now, heartbeatAtMillis = now)) }
        }
        true
    }

    /**
     * Ends the session, writes it (unless the policy discards it), and returns what happened.
     *
     * The work runs under [NonCancellable]: a stop is the only moment the last samples and
     * `endedAtMillis` reach the file, and the caller is often a service that is being torn down right
     * after asking (its own scope is cancelled in `onDestroy`). Without this, a cancellation between
     * the snapshot and the write left a two-hour log with no end time and everything after the last
     * checkpoint missing.
     *
     * [cause] is stamped into the header so the next reader knows which of the five close-out paths ran;
     * `null` leaves the field absent, as it was before the field existed.
     */
    public suspend fun stop(cause: StopCause? = null): FinishedSession? =
        withContext(NonCancellable) { finishSession(cause) }

    private suspend fun finishSession(cause: StopCause?): FinishedSession? {
        gpsJob?.cancel()
        checkpointJob?.cancel()
        motionJob?.cancel()
        heartbeatJob?.cancel()
        watchdogJob?.cancel()
        healthJob?.cancel()
        gpsJob = null
        checkpointJob = null
        motionJob = null
        heartbeatJob = null
        watchdogJob = null
        healthJob = null
        stopFallback("session_stop")
        events.record("session:stop", "cause=${cause?.name ?: "none"}")

        val endedAt = time.nowMillis()
        val pending = lock.withLock {
            val meta = current
            if (meta == null) {
                null
            } else {
                stopping = true
                val provisional = buildLog(
                    meta.copy(
                        endedAtMillis = endedAt,
                        stopCause = cause,
                        heartbeatAtMillis = maxOf(meta.heartbeatAtMillis ?: meta.startedAtMillis, endedAt),
                    ),
                )
                // The notification and the discard rule both need a trace of the adapter, not just GPS.
                // A held stationary sample is not a measurement, so it does not make a parked test into
                // an OBD drive that is kept regardless of distance.
                val hasObdTelemetry = committedObd || provisional.hasMeasuredObd()
                PendingStop(meta = meta, log = provisional, hasObdTelemetry = hasObdTelemetry)
            }
        } ?: return null
        val meta = pending.meta
        val stats = pending.log.stats()
        val reason = CarTriggerPolicy(settings).discardReason(meta.trigger.kind, stats, pending.hasObdTelemetry)
        val keep = reason == null
        // File I/O stays outside the lock: the GPS collector must not wait for the disk. It does hold
        // the write mutex, so a checkpoint resumed after a freeze cannot overwrite this close-out.
        val saved = writeMutex.withMutex {
            if (keep) {
                if (writeSession(pending.log, "final")) true else {
                    kotlinx.coroutines.delay(300L)
                    writeSession(lock.withLock { buildLog(pending.log.session) }, "final")
                }
            } else {
                runCatching { store.delete(meta.id) }.isSuccess
            }
        }
        // The marker goes only after the final write reached the disk, so a death between the two leaves
        // a marker whose log already carries an end time — and recovery clears it without touching the
        // log. A write that failed keeps it: the marker is the only pointer a later run has to the
        // checkpoint that is still open, and dropping it is what left the 12/12 log to an orphan pass.
        if (saved) runCatching { markers.clear(meta.id) }
        lock.withLock {
            current = null
            samples.clear()
            motion.reset()
            distanceMeters = 0.0
            gpsSampleFilter?.reset()
            gpsSampleFilter = null
            steeringFilter.reset()
            gForces.reset()
            stopping = false
            sawObdReading = false
        }
        val finished = FinishedSession(id = meta.id, stats = stats, saved = keep && saved, discardReason = reason)
        mutableSnapshot.value = RecorderSnapshot.Idle.copy(
            finished = finished,
            lastDiscardReason = reason,
            lastSavedId = if (keep && saved) meta.id else null,
            lastSaveFailure = lastSaveFailure,
        )
        return finished
    }

    /** True while a session is active. */
    public val isRecording: Boolean get() = lock.withLock { current != null }

    /**
     * Stamps the start slate beep onto the session that is recording.
     *
     * The controller calls this immediately after it handed the beep to the platform, so the value is
     * the request instant on the same wall clock as [SessionMeta.startedAtMillis]. It returns `false`
     * when there is nothing sensible to stamp: no session (the request raced a stop), a session that
     * already carries a stamp, or one that is being written out. A stamp below the start is clamped up
     * to it, because the codec and the overlay reject a beep outside the session window; a stamp after
     * a known end is refused for the same reason.
     */
    public fun attachSyncBeep(atMillis: Long): Boolean = lock.withLock {
        val meta = current ?: return@withLock false
        if (stopping || meta.syncBeepAtMillis != null) return@withLock false
        val beepAt = atMillis.coerceAtLeast(meta.startedAtMillis)
        val ended = meta.endedAtMillis
        if (ended != null && beepAt > ended) return@withLock false
        current = meta.copy(syncBeepAtMillis = beepAt)
        true
    }

    /**
     * Stamps the visual pre-drive anchor ([SyncAnchor]) onto the session that is recording.
     *
     * The controller's brake detector reports the release instant; this only guards it: a session must
     * exist, must not already carry an anchor, must not be closing, and the instant must sit inside the
     * session window the codec enforces. Anything outside is refused rather than clamped, because an
     * anchor that is off by the clamp is worse for a video edit than a missing one.
     */
    public fun attachSyncAnchor(anchor: SyncAnchor): Boolean = lock.withLock {
        val meta = current ?: return@withLock false
        if (stopping || meta.syncAnchor != null) return@withLock false
        val ended = meta.endedAtMillis
        if (anchor.atMillis < meta.startedAtMillis || (ended != null && anchor.atMillis > ended)) {
            return@withLock false
        }
        current = meta.copy(syncAnchor = anchor)
        true
    }

    private suspend fun collectLocations() {
        val config = settings()
        try {
            gps.locationUpdates.collect { location -> ingestFix(location, config, fromFallback = false) }
            // The flow completed on its own: Weft's channel was closed (permission revoked, no provider,
            // the subscription torn down from inside the plugin). Nothing in the recorder can revive that
            // stream and this collector will never be called again, which is a different event from "no
            // fix for a while" — and the one the fallback request exists for.
            onPrimaryStreamEnded("completed")
        } catch (error: GpsException) {
            val state = when (error.reason) {
                run.thespot.weft.sensor.gps.GpsFailureReason.PERMISSION_REQUIRED -> GpsState.PERMISSION_REQUIRED
                run.thespot.weft.sensor.gps.GpsFailureReason.LOCATION_UNAVAILABLE,
                run.thespot.weft.sensor.gps.GpsFailureReason.PLATFORM_NOT_INITIALIZED -> GpsState.UNAVAILABLE

                run.thespot.weft.sensor.gps.GpsFailureReason.PLATFORM_FAILURE -> GpsState.ERROR
            }
            mutableSnapshot.update { it.copy(gpsState = state, gpsMessage = error.message) }
            onPrimaryStreamEnded("failed:${error.reason.name}")
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            mutableSnapshot.update { it.copy(gpsState = GpsState.ERROR, gpsMessage = error.message) }
            onPrimaryStreamEnded("error:${error.message ?: "unknown"}")
        }
    }

    /**
     * Accepts one fix from either stream and decides what it does to the session.
     *
     * [fromFallback] only changes two things: the counter that says the recorder kept its own request
     * alive, and the clock the fallback's exit condition watches. Everything downstream — the gap
     * accounting, the filter, the sample, the live state — is the same path, because a fix from the
     * recorder's own request is a fix like any other, only delivered on a thread the main-thread stall
     * could not stop.
     */
    private suspend fun ingestFix(location: GpsLocation, config: RecorderSettings, fromFallback: Boolean) {
        lock.withLock {
            if (stopping) return@withLock
            val meta = current ?: return@withLock
            // A fix arrived, accepted or not: the stream is alive, so the no-fix watchdog stands down.
            val fixAtMillis = time.nowMillis()
            if (fromFallback) {
                diag.fallbackFixes += 1
            } else {
                lastPrimaryFixAtMillis = fixAtMillis
            }
            diag.fixCount += 1
                    // The receiver's own timestamp, not the recorder's clock: a fix carries where it was,
                    // and its time is what places it on the track. It is not monotonic though — a
                    // corrected wall clock, a re-delivered fix and a receiver that stamps a hair earlier
                    // all produce a value lower than the last one, and a file whose `t` steps back is one
                    // the validator refuses (2026-12-13's two hours went that way). The offset is clamped
                    // up to the last kept sample's instant, which keeps the position and the order.
                    val offset = (location.timestampMillis - meta.startedAtMillis).coerceAtLeast(0L)
                    // Screen the stream for a hole before the fix is judged: a fix the filter drops is
                    // still proof that the receiver is answering, so only silence counts as a hole.
                    lastFixOffsetMillis?.let { previousFix ->
                        val hole = offset - previousFix
                        if (hole > GPS_GAP_MIN_MILLIS) diag.recordGap(hole)
                    }
                    lastFixOffsetMillis = maxOf(offset, lastFixOffsetMillis ?: offset)
                    val last = samples.lastOrNull()
                    val orderedOffset = if (last != null) offset.coerceAtLeast(last.offsetMillis) else offset
                    if (last != null && orderedOffset - last.offsetMillis < config.minimumSampleIntervalMillis) {
                        return@withLock
                    }
                    if (last != null && orderedOffset != offset) diag.offsetRegressions += 1

                    val speedKph = location.speedMetersPerSecond
                        ?.let { it * 3.6 }
                        ?.takeIf { it.isFinite() }
                        ?.coerceAtLeast(0.0)
                    val live = obdTelemetry()?.takeIf { timed ->
                        time.nowMillis() - timed.atMillis <= OBD_READING_MAX_AGE_MILLIS
                    }
                    val reading = live?.telemetry
                    if (live != null) sawObdReading = true
                    // A stopped car whose adapter went quiet used to leave a plain gap, which the
                    // overlay filled by interpolating between the moving values on either side. Hold
                    // the last stationary reading instead and say so on the sample.
                    val holding = reading == null && sawObdReading &&
                        (speedKph == null || speedKph <= MotionTimeline.STATIONARY_SPEED_KPH)
                    // The hold is stamped after the fix is screened: a synthesized zero must never tell
                    // the filter that the car stood still, or the fix would be swallowed as drift.
                    val sampleSpeedKph = speedKph ?: reading?.speedKph
                    val bearing = location.bearingDegrees?.normalizeBearing()
                    val filter = gpsSampleFilter ?: return@withLock
                    // Screen the fix before the steering filter sees it: a fix that never reaches the log
                    // must not move the filter's trusted angle, its reading clock, or its course window,
                    // or a dropped course could satisfy the guard behind a kept fix's back.
                    val candidate = DriveSample(
                        offsetMillis = offset,
                        lat = location.latitude,
                        lon = location.longitude,
                        speedKph = speedKph,
                        bearingDegrees = bearing,
                        altitudeMeters = location.altitudeMeters,
                        accuracyMeters = location.horizontalAccuracyMeters,
                        rpm = reading?.rpm,
                        obdSpeedKph = reading?.speedKph,
                        throttlePct = reading?.throttlePct,
                        coolantTempC = reading?.coolantTempC,
                        engineLoadPct = reading?.engineLoadPct,
                        brakePercent = reading?.brakePercent
                            ?: reading?.brakePressed?.let { pressed -> if (pressed) 100.0 else 0.0 },
                        accelPedalPercent = reading?.accelPedalPercent,
                        gear = reading?.gear,
                        gearSelector = reading?.gearSelector?.label,
                        gearManual = reading?.gearSelector?.manual?.takeIf { manual -> manual },
                    )
                    val decision = filter.decide(candidate, last)
                    when (decision) {
                        is GpsSampleDecision.Drop -> {
                            when (decision.reason) {
                                GpsSampleRejection.LOW_ACCURACY -> diag.droppedLowAccuracy += 1
                                GpsSampleRejection.IMPLAUSIBLE_JUMP -> diag.droppedImplausibleJump += 1
                            }
                            return@withLock
                        }

                        GpsSampleDecision.Stationary -> {
                            // A parked car keeps its clock and speed readout live; its track does not move.
                            diag.swallowedStationary += 1
                            publishLive(offsetMillis = orderedOffset, sample = null, speedKph = 0.0)
                            return@withLock
                        }

                        GpsSampleDecision.Keep, GpsSampleDecision.Reanchor, GpsSampleDecision.KeepApprox -> Unit
                    }
                    val approximate = decision == GpsSampleDecision.KeepApprox
                    if (approximate) diag.approximateSamples += 1

                    // Torn MDPS bytes and one-frame adapter misreads must not reach the log or the G load.
                    // The course lets the filter tell a stale trusted angle from a torn reading.
                    val steeringAngleDeg = steeringFilter.accept(
                        rawDeg = reading?.steeringAngleDeg,
                        speedKph = sampleSpeedKph,
                        atMillis = location.timestampMillis,
                        courseDeg = bearing,
                    )
                    val load = gForces.sample(
                        speedKph = sampleSpeedKph,
                        steeringAngleDeg = steeringAngleDeg,
                        atMillis = location.timestampMillis,
                    )
                    val hold = if (holding) stationaryHoldReading() else null
                    val sample = candidate.copy(
                        offsetMillis = orderedOffset,
                        rpm = reading?.rpm ?: hold?.rpm,
                        obdSpeedKph = reading?.speedKph ?: hold?.speedKph,
                        throttlePct = reading?.throttlePct ?: hold?.throttlePct,
                        accelPedalPercent = reading?.accelPedalPercent ?: hold?.accelPedalPercent,
                        steeringAngleDeg = steeringAngleDeg,
                        lateralG = load.lateralG,
                        longitudinalG = load.longitudinalG,
                        obdHold = if (hold != null) true else null,
                        approx = if (approximate) true else null,
                    )
                    // Everything the sample carries came from a car bus or a receiver, and either can
                    // hand over a value the file's contract does not allow. Repair it here rather than at
                    // the checkpoint: a sample the writer has to fix is a sample the reader would have
                    // refused, and a refused sample used to cost the whole drive.
                    val sanitized = DriveSampleSanitizer.sanitize(sample)
                    val kept = sanitized.sample
                    if (kept == null) {
                        diag.droppedInvalidFixes += 1
                        events.record("gps:invalid", sanitized.summary)
                        publishLive(offsetMillis = orderedOffset, sample = null, speedKph = sampleSpeedKph)
                        return@withLock
                    }
                    if (sanitized.clampedFields > 0) {
                        diag.sanitizedSamples += 1
                        diag.clampedFields += sanitized.clampedFields
                        if (sanitized.clampedFields >= NOTEWORTHY_CLAMP_FIELDS) {
                            events.record("gps:clamped", sanitized.summary)
                        }
                    }
                    samples += kept
                    if (decision == GpsSampleDecision.Keep && last != null) {
                        distanceMeters += legDistanceMeters(last, kept)
                    }
                    publishLive(offsetMillis = orderedOffset, sample = kept)
        }
    }

    /**
     * Marks the primary stream as gone and says so in the log.
     *
     * The earlier default was silence: a completed or failed collector set a UI state and returned, so a
     * session whose plugin stream died looked exactly like one whose receiver went quiet — the 12/13 log
     * could not tell them apart, and the watchdog kept "re-acquiring" a stream that no longer existed.
     */
    private fun onPrimaryStreamEnded(detail: String) {
        primaryStreamDown = true
        diag.primaryStreamEnds += 1
        events.record("gps:stream_end", detail)
    }

    /**
     * Publishes the live session to the UI. A [sample] also moves the displayed position; the
     * stationary case passes `null` so the marker stays on the last recorded point instead of
     * following the receiver's wobble, while the duration keeps counting.
     */
    private fun publishLive(offsetMillis: Long, sample: DriveSample?, speedKph: Double? = sample?.speedKph) {
        mutableSnapshot.update { snapshot ->
            val session = snapshot.session ?: return@update snapshot
            snapshot.copy(
                gpsState = GpsState.LIVE,
                gpsMessage = null,
                session = session.copy(
                    sampleCount = samples.size,
                    distanceMeters = distanceMeters,
                    durationMillis = offsetMillis,
                    speedKph = speedKph,
                    bearingDegrees = sample?.bearingDegrees ?: session.bearingDegrees,
                    latitude = sample?.lat ?: session.latitude,
                    longitude = sample?.lon ?: session.longitude,
                ),
            )
        }
    }

    /**
     * Records the high-rate telemetry timeline while a session runs.
     *
     * One entry per adapter reading, at the reading's own instant: the loop only checks whether a new
     * answer arrived, so its cadence is the poll cadence (5 Hz and up) rather than a timer's. When the
     * adapter goes quiet while the car stands still, one hold entry per
     * [MOTION_HOLD_REPEAT_MILLIS] keeps the timeline covering the gap with a stated zero instead of a
     * hole that a reader would fill by interpolating.
     */
    private suspend fun collectMotion() {
        while (true) {
            kotlinx.coroutines.delay(settings().motionSampleIntervalMillis.coerceAtLeast(MIN_MOTION_INTERVAL_MILLIS))
            val meta = lock.withLock { current } ?: return
            try {
                val reading = obdTelemetry()
                val now = time.nowMillis()
                lock.withLock {
                    if (stopping || current == null) return@withLock
                    val fresh = reading?.takeIf { timed -> now - timed.atMillis <= OBD_READING_HOLD_AFTER_MILLIS }
                    if (fresh != null) {
                        sawObdReading = true
                        motion.record(fresh, meta.startedAtMillis)
                        return@withLock
                    }
                    // Nothing new from the adapter: only a car that is standing still gets a hold, so a
                    // dropout on the motorway stays a gap instead of inventing a stationary minute.
                    if (!sawObdReading || !isStandingStill()) return@withLock
                    val offset = (now - meta.startedAtMillis).coerceAtLeast(0L)
                    val lastEntry = motion.lastEntryOffset()
                    if (lastEntry != null && offset - lastEntry < MOTION_HOLD_REPEAT_MILLIS) return@withLock
                    motion.hold(offset)
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                // A collector that dies here used to die for the rest of the session with nothing in the
                // log to say so: every later reading was dropped and the timeline simply stopped. The
                // loop now survives its own failure and leaves the trace behind.
                events.record("motion:error", error.message ?: "unknown")
            }
        }
    }

    /** True when the adapter's own last reading says the car is not moving. */
    private fun isStandingStill(): Boolean {
        val speed = motion.lastSpeedKph() ?: return false
        return speed <= MotionTimeline.STATIONARY_SPEED_KPH
    }

    /**
     * The telemetry a stopped car carries while the adapter is silent: the speed and the pedal are zero
     * because the car is not moving, and the RPM repeats the last reading taken while it stood still.
     */
    private fun stationaryHoldReading(): ObdTelemetry = ObdTelemetry(
        rpm = motion.idleRpm(),
        speedKph = 0.0,
        throttlePct = 0.0,
        accelPedalPercent = 0.0,
    )

    private suspend fun checkpointLoop() {
        var retry = false
        while (true) {
            val interval = settings().checkpointIntervalMillis
            kotlinx.coroutines.delay(if (retry) minOf(interval, 2_000L) else interval)
            retry = !checkpoint(force = false)
        }
    }

    /**
     * Proves the process is alive to a later run: the header's heartbeat and the on-disk marker.
     *
     * The marker is what makes a process death recoverable. A 15 s checkpoint alone bounds the loss at
     * 15 s, but it cannot tell a later run *when* the process died; the 5 s heartbeat can, and it is the
     * instant the recovered log closes at.
     */
    private suspend fun heartbeatLoop(id: String) {
        var previousBeatAt = 0L
        while (true) {
            kotlinx.coroutines.delay(settings().heartbeatIntervalMillis.coerceAtLeast(MIN_HEARTBEAT_INTERVAL_MILLIS))
            val now = time.nowMillis()
            var running = false
            var frozeMillis = 0L
            lock.withLock {
                val meta = current
                if (meta != null) {
                    // A beat that arrives long after its delay says the process was not running: Android's
                    // App Freezer stopped every thread, or the phone slept. Nothing was recorded in that
                    // stretch, so the log says how long it was instead of leaving a silent hole that a
                    // reader would take for a drive.
                    if (previousBeatAt > 0L && now - previousBeatAt >= FREEZE_GAP_MIN_MILLIS) {
                        diag.freezeGaps += 1
                        diag.freezeGapMillis += now - previousBeatAt
                        frozeMillis = now - previousBeatAt
                    }
                    previousBeatAt = now
                    current = meta.copy(heartbeatAtMillis = now)
                    running = true
                }
            }
            if (!running) return
            if (frozeMillis > 0L) {
                // The thaw is the only moment this evidence exists, and the process can be killed before the
                // next 15 s checkpoint. The 12/13 drive proved it: its last checkpoint was written at
                // 315 s, the freeze gap was counted at 1910 s — and then the process died, so the count
                // never reached the file and the recovered log looked like a process that had been alive
                // for thirty-two minutes. Persisting the counter at the thaw is what makes the next one
                // readable.
                events.record("proc:freeze", "${frozeMillis / MILLIS_PER_SECOND}s without a beat")
                // Everything the freeze stopped is asked to run again now rather than at the next tick of a
                // loop that may itself have been frozen: the location watchdog re-registers on its next
                // tick because this resets the clock it waits on, and the adapter's own silence guard
                // reconnects because the readings are stale.
                lock.withLock {
                    lastPrimaryFixAtMillis = 0L
                    lastReacquireAtMillis = 0L
                }
                runCatching { checkpointNow() }
            }
            runCatching { markers.touch(id, now) }
        }
    }

    /**
     * Re-registers the location listener when no fix arrives at all for a while.
     *
     * Weft's location stream has no provider-status callback, so a provider that is restarted or
     * temporarily disabled mid-drive leaves a stream that never emits again; the 12/09 log's 181 s hole
     * has this shape. Cancelling the collection and starting it again is the only recovery the app can
     * do on its own, and the attempt is counted in the log's diagnostics.
     */
    private suspend fun gpsWatchdogLoop() {
        while (true) {
            kotlinx.coroutines.delay(GPS_WATCHDOG_TICK_MILLIS)
            val stallMillis = settings().noFixReacquireMillis.coerceAtLeast(GPS_STALL_MIN_MILLIS / 2)
            val now = time.nowMillis()
            var running = false
            var restart = false
            var attempts = 0
            lock.withLock {
                running = current != null
                if (running && !stopping &&
                    now - maxOf(lastPrimaryFixAtMillis, lastReacquireAtMillis) >= stallMillis
                ) {
                    // Reset the re-registration clock first: the new collection needs a full window before
                    // another restart, or a device that is genuinely out of signal would be torn down every
                    // tick. The fix clock is left alone — that is what the fill-in request watches.
                    lastReacquireAtMillis = now
                    diag.noFixReacquireCount += 1
                    attempts = diag.noFixReacquireCount
                    restart = true
                }
            }
            if (!running) return
            if (!restart) continue
            events.record("gps:reacquire", "attempt=$attempts streamDown=$primaryStreamDown")
            // Drain a fix already queued at the watchdog boundary before replacing the collector.
            kotlinx.coroutines.yield()
            if (lock.withLock { current == null || stopping || lastPrimaryFixAtMillis >= now }) continue
            val previous = gpsJob
            gpsJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { collectLocations() }
            previous?.cancel()
            mutableSnapshot.update {
                it.copy(
                    gpsState = GpsState.WAITING_FOR_FIX,
                    gpsMessage = "위치 신호가 끊겼습니다 · 위치 수신을 다시 시작했습니다",
                )
            }
        }
    }

    /**
     * Watches what the two collectors cannot see about themselves: the main thread and a silent adapter.
     *
     * The 12/13 drive is the shape this loop exists for: fixes and adapter readings stopped at the same
     * second, and the file could not say why. The freeze counter explains that one (the process was stopped
     * and the counter died before its next checkpoint), but a stalled *main thread* looks identical from
     * outside — both streams are delivered there, the heartbeat runs elsewhere, and the app's only recovery
     * (re-registering the listener) is itself dispatched on that thread. Telling the two apart is the point.
     *
     * Three jobs, all from a background thread:
     *
     * 1. **Probe the main thread.** A probe that does not answer within [MAIN_PROBE_TIMEOUT_MILLIS] is
     *    counted as a stall, with its length, and written to the black box. A freeze also fails the probe,
     *    so the heartbeat's own late beat (`proc:freeze`) is what separates them: on time beats plus an
     *    unanswered probe is a main-thread stall, and a late beat is a stopped process.
     * 2. **Fill in for a silent stream.** When the primary stream has produced nothing for
     *    [FALLBACK_AFTER_MILLIS] — or has ended outright — the recorder's own location request starts and
     *    feeds [ingestFix] from its own thread, and stops again once a primary fix arrives.
     * 3. **Count adapter silences.** A gap with no reading is not an error the loop can raise; it is the
     *    signature of a link that stays "connected" and answers nothing, so it is counted here where the
     *    file can carry it.
     */
    private suspend fun healthWatchdogLoop() {
        var stalledSinceMillis: Long? = null
        var lastStallReportMillis: Long = 0L
        while (true) {
            kotlinx.coroutines.delay(HEALTH_TICK_MILLIS)
            val meta = lock.withLock { current } ?: return
            val now = time.nowMillis()
            val startedAt = meta.startedAtMillis

            val answered = kotlinx.coroutines.withTimeoutOrNull(MAIN_PROBE_TIMEOUT_MILLIS) {
                mainThreadProbe()
            } ?: false
            if (!answered) {
                val since = stalledSinceMillis
                val stallMillis = if (since == null) 0L else now - since
                if (since == null) {
                    stalledSinceMillis = now
                    lock.withLock { diag.mainStallCount += 1 }
                    events.record("main:stall", "no answer in ${MAIN_PROBE_TIMEOUT_MILLIS} ms")
                }
                lock.withLock {
                    diag.mainStallMaxMillis = maxOf(diag.mainStallMaxMillis, stallMillis)
                    diag.mainStallLastOffsetMillis = (now - startedAt).coerceAtLeast(0L)
                }
                // One line a minute while the stall lasts: a 5 s line would bury every other event in a
                // hundred-line buffer, and a stall that long is exactly when the others stop arriving.
                if (now - lastStallReportMillis >= MAIN_STALL_REPORT_MILLIS) {
                    lastStallReportMillis = now
                    events.record("main:stall", "still unanswered ${stallMillis / MILLIS_PER_SECOND}s")
                }
            } else if (stalledSinceMillis != null) {
                val since = stalledSinceMillis
                val total = if (since == null) 0L else now - since
                lock.withLock { diag.mainStallMillis += total }
                events.record("main:resumed", "after ${total / MILLIS_PER_SECOND}s")
                stalledSinceMillis = null
                lastStallReportMillis = 0L
            }

            val primarySilentMillis = now - lock.withLock { lastPrimaryFixAtMillis }
            if (fallbackLocations != null && !fallbackRunning &&
                (primaryStreamDown || primarySilentMillis >= FALLBACK_AFTER_MILLIS)
            ) {
                startFallback("primary silent ${primarySilentMillis / MILLIS_PER_SECOND}s")
            } else if (fallbackRunning) {
                val primarySinceFallback = lock.withLock { lastPrimaryFixAtMillis - fallbackStartedAtMillis }
                if (primarySinceFallback > 0L) stopFallback("primary fix returned")
            }

            val reading = obdTelemetry()
            if (reading != null && reading.atMillis > lastObdAtMillis) {
                lastObdAtMillis = reading.atMillis
                val silentSince = obdSilentSinceMillis
                if (silentSince > 0L) {
                    val silentMillis = (reading.atMillis - silentSince).coerceAtLeast(0L)
                    lock.withLock {
                        diag.obdSilenceCount += 1
                        diag.obdSilenceMillis += silentMillis
                    }
                    events.record("obd:resumed", "after ${silentMillis / MILLIS_PER_SECOND}s")
                    obdSilentSinceMillis = 0L
                }
            } else if (obdSilentSinceMillis == 0L && now - maxOf(lastObdAtMillis, startedAt) >= OBD_SILENCE_MIN_MILLIS) {
                obdSilentSinceMillis = now
                events.record("obd:silent", "no reading for ${(now - maxOf(lastObdAtMillis, startedAt)) / MILLIS_PER_SECOND}s")
            }
        }
    }

    /** Starts the recorder's own location request; the fix handler hops back onto [scope]. */
    private fun startFallback(reason: String) {
        val source = fallbackLocations ?: return
        fallbackRunning = true
        fallbackStartedAtMillis = time.nowMillis()
        lock.withLock { diag.fallbackStarts += 1 }
        events.record("gps:fallback_start", reason)
        runCatching {
            source.start(
                onFix = { location ->
                    scope.launch { ingestFix(location, settings(), fromFallback = true) }
                },
                onFailure = { message ->
                    fallbackRunning = false
                    events.record("gps:fallback_fail", message)
                },
            )
        }.onFailure { error ->
            fallbackRunning = false
            events.record("gps:fallback_fail", error.message ?: "unknown")
        }
    }

    /** Removes the recorder's own location request. */
    private fun stopFallback(reason: String) {
        if (!fallbackRunning) return
        fallbackRunning = false
        runCatching { fallbackLocations?.stop() }
        events.record("gps:fallback_stop", reason)
    }

    private fun buildLog(meta: SessionMeta): DriveLog {
        val written = samples.toList()
        // The same question a reader of the file asks: how many holes are in the stream that was
        // written down, and how wide are they. It is not the fix stream's answer (see GpsDiag.gapCount):
        // a rest writes no sample while the receiver keeps answering, so one rest is one hole here and
        // dozens of silences there. Recording both is what keeps the next investigation from subtracting
        // two different objects — the 12/12 log's 27.386 s residual — and calling it lost data.
        var sampleGaps = 0
        var sampleGapMillis = 0L
        for (index in 1 until written.size) {
            val delta = written[index].offsetMillis - written[index - 1].offsetMillis
            if (delta > GPS_GAP_MIN_MILLIS) {
                sampleGaps += 1
                sampleGapMillis += delta
            }
        }
        return DriveLog(
            session = meta,
            samples = written,
            motion = motion.snapshot(),
            diag = buildDiag(meta, sampleGaps, sampleGapMillis),
        )
    }

    /**
     * What the file carries about the recorder's own sensors, or `null` when nothing was measured.
     *
     * The three blocks have separate lifetimes: the counters are session counters, the black box is a
     * process buffer trimmed to the session, and the main-thread block is present only while a probe was
     * asked. Any one of them being non-empty is enough to write the block, which is what keeps a session
     * whose only symptom was a stall from looking like a clean drive with no diagnostics at all.
     */
    private fun buildDiag(meta: SessionMeta, sampleGaps: Int, sampleGapMillis: Long): DriveLogDiag? {
        val gps = diag.snapshot(sampleGapCount = sampleGaps, sampleGapMillis = sampleGapMillis)
        val eventLines = events.snapshot(meta.startedAtMillis)
        val mainThread = diag.mainThreadSnapshot()
        if (gps.isEmpty && eventLines.isEmpty() && mainThread == null) return null
        return DriveLogDiag(gps = gps, events = eventLines, mainThread = mainThread)
    }

    /** The state [stop] needs once it leaves [lock]; the file write happens after that. */
    private data class PendingStop(
        val meta: SessionMeta,
        val log: DriveLog,
        val hasObdTelemetry: Boolean,
    )

    private fun Double.normalizeBearing(): Double = ((this % 360.0) + 360.0) % 360.0

    /** Rough progress used by the notification: total distance rounded to 100 m. */
    public fun distanceHundredMeters(): Long = lock.withLock { (distanceMeters / 100.0).roundToLong() }

    private companion object {
        /** A reading older than this is not copied into a sample; the adapter stopped answering. */
        const val OBD_READING_MAX_AGE_MILLIS: Long = 5_000L

        /** A reading older than this cannot extend the motion timeline, only a hold can. */
        const val OBD_READING_HOLD_AFTER_MILLIS: Long = 1_000L

        /** Shortest motion-collector tick; the entries themselves follow the adapter's own answers. */
        const val MIN_MOTION_INTERVAL_MILLIS: Long = 40L

        /** How often a stationary dropout is re-stated on the timeline. */
        const val MOTION_HOLD_REPEAT_MILLIS: Long = 1_000L

        /** Floor of the heartbeat period; a shorter one only wakes the process for nothing. */
        const val MIN_HEARTBEAT_INTERVAL_MILLIS: Long = 1_000L

        /** How often the no-fix watchdog looks at the clock. */
        const val GPS_WATCHDOG_TICK_MILLIS: Long = 5_000L

        /** How often the health watchdog probes the main thread and looks at both streams. */
        const val HEALTH_TICK_MILLIS: Long = 5_000L

        /** How long a main-thread probe may go unanswered before it counts as a stall. */
        const val MAIN_PROBE_TIMEOUT_MILLIS: Long = 2_000L

        /** While a stall lasts, one black-box line a minute instead of one a tick. */
        const val MAIN_STALL_REPORT_MILLIS: Long = 60_000L

        /** Primary silence at which the recorder's own location request takes over. */
        const val FALLBACK_AFTER_MILLIS: Long = 45_000L

        /** Adapter silence at which a session counts it as one silence. */
        const val OBD_SILENCE_MIN_MILLIS: Long = 30_000L

        /** Seconds divisor for the black box's human-readable details. */
        const val MILLIS_PER_SECOND: Long = 1_000L

        /** A repair touching this many values in one sample is worth a black-box line of its own. */
        const val NOTEWORTHY_CLAMP_FIELDS: Int = 2

        /**
         * A heartbeat later than this after its own delay means the process was stopped, not slow.
         *
         * Twelve heartbeat periods: long enough that a loaded phone or a short doze does not count,
         * short enough that one freeze is one counted stretch.
         */
        const val FREEZE_GAP_MIN_MILLIS: Long = 60_000L

        /** The header's app version when the host cannot report one; also the model's default. */
        const val UNKNOWN_APP_VERSION: String = "unknown"
    }

    /** Mutable counters for one session, copied into the log at every write. */
    private class MutableGpsDiag {
        var droppedLowAccuracy: Int = 0
        var droppedImplausibleJump: Int = 0
        var swallowedStationary: Int = 0
        var approximateSamples: Int = 0
        var gapCount: Int = 0
        var gapMillis: Long = 0L
        var noFixReacquireCount: Int = 0
        var freezeGaps: Int = 0
        var freezeGapMillis: Long = 0L
        var fixCount: Int = 0
        var fallbackFixes: Int = 0
        var fallbackStarts: Int = 0
        var primaryStreamEnds: Int = 0
        var obdSilenceCount: Int = 0
        var obdSilenceMillis: Long = 0L
        var offsetRegressions: Int = 0
        var sanitizedSamples: Int = 0
        var clampedFields: Int = 0
        var droppedInvalidFixes: Int = 0
        var saveFailures: Int = 0
        var repairedWrites: Int = 0
        var truncatedSamples: Int = 0
        var mainStallCount: Int = 0
        var mainStallMaxMillis: Long = 0L
        var mainStallMillis: Long = 0L
        var mainStallLastOffsetMillis: Long? = null

        fun reset() {
            droppedLowAccuracy = 0
            droppedImplausibleJump = 0
            swallowedStationary = 0
            approximateSamples = 0
            gapCount = 0
            gapMillis = 0L
            noFixReacquireCount = 0
            freezeGaps = 0
            freezeGapMillis = 0L
            fixCount = 0
            fallbackFixes = 0
            fallbackStarts = 0
            primaryStreamEnds = 0
            obdSilenceCount = 0
            obdSilenceMillis = 0L
            offsetRegressions = 0
            sanitizedSamples = 0
            clampedFields = 0
            droppedInvalidFixes = 0
            saveFailures = 0
            repairedWrites = 0
            truncatedSamples = 0
            mainStallCount = 0
            mainStallMaxMillis = 0L
            mainStallMillis = 0L
            mainStallLastOffsetMillis = null
        }

        /** Records one hole in the fix stream: no fix at all arrived for [holeMillis]. */
        fun recordGap(holeMillis: Long) {
            gapCount += 1
            gapMillis += holeMillis
        }

        /** Returns the block the log carries; [sampleGapCount] and [sampleGapMillis] come from the samples. */
        fun snapshot(sampleGapCount: Int = 0, sampleGapMillis: Long = 0L): GpsDiag {
            return GpsDiag(
                droppedLowAccuracy = droppedLowAccuracy,
                droppedImplausibleJump = droppedImplausibleJump,
                swallowedStationary = swallowedStationary,
                approximateSamples = approximateSamples,
                gapCount = gapCount,
                gapMillis = gapMillis,
                noFixReacquireCount = noFixReacquireCount,
                freezeGaps = freezeGaps,
                freezeGapMillis = freezeGapMillis,
                fixCount = fixCount,
                sampleGapCount = sampleGapCount,
                sampleGapMillis = sampleGapMillis,
                fallbackFixes = fallbackFixes,
                fallbackStarts = fallbackStarts,
                primaryStreamEnds = primaryStreamEnds,
                obdSilenceCount = obdSilenceCount,
                obdSilenceMillis = obdSilenceMillis,
                sanitizedSamples = sanitizedSamples,
                offsetRegressions = offsetRegressions,
                clampedFields = clampedFields,
                droppedInvalidFixes = droppedInvalidFixes,
                saveFailures = saveFailures,
                repairedWrites = repairedWrites,
                truncatedSamples = truncatedSamples,
            )
        }

        /**
         * The main-thread block, or `null` when the thread answered every probe.
         *
         * A session with no stall writes nothing here rather than a block of zeroes: the block's presence
         * is the signal, and an all-zero block would make a healthy drive and an unprobed one identical.
         */
        fun mainThreadSnapshot(): MainThreadDiag? {
            if (mainStallCount == 0 && mainStallMaxMillis == 0L && mainStallMillis == 0L) return null
            return MainThreadDiag(
                stalls = mainStallCount,
                maxMillis = mainStallMaxMillis,
                totalMillis = mainStallMillis,
                lastAtMillis = mainStallLastOffsetMillis,
            )
        }
    }
}
