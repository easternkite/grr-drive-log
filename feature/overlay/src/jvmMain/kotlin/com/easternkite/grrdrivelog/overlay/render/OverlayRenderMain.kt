package com.easternkite.grrdrivelog.overlay.render

import com.easternkite.grrdrivelog.core.DriveLogCodec
import com.easternkite.grrdrivelog.core.DriveLogFormatException
import java.nio.file.Files
import java.util.Locale
import kotlin.math.ceil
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
        OverlayFrameRenderer(
            log = log,
            width = options.width,
            height = options.height,
            layout = options.layout,
            startMs = options.startMs,
            endMs = requestedEndMs,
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
