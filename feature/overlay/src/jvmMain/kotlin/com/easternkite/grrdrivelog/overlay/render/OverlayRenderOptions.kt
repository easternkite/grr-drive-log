package com.easternkite.grrdrivelog.overlay.render

import com.easternkite.grrdrivelog.overlay.FollowMapDefaults
import com.easternkite.grrdrivelog.overlay.OverlayHudLayout
import java.nio.file.Path
import kotlin.math.roundToLong

private const val MIN_FPS: Int = 1
private const val MAX_FPS: Int = 240
private const val MIN_MAP_VIEW_METERS: Double = 50.0
private const val MAX_MAP_VIEW_METERS: Double = 5_000.0

/**
 * How the route card frames the drive.
 */
public enum class RouteCardCamera {
    /** High-zoom chase camera: cached tiles, the car centred, only the road ahead drawn. */
    Follow,

    /** One image of the whole route fitted into the card (the pre-follow-camera card). */
    Fit,
}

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
    public val mapBackdrop: MapBackdropMode = MapBackdropMode.None,
    public val mapImagePath: Path? = null,
    public val mapApiKey: String? = null,
    /** CARTO style key or Mapbox style id; `null` keeps the provider's default. */
    public val mapStyle: String? = null,
    public val mapZoom: Int? = null,
    public val mapCacheDirectory: Path = MapBackdropConfig.defaultCacheDirectory(),
    public val mapSupersample: Int = 2,
    public val mapCamera: RouteCardCamera = RouteCardCamera.Follow,
    public val mapViewMeters: Double = FollowMapDefaults.VIEW_WIDTH_METERS,
) {
    /** Attribution line the map licence requires; `null` when there is no backdrop. */
    public val mapCredit: String?
        get() = when (mapBackdrop) {
            MapBackdropMode.None -> null
            MapBackdropMode.File -> null
            MapBackdropMode.Carto -> "\u00a9 OpenStreetMap \u00a9 CARTO"
            MapBackdropMode.Mapbox -> "\u00a9 Mapbox \u00a9 OpenStreetMap"
        }
}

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
  --layout corner|bottom-strip|pods
                                HUD layout preset (default: corner)
  --ffmpeg <path>               Path to ffmpeg executable (default: ffmpeg)
  --map-backdrop none|carto|mapbox|file
                                Route-card map backdrop (default: none = grid card)
  --map-image <file.png>        Local PNG for --map-backdrop file (no network)
  --map-key <key>               CARTO or Mapbox API key (or set the GRR_MAP_KEY environment variable)
  --map-style <style>           CARTO style (dark_all, dark_nolabels, voyager) or Mapbox style
                                (dark-v11, or owner/style); defaults per provider
  --map-zoom <auto|int>         Tile zoom, or auto to fit the route box (default: auto)
  --map-cache <dir>             Tile/composite cache (default: ~/Library/Caches/GRR/hud-map)
  --map-supersample <1|2>       Extra zoom levels beyond the fit zoom (default: 2)
  --map-camera follow|fit       follow (default): a high-zoom chase camera that tracks the car on
                                cached Mapbox tiles and draws only the road ahead;
                                fit: one image of the whole route fitted into the card
  --map-view <metres>           Ground width the follow camera shows across the card (default: 400)
  --verify-pixels               Run headless RGBA/alpha pixel-format self-check and exit
  --help                        Print this usage text and exit 0

At least one of --out or --preview-png is required (unless --verify-pixels or --help is used).
Without a key, or when the provider fails, the route card falls back to its reference grid."""

/**
 * Parses CLI [args] into [OverlayRenderOptions].
 *
 * Passing `--help` throws [OverlayRenderHelpRequestedException] so [main] prints
 * [OVERLAY_RENDER_USAGE] and exits `0`. Any invalid, unknown, or missing required argument throws
 * [IllegalArgumentException] with [OVERLAY_RENDER_USAGE] included in its message.
 */
public fun parseOverlayRenderOptions(
    args: Array<String>,
    environment: Map<String, String> = System.getenv(),
): OverlayRenderOptions {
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
    var mapBackdrop: MapBackdropMode? = null
    var mapImagePath: Path? = null
    var mapApiKey: String? = null
    var mapStyle: String? = null
    var mapZoom: Int? = null
    var mapCacheDirectory = MapBackdropConfig.defaultCacheDirectory()
    var mapSupersample = 2
    var mapCamera = RouteCardCamera.Follow
    var mapViewMeters = FollowMapDefaults.VIEW_WIDTH_METERS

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
                    "pods", "option-a", "twin-pods" -> OverlayHudLayout.Pods
                    else -> badArg(
                        "Unknown --layout value '$raw' (expected corner, bottom-strip or pods)",
                    )
                }
            }
            "--map-backdrop" -> {
                val raw = nextValue()
                mapBackdrop = when (raw) {
                    "none" -> MapBackdropMode.None
                    "carto" -> MapBackdropMode.Carto
                    "mapbox" -> MapBackdropMode.Mapbox
                    "file" -> MapBackdropMode.File
                    else -> badArg(
                        "Unknown --map-backdrop value '$raw' (expected none, carto, mapbox or file)",
                    )
                }
            }
            "--map-image" -> mapImagePath = parsePath(flag, nextValue())
            "--map-key" -> {
                val raw = nextValue()
                if (raw.isBlank()) badArg("--map-key must not be blank")
                mapApiKey = raw
            }
            "--map-style" -> {
                val raw = nextValue()
                if (raw.isBlank()) badArg("--map-style must not be blank")
                mapStyle = raw
            }
            "--map-zoom" -> {
                val raw = nextValue()
                mapZoom = if (raw == "auto") {
                    null
                } else {
                    val parsed = parseIntArg(flag, raw)
                    if (parsed !in MIN_ZOOM..MAX_ZOOM) {
                        badArg("--map-zoom must be auto or $MIN_ZOOM..$MAX_ZOOM, got $parsed")
                    }
                    parsed
                }
            }
            "--map-cache" -> mapCacheDirectory = parsePath(flag, nextValue())
            "--map-supersample" -> {
                val parsed = parseIntArg(flag, nextValue())
                if (parsed !in 1..2) badArg("--map-supersample must be 1 or 2, got $parsed")
                mapSupersample = parsed
            }
            "--map-camera" -> {
                val raw = nextValue()
                mapCamera = when (raw) {
                    "follow", "chase" -> RouteCardCamera.Follow
                    "fit", "route" -> RouteCardCamera.Fit
                    else -> badArg("Unknown --map-camera value '$raw' (expected follow or fit)")
                }
            }
            "--map-view" -> {
                val raw = nextValue()
                val parsed = raw.toDoubleOrNull()
                if (parsed == null || !parsed.isFinite() || parsed !in MIN_MAP_VIEW_METERS..MAX_MAP_VIEW_METERS) {
                    badArg(
                        "--map-view must be ${MIN_MAP_VIEW_METERS.toInt()}..${MAX_MAP_VIEW_METERS.toInt()} " +
                            "metres, got '$raw'",
                    )
                }
                mapViewMeters = parsed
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
    val resolvedBackdrop = mapBackdrop ?: if (mapImagePath != null) {
        MapBackdropMode.File
    } else {
        MapBackdropMode.None
    }
    if (resolvedBackdrop == MapBackdropMode.File && mapImagePath == null) {
        badArg("--map-backdrop file requires --map-image <file.png>")
    }
    if (resolvedBackdrop == MapBackdropMode.None && mapImagePath != null) {
        badArg("--map-image needs --map-backdrop file")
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
        mapBackdrop = resolvedBackdrop,
        mapImagePath = mapImagePath,
        mapApiKey = mapApiKey ?: environment[MAP_KEY_ENV]?.takeIf { it.isNotBlank() },
        mapStyle = mapStyle,
        mapZoom = mapZoom,
        mapCacheDirectory = mapCacheDirectory,
        mapSupersample = mapSupersample,
        mapCamera = mapCamera,
        mapViewMeters = mapViewMeters,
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
