package com.easternkite.grrdrivelog.overlay.render

import java.util.Locale

/**
 * One progress line for the frame loop, e.g. `frame 600/1800 (33%) eta 0:20`.
 *
 * The percentage and estimate describe the whole render, not the last second, so a long export
 * shows how far it has to go. The estimate is omitted before the first frame (no rate to project
 * from) and on the final frame. [totalFrames] `0` reports `0%` instead of dividing by zero.
 */
public fun formatRenderProgress(
    renderedFrames: Int,
    totalFrames: Int,
    elapsedSeconds: Double,
): String {
    val total = totalFrames.coerceAtLeast(0)
    val done = renderedFrames.coerceIn(0, total)
    val percent = if (total == 0) 0 else done * 100 / total
    val line = String.format(Locale.US, "frame %d/%d (%d%%)", done, total, percent)
    if (done <= 0 || done >= total || !elapsedSeconds.isFinite() || elapsedSeconds <= 0.0) return line
    val remaining = (elapsedSeconds * (total - done) / done).toLong().coerceAtLeast(0L)
    return "$line eta ${formatEtaSeconds(remaining)}"
}

/** A requested timestamp the CLI had to clamp into the session window, or `null` when it fit. */
public fun clampNotice(
    label: String,
    requestedMs: Long,
    actualMs: Long,
): String? = if (requestedMs == actualMs) {
    null
} else {
    "$label: $requestedMs ms is outside the render window, clamped to $actualMs ms"
}

/** `m:ss` estimate, hours included only when the export really is that long. */
private fun formatEtaSeconds(seconds: Long): String {
    val hours = seconds / 3_600L
    val minutes = (seconds % 3_600L) / 60L
    val rest = seconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, rest)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, rest)
    }
}
