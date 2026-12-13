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

    /**
     * A segment that continues the session a previous process left open.
     *
     * The process died mid-drive (the 12/12 log stopped at 736 s and lost the remaining two hours),
     * and the next run closes that log at its last heartbeat and starts this one straight after it —
     * `t = 0` of the new segment is where the old one ended, and [TriggerInfo.resumedFrom] names it.
     * Additive within schema v1: a log recorded before this value existed simply never carries it.
     */
    @SerialName("resume")
    RESUME,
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
    /**
     * The session this one continues, set only when [kind] is [TriggerKind.RESUME].
     *
     * The two files are joined by this id, not by time: the old log ends on its last heartbeat and
     * this one starts a moment later, so a reader can splice them (and say how much of the drive the
     * process death cost) without guessing from an unexplained hole in the track.
     */
    public val resumedFrom: String? = null,
)

/**
 * What kind of deliberate pre-drive mark [SyncAnchor] records.
 *
 * The anchor is a moment the dash-camera video shows unmistakably, so an editor can lock the log's
 * `t = 0` to it: the beep is heard on the audio track, the brake release is seen on the car itself.
 */
@Serializable
public enum class SyncAnchorKind {
    /**
     * The instant the brake pedal was released after a deliberate full press while stationary: the
     * brake lamps go out on the recorded video, at the same moment the ABS answer stops reporting the
     * switch.
     */
    @SerialName("brake_release")
    BRAKE_RELEASE,
}

/**
 * A deliberate pre-drive mark that ties the log to a video frame.
 *
 * [atMillis] is the wall-clock instant it was observed, on the same clock as
 * [SessionMeta.startedAtMillis] and [SessionMeta.syncBeepAtMillis], so
 * `atMillis - startedAtMillis` is where the mark sits on the log's own timeline. Additive within
 * schema v1: it is absent when no mark was performed or when the car does not report the signal the
 * mark is read from, so an older log and a log recorded without one still load.
 */
@Serializable
public data class SyncAnchor(
    public val kind: SyncAnchorKind,
    @SerialName("atMillis") public val atMillis: Long,
)

/**
 * Why the recorder closed the session.
 *
 * The wall-clock window alone cannot say this: a session that ended at `started + 691 s` is either a
 * car-link grace stop or a foreground-service destroy, and a session with no `endedAtMillis` is a
 * process death. Recording the cause turns that thirty-minute reconstruction into one field.
 * [PROCESS_LOST] is never written by a live recorder: it is stamped when a later process finds the
 * session marker of a run that died and closes the checkpoint it left behind.
 */
@Serializable
public enum class StopCause {
    /** The driver pressed 주행종료 (the screen or the notification). */
    @SerialName("manual")
    MANUAL,

    /** The car Bluetooth link stayed down through the grace window. */
    @SerialName("bt_grace")
    BT_GRACE,

    /** The engine went quiet after the car started (ignition-off policy). */
    @SerialName("ignition")
    IGNITION,

    /** The foreground service was destroyed while the session was open. */
    @SerialName("service_destroy")
    SERVICE_DESTROY,

    /** The process died and a later run closed the last checkpoint as the marker's heartbeat. */
    @SerialName("process_lost")
    PROCESS_LOST,
}

/** Session header: identity, wall-clock window, vehicle, and trigger. */
@Serializable
public data class SessionMeta(
    public val id: String,
    public val startedAtMillis: Long,
    public val endedAtMillis: Long? = null,
    public val vehicle: VehicleProfile = VehicleProfile(),
    public val trigger: TriggerInfo = TriggerInfo(TriggerKind.MANUAL),
    /**
     * The version of the app that wrote this log, as the platform reports it.
     *
     * The 12/12 log could not be tied to a build: the field existed with a default of `"1.0.0"` and the
     * codec skips defaults, so the key was simply absent and the value the app never set could not be
     * recovered. The default now says `"unknown"` — which is what a host that reports nothing really
     * knows — and the recorder stamps the version the platform reports for the running build, so a
     * shared log names its build.
     *
     * Additive within schema v1: an older log, and one written by a host that cannot report a version,
     * decodes to `"unknown"`.
     */
    public val appVersion: String = "unknown",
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

    /**
     * A deliberate pre-drive mark the camera can see, recorded once per session.
     *
     * The beep above is the audio cue; this is the visual one. While the car stands still before the
     * drive, a full brake press and release is something the dash-camera sees (the brake lamps go
     * out) and the ABS controller reports, so an editor can align the video to it without audio at
     * all — for example when the radio drowned the beep.
     *
     * Additive within schema v1: absent when the driver did not perform the mark, when the adapter
     * did not answer the brake query, or in a log recorded before this feature.
     */
    public val syncAnchor: SyncAnchor? = null,

    /**
     * Why the recorder closed the session, when the recorder itself knows.
     *
     * Additive within schema v1: absent in a log written before this field existed and in a log whose
     * recorder could not run the close-out at all (a process death leaves no recorder to stamp it —
     * that session is closed later by [StopCause.PROCESS_LOST]).
     */
    public val stopCause: StopCause? = null,

    /**
     * The last instant the recording process proved it was alive, on the same wall clock as
     * [startedAtMillis].
     *
     * The recorder refreshes it every few seconds in memory and in the on-disk session marker, so a
     * process that dies between checkpoints still leaves a bounded end: the recovered log closes at
     * this instant instead of at its last 15 s checkpoint. Additive within schema v1 and absent in an
     * older log.
     */
    public val heartbeatAtMillis: Long? = null,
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
    /**
     * Selector position from the transmission block (`7E1` `2201A0`): `P`, `R`, `N`, `D1`–`D8` or
     * `M1`–`M8`.
     *
     * The `01A4` byte in [gear] cannot tell park from neutral, and on the reference car that PID is not
     * answered at all; this field is the reading the cluster itself would show, so the HUD chip and a
     * reader that wants the lever position use it. Additive within schema v1: absent in a log recorded
     * before it existed, without an adapter, or on a car whose transmission controller does not answer
     * the block, so older logs still load and a log from earlier versions stays byte-identical.
     */
    @SerialName("gsel") public val gearSelector: String? = null,
    /**
     * True when [gearSelector] came from the manual gate (`M1`–`M8`), absent otherwise.
     *
     * The label already carries the `M`, so this key exists for readers that only want to know whether
     * the driver shifted by hand without parsing the string. Additive within schema v1 like [gearSelector].
     */
    @SerialName("gman") public val gearManual: Boolean? = null,
    /** Lateral (cornering) load transfer in g, positive in a right-hand turn. */
    @SerialName("glat") public val lateralG: Double? = null,
    /** Longitudinal load transfer in g, positive while accelerating and negative while braking. */
    @SerialName("glon") public val longitudinalG: Double? = null,
    /**
     * True when the adapter had stopped answering while the car stood still, and the telemetry on
     * this sample is a hold of the last stationary reading rather than a fresh measurement.
     *
     * A stationary dropout used to leave a gap that the overlay filled by interpolating between the
     * moving values on either side, which is where a parked car's accelerator and RPM climbed in the
     * finished video. A hold sample says "the car is stopped, these are the held idle values", so a
     * reader can keep the frame still instead of inventing motion. It is recorded only when the car is
     * stationary by GPS and the adapter's newest reading is older than the freshness window.
     */
    @SerialName("ohd") public val obdHold: Boolean? = null,

    /**
     * True when this fix came from a coarse source (a network or fused fix rather than the GPS
     * receiver): the position is kept so the route does not break, but its accuracy is measured in
     * tens to hundreds of meters.
     *
     * The recorder drops a coarse fix while the car is parked, because that is a tower fix that would
     * start a route at the wrong place, and keeps it while the car is moving, where a gap in the route
     * is worse than a rough point. A sample whose leg is not trustworthy does not add to the distance:
     * it re-anchors the track, the same way the recorder re-anchors after repeated impossible jumps.
     */
    @SerialName("apx") public val approx: Boolean? = null,
)

/**
 * One telemetry entry of the high-rate motion timeline.
 *
 * The location samples follow the GPS receiver at 1–2 Hz, which is all a route needs; the HUD
 * needle, the pedal bars and the g-meter need the adapter's own answer rate (5 Hz and up), so they
 * read them here instead of interpolating across a whole GPS interval. [DriveLog.motion] holds one
 * entry per adapter reading, so its cadence is the live poll cadence, not a fixed grid.
 *
 * The keys mirror [DriveSample]'s so a reader that already understands a sample understands an
 * entry: [obdSpeedKph] is `okph`, [steeringAngleDeg] is `str`, and the derived load pair keeps
 * `glat`/`glon`. Everything is additive within schema v1: a log recorded without an adapter has no
 * `motion` array at all, and every field is absent when the adapter did not supply it.
 */
@Serializable
public data class MotionSample(
    @SerialName("t") public val offsetMillis: Long,
    /** Engine speed in RPM (`010C`). */
    @SerialName("rpm") public val rpm: Double? = null,
    /** ECU vehicle speed in km/h (`010D`). */
    @SerialName("okph") public val obdSpeedKph: Double? = null,
    /** Steering wheel angle in degrees clockwise (`7D4` `220101`). */
    @SerialName("str") public val steeringAngleDeg: Double? = null,
    /** Accelerator pedal, 0–100 % (`7E0` `014A`). */
    @SerialName("apd") public val accelPedalPercent: Double? = null,
    /** Brake pedal, 0–100 % (`7D1` `22C101`). */
    @SerialName("brk") public val brakePercent: Double? = null,
    /** Lateral load in g derived from the steering angle and the speed at this reading. */
    @SerialName("glat") public val lateralG: Double? = null,
    /** Longitudinal load in g derived from the speed change between readings. */
    @SerialName("glon") public val longitudinalG: Double? = null,
    /** Set on an entry that holds the last stationary reading while the adapter is silent. */
    @SerialName("ohd") public val obdHold: Boolean? = null,
)

/**
 * A complete drive log file: the header, the ordered location samples, and the optional high-rate
 * telemetry timeline.
 *
 * [motion] is additive within schema v1 and absent in a log recorded without an adapter, so every
 * reader that predates it keeps working on the shape it already knows.
 */
@Serializable
public data class DriveLog(
    public val schemaVersion: Int = DRIVE_LOG_SCHEMA_VERSION,
    public val session: SessionMeta,
    public val samples: List<DriveSample> = emptyList(),
    public val motion: List<MotionSample> = emptyList(),
    /**
     * What the recorder measured about its own sensors during the session; see [DriveLogDiag].
     *
     * Additive within schema v1 and absent in a log recorded without any rejected fix, gap or
     * recovery, so an ordinary log keeps its shape and older logs still load.
     */
    public val diag: DriveLogDiag? = null,
)

/**
 * How many state transitions the recorder keeps in a session's black box; see [DiagEvent].
 *
 * One hundred lines is enough to hold the last few minutes of a drive at the rate the pipeline changes
 * state (a fix stall, a re-acquisition, an adapter drop, a foreground start), and small enough that a
 * 15 s checkpoint stays a few kilobytes.
 */
public const val DIAG_EVENT_CAPACITY: Int = 100

/**
 * Sensor diagnostics for one session: why fixes were rejected, where the track has holes, and what the
 * pipeline was doing at the moment it stopped.
 *
 * The 12/09 early-stop audit could not tell "no GPS signal" from "every fix was thrown away"
 * because a rejected fix left no trace. These counters are the trace: a session that stops early now
 * carries the evidence for the next investigation. The three blocks below answer the question the
 * counters cannot — *what happened to the process and to the two delivery threads* — and they are
 * additive within schema v1 (absent in a log recorded before they existed, absent when nothing was
 * measured), so older readers keep working on the shape they already know.
 */
@Serializable
public data class DriveLogDiag(
    public val gps: GpsDiag = GpsDiag(),

    /**
     * The last few state transitions of the recording pipeline, oldest first.
     *
     * The 12/13 drive lost GPS and the adapter at the same second, and the file could not say whether
     * the app had tried to restart either of them: the re-acquisition counter only proves an attempt in
     * aggregate, and nothing at all recorded a foreground start, an adapter drop, a memory trim or a
     * main-thread stall. These lines are the black box for the next one; see [DiagEvent].
     */
    @SerialName("events") public val events: List<DiagEvent> = emptyList(),

    /**
     * How long the **main thread** went without answering during the session.
     *
     * Both fix delivery (`LocationListener` on the main looper) and adapter delivery (the GATT callback
     * executor) arrive on the main thread, while the recorder's own loops run on a background
     * dispatcher. A session whose fixes and readings stop together while its heartbeat keeps beating is
     * therefore a main-thread problem, not a sensor problem — and the file used to have no way to say
     * so. `null` when the host cannot probe (a JVM run, a preview).
     */
    @SerialName("main") public val mainThread: MainThreadDiag? = null,

    /**
     * What the OS itself said about the exit of the process that wrote this session.
     *
     * Present only on a recovered session: `SessionRecovery` closes the log a dead process left open,
     * and the Android host reads `ActivityManager.getHistoricalProcessExitReasons` at that moment. It
     * turns "the OS killed us, we think" into the platform's own reason (`LOW_MEMORY`, `ANR`, `FREEZER`,
     * `SIGNALED`, …), which is the one fact a drive log could never carry before.
     */
    @SerialName("exit") public val exit: ExitDiag? = null,
)

/**
 * One line of a session's black box: a state transition, stamped on both clocks.
 *
 * [kind] is a stable short name (`fgs:ok`, `gps:reacquire`, `obd:lost`, `mem:trim`, …), so a reader can
 * count one kind without parsing prose, and [detail] is free text the writer controls — a counter, a
 * foreground type mask, an exception message. Neither carries a coordinate or a personal value: the
 * black box is meant to be attached to a bug report as it is.
 */
@Serializable
public data class DiagEvent(
    /** Milliseconds since the session started; `0` for a line written just before it started. */
    @SerialName("t") public val offsetMillis: Long,
    /** Wall clock, so a line can be lined up with the `logcat`/`dropbox` a bug report carries. */
    @SerialName("at") public val atMillis: Long,
    /** Stable short name of the transition, such as `gps:fallback_start`. */
    @SerialName("ev") public val kind: String,
    /** Free-form detail the writer chose; never a location or a personal value. */
    @SerialName("d") public val detail: String? = null,
)

/**
 * How the main thread behaved during one session, as seen from the recorder's background watchdog.
 *
 * A probe is posted to the main dispatcher every few seconds; on a healthy phone it answers in
 * milliseconds. An unanswered probe is the only in-app signal that the thread which delivers both GPS
 * fixes and Bluetooth notifications has stopped, and a session that records it can be read instead of
 * guessed at.
 */
@Serializable
public data class MainThreadDiag(
    /** Number of separate stretches in which the main thread did not answer a probe. */
    @SerialName("stalls") public val stalls: Int = 0,
    /** The longest single unanswered stretch, in milliseconds. */
    @SerialName("maxMillis") public val maxMillis: Long = 0L,
    /** Total unanswered time across those stretches, in milliseconds. */
    @SerialName("totalMillis") public val totalMillis: Long = 0L,
    /** Session offset of the last unanswered probe, when one was seen. */
    @SerialName("lastAt") public val lastAtMillis: Long? = null,
)

/**
 * The platform's own record of why the process that wrote a session stopped.
 *
 * Mirrors the fields of Android's `ApplicationExitInfo` that survive an encode: the reason code and its
 * name, the sub-reason and status when the platform sets them, the description (which can name the
 * component the platform blamed), the instant the OS recorded, and the memory the process held. The
 * app never wrote any of this before, which is why every process death so far was only ever described
 * as `process_lost` — the app's own word for "it did not close the file".
 */
@Serializable
public data class ExitDiag(
    /** `ApplicationExitInfo.getReason()`. */
    @SerialName("reason") public val reason: Int,
    /** The platform constant's name, so a reader does not need Android's integer table. */
    @SerialName("reasonName") public val reasonName: String,
    /** `getSubReason()`, when the platform reports one. */
    @SerialName("sub") public val subReason: Int? = null,
    /** `getStatus()`, when the platform reports one. */
    @SerialName("status") public val status: Int? = null,
    /** `getDescription()`: the platform's own words about the exit. */
    @SerialName("desc") public val description: String? = null,
    /** When the OS recorded the exit, in wall-clock milliseconds. */
    @SerialName("at") public val timestampMillis: Long,
    @SerialName("pssKb") public val pssKb: Int? = null,
    @SerialName("rssKb") public val rssKb: Int? = null,
    @SerialName("importance") public val importance: Int? = null,
) {
    /**
     * True when the OS ended the process rather than the app failing: a low-memory kill, a kill on
     * behalf of another app, or the app freezer. An `ANR`, a `CRASH` or `SIGNALED` is the app's own
     * failure and reads differently on purpose.
     */
    public val killedByOs: Boolean
        get() = reasonName == "LOW_MEMORY" || reasonName == "KILLED_BY_OTHER" || reasonName == "FREEZER" ||
            reasonName == "EXCESSIVE_RESOURCE_USAGE"
}

/** GPS pipeline counters and gap totals for one session. */
@Serializable
public data class GpsDiag(
    /** Fixes rejected for reporting no accuracy or one beyond every accepted band. */
    @SerialName("dropAcc") public val droppedLowAccuracy: Int = 0,

    /** Fixes rejected as an impossible jump from the last kept fix. */
    @SerialName("dropJump") public val droppedImplausibleJump: Int = 0,

    /** Fixes held out of the track because the parked car was only wobbling. */
    @SerialName("dropParked") public val swallowedStationary: Int = 0,

    /** Coarse (network/fused) fixes that were kept as an approximate anchor. */
    @SerialName("approx") public val approximateSamples: Int = 0,

    /**
     * Number of holes in the fix stream longer than [GPS_GAP_MIN_MILLIS].
     *
     * A hole is measured between two fixes the receiver delivered; one that happens inside a rest, where
     * the receiver answers a few seconds apart, counts here even though no sample was written between
     * them. [sampleGapCount] is the same question asked of the file a reader actually sees.
     */
    @SerialName("gaps") public val gapCount: Int = 0,

    /**
     * Total of those intervals, in milliseconds: the sum of the fix-to-fix distances, not the missing
     * time — each counted interval contains one nominal fix period that was never silent.
     */
    @SerialName("gapMillis") public val gapMillis: Long = 0,

    /** Times the GPS listener was torn down and re-registered after [GPS_STALL_MIN_MILLIS] of silence. */
    @SerialName("reacquire") public val noFixReacquireCount: Int = 0,

    /**
     * Fixes the location stream delivered at all, before any of them was judged.
     *
     * It is what makes [gapCount] readable: `fixes - samples - dropParked - dropAcc - dropJump` is the
     * number of fixes that were skipped for arriving inside the recorder's minimum sample interval, and
     * the sum has to close. The 12/12 log could not be reconciled that way — 73 fix-stream silences totaling
     * 555.386 s against 213 written samples — because the number of fixes was never written down.
     */
    @SerialName("fixes") public val fixCount: Int = 0,

    /**
     * Holes in the **written** sample stream: consecutive samples further apart than [GPS_GAP_MIN_MILLIS].
     *
     * This is the number a reader of the file can compute for itself, and it is not the same object as
     * [gapCount]: a car standing still writes no sample while its receiver keeps answering slowly, so a
     * whole rest reads as one hole here and as dozens of silences there. Both numbers are recorded so the
     * next investigation never has to subtract one from the other to explain a residual.
     */
    @SerialName("sampleGaps") public val sampleGapCount: Int = 0,

    /** Total distance between those consecutive samples, in milliseconds (the same rule as [gapMillis]). */
    @SerialName("sampleGapMillis") public val sampleGapMillis: Long = 0,

    /**
     * Times the process stopped running in the middle of the session (Android's App Freezer, or sleep).
     *
     * The recorder's heartbeat is a gap-free clock while the process runs, so a beat that arrives far
     * after its delay is the one signal an app has that the platform stopped it. Nothing was recorded
     * in that stretch; the 12/12 drive lost two hours to one such stop, and the log used to say nothing
     * about it.
     */
    @SerialName("freezeGaps") public val freezeGaps: Int = 0,

    /** Total length of those stopped stretches, in milliseconds. */
    @SerialName("freezeGapMillis") public val freezeGapMillis: Long = 0L,

    /**
     * Fixes that came from the recorder's own location request rather than from the primary Weft stream.
     *
     * That request runs on its own `HandlerThread`, so it keeps delivering while the main thread — the
     * thread the primary stream reports on — is stalled. A session with a positive count here is a
     * session the recorder kept alive through a stall of the thread that used to be the only source.
     */
    @SerialName("fbFixes") public val fallbackFixes: Int = 0,

    /** Times the fallback request had to be started because the primary stream went silent. */
    @SerialName("fbStarts") public val fallbackStarts: Int = 0,

    /**
     * Times the primary location stream ended on its own (it completed, or failed after starting).
     *
     * The primary stream lives inside the Weft plugin, so a stream that ends leaves the recorder with a
     * collector that will never be called again. Counting it separately from [noFixReacquireCount] is
     * what tells "the plugin closed" apart from "the receiver went silent" in the next investigation.
     */
    @SerialName("streamEnds") public val primaryStreamEnds: Int = 0,

    /** Stretches in which the adapter produced no reading at all while a session was recording. */
    @SerialName("obdSilences") public val obdSilenceCount: Int = 0,

    /** Total length of those adapter silences, in milliseconds. */
    @SerialName("obdSilenceMillis") public val obdSilenceMillis: Long = 0L,

    /** Samples the collector had to bring into the file's windows before keeping them.
     *
     * A PID answer of `118 %`, a lateral g beyond the estimator's clamp or a `NaN` altitude used to be
     * written untouched and then rejected by the encoder at the next checkpoint — and because the write
     * path swallowed the rejection, every later checkpoint failed too (2026-12-13: the log kept 15:16:23
     * and lost the two hours after it). The sample is now repaired as it arrives and this counter says how
     * often that happened, so a driver whose adapter is noisy can be told why.
     */
    @SerialName("sanitized") public val sanitizedSamples: Int = 0,

    /**
     * Fixes whose own timestamp was earlier than the last kept sample's instant.
     *
     * The receiver may re-deliver a fix, the platform may correct the wall clock mid-drive, and a fused
     * fix can be stamped a hair before the one before it. The sample is kept and its offset is clamped up
     * to the previous one — but a file whose `t` steps back is one the validator refuses, so the count is
     * what tells the next investigation that the track's clock needed repairing.
     */
    @SerialName("tBack") public val offsetRegressions: Int = 0,

    /** Individual values repaired across those samples: one sample can carry several. */
    @SerialName("clamped") public val clampedFields: Int = 0,

    /**
     * Fixes dropped because their position could not be used at all (non-finite or outside ±90/±180).
     *
     * A drive sample without a place on Earth is not a sample, so it is the one defect the collector
     * drops rather than repairs; a fix the filter already rejected is counted in `dropAcc`/`dropJump`
     * instead, and this one only ever counts a fix that reached the sample builder.
     */
    @SerialName("dropBad") public val droppedInvalidFixes: Int = 0,

    /**
     * Writes that failed, at a checkpoint or at the close-out.
     *
     * The recorder used to discard this outcome (`runCatching { store.save(log) }` with nothing read
     * back), which is why the 12/13 loss was invisible until the driver looked for the drive. A failed
     * write now leaves a line in the black box and this count in the file that is eventually written.
     */
    @SerialName("saveFails") public val saveFailures: Int = 0,

    /** Writes that only reached the disk after [DriveLogRepair] repaired the payload. */
    @SerialName("repaired") public val repairedWrites: Int = 0,

    /**
     * Samples cut from the end of the body so the session could still be written.
     *
     * The last resort of the write ladder: when even the repaired payload does not encode, the body is
     * shortened until it does. A log that ends early and says so is worth more than no log at all.
     */
    @SerialName("truncated") public val truncatedSamples: Int = 0,
) {
    /** True when nothing was measured, so the block is not written at all. */
    public val isEmpty: Boolean
        get() = droppedLowAccuracy == 0 && droppedImplausibleJump == 0 && swallowedStationary == 0 &&
            approximateSamples == 0 && gapCount == 0 && gapMillis == 0L && noFixReacquireCount == 0 &&
            freezeGaps == 0 && freezeGapMillis == 0L && fixCount == 0 && sampleGapCount == 0 &&
            sampleGapMillis == 0L && fallbackFixes == 0 && fallbackStarts == 0 && primaryStreamEnds == 0 &&
            obdSilenceCount == 0 && obdSilenceMillis == 0L && sanitizedSamples == 0 && clampedFields == 0 &&
            droppedInvalidFixes == 0 && saveFailures == 0 && repairedWrites == 0 && truncatedSamples == 0 &&
            offsetRegressions == 0
}

/** A gap between two incoming fixes shorter than this is ordinary 1 Hz jitter. */
public const val GPS_GAP_MIN_MILLIS: Long = 2_000L

/** Silence longer than this while recording re-registers the location listener. */
public const val GPS_STALL_MIN_MILLIS: Long = 30_000L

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
        INVALID_DIAG,
        INVALID_TRIGGER,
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
