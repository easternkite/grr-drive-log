package com.easternkite.grrdrivelog.recording

import com.easternkite.grrdrivelog.core.DIAG_EVENT_CAPACITY
import com.easternkite.grrdrivelog.core.DiagEvent

/**
 * The recorder's black box: the last [capacity] state transitions of one process, in memory.
 *
 * A drive log could always say what the samples were; it could not say what the pipeline was doing
 * when they stopped. The 12/13 drive lost GPS and the adapter at the same second with a live
 * heartbeat, and the file left three questions open — did the foreground start succeed, did the
 * watchdog re-register the location listener, did the adapter link drop or just go quiet. Each of
 * those is a line here.
 *
 * The buffer is process-wide rather than session-wide on purpose: the foreground service start and the
 * Bluetooth trigger that precede a session are exactly the lines worth keeping, and a session that
 * never starts (the blocked automatic start) leaves no log to carry them. [snapshot] therefore keeps
 * the lines written shortly before the session began, at offset `0`.
 *
 * Every write is synchronized and every line is copied on the way out, because the writers are the
 * service (main thread), the adapter source (its own coroutine), the recorder's loops (background) and
 * the watchdog — and the reader is a checkpoint that must not see a half-built list.
 */
public class DiagEventLog(
    private val capacity: Int = DIAG_EVENT_CAPACITY,
    private val clock: TimeSource,
) {
    private val lock = Any()
    private val lines: ArrayDeque<Line> = ArrayDeque(capacity)

    private data class Line(val atMillis: Long, val kind: String, val detail: String?)

    /** Appends one line; the oldest is dropped once the buffer is full. Never throws. */
    public fun record(kind: String, detail: String? = null) {
        val line = Line(clock.nowMillis(), kind, detail?.take(MAX_DETAIL_LENGTH))
        synchronized(lock) {
            if (lines.size >= capacity) lines.removeFirst()
            lines.addLast(line)
        }
    }

    /**
     * Copies the buffer as log lines timed against [startedAtMillis].
     *
     * A line written before the session began appears at offset `0` rather than being dropped. The list is
     * made non-decreasing while it is built, not just clamped at zero: Android corrects the wall clock
     * mid-drive, and a correction backwards used to leave two lines out of order — which the encoder then
     * refused, failing every checkpoint from that moment for the rest of the drive (2026-12-13). A line is
     * worth more with a saturating offset than not at all.
     */
    public fun snapshot(startedAtMillis: Long): List<DiagEvent> = synchronized(lock) {
        var previousOffset = 0L
        lines
            .filter { line -> line.atMillis >= startedAtMillis - PRE_SESSION_SLACK_MILLIS }
            .map { line ->
                val offset = (line.atMillis - startedAtMillis).coerceAtLeast(previousOffset)
                previousOffset = offset
                DiagEvent(
                    offsetMillis = offset,
                    atMillis = line.atMillis,
                    kind = line.kind,
                    detail = line.detail,
                )
            }
    }

    /** Drops every line; the host calls it when it starts a fresh process view, not per session. */
    public fun clear() {
        synchronized(lock) { lines.clear() }
    }

    private companion object {
        /** How much of the run-up to a session is kept: enough for the start that triggered it. */
        const val PRE_SESSION_SLACK_MILLIS: Long = 15_000L

        /** A detail longer than this is a stack trace, and a stack trace is what `logcat` is for. */
        const val MAX_DETAIL_LENGTH: Int = 160
    }
}
