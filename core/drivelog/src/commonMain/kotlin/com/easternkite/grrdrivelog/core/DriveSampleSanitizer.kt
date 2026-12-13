package com.easternkite.grrdrivelog.core

/**
 * The one place a value from the car bus or the receiver is made to fit the file's contract.
 *
 * The collector used to write what it was handed. A PID answer of `118 %` for the accelerator pedal, a
 * lateral g the estimator had not clamped, a `NaN` altitude from a fused fix, or a timestamp that stepped
 * back a millisecond all went into `samples` untouched, and [DriveLogCodec.validate] then refused the
 * *entire* log at the next checkpoint — which is how 2026-12-13's drive lost every sample after 15:16:23
 * while the app kept recording for two more hours.
 *
 * The rules here are deliberately lossless where they can be: a number outside its window is brought to
 * the window and counted (a pedal at 118 % *is* a fully pressed pedal), a value that cannot mean anything
 * (`NaN`, an infinite speed) becomes absent, and a sample whose *position* is unusable is dropped — a
 * drive sample without a place on Earth is not a sample. Every change is counted so the log can say that
 * it happened instead of a reader having to guess.
 *
 * The same object is used by [DriveLogRepair] on older or foreign payloads, so a file this build did not
 * collect is decoded with the same windows it was written against.
 */
public object DriveSampleSanitizer {
    /**
     * One sample, brought inside the contract.
     *
     * [sample] is `null` only when the position itself is unusable ([droppedPosition]); every other
     * defect is repaired in place. [clampedFields] counts the values that changed and [notes] names them
     * for the black box (at most [MAX_NOTES], because a log line is not a log file).
     */
    public fun sanitize(sample: DriveSample): SampleSanitization {
        val notes = ArrayList<String>(4)
        var clamped = 0

        fun note(name: String, from: Any?, to: Any?) {
            if (notes.size >= MAX_NOTES) return
            notes += "$name $from→$to"
        }

        if (!sample.lat.isFinite() || sample.lat !in DriveLogLimits.MIN_LATITUDE..DriveLogLimits.MAX_LATITUDE ||
            !sample.lon.isFinite() ||
            sample.lon !in DriveLogLimits.MIN_LONGITUDE..DriveLogLimits.MAX_LONGITUDE
        ) {
            return SampleSanitization(
                sample = null,
                droppedPosition = true,
                notes = listOf("position ${sample.lat},${sample.lon}"),
            )
        }

        var offset = sample.offsetMillis
        if (offset < 0L) {
            note("t", offset, 0L)
            clamped += 1
            offset = 0L
        }

        val speed = fit(sample.speedKph, 0.0, DriveLogLimits.MAX_GPS_SPEED_KPH)
        if (speed != sample.speedKph) {
            note("speed", sample.speedKph, speed)
            clamped += 1
        }

        val bearing = when {
            sample.bearingDegrees == null -> null
            !sample.bearingDegrees.isFinite() -> null
            else -> {
                val normalized = ((sample.bearingDegrees % DriveLogLimits.MAX_BEARING_DEGREES) +
                    DriveLogLimits.MAX_BEARING_DEGREES) % DriveLogLimits.MAX_BEARING_DEGREES
                if (normalized >= DriveLogLimits.MAX_BEARING_DEGREES) 0.0 else normalized
            }
        }
        if (bearing != sample.bearingDegrees) {
            note("bearing", sample.bearingDegrees, bearing)
            clamped += 1
        }

        val altitude = fit(sample.altitudeMeters, -1_000.0, 12_000.0)
        if (altitude != sample.altitudeMeters) {
            note("altitude", sample.altitudeMeters, altitude)
            clamped += 1
        }

        val accuracy = fit(sample.accuracyMeters, 0.0, 100_000.0)
        if (accuracy != sample.accuracyMeters) {
            note("accuracy", sample.accuracyMeters, accuracy)
            clamped += 1
        }

        val rpm = fit(sample.rpm, 0.0, DriveLogLimits.MAX_RPM)
        if (rpm != sample.rpm) {
            note("rpm", sample.rpm, rpm)
            clamped += 1
        }

        val obdSpeed = fit(sample.obdSpeedKph, 0.0, DriveLogLimits.MAX_OBD_SPEED_KPH)
        if (obdSpeed != sample.obdSpeedKph) {
            note("obd speed", sample.obdSpeedKph, obdSpeed)
            clamped += 1
        }

        val throttle = fit(sample.throttlePct, 0.0, DriveLogLimits.MAX_PERCENT)
        if (throttle != sample.throttlePct) {
            note("throttle", sample.throttlePct, throttle)
            clamped += 1
        }

        val coolant = fit(sample.coolantTempC, DriveLogLimits.MIN_COOLANT_C, DriveLogLimits.MAX_COOLANT_C)
        if (coolant != sample.coolantTempC) {
            note("coolant", sample.coolantTempC, coolant)
            clamped += 1
        }

        val load = fit(sample.engineLoadPct, 0.0, DriveLogLimits.MAX_PERCENT)
        if (load != sample.engineLoadPct) {
            note("engine load", sample.engineLoadPct, load)
            clamped += 1
        }

        val steering = fit(sample.steeringAngleDeg, DriveLogLimits.MIN_STEERING_DEG, DriveLogLimits.MAX_STEERING_DEG)
        if (steering != sample.steeringAngleDeg) {
            note("steering", sample.steeringAngleDeg, steering)
            clamped += 1
        }

        val brake = fit(sample.brakePercent, 0.0, DriveLogLimits.MAX_PERCENT)
        if (brake != sample.brakePercent) {
            note("brake", sample.brakePercent, brake)
            clamped += 1
        }

        val accelPedal = fit(sample.accelPedalPercent, 0.0, DriveLogLimits.MAX_PERCENT)
        if (accelPedal != sample.accelPedalPercent) {
            note("accel pedal", sample.accelPedalPercent, accelPedal)
            clamped += 1
        }

        val gear = sample.gear?.coerceIn(DriveLogLimits.MIN_GEAR, DriveLogLimits.MAX_FORWARD_GEAR)
        if (gear != sample.gear) {
            note("gear", sample.gear, gear)
            clamped += 1
        }

        // The selector is a label the file fixes, not a number: an unknown one is dropped rather than
        // guessed, and the manual flag is derived from the label it is supposed to mirror.
        val selector = GearSelector.fromLabel(sample.gearSelector)
        val selectorLabel = sample.gearSelector?.takeIf { selector != null }
        if (selectorLabel != sample.gearSelector) {
            note("selector", sample.gearSelector, null)
            clamped += 1
        }
        val manual = when {
            selector == null -> null
            selector.manual -> true
            else -> null
        }
        if (manual != sample.gearManual) {
            note("manual", sample.gearManual, manual)
            clamped += 1
        }

        val lateral = fit(sample.lateralG, -DriveLogLimits.MAX_G, DriveLogLimits.MAX_G)
        if (lateral != sample.lateralG) {
            note("lateral g", sample.lateralG, lateral)
            clamped += 1
        }

        val longitudinal = fit(sample.longitudinalG, -DriveLogLimits.MAX_G, DriveLogLimits.MAX_G)
        if (longitudinal != sample.longitudinalG) {
            note("longitudinal g", sample.longitudinalG, longitudinal)
            clamped += 1
        }

        if (clamped == 0) return SampleSanitization(sample = sample)

        return SampleSanitization(
            sample = sample.copy(
                offsetMillis = offset,
                speedKph = speed,
                bearingDegrees = bearing,
                altitudeMeters = altitude,
                accuracyMeters = accuracy,
                rpm = rpm,
                obdSpeedKph = obdSpeed,
                throttlePct = throttle,
                coolantTempC = coolant,
                engineLoadPct = load,
                steeringAngleDeg = steering,
                brakePercent = brake,
                accelPedalPercent = accelPedal,
                gear = gear,
                gearSelector = selectorLabel,
                gearManual = manual,
                lateralG = lateral,
                longitudinalG = longitudinal,
            ),
            clampedFields = clamped,
            notes = notes,
        )
    }

    /**
     * One high-rate timeline entry, brought inside the same windows.
     *
     * A motion entry carries no position, so it is never dropped: the worst a bad number can do is become
     * absent, and the timeline's own order guard already refuses an entry that would step back in time.
     */
    public fun sanitize(entry: MotionSample): MotionSample {
        val sanitized = entry.copy(
            offsetMillis = entry.offsetMillis.coerceAtLeast(0L),
            rpm = fit(entry.rpm, 0.0, DriveLogLimits.MAX_RPM),
            obdSpeedKph = fit(entry.obdSpeedKph, 0.0, DriveLogLimits.MAX_OBD_SPEED_KPH),
            steeringAngleDeg = fit(
                entry.steeringAngleDeg,
                DriveLogLimits.MIN_STEERING_DEG,
                DriveLogLimits.MAX_STEERING_DEG,
            ),
            accelPedalPercent = fit(entry.accelPedalPercent, 0.0, DriveLogLimits.MAX_PERCENT),
            brakePercent = fit(entry.brakePercent, 0.0, DriveLogLimits.MAX_PERCENT),
            lateralG = fit(entry.lateralG, -DriveLogLimits.MAX_G, DriveLogLimits.MAX_G),
            longitudinalG = fit(entry.longitudinalG, -DriveLogLimits.MAX_G, DriveLogLimits.MAX_G),
        )
        return sanitized
    }

    /** A value brought into its window, or `null` when it is not a finite number at all. */
    private fun fit(value: Double?, minimum: Double, maximum: Double): Double? =
        DriveLogLimits.clampOrNull(value, minimum, maximum)

    private const val MAX_NOTES: Int = 6
}

/** What [DriveSampleSanitizer.sanitize] did to one sample. */
public data class SampleSanitization(
    public val sample: DriveSample?,
    public val clampedFields: Int = 0,
    public val droppedPosition: Boolean = false,
    public val notes: List<String> = emptyList(),
) {
    /** True when anything at all changed; the collector counts these to say so in the log. */
    public val changed: Boolean
        get() = droppedPosition || clampedFields > 0

    /** One short description for a diagnostics line, or `null` when nothing changed. */
    public val summary: String?
        get() = when {
            notes.isEmpty() -> null
            else -> notes.joinToString(separator = ", ")
        }
}
