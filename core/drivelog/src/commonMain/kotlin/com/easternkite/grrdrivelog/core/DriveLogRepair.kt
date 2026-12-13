package com.easternkite.grrdrivelog.core

/**
 * Brings an already-built log inside the file's contract instead of letting the write fail.
 *
 * [DriveLogCodec.encode] is deliberately strict: a file that says a session ended before it started, or
 * that carries two samples in the same instant with the earlier one second, is a file a reader cannot
 * trust. But the recorder is not a reader — at the moment it writes, a rejected log means *nothing is
 * written at all*, and that is how the 2026-12-13 drive kept only its last good checkpoint while the
 * phone recorded two more hours. Losing a drive to one bad number is the greater corruption.
 *
 * So the writer repairs first and encodes after: every rule the validator enforces has a repair here,
 * the repairs are named and counted, and the repaired payload is validated again before it is written.
 * What cannot be repaired (a blank session id, an unknown schema) is left to fail, because a file that
 * cannot name its session has no home on disk either.
 *
 * The repairs are ordered from the header to the body on purpose: a window repair can make a sample
 * unreachable (an anchor moved past it), and the body pass then sees the header it will be written with.
 */
public object DriveLogRepair {
    /** The repaired log, what was changed, and how much of the body had to go. */
    public data class Repaired(
        public val log: DriveLog,
        public val repairs: List<String> = emptyList(),
        public val samplesDropped: Int = 0,
        public val clampedFields: Int = 0,
    ) {
        /** One line a checkpoint can put in the black box. */
        public val summary: String
            get() = buildString {
                append(repairs.take(MAX_SUMMARY_REPAIRS).joinToString(", "))
                if (repairs.size > MAX_SUMMARY_REPAIRS) append(", +${repairs.size - MAX_SUMMARY_REPAIRS} more")
            }
    }

    /**
     * Repairs [log] and returns it with a name for every change.
     *
     * The function is total: it always answers with a log, and a caller that cannot use the answer (a
     * blank id) is told so by the encoder, not here.
     */
    public fun repair(log: DriveLog): Repaired {
        val repairs = ArrayList<String>()
        var clampedFields = 0

        // --- header -------------------------------------------------------------------------------
        var session = log.session
        val started = session.startedAtMillis
        var ended = session.endedAtMillis
        if (ended != null && ended < started) {
            repairs += "session end ${ended - started} ms before start → clamped"
            ended = started
        }
        var cause = session.stopCause
        if (cause != null && ended == null) {
            repairs += "stopCause $cause without an end → dropped"
            cause = null
        }
        var beep = session.syncBeepAtMillis
        if (beep != null && (beep < started || (ended != null && beep > ended))) {
            repairs += "sync beep $beep outside the session → clamped"
            beep = beep.coerceIn(started, ended ?: Long.MAX_VALUE)
        }
        var heartbeat = session.heartbeatAtMillis
        if (heartbeat != null && (heartbeat < started || (ended != null && heartbeat > ended))) {
            repairs += "heartbeat $heartbeat outside the session → clamped"
            heartbeat = heartbeat.coerceIn(started, ended ?: Long.MAX_VALUE)
        }
        var anchor = session.syncAnchor
        if (anchor != null && (anchor.atMillis < started || (ended != null && anchor.atMillis > ended))) {
            repairs += "sync anchor ${anchor.atMillis} outside the session → clamped"
            anchor = anchor.copy(atMillis = anchor.atMillis.coerceIn(started, ended ?: Long.MAX_VALUE))
        }
        var trigger = session.trigger
        if (trigger.kind == TriggerKind.RESUME && trigger.resumedFrom.isNullOrBlank()) {
            // A continuation that cannot name the session it continues is a fresh drive, not a splice:
            // claiming RESUME with no predecessor would make a reader join it to the wrong file.
            repairs += "RESUME without a predecessor → recorded as manual"
            trigger = TriggerInfo(
                kind = TriggerKind.MANUAL,
                deviceName = trigger.deviceName,
                deviceAddress = trigger.deviceAddress,
                resumedFrom = null,
            )
        } else if (trigger.kind != TriggerKind.RESUME && trigger.resumedFrom != null) {
            repairs += "predecessor ${trigger.resumedFrom} on a ${trigger.kind} session → dropped"
            trigger = trigger.copy(resumedFrom = null)
        }
        session = session.copy(
            endedAtMillis = ended,
            stopCause = cause,
            syncBeepAtMillis = beep,
            heartbeatAtMillis = heartbeat,
            syncAnchor = anchor,
            trigger = trigger,
        )

        // --- samples ------------------------------------------------------------------------------
        val samples = ArrayList<DriveSample>(log.samples.size)
        var previousOffset = 0L
        var dropped = 0
        log.samples.forEachIndexed { index, sample ->
            val sanitized = DriveSampleSanitizer.sanitize(sample)
            val kept = sanitized.sample
            if (kept == null) {
                dropped += 1
                if (repairs.size < MAX_NAMED_REPAIRS) {
                    repairs += "sample $index dropped: ${sanitized.summary}"
                }
                return@forEachIndexed
            }
            clampedFields += sanitized.clampedFields
            if (sanitized.clampedFields > 0 && repairs.size < MAX_NAMED_REPAIRS) {
                repairs += "sample $index: ${sanitized.summary}"
            }
            val ordered = if (kept.offsetMillis < previousOffset) {
                if (repairs.size < MAX_NAMED_REPAIRS) {
                    repairs += "sample $index: t ${kept.offsetMillis}→$previousOffset"
                }
                kept.copy(offsetMillis = previousOffset)
            } else {
                kept
            }
            previousOffset = ordered.offsetMillis
            samples += ordered
        }
        if (dropped > 0) repairs += "dropped $dropped sample(s) with an unusable position"

        // --- motion timeline ----------------------------------------------------------------------
        val motion = ArrayList<MotionSample>(log.motion.size)
        var previousMotion = 0L
        log.motion.forEachIndexed { index, entry ->
            val sanitized = DriveSampleSanitizer.sanitize(entry)
            val ordered = if (sanitized.offsetMillis < previousMotion) {
                if (repairs.size < MAX_NAMED_REPAIRS) {
                    repairs += "motion $index: t ${sanitized.offsetMillis}→$previousMotion"
                }
                sanitized.copy(offsetMillis = previousMotion)
            } else {
                sanitized
            }
            previousMotion = ordered.offsetMillis
            motion += ordered
        }

        // --- diagnostics --------------------------------------------------------------------------
        val diag = log.diag?.let { repairDiag(it, repairs) }

        val repairedLog = log.copy(
            session = session,
            samples = samples,
            motion = motion,
            diag = diag,
        )
        return Repaired(
            log = repairedLog,
            repairs = repairs,
            samplesDropped = dropped,
            clampedFields = clampedFields,
        )
    }

    private fun repairDiag(diag: DriveLogDiag, repairs: MutableList<String>): DriveLogDiag {
        val gps = diag.gps
        var countersChanged = false
        fun nonNegative(value: Int): Int = if (value < 0) {
            countersChanged = true
            0
        } else {
            value
        }

        var fixCount = nonNegative(gps.fixCount)
        var gapCount = nonNegative(gps.gapCount)
        val fallbackFixes = nonNegative(gps.fallbackFixes)
        if (fallbackFixes > fixCount) {
            countersChanged = true
            fixCount = fallbackFixes
        }
        if (fixCount > 0 && gapCount > fixCount) {
            countersChanged = true
            gapCount = fixCount
        }
        val repairedGps = gps.copy(
            droppedLowAccuracy = nonNegative(gps.droppedLowAccuracy),
            droppedImplausibleJump = nonNegative(gps.droppedImplausibleJump),
            swallowedStationary = nonNegative(gps.swallowedStationary),
            approximateSamples = nonNegative(gps.approximateSamples),
            gapCount = gapCount,
            gapMillis = gps.gapMillis.coerceAtLeast(0L),
            noFixReacquireCount = nonNegative(gps.noFixReacquireCount),
            fixCount = fixCount,
            sampleGapCount = nonNegative(gps.sampleGapCount),
            sampleGapMillis = gps.sampleGapMillis.coerceAtLeast(0L),
            freezeGaps = nonNegative(gps.freezeGaps),
            freezeGapMillis = gps.freezeGapMillis.coerceAtLeast(0L),
            fallbackFixes = fallbackFixes,
            fallbackStarts = nonNegative(gps.fallbackStarts),
            primaryStreamEnds = nonNegative(gps.primaryStreamEnds),
            obdSilenceCount = nonNegative(gps.obdSilenceCount),
            obdSilenceMillis = gps.obdSilenceMillis.coerceAtLeast(0L),
            sanitizedSamples = nonNegative(gps.sanitizedSamples),
            offsetRegressions = nonNegative(gps.offsetRegressions),
            clampedFields = nonNegative(gps.clampedFields),
            droppedInvalidFixes = nonNegative(gps.droppedInvalidFixes),
            saveFailures = nonNegative(gps.saveFailures),
            repairedWrites = nonNegative(gps.repairedWrites),
            truncatedSamples = nonNegative(gps.truncatedSamples),
        )
        if (countersChanged) repairs += "diag counters brought into range"

        var previousEvent = 0L
        val events = ArrayList<DiagEvent>(diag.events.size)
        diag.events.forEachIndexed { index, event ->
            if (event.kind.isBlank()) {
                if (repairs.size < MAX_NAMED_REPAIRS) repairs += "diag event $index has no kind → dropped"
                return@forEachIndexed
            }
            val ordered = if (event.offsetMillis < previousEvent) {
                if (repairs.size < MAX_NAMED_REPAIRS) {
                    repairs += "diag event $index: t ${event.offsetMillis}→$previousEvent"
                }
                event.copy(offsetMillis = previousEvent)
            } else {
                event
            }
            previousEvent = ordered.offsetMillis
            events += ordered
        }
        val capped = if (events.size > DIAG_EVENT_CAPACITY) {
            repairs += "diag carried ${events.size} events → kept the newest $DIAG_EVENT_CAPACITY"
            events.takeLast(DIAG_EVENT_CAPACITY)
        } else {
            events
        }

        val main = diag.mainThread?.let { block ->
            val stalls = block.stalls.coerceAtLeast(0)
            block.copy(
                stalls = stalls,
                maxMillis = block.maxMillis.coerceAtLeast(0L),
                totalMillis = block.totalMillis.coerceAtLeast(0L),
                lastAtMillis = block.lastAtMillis?.takeIf { it >= 0L },
            )
        }
        val exit = diag.exit?.takeIf { it.reasonName.isNotBlank() && it.timestampMillis >= 0L }

        return diag.copy(gps = repairedGps, events = capped, mainThread = main, exit = exit)
    }

    private const val MAX_NAMED_REPAIRS: Int = 20
    private const val MAX_SUMMARY_REPAIRS: Int = 6
}
