package com.easternkite.grrdrivelog.overlay.render

import androidx.compose.ui.graphics.ImageBitmap
import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveLogCodec
import com.easternkite.grrdrivelog.core.DriveLogFormatException
import com.easternkite.grrdrivelog.core.OverlayTimelineSampler
import com.easternkite.grrdrivelog.overlay.OverlayHudDefaults
import com.easternkite.grrdrivelog.overlay.OverlayHudLayout
import java.nio.file.Files
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.system.exitProcess

private const val EXIT_USAGE_ERROR: Int = 2
private const val EXIT_UNEXPECTED_ERROR: Int = 1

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
        val mapBackdrop = prepareMapBackdrop(options, log)
        OverlayFrameRenderer(
            log = log,
            width = options.width,
            height = options.height,
            layout = options.layout,
            startMs = options.startMs,
            endMs = requestedEndMs,
            mapBackdrop = mapBackdrop,
            mapCredit = if (mapBackdrop != null) options.mapCredit else null,
        ).use { renderer ->
            val sampler = renderer.sampler

            val previewPath = options.previewPngPath
            if (previewPath != null) {
                val previewMs = options.previewTimeMs ?: (sampler.startMs + sampler.durationMs / 2L)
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
                    System.err.println("Render window [${sampler.startMs} ms, ${sampler.endMs} ms] contains 0 frames.")
                    exitProcess(EXIT_USAGE_ERROR)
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
                        if (renderedCount % options.fps == 0) {
                            println("frame $renderedCount/$frameCount")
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

/**
 * Resolves the route-card backdrop once, before the frame loop: a local PNG for
 * `--map-backdrop file`, a stitched CARTO tile sheet for `carto`, one Mapbox Static image for
 * `mapbox`, or `null` (grid card) for `none`
 * and for every failure path. An unreadable `--map-image` is a usage error rather than a silent
 * fallback, because the caller asked for a specific file.
 */
private fun prepareMapBackdrop(options: OverlayRenderOptions, log: DriveLog): ImageBitmap? {
    val card = routeCardPixels(options)
    return when (options.mapBackdrop) {
        MapBackdropMode.None -> null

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
            decodeMapBitmap(bytes) ?: run {
                System.err.println("map: $path is not a decodable PNG/JPEG -> grid fallback")
                null
            }
        }

        MapBackdropMode.Carto, MapBackdropMode.Mapbox -> {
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
            val config = MapBackdropConfig(
                provider = provider,
                style = options.mapStyle.orEmpty(),
                apiKey = options.mapApiKey,
                zoom = options.mapZoom,
                supersample = options.mapSupersample,
                cacheDirectory = options.mapCacheDirectory,
            )
            val fetcher = HttpMapTileFetcher(config.timeoutMillis, config.userAgent)
            val logger: (String) -> Unit = { line -> println(line) }
            val loader: MapBackdropSource = when (provider) {
                MapBackdropProvider.Carto -> CartoMapBackdropLoader(config, fetcher, logger)
                MapBackdropProvider.Mapbox -> MapboxStaticBackdropLoader(config, fetcher, logger)
            }
            val loaded = loader.prepare(sampler.routeSamples(), card.first, card.second) ?: return null
            decodeMapBitmap(loaded.pngBytes) ?: run {
                println("map: backdrop image could not be decoded -> grid fallback")
                null
            }
        }
    }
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
