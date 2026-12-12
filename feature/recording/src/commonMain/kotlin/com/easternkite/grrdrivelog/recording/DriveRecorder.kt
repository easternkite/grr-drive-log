package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogDiag
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.DriveStats
import com.easternkite.grrdrivelog.core.GForceEstimator
import com.easternkite.grrdrivelog.core.GPS_GAP_MIN_MILLIS
import com.easternkite.grrdrivelog.core.GPS_STALL_MIN_MILLIS
import com.easternkite.grrdrivelog.core.GpsDiag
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
) {
    private val mutableSnapshot = MutableStateFlow(RecorderSnapshot.Idle)
    public val snapshot: StateFlow<RecorderSnapshot> = mutableSnapshot.asStateFlow()

    private val samples: MutableList<DriveSample> = mutableListOf()
    private val motion = MotionTimeline()
    private var current: SessionMeta? = null
    private var gpsJob: Job? = null
    private var checkpointJob: Job? = null
    private var motionJob: Job? = null
    private var heartbeatJob: Job? = null
    private var watchdogJob: Job? = null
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

    /** Last instant any fix arrived, accepted or not: a fix proves the stream is alive. */
    private var lastFixAtMillis: Long = 0L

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
        diag.reset()
        lastFixAtMillis = now
        lastFixOffsetMillis = null
        stopping = false
        sawObdReading = false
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
        gpsJob = null
        checkpointJob = null
        motionJob = null
        heartbeatJob = null
        watchdogJob = null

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
                val hasObdTelemetry = samples.any { sample ->
                    sample.obdHold != true && (
                        sample.rpm != null || sample.obdSpeedKph != null || sample.throttlePct != null ||
                            sample.coolantTempC != null || sample.engineLoadPct != null ||
                            sample.steeringAngleDeg != null || sample.brakePercent != null ||
                            sample.accelPedalPercent != null || sample.gear != null ||
                            sample.gearSelector != null
                        )
                }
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
                runCatching { store.save(pending.log) }.isSuccess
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
        mutableSnapshot.value = RecorderSnapshot.Idle.copy(
            lastDiscardReason = reason,
            lastSavedId = if (keep && saved) meta.id else null,
        )
        return FinishedSession(id = meta.id, stats = stats, saved = keep && saved, discardReason = reason)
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
            gps.locationUpdates.collect { location ->
                lock.withLock {
                    if (stopping) return@withLock
                    val meta = current ?: return@withLock
                    // A fix arrived, accepted or not: the stream is alive, so the no-fix watchdog stands down.
                    lastFixAtMillis = time.nowMillis()
                    diag.fixCount += 1
                    val offset = (location.timestampMillis - meta.startedAtMillis).coerceAtLeast(0L)
                    // Screen the stream for a hole before the fix is judged: a fix the filter drops is
                    // still proof that the receiver is answering, so only silence counts as a hole.
                    lastFixOffsetMillis?.let { previousFix ->
                        val hole = offset - previousFix
                        if (hole > GPS_GAP_MIN_MILLIS) diag.recordGap(hole)
                    }
                    lastFixOffsetMillis = offset
                    val last = samples.lastOrNull()
                    if (last != null && offset - last.offsetMillis < config.minimumSampleIntervalMillis) return@withLock

                    val speedKph = location.speedMetersPerSecond?.let { it * 3.6 }?.coerceAtLeast(0.0)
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
                            publishLive(offsetMillis = offset, sample = null, speedKph = 0.0)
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
                    samples += sample
                    if (decision == GpsSampleDecision.Keep && last != null) {
                        distanceMeters += legDistanceMeters(last, sample)
                    }
                    publishLive(offsetMillis = offset, sample = sample)
                }
            }
        } catch (error: GpsException) {
            val state = when (error.reason) {
                run.thespot.weft.sensor.gps.GpsFailureReason.PERMISSION_REQUIRED -> GpsState.PERMISSION_REQUIRED
                run.thespot.weft.sensor.gps.GpsFailureReason.LOCATION_UNAVAILABLE,
                run.thespot.weft.sensor.gps.GpsFailureReason.PLATFORM_NOT_INITIALIZED -> GpsState.UNAVAILABLE
                run.thespot.weft.sensor.gps.GpsFailureReason.PLATFORM_FAILURE -> GpsState.ERROR
            }
            mutableSnapshot.update { it.copy(gpsState = state, gpsMessage = error.message) }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            mutableSnapshot.update { it.copy(gpsState = GpsState.ERROR, gpsMessage = error.message) }
        }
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
        while (true) {
            kotlinx.coroutines.delay(settings().checkpointIntervalMillis)
            val running = lock.withLock { current != null }
            if (!running) return
            val log = lock.withLock {
                val meta = current ?: return@withLock null
                if (stopping || samples.isEmpty()) null else buildLog(meta)
            }
            // The snapshot is taken under the lock; the disk write is not. A failing checkpoint must
            // not escape into the app scope, where an uncaught exception ends the process.
            if (log == null) continue
            writeMutex.withMutex {
                // A close-out may have run while this checkpoint waited for the write lock.
                if (lock.withLock { current != null && !stopping }) runCatching { store.save(log) }
            }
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
                    }
                    previousBeatAt = now
                    current = meta.copy(heartbeatAtMillis = now)
                    running = true
                }
            }
            if (!running) return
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
            lock.withLock {
                running = current != null
                if (running && !stopping && now - lastFixAtMillis >= stallMillis) {
                    // Reset the clock first: the re-registered collection needs a full window before another
                    // restart, or a device that is genuinely out of signal would be torn down every tick.
                    lastFixAtMillis = now
                    diag.noFixReacquireCount += 1
                    restart = true
                }
            }
            if (!running) return
            if (!restart) continue
            gpsJob?.cancel()
            gpsJob = scope.launch { collectLocations() }
            mutableSnapshot.update {
                it.copy(
                    gpsState = GpsState.WAITING_FOR_FIX,
                    gpsMessage = "위치 신호가 끊겼습니다 · 위치 수신을 다시 시작했습니다",
                )
            }
        }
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
            diag = diag.snapshot(sampleGapCount = sampleGaps, sampleGapMillis = sampleGapMillis)
                .takeUnless { it.isEmpty }
                ?.let { gps -> DriveLogDiag(gps = gps) },
        )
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
            )
        }
    }
}
