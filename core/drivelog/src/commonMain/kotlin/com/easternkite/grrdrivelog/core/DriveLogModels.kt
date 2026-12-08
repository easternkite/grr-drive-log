package com.easternkite.grrdrivelog.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Current on-disk schema. The overlay renderer rejects a log whose version it does not know. */
public const val DRIVE_LOG_SCHEMA_VERSION: Int = 1

/**
 * Highest forward gear an OBD-II `01A4` answer can carry.
 *
 * The standard reports `0` for neutral or park and `1`–`10` for the forward gears; a larger byte is a
 * torn or non-conforming answer, so the decoder drops it and the codec rejects a log that carries it.
 */
public const val MAX_GEAR: Int = 10

/** How a recording session was started. */
@Serializable
public enum class TriggerKind {
    @SerialName("manual")
    MANUAL,

    @SerialName("car_bluetooth")
    CAR_BLUETOOTH,
}

/** The car the session was recorded in. The marker asset names the top-view image the renderer uses. */
@Serializable
public data class VehicleProfile(
    public val name: String = "Grandeur IG",
    public val markerAsset: String = "grandeur-ig-marker-black-v2.png",
)

/** What started (and, for an automatic session, what was expected to stop) the session. */
@Serializable
public data class TriggerInfo(
    public val kind: TriggerKind,
    public val deviceName: String? = null,
    public val deviceAddress: String? = null,
)

/** Session header: identity, wall-clock window, vehicle, and trigger. */
@Serializable
public data class SessionMeta(
    public val id: String,
    public val startedAtMillis: Long,
    public val endedAtMillis: Long? = null,
    public val vehicle: VehicleProfile = VehicleProfile(),
    public val trigger: TriggerInfo = TriggerInfo(TriggerKind.MANUAL),
    public val appVersion: String = "1.0.0",
    public val notes: String? = null,
    /**
     * The instant the start slate beep was handed to the platform, on the same wall clock as
     * [startedAtMillis].
     *
     * The beep is how a dash-camera video and this log find each other: the sound leaves the phone and
     * the camera records it, so `syncBeepAtMillis - startedAtMillis` is where the log's `t = 0` sits in
     * the beep's onset. The stamp is the request instant, not the instant the speaker emitted the tone;
     * that constant device latency is corrected by the offset tool, not by the log.
     *
     * Additive within schema v1 like the optional sample telemetry: it is absent when no beep was
     * requested (setting off, no player, the platform refused, or a session that was already running),
     * so a log recorded without a slate stays byte-identical and older logs still load.
     */
    public val syncBeepAtMillis: Long? = null,
)

/**
 * One location fix.
 *
 * [offsetMillis] is relative to [SessionMeta.startedAtMillis] so the overlay can scrub the log
 * without depending on the device clock. Keys are short because a one-hour drive at 1 Hz is 3600
 * samples in a file that is shared to a PC by hand.
 *
 * The OBD-II fields and the three UDS-only readings — [steeringAngleDeg] (steering wheel angle in
 * degrees clockwise), [brakePercent] (brake pedal, 0–100 %), and [accelPedalPercent] (accelerator
 * pedal, 0–100 %) — are additive within schema v1: they are absent when no adapter was connected,
 * and the UDS readings stay absent on a car whose adapter does not answer the UDS queries yet. The
 * transmission gear [gear] is additive the same way, so a log recorded without an adapter or on a
 * car that refuses `01A4` keeps the older shape. The
 * load-transfer pair [lateralG] and [longitudinalG] is additive the same way: it is derived from the
 * speed and the steering angle, so a log recorded without those readings simply has no g values. A
 * log recorded without them stays byte-identical, and a reader that does not know them ignores them
 * (`ignoreUnknownKeys`). Because appending optional keys breaks no reader, the schema version does
 * not change and logs recorded by earlier versions stay loadable.
 */
@Serializable
public data class DriveSample(
    @SerialName("t") public val offsetMillis: Long,
    @SerialName("lat") public val lat: Double,
    @SerialName("lon") public val lon: Double,
    @SerialName("kph") public val speedKph: Double? = null,
    @SerialName("brg") public val bearingDegrees: Double? = null,
    @SerialName("alt") public val altitudeMeters: Double? = null,
    @SerialName("acc") public val accuracyMeters: Double? = null,
    @SerialName("rpm") public val rpm: Double? = null,
    @SerialName("okph") public val obdSpeedKph: Double? = null,
    @SerialName("thr") public val throttlePct: Double? = null,
    @SerialName("clt") public val coolantTempC: Double? = null,
    @SerialName("load") public val engineLoadPct: Double? = null,
    @SerialName("str") public val steeringAngleDeg: Double? = null,
    @SerialName("brk") public val brakePercent: Double? = null,
    @SerialName("apd") public val accelPedalPercent: Double? = null,
    /**
     * Transmission actual gear from OBD-II `01A4`: `0` is neutral or park, `1`–[MAX_GEAR] are the
     * forward gears. The PID cannot tell park from neutral, so the HUD shows `0` as `N`.
     */
    @SerialName("gear") public val gear: Int? = null,
    /** Lateral (cornering) load transfer in g, positive in a right-hand turn. */
    @SerialName("glat") public val lateralG: Double? = null,
    /** Longitudinal load transfer in g, positive while accelerating and negative while braking. */
    @SerialName("glon") public val longitudinalG: Double? = null,
)

/** A complete drive log file: the header plus the ordered location samples. */
@Serializable
public data class DriveLog(
    public val schemaVersion: Int = DRIVE_LOG_SCHEMA_VERSION,
    public val session: SessionMeta,
    public val samples: List<DriveSample> = emptyList(),
)

/** A log that cannot be trusted: wrong schema, out-of-order samples, or impossible coordinates. */
public class DriveLogFormatException(
    public val reason: Reason,
    message: String,
) : IllegalArgumentException(message) {
    /** Why the payload was rejected. */
    public enum class Reason {
        INVALID_JSON,
        UNSUPPORTED_SCHEMA,
        EMPTY_SESSION_ID,
        INVALID_TIME_RANGE,
        INVALID_SAMPLE_ORDER,
        INVALID_COORDINATE,
        INVALID_SPEED,
        INVALID_BEARING,
        INVALID_TELEMETRY,
    }
}

/** Compact summary of a stored session, shown in the session list without decoding every sample. */
public data class DriveLogSummary(
    public val id: String,
    public val startedAtMillis: Long,
    public val endedAtMillis: Long?,
    public val trigger: TriggerKind,
    public val vehicleName: String,
    public val stats: DriveStats,
)

/** Aggregate numbers derived from the samples of one session. */
public data class DriveStats(
    public val sampleCount: Int,
    public val durationMillis: Long,
    public val distanceMeters: Double,
    public val maxSpeedKph: Double,
    public val averageSpeedKph: Double,
    public val movingDurationMillis: Long,
) {
    public companion object {
        /** Speed above which a sample counts as moving, in km/h. */
        public const val MOVING_SPEED_KPH: Double = 3.0

        public val EMPTY: DriveStats = DriveStats(0, 0L, 0.0, 0.0, 0.0, 0L)
    }
}
