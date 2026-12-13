package com.easternkite.grrdrivelog.core

import kotlinx.serialization.json.Json

/** Reads and writes the versioned drive-log JSON that the app shares and the overlay renders. */
public object DriveLogCodec {
    /** Wire format: compact keys, no nulls the overlay would have to special-case, stable field order. */
    public val json: Json = Json {
        encodeDefaults = false
        explicitNulls = false
        ignoreUnknownKeys = true
        prettyPrint = false
    }

    public fun encode(log: DriveLog): String {
        validate(log)
        return json.encodeToString(DriveLog.serializer(), log)
    }

    /**
     * Encodes [log] for storage, repairing what the contract rejects instead of failing the write.
     *
     * [encode] is the reader's contract and stays strict; this is the writer's last step, and the two are
     * not the same job. A strict encode of a two-hour drive fails on one bad number, and a checkpoint that
     * fails writes nothing — which is exactly how 2026-12-13 lost everything after 15:16:23. So the ladder
     * here is:
     *
     * 1. strict, unchanged payload → nothing to report;
     * 2. [DriveLogRepair] (clamp the header, sanitize the body, order the diagnostics) → strict again;
     * 3. shorten the body until it encodes (samples first, then the motion timeline);
     * 4. the header alone, with an empty body.
     *
     * Every step down the ladder is named in [StorageEncoding.repairs], and the text returned by 2–4 has
     * passed [validate] before it is handed back: a repaired file is still a valid file, and the repair is
     * what the driver is told about, not a licence to write a broken one.
     *
     * Throws only when even the header cannot be written (a blank session id, an unknown schema), which is
     * a payload with no home on disk rather than a body this build could not fit.
     */
    public fun encodeForStorage(log: DriveLog): StorageEncoding {
        runCatching { return StorageEncoding(text = encode(log)) }
        val repaired = DriveLogRepair.repair(log)
        try {
            return StorageEncoding(
                text = encode(repaired.log),
                repairs = repaired.repairs,
                samplesDropped = repaired.samplesDropped,
            )
        } catch (_: Exception) {
            // Fall through to the truncation ladder: the header is still worth writing.
        }

        // The header is fine but the body is not: keep the longest prefix that encodes, so the drive up to
        // the point the file could describe is kept instead of all of it being thrown away.
        val body = repaired.log
        val keptSamples = longestPrefix(body.samples.size) { count ->
            runCatching { encode(body.copy(samples = body.samples.take(count))) }.isSuccess
        }
        if (keptSamples > 0) {
            val keptMotion = longestPrefix(body.motion.size) { count ->
                runCatching {
                    encode(
                        body.copy(
                            samples = body.samples.take(keptSamples),
                            motion = body.motion.take(count),
                        ),
                    )
                }.isSuccess
            }
            val dropped = body.samples.size - keptSamples
            return StorageEncoding(
                text = encode(
                    body.copy(
                        samples = body.samples.take(keptSamples),
                        motion = body.motion.take(keptMotion),
                    ),
                ),
                repairs = repaired.repairs + "samples truncated to $keptSamples (+$dropped not written)",
                samplesDropped = repaired.samplesDropped + dropped,
                truncated = true,
            )
        }

        val headerOnly = body.copy(
            samples = emptyList(),
            motion = emptyList(),
            diag = body.diag?.copy(events = emptyList()),
        )
        return StorageEncoding(
            text = encode(headerOnly),
            repairs = repaired.repairs + "body dropped: ${body.samples.size} samples could not be written",
            samplesDropped = repaired.samplesDropped + body.samples.size,
            truncated = true,
        )
    }

    /**
     * The largest `count` in `0..size` for which [encodes] is true, assuming it is true for every smaller
     * count: a body that fails at sample `k` fails for every prefix that includes `k`.
     */
    private inline fun longestPrefix(size: Int, encodes: (Int) -> Boolean): Int {
        if (size == 0) return 0
        if (encodes(size)) return size
        var low = 0
        var high = size
        var best = 0
        while (low <= high) {
            val middle = (low + high) / 2
            if (encodes(middle)) {
                best = middle
                low = middle + 1
            } else {
                high = middle - 1
            }
        }
        return best
    }

    /** The text to write plus what it cost to make it writable. */
    public data class StorageEncoding(
        public val text: String,
        /** Named repairs, empty when the payload encoded unchanged. */
        public val repairs: List<String> = emptyList(),
        /** Samples the repair (or the truncation) removed from the body. */
        public val samplesDropped: Int = 0,
        /** True when the body had to be shortened to be written at all. */
        public val truncated: Boolean = false,
    ) {
        public val repaired: Boolean get() = repairs.isNotEmpty()
    }

    /** Decodes and fully validates [text]; throws [DriveLogFormatException] with the rejection reason. */
    public fun decode(text: String): DriveLog {
        val log = try {
            json.decodeFromString(DriveLog.serializer(), text)
        } catch (error: Exception) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_JSON,
                message = "Drive log is not valid JSON for schema $DRIVE_LOG_SCHEMA_VERSION: ${error.message}",
            )
        }
        validate(log)
        return log
    }

    /** Checks every invariant the app and the overlay rely on. */
    public fun validate(log: DriveLog) {
        if (log.schemaVersion != DRIVE_LOG_SCHEMA_VERSION) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.UNSUPPORTED_SCHEMA,
                message = "Unsupported drive log schema ${log.schemaVersion}; expected $DRIVE_LOG_SCHEMA_VERSION",
            )
        }
        if (log.session.id.isBlank()) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.EMPTY_SESSION_ID,
                message = "Session id must not be blank",
            )
        }
        val ended = log.session.endedAtMillis
        if (ended != null && ended < log.session.startedAtMillis) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_TIME_RANGE,
                message = "Session ends before it starts: ${log.session.startedAtMillis} > $ended",
            )
        }
        // A start-slate stamp outside the session window would flip the sign of the video offset without
        // any later step noticing, so both bounds are enforced here and in the overlay validator.
        val started = log.session.startedAtMillis
        val beep = log.session.syncBeepAtMillis
        if (beep != null) {
            if (beep < started || (ended != null && beep > ended)) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_TIME_RANGE,
                    message = "Session sync beep $beep is outside $started..$ended",
                )
            }
        }
        // A close-out cause without a close-out is a contradiction: a reader would report "stopped by
        // the car link" for a log that never ended. The heartbeat, when present, must sit inside the
        // window the same way the beep does, because a recovered log closes exactly on it.
        val cause = log.session.stopCause
        if (cause != null && ended == null) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_TIME_RANGE,
                message = "Session carries stopCause $cause without an endedAtMillis",
            )
        }
        val heartbeat = log.session.heartbeatAtMillis
        if (heartbeat != null && (heartbeat < started || (ended != null && heartbeat > ended))) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_TIME_RANGE,
                message = "Session heartbeat $heartbeat is outside $started..$ended",
            )
        }
        // The visual anchor carries the same risk as the beep: one millisecond outside the window and
        // an editor aligns the video to the wrong side of the drive.
        val anchor = log.session.syncAnchor
        if (anchor != null) {
            val anchorAt = anchor.atMillis
            if (anchorAt < started || (ended != null && anchorAt > ended)) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_TIME_RANGE,
                    message = "Session sync anchor ${anchor.kind} $anchorAt is outside $started..$ended",
                )
            }
        }
        // A segment that continues a lost session must name it, and only such a segment may: the id is
        // how two files are joined after a process death, and a log that claims a predecessor it does
        // not have is a file a reader would splice into the wrong drive.
        val trigger = log.session.trigger
        if (trigger.kind == TriggerKind.RESUME) {
            if (trigger.resumedFrom.isNullOrBlank()) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_TRIGGER,
                    message = "Session was resumed without the id it continues",
                )
            }
        } else if (trigger.resumedFrom != null) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_TRIGGER,
                message = "Session of kind ${trigger.kind} names a resumed session ${trigger.resumedFrom}",
            )
        }
        log.diag?.let { validateDiag(it) }
        var previousOffset = Long.MIN_VALUE
        log.samples.forEachIndexed { index, sample ->
            if (sample.offsetMillis < 0L || sample.offsetMillis < previousOffset) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_SAMPLE_ORDER,
                    message = "Sample $index has offset ${sample.offsetMillis} after $previousOffset",
                )
            }
            previousOffset = sample.offsetMillis
            if (!sample.lat.isFinite() || sample.lat !in -90.0..90.0) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_COORDINATE,
                    message = "Sample $index has latitude ${sample.lat}",
                )
            }
            if (!sample.lon.isFinite() || sample.lon !in -180.0..180.0) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_COORDINATE,
                    message = "Sample $index has longitude ${sample.lon}",
                )
            }
            val speed = sample.speedKph
            if (speed != null && (!speed.isFinite() || speed < 0.0)) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_SPEED,
                    message = "Sample $index has speed $speed",
                )
            }
            val bearing = sample.bearingDegrees
            if (bearing != null && (!bearing.isFinite() || bearing < 0.0 || bearing >= 360.0)) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_BEARING,
                    message = "Sample $index has bearing $bearing",
                )
            }
            validateTelemetry(index, sample)
        }
        var previousMotionOffset = Long.MIN_VALUE
        log.motion.forEachIndexed { index, entry ->
            if (entry.offsetMillis < 0L || entry.offsetMillis < previousMotionOffset) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_SAMPLE_ORDER,
                    message = "Motion $index has offset ${entry.offsetMillis} after $previousMotionOffset",
                )
            }
            previousMotionOffset = entry.offsetMillis
            validateMotionTelemetry(index, entry)
        }
    }

    /** Diagnostics are counters: a negative value means the payload was not written by the recorder. */
    private fun validateDiag(diag: DriveLogDiag) {
        val gps = diag.gps
        val counters = listOf(
            "dropAcc" to gps.droppedLowAccuracy,
            "dropJump" to gps.droppedImplausibleJump,
            "dropParked" to gps.swallowedStationary,
            "approx" to gps.approximateSamples,
            "gaps" to gps.gapCount,
            "reacquire" to gps.noFixReacquireCount,
            "freezeGaps" to gps.freezeGaps,
            "fixes" to gps.fixCount,
            "sampleGaps" to gps.sampleGapCount,
            "fbFixes" to gps.fallbackFixes,
            "fbStarts" to gps.fallbackStarts,
            "streamEnds" to gps.primaryStreamEnds,
            "obdSilences" to gps.obdSilenceCount,
            "sanitized" to gps.sanitizedSamples,
            "tBack" to gps.offsetRegressions,
            "clamped" to gps.clampedFields,
            "dropBad" to gps.droppedInvalidFixes,
            "saveFails" to gps.saveFailures,
            "repaired" to gps.repairedWrites,
            "truncated" to gps.truncatedSamples,
        )
        counters.firstOrNull { (_, value) -> value < 0 }?.let { (name, value) ->
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_DIAG,
                message = "diag $name is negative: $value",
            )
        }
        if (gps.gapMillis < 0L) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_DIAG,
                message = "diag gapMillis is negative: ${gps.gapMillis}",
            )
        }
        if (gps.freezeGapMillis < 0L) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_DIAG,
                message = "diag freezeGapMillis is negative: ${gps.freezeGapMillis}",
            )
        }
        if (gps.sampleGapMillis < 0L) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_DIAG,
                message = "diag sampleGapMillis is negative: ${gps.sampleGapMillis}",
            )
        }
        if (gps.obdSilenceMillis < 0L) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_DIAG,
                message = "diag obdSilenceMillis is negative: ${gps.obdSilenceMillis}",
            )
        }
        // A fallback fix is a fix: it is counted in `fixes` too, so it cannot exceed it. The same holds
        // for the starts that produced them — a session cannot report more streams than starts.
        if (gps.fallbackFixes > gps.fixCount) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_DIAG,
                message = "diag counts ${gps.fallbackFixes} fallback fixes in ${gps.fixCount} fixes",
            )
        }
        if (diag.events.size > DIAG_EVENT_CAPACITY) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_DIAG,
                message = "diag carries ${diag.events.size} events, more than $DIAG_EVENT_CAPACITY",
            )
        }
        var previousEventOffset = Long.MIN_VALUE
        diag.events.forEachIndexed { index, event ->
            if (event.offsetMillis < 0L || event.offsetMillis < previousEventOffset) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_DIAG,
                    message = "diag event $index has offset ${event.offsetMillis} after $previousEventOffset",
                )
            }
            previousEventOffset = event.offsetMillis
            if (event.kind.isBlank()) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_DIAG,
                    message = "diag event $index has no kind",
                )
            }
        }
        diag.mainThread?.let { main ->
            val mainCounters = listOf(
                "main.stalls" to main.stalls,
                "main.maxMillis" to main.maxMillis.toInt(),
            )
            mainCounters.firstOrNull { (_, value) -> value < 0 }?.let { (name, value) ->
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_DIAG,
                    message = "diag $name is negative: $value",
                )
            }
            if (main.totalMillis < 0L) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_DIAG,
                    message = "diag main totalMillis is negative: ${main.totalMillis}",
                )
            }
        }
        diag.exit?.let { exit ->
            if (exit.reasonName.isBlank() || exit.timestampMillis < 0L) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_DIAG,
                    message = "diag exit is not a recorded exit: ${exit.reasonName} at ${exit.timestampMillis}",
                )
            }
        }
        // A running count cannot exceed the fixes that were delivered: a file that says otherwise was
        // not written by the recorder, and every reconciliation built on these numbers would be wrong.
        if (gps.fixCount > 0 && gps.gapCount > gps.fixCount) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_DIAG,
                message = "diag counts ${gps.gapCount} fix gaps in ${gps.fixCount} fixes",
            )
        }
    }

    /** A motion entry carries the same car-bus values as a sample, so the same windows apply. */
    private fun validateMotionTelemetry(index: Int, entry: MotionSample) {
        entry.rpm?.let { rpm -> requireTelemetry(index, "motion rpm", rpm, 0.0, MAX_RPM) }
        entry.obdSpeedKph?.let { speed -> requireTelemetry(index, "motion obd speed", speed, 0.0, MAX_OBD_SPEED_KPH) }
        entry.steeringAngleDeg?.let { steering ->
            requireTelemetry(index, "motion steering", steering, MIN_STEERING_DEG, MAX_STEERING_DEG)
        }
        entry.accelPedalPercent?.let { pedal -> requireTelemetry(index, "motion accel pedal", pedal, 0.0, MAX_PERCENT) }
        entry.brakePercent?.let { brake -> requireTelemetry(index, "motion brake", brake, 0.0, MAX_PERCENT) }
        entry.lateralG?.let { lateral -> requireTelemetry(index, "motion lateral g", lateral, -MAX_G, MAX_G) }
        entry.longitudinalG?.let { longitudinal ->
            requireTelemetry(index, "motion longitudinal g", longitudinal, -MAX_G, MAX_G)
        }
    }

    /** OBD-II and UDS telemetry values come from a car bus, so an out-of-range number means a corrupted sample. */
    private fun validateTelemetry(index: Int, sample: DriveSample) {
        sample.rpm?.let { rpm ->
            requireTelemetry(index, "rpm", rpm, 0.0, MAX_RPM)
        }
        sample.obdSpeedKph?.let { speed ->
            requireTelemetry(index, "obd speed", speed, 0.0, MAX_OBD_SPEED_KPH)
        }
        sample.throttlePct?.let { throttle ->
            requireTelemetry(index, "throttle", throttle, 0.0, MAX_PERCENT)
        }
        sample.coolantTempC?.let { coolant ->
            requireTelemetry(index, "coolant", coolant, MIN_COOLANT_C, MAX_COOLANT_C)
        }
        sample.engineLoadPct?.let { load ->
            requireTelemetry(index, "engine load", load, 0.0, MAX_PERCENT)
        }
        sample.steeringAngleDeg?.let { steering ->
            requireTelemetry(index, "steering", steering, MIN_STEERING_DEG, MAX_STEERING_DEG)
        }
        sample.brakePercent?.let { brake ->
            requireTelemetry(index, "brake", brake, 0.0, MAX_PERCENT)
        }
        sample.accelPedalPercent?.let { accelPedal ->
            requireTelemetry(index, "accel pedal", accelPedal, 0.0, MAX_PERCENT)
        }
        sample.gear?.let { gear ->
            if (gear !in MIN_GEAR..MAX_GEAR) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_TELEMETRY,
                    message = "Sample $index has gear $gear outside $MIN_GEAR..$MAX_GEAR",
                )
            }
        }
        sample.gearSelector?.let { label ->
            val selector = GearSelector.fromLabel(label) ?: throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_TELEMETRY,
                message = "Sample $index has selector $label, which is not P, R, N, D1..D$MAX_SELECTOR_GEAR " +
                    "or M1..M$MAX_SELECTOR_GEAR",
            )
            // The manual flag only ever mirrors the label, so a file that disagrees with itself is corrupt.
            val manual = sample.gearManual
            if (manual != null && manual != selector.manual) {
                throw DriveLogFormatException(
                    reason = DriveLogFormatException.Reason.INVALID_TELEMETRY,
                    message = "Sample $index has selector $label with manual=$manual",
                )
            }
        }
        if (sample.gearSelector == null && sample.gearManual != null) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_TELEMETRY,
                message = "Sample $index carries a manual gear flag without a selector",
            )
        }
        sample.lateralG?.let { lateral ->
            requireTelemetry(index, "lateral g", lateral, -MAX_G, MAX_G)
        }
        sample.longitudinalG?.let { longitudinal ->
            requireTelemetry(index, "longitudinal g", longitudinal, -MAX_G, MAX_G)
        }
    }

    private fun requireTelemetry(index: Int, name: String, value: Double, minimum: Double, maximum: Double) {
        if (!value.isFinite() || value < minimum || value > maximum) {
            throw DriveLogFormatException(
                reason = DriveLogFormatException.Reason.INVALID_TELEMETRY,
                message = "Sample $index has $name $value outside $minimum..$maximum",
            )
        }
    }

    private const val MAX_RPM: Double = DriveLogLimits.MAX_RPM
    private const val MAX_OBD_SPEED_KPH: Double = DriveLogLimits.MAX_OBD_SPEED_KPH
    private const val MIN_COOLANT_C: Double = DriveLogLimits.MIN_COOLANT_C
    private const val MAX_COOLANT_C: Double = DriveLogLimits.MAX_COOLANT_C
    private const val MIN_STEERING_DEG: Double = DriveLogLimits.MIN_STEERING_DEG
    private const val MAX_STEERING_DEG: Double = DriveLogLimits.MAX_STEERING_DEG
    private const val MAX_PERCENT: Double = DriveLogLimits.MAX_PERCENT

    /** `01A4` reports `0` for neutral or park; no gearbox has more than [MAX_GEAR] forward gears. */
    private const val MIN_GEAR: Int = DriveLogLimits.MIN_GEAR

    /** The estimator clamps at this value; anything larger in a file is corruption. */
    private const val MAX_G: Double = DriveLogLimits.MAX_G
}
