package com.easternkite.grrdrivelog.overlay.render

import com.easternkite.grrdrivelog.overlay.OverlayHudLayout
import java.nio.file.Path
import kotlin.math.roundToLong

private const val MIN_FPS: Int = 1
private const val MAX_FPS: Int = 240

/**
 * Parsed command-line options for the headless JVM HUD overlay renderer.
 *
 * At least one of [outputPath] and [previewPngPath] is always non-null when produced by
 * [parseOverlayRenderOptions].
 */
public data class OverlayRenderOptions(
    public val sessionPath: Path,
    public val outputPath: Path? = null,
    public val previewPngPath: Path? = null,
    public val previewTimeMs: Long? = null,
    public val fps: Int = 60,
    public val startMs: Long = 0L,
    public val endMs: Long? = null,
    public val width: Int = 1920,
    public val height: Int = 1080,
    public val layout: OverlayHudLayout = OverlayHudLayout.Corner,
    public val ffmpegPath: String = "ffmpeg",
)

/**
 * Thrown by [parseOverlayRenderOptions] when `--help` is passed so the CLI entrypoint can print
 * [OVERLAY_RENDER_USAGE] and exit cleanly with code `0`.
 */
public class OverlayRenderHelpRequestedException : RuntimeException(OVERLAY_RENDER_USAGE)

/** Usage text printed on `--help` or included in argument-validation errors. */
public const val OVERLAY_RENDER_USAGE: String = """Usage: renderOverlay [options]

Options:
  --session <json>              Drive-log JSON file to render (required)
  --out <file.mov>              Output ProRes 4444 .mov file (alpha preserved)
  --preview-png <file.png>      Render a single transparent PNG frame
  --preview-time <seconds>      Timestamp for --preview-png (default: window midpoint)
  --start <seconds>             Start of render window in seconds (default: 0)
  --end <seconds>               End of render window in seconds (default: session end)
  --fps <int>                   Frame rate in 1..240 (default: 60)
  --width <int>                 Frame width in pixels (default: 1920)
  --height <int>                Frame height in pixels (default: 1080)
  --layout corner|bottom-strip  HUD layout preset (default: corner)
  --ffmpeg <path>               Path to ffmpeg executable (default: ffmpeg)
  --verify-pixels               Run headless RGBA/alpha pixel-format self-check and exit
  --help                        Print this usage text and exit 0

At least one of --out or --preview-png is required (unless --verify-pixels or --help is used)."""

/**
 * Parses CLI [args] into [OverlayRenderOptions].
 *
 * Passing `--help` throws [OverlayRenderHelpRequestedException] so [main] prints
 * [OVERLAY_RENDER_USAGE] and exits `0`. Any invalid, unknown, or missing required argument throws
 * [IllegalArgumentException] with [OVERLAY_RENDER_USAGE] included in its message.
 */
public fun parseOverlayRenderOptions(args: Array<String>): OverlayRenderOptions {
    if (args.any { it == "--help" || it == "-h" }) {
        throw OverlayRenderHelpRequestedException()
    }

    var sessionPath: Path? = null
    var outputPath: Path? = null
    var previewPngPath: Path? = null
    var previewTimeMs: Long? = null
    var fps = 60
    var startMs = 0L
    var endMs: Long? = null
    var width = 1920
    var height = 1080
    var layout = OverlayHudLayout.Corner
    var ffmpegPath = "ffmpeg"

    var index = 0
    while (index < args.size) {
        val rawArg = args[index]
        val eqIndex = rawArg.indexOf('=')
        val flag: String
        val inlineValue: String?
        if (rawArg.startsWith("--") && eqIndex > 2) {
            flag = rawArg.substring(0, eqIndex)
            inlineValue = rawArg.substring(eqIndex + 1)
        } else {
            flag = rawArg
            inlineValue = null
        }

        fun nextValue(): String {
            if (inlineValue != null) {
                if (inlineValue.isEmpty()) badArg("Missing value for $flag")
                return inlineValue
            }
            if (index + 1 >= args.size) badArg("Missing value for $flag")
            index += 1
            return args[index]
        }

        when (flag) {
            "--session" -> sessionPath = parsePath(flag, nextValue())
            "--out" -> outputPath = parsePath(flag, nextValue())
            "--preview-png" -> previewPngPath = parsePath(flag, nextValue())
            "--preview-time" -> previewTimeMs = parseSecondsToMs(flag, nextValue())
            "--start" -> startMs = parseSecondsToMs(flag, nextValue())
            "--end" -> endMs = parseSecondsToMs(flag, nextValue())
            "--fps" -> {
                val parsed = parseIntArg(flag, nextValue())
                if (parsed !in MIN_FPS..MAX_FPS) {
                    badArg("--fps must be in $MIN_FPS..$MAX_FPS, got $parsed")
                }
                fps = parsed
            }
            "--width" -> {
                val parsed = parseIntArg(flag, nextValue())
                if (parsed <= 0) badArg("--width must be positive, got $parsed")
                width = parsed
            }
            "--height" -> {
                val parsed = parseIntArg(flag, nextValue())
                if (parsed <= 0) badArg("--height must be positive, got $parsed")
                height = parsed
            }
            "--layout" -> {
                val raw = nextValue()
                layout = when (raw) {
                    "corner" -> OverlayHudLayout.Corner
                    "bottom-strip" -> OverlayHudLayout.BottomStrip
                    else -> badArg("Unknown --layout value '$raw' (expected corner or bottom-strip)")
                }
            }
            "--ffmpeg" -> {
                val raw = nextValue()
                if (raw.isBlank()) badArg("--ffmpeg must not be blank")
                ffmpegPath = raw
            }
            else -> badArg("Unknown argument: $rawArg")
        }
        index += 1
    }

    val resolvedSession = sessionPath ?: badArg("Missing required --session argument")
    if (outputPath == null && previewPngPath == null) {
        badArg("At least one of --out or --preview-png is required")
    }
    if (endMs != null && endMs < startMs) {
        badArg("--end (${endMs}ms) must not be earlier than --start (${startMs}ms)")
    }

    return OverlayRenderOptions(
        sessionPath = resolvedSession,
        outputPath = outputPath,
        previewPngPath = previewPngPath,
        previewTimeMs = previewTimeMs,
        fps = fps,
        startMs = startMs,
        endMs = endMs,
        width = width,
        height = height,
        layout = layout,
        ffmpegPath = ffmpegPath,
    )
}

private fun parsePath(flag: String, value: String): Path {
    if (value.isBlank()) badArg("$flag must not be blank")
    return Path.of(value)
}

private fun parseSecondsToMs(flag: String, value: String): Long {
    val seconds = value.toDoubleOrNull()
        ?: badArg("Invalid number for $flag: '$value'")
    if (!seconds.isFinite() || seconds < 0.0) {
        badArg("$flag must be a non-negative finite number of seconds, got '$value'")
    }
    return (seconds * 1000.0).roundToLong()
}

private fun parseIntArg(flag: String, value: String): Int =
    value.toIntOrNull() ?: badArg("Invalid integer for $flag: '$value'")

private fun badArg(reason: String): Nothing {
    throw IllegalArgumentException("$reason\n\n$OVERLAY_RENDER_USAGE")
}
