package com.easternkite.grrdrivelog.overlay.render

import androidx.compose.ui.graphics.ImageBitmap
import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogCodec
import com.easternkite.grrdrivelog.core.DriveLogFormatException
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.OverlayTimelineSampler
import com.easternkite.grrdrivelog.overlay.FollowMapDefaults
import com.easternkite.grrdrivelog.overlay.MapTileSource
import com.easternkite.grrdrivelog.overlay.OverlayHudDefaults
import com.easternkite.grrdrivelog.overlay.OverlayHudLayout
import java.nio.file.Files
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.system.exitProcess

private const val EXIT_USAGE_ERROR: Int = 2
private const val EXIT_UNEXPECTED_ERROR: Int = 1

/** Fixes around a still preview whose cells are fetched, so a preview costs one tile, not a drive. */
private const val PREVIEW_MARGIN_MILLIS: Long = 2_000L

/** Headless CLI entrypoint for rendering the Compose HUD to PNG preview and/or ProRes 4444 MOV. */
public fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")

    if (args.size == 1 && args[0] == "--verify-pixels") {
        try {
            println(verifyPixelFormat())
        } catch (error: Exception) {
            System.err.println(error.message ?: error.toString())
            exitProcess(EXIT_UNEXPECTED_ERROR)
        }
        return
    }

    val options = try {
        parseOverlayRenderOptions(args)
    } catch (_: OverlayRenderHelpRequestedException) {
        println(OVERLAY_RENDER_USAGE)
        exitProcess(0)
    } catch (error: IllegalArgumentException) {
        System.err.println(error.message)
        exitProcess(EXIT_USAGE_ERROR)
    }

    try {
        val rawJson = Files.readString(options.sessionPath)
        val log = try {
            DriveLogCodec.decode(rawJson)
        } catch (error: DriveLogFormatException) {
            System.err.println("Invalid drive log (${error.reason}): ${error.message}")
            exitProcess(EXIT_USAGE_ERROR)
        }

        val requestedEndMs = options.endMs ?: Long.MAX_VALUE
        val routeCard = prepareRouteCard(options, log)
        OverlayFrameRenderer(
            log = log,
            width = options.width,
            height = options.height,
            layout = options.layout,
            startMs = options.startMs,
            endMs = requestedEndMs,
            mapBackdrop = routeCard.fitImage,
            mapCredit = if (routeCard.hasBackdrop) options.mapCredit else null,
            mapTiles = routeCard.tiles,
            mapViewMeters = routeCard.viewMeters,
        ).use { renderer ->
            val sampler = renderer.sampler

            val previewPath = options.previewPngPath
            if (previewPath != null) {
                val requestedPreviewMs = options.previewTimeMs ?: (sampler.startMs + sampler.durationMs / 2L)
                val previewMs = requestedPreviewMs.coerceIn(sampler.startMs, sampler.endMs)
                clampNotice("preview", requestedPreviewMs, previewMs)?.let { println(it) }
                val pngBytes = renderer.renderFramePng(previewMs)
                previewPath.parent?.let { Files.createDirectories(it) }
                Files.write(previewPath, pngBytes)
                println("preview: $previewPath (${pngBytes.size} bytes, t=$previewMs ms)")
            }

            val outputPath = options.outputPath
            if (outputPath != null) {
                val windowMs = (sampler.endMs - sampler.startMs).coerceAtLeast(0L)
                val frameCount = ceil(windowMs / 1000.0 * options.fps).toInt()
                if (frameCount <= 0) {
                    System.err.println(
                        "Render window [${sampler.startMs} ms, ${sampler.endMs} ms] contains 0 frames " +
                            "(the session ends at ${sampler.endMs} ms; pass --start before that).",
                    )
                    exitProcess(EXIT_USAGE_ERROR)
                }
                options.endMs?.let { requestedEnd ->
                    clampNotice("--end", requestedEnd, sampler.endMs)?.let { println(it) }
                }

                val startedNanos = System.nanoTime()
                ProResPipeEncoder(
                    output = outputPath,
                    width = options.width,
                    height = options.height,
                    fps = options.fps,
                    ffmpegPath = options.ffmpegPath,
                ).use { encoder ->
                    for (frameIndex in 0 until frameCount) {
                        val tMs = sampler.startMs + (frameIndex * 1000.0 / options.fps).roundToLong()
                        val rgba = renderer.renderFrameRgba(tMs)
                        encoder.writeFrame(rgba)
                        val renderedCount = frameIndex + 1
                        if (renderedCount % options.fps == 0 || renderedCount == frameCount) {
                            val elapsedSeconds = (System.nanoTime() - startedNanos) / 1_000_000_000.0
                            println(formatRenderProgress(renderedCount, frameCount, elapsedSeconds))
                        }
                    }
                }

                val elapsedSeconds = (System.nanoTime() - startedNanos) / 1_000_000_000.0
                val videoSeconds = frameCount.toDouble() / options.fps.toDouble()
                val fileBytes = Files.size(outputPath)
                println(
                    String.format(
                        Locale.US,
                        "rendered: %d frames, %.2f s, %d bytes, elapsed %.2f s -> %s",
                        frameCount,
                        videoSeconds,
                        fileBytes,
                        elapsedSeconds,
                        outputPath,
                    ),
                )
            }
        }
    } catch (error: Exception) {
        System.err.println(error.message ?: error.toString())
        exitProcess(EXIT_UNEXPECTED_ERROR)
    }
}

/** What the route card draws on: a fitted whole-route image, follow-camera tiles, or nothing. */
private class RouteCardMap(
    val fitImage: ImageBitmap? = null,
    val tiles: MapTileSource? = null,
    val viewMeters: Double = FollowMapDefaults.VIEW_WIDTH_METERS,
) {
    val hasBackdrop: Boolean get() = fitImage != null || tiles != null
}

/**
 * Resolves the route-card map once, before the frame loop: a local PNG for `--map-backdrop file`,
 * a stitched CARTO tile sheet for `carto`, a set of high-zoom follow tiles or one fitted Mapbox
 * image for `mapbox`, and nothing (grid card) for `none` and for every failure path.
 *
 * `mapbox` defaults to the follow camera: the tiles cover the render window only (a still preview
 * fetches the cells around its timestamp), each one is requested once, and the disk cache answers
 * the next run. When the follow camera cannot get any tile, the fitted single image is tried
 * before the plain card, so a network hiccup costs the zoom, not the map. An unreadable
 * `--map-image` is a usage error rather than a silent fallback, because the caller asked for a
 * specific file.
 */
private fun prepareRouteCard(options: OverlayRenderOptions, log: DriveLog): RouteCardMap {
    val card = routeCardPixels(options)
    return when (options.mapBackdrop) {
        MapBackdropMode.None -> RouteCardMap()

        MapBackdropMode.File -> {
            val path = options.mapImagePath
            if (path == null) {
                System.err.println("map: --map-backdrop file requires --map-image")
                exitProcess(EXIT_USAGE_ERROR)
            }
            val bytes = runCatching { Files.readAllBytes(path) }.getOrElse { error ->
                System.err.println("map: cannot read $path (${error.message})")
                exitProcess(EXIT_USAGE_ERROR)
            }
            RouteCardMap(
                fitImage = decodeMapBitmap(bytes) ?: run {
                    System.err.println("map: $path is not a decodable PNG/JPEG -> grid fallback")
                    null
                },
            )
        }

        MapBackdropMode.Carto -> RouteCardMap(fitImage = prepareFittedImage(options, log, card))

        MapBackdropMode.Mapbox -> {
            val follow = if (options.mapCamera == RouteCardCamera.Follow) {
                prepareFollowMapBackdrop(
                    config = mapConfig(options, MapBackdropProvider.Mapbox),
                    fetcher = HttpMapTileFetcher(),
                    logger = { line -> println(line) },
                    samples = followWindowSamples(options, log),
                    viewWidthMeters = options.mapViewMeters,
                )
            } else {
                null
            }
            if (follow != null) {
                RouteCardMap(tiles = follow.tileSource(), viewMeters = options.mapViewMeters)
            } else {
                RouteCardMap(fitImage = prepareFittedImage(options, log, card))
            }
        }
    }
}

/** The pre-follow-camera card: one image of the whole route fitted to the card. */
private fun prepareFittedImage(
    options: OverlayRenderOptions,
    log: DriveLog,
    card: Pair<Int, Int>,
): ImageBitmap? {
    val sampler = OverlayTimelineSampler(
        log = log,
        startMillis = options.startMs,
        endMillis = options.endMs ?: Long.MAX_VALUE,
    )
    val provider = if (options.mapBackdrop == MapBackdropMode.Mapbox) {
        MapBackdropProvider.Mapbox
    } else {
        MapBackdropProvider.Carto
    }
    val config = mapConfig(options, provider)
    val fetcher = HttpMapTileFetcher(config.timeoutMillis, config.userAgent)
    val logger: (String) -> Unit = { line -> println(line) }
    val loader: MapBackdropSource = when (provider) {
        MapBackdropProvider.Carto -> CartoMapBackdropLoader(config, fetcher, logger)
        MapBackdropProvider.Mapbox -> MapboxStaticBackdropLoader(config, fetcher, logger)
    }
    val loaded = loader.prepare(sampler.routeSamples(), card.first, card.second) ?: return null
    return decodeMapBitmap(loaded.pngBytes) ?: run {
        println("map: backdrop image could not be decoded -> grid fallback")
        null
    }
}

private fun mapConfig(options: OverlayRenderOptions, provider: MapBackdropProvider): MapBackdropConfig =
    MapBackdropConfig(
        provider = provider,
        style = options.mapStyle.orEmpty(),
        apiKey = options.mapApiKey,
        zoom = options.mapZoom,
        supersample = options.mapSupersample,
        cacheDirectory = options.mapCacheDirectory,
    )

/**
 * The fixes whose follow tiles this render can need: every sample of the output window, plus — when
 * a still is written too — the two seconds around its timestamp, or the nearest fix when the log
 * has none that close. A preview alone therefore asks for one cell instead of the whole drive.
 */
internal fun followWindowSamples(options: OverlayRenderOptions, log: DriveLog): List<DriveSample> {
    val samples = log.samples
    if (samples.isEmpty()) return emptyList()
    val preview = if (options.previewPngPath != null) previewInstantMs(options, samples) else null
    if (options.outputPath == null) {
        val at = preview ?: return samples
        return nearSamples(samples, at)
    }
    val start = options.startMs
    val end = options.endMs ?: Long.MAX_VALUE
    val window = samples.filter { it.offsetMillis in start..end }
    if (preview == null) return window
    return (window + nearSamples(samples, preview)).distinctBy { it.offsetMillis }
}

/** The samples within the preview margin of [at], or the single nearest fix when none is that close. */
private fun nearSamples(samples: List<DriveSample>, at: Long): List<DriveSample> =
    samples.filter { abs(it.offsetMillis - at) <= PREVIEW_MARGIN_MILLIS }
        .ifEmpty { listOfNotNull(samples.minByOrNull { abs(it.offsetMillis - at) }) }

/**
 * The timestamp a still preview renders: `--preview-time`, or the midpoint of the sampled window —
 * `--start`..`--end` when they are given, the whole log otherwise. It has to match
 * [OverlayTimelineSampler]'s own default, or the tiles would be fetched for the wrong place.
 */
private fun previewInstantMs(options: OverlayRenderOptions, samples: List<DriveSample>): Long {
    options.previewTimeMs?.let { return it }
    val last = samples.lastOrNull()?.offsetMillis ?: 0L
    val start = options.startMs.coerceIn(0L, last)
    val end = (options.endMs ?: last).coerceIn(start, last)
    return start + (end - start) / 2L
}

/** Pixel size of the route card for the requested output frame. */
private fun routeCardPixels(options: OverlayRenderOptions): Pair<Int, Int> {
    if (options.layout != OverlayHudLayout.Pods) {
        val side = OverlayHudDefaults.MiniRouteMapSize.value.roundToInt()
        return side to side
    }
    val scale = minOf(
        options.width / OverlayHudDefaults.ReferenceFrameWidth.value,
        options.height / OverlayHudDefaults.ReferenceFrameHeight.value,
    )
    val width = (OverlayHudDefaults.RouteCardWidth.value * scale).roundToInt().coerceAtLeast(1)
    val height = (OverlayHudDefaults.RouteCardHeight.value * scale).roundToInt().coerceAtLeast(1)
    return width to height
}
