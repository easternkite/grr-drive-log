package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogStore
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.DriveStats
import com.easternkite.grrdrivelog.core.SessionMeta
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
) {
    private val mutableSnapshot = MutableStateFlow(RecorderSnapshot.Idle)
    public val snapshot: StateFlow<RecorderSnapshot> = mutableSnapshot.asStateFlow()

    private val samples: MutableList<DriveSample> = mutableListOf()
    private var current: SessionMeta? = null
    private var gpsJob: Job? = null
    private var checkpointJob: Job? = null
    private var distanceMeters: Double = 0.0
    private var gpsSampleFilter: GpsSampleFilter? = null

    /** Starts a new session unless one is already running. */
    public fun start(trigger: TriggerInfo): Boolean {
        if (current != null) return false
        val now = time.nowMillis()
        val id = sessionIdFactory(now)
        val config = settings()
        gpsSampleFilter = GpsSampleFilter(
            maxAccuracyMeters = config.maxAccuracyMeters,
            maxPlausibleSpeedKph = config.maxPlausibleSpeedKph,
            maxJumpCheckGapMillis = config.maxJumpCheckGapMillis,
            stationarySpeedKph = config.stationarySpeedKph,
            stationaryDriftFloorMeters = config.stationaryDriftFloorMeters,
        ).also { it.reset() }
        current = SessionMeta(
            id = id,
            startedAtMillis = now,
            vehicle = VehicleProfile(name = config.vehicleName, markerAsset = config.markerAsset),
            trigger = trigger,
        )
        samples.clear()
        distanceMeters = 0.0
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
        return true
    }

    /** Ends the session, writes it (unless the policy discards it), and returns what happened. */
    public suspend fun stop(): FinishedSession? {
        val meta = current ?: return null
        gpsJob?.cancel()
        checkpointJob?.cancel()
        gpsJob = null
        checkpointJob = null

        val endedAt = time.nowMillis()
        val trigger = meta.trigger.kind
        val provisional = buildLog(meta.copy(endedAtMillis = endedAt))
        val stats = provisional.stats()
        // The notification and the discard rule both need a trace of the adapter, not just GPS.
        val hasObdTelemetry = samples.any { sample ->
            sample.rpm != null || sample.obdSpeedKph != null || sample.throttlePct != null ||
                sample.coolantTempC != null || sample.engineLoadPct != null ||
                sample.steeringAngleDeg != null || sample.brakePercent != null ||
                sample.accelPedalPercent != null
        }
        val reason = CarTriggerPolicy(settings).discardReason(trigger, stats, hasObdTelemetry)
        val keep = reason == null
        if (keep) {
            store.save(provisional)
        } else {
            store.delete(meta.id)
        }

        current = null
        samples.clear()
        distanceMeters = 0.0
        gpsSampleFilter?.reset()
        gpsSampleFilter = null
        mutableSnapshot.value = RecorderSnapshot.Idle.copy(
            lastDiscardReason = reason,
            lastSavedId = if (keep) meta.id else null,
        )
        return FinishedSession(id = meta.id, stats = stats, saved = keep, discardReason = reason)
    }

    /** True while a session is active. */
    public val isRecording: Boolean get() = current != null

    private suspend fun collectLocations() {
        val config = settings()
        try {
            gps.locationUpdates.collect { location ->
                val meta = current ?: return@collect
                val offset = (location.timestampMillis - meta.startedAtMillis).coerceAtLeast(0L)
                val last = samples.lastOrNull()
                if (last != null && offset - last.offsetMillis < config.minimumSampleIntervalMillis) return@collect

                val speedKph = location.speedMetersPerSecond?.let { it * 3.6 }?.coerceAtLeast(0.0)
                val reading = obdTelemetry()?.takeIf { timed ->
                    time.nowMillis() - timed.atMillis <= OBD_READING_MAX_AGE_MILLIS
                }?.telemetry
                val sample = DriveSample(
                    offsetMillis = offset,
                    lat = location.latitude,
                    lon = location.longitude,
                    speedKph = speedKph,
                    bearingDegrees = location.bearingDegrees?.normalizeBearing(),
                    altitudeMeters = location.altitudeMeters,
                    accuracyMeters = location.horizontalAccuracyMeters,
                    rpm = reading?.rpm,
                    obdSpeedKph = reading?.speedKph,
                    throttlePct = reading?.throttlePct,
                    coolantTempC = reading?.coolantTempC,
                    engineLoadPct = reading?.engineLoadPct,
                    steeringAngleDeg = reading?.steeringAngleDeg,
                    brakePercent = reading?.brakePressed?.let { pressed -> if (pressed) 100.0 else 0.0 }
                        ?: reading?.brakePercent,
                    accelPedalPercent = reading?.accelPedalPercent,
                )
                val filter = gpsSampleFilter ?: return@collect
                when (filter.decide(sample, last)) {
                    GpsSampleDecision.Keep -> {
                        samples += sample
                        if (last != null) {
                            distanceMeters += legDistanceMeters(last, sample)
                        }
                        publishLive(offsetMillis = offset, sample = sample)
                    }
                    GpsSampleDecision.Reanchor -> {
                        samples += sample
                        publishLive(offsetMillis = offset, sample = sample)
                    }
                    // A parked car keeps its clock and speed readout live; its track does not move.
                    GpsSampleDecision.Stationary ->
                        publishLive(offsetMillis = offset, sample = null, speedKph = 0.0)
                    is GpsSampleDecision.Drop -> return@collect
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

    private suspend fun checkpointLoop() {
        while (true) {
            kotlinx.coroutines.delay(settings().checkpointIntervalMillis)
            val meta = current ?: return
            if (samples.isEmpty()) continue
            store.save(buildLog(meta))
        }
    }

    private fun buildLog(meta: SessionMeta): DriveLog = DriveLog(session = meta, samples = samples.toList())

    private fun Double.normalizeBearing(): Double = ((this % 360.0) + 360.0) % 360.0

    /** Rough progress used by the notification: total distance rounded to 100 m. */
    public fun distanceHundredMeters(): Long = (distanceMeters / 100.0).roundToLong()

    private companion object {
        /** A reading older than this is not copied into a sample; the adapter stopped answering. */
        const val OBD_READING_MAX_AGE_MILLIS: Long = 5_000L
    }
}
