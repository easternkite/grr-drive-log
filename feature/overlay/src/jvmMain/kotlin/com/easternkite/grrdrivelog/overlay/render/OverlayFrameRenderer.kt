package com.easternkite.grrdrivelog.overlay.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.Density
import com.easternkite.grrdrivelog.core.DriveLog
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.core.GForcePoint
import com.easternkite.grrdrivelog.core.OverlayTimelineSampler
import com.easternkite.grrdrivelog.overlay.DriveHudOverlay
import com.easternkite.grrdrivelog.overlay.FollowMapDefaults
import com.easternkite.grrdrivelog.overlay.MapTileSource
import com.easternkite.grrdrivelog.overlay.OverlayHudLayout
import com.easternkite.grrdrivelog.overlay.ProvideOverlayHudTheme
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

private const val BYTES_PER_PIXEL: Int = 4
private const val NANOS_PER_MILLI: Long = 1_000_000L

/**
 * Headless Compose-to-Skia HUD renderer backed by a single reusable [ImageComposeScene].
 *
 * Callers drive it at arbitrary timestamps via [renderFrameRgba] (for streaming into ffmpeg) or
 * [renderFramePng] (for single-frame previews) and must [close] it when finished.
 */
public class OverlayFrameRenderer(
    log: DriveLog,
    private val width: Int = 1920,
    private val height: Int = 1080,
    private val layout: OverlayHudLayout = OverlayHudLayout.Corner,
    startMs: Long = 0L,
    endMs: Long = Long.MAX_VALUE,
    private val mapBackdrop: ImageBitmap? = null,
    private val mapCredit: String? = null,
    private val mapTiles: MapTileSource? = null,
    private val mapViewMeters: Double = FollowMapDefaults.VIEW_WIDTH_METERS,
) : AutoCloseable {
    init {
        require(width > 0) { "width must be positive, got $width" }
        require(height > 0) { "height must be positive, got $height" }
    }

    /** Timeline sampler over the requested `[startMs, endMs]` slice. */
    public val sampler: OverlayTimelineSampler = OverlayTimelineSampler(
        log = log,
        startMillis = startMs,
        endMillis = endMs,
    )

    private val routeSamples: List<DriveSample> = sampler.routeSamples()

    /** Session peak, computed once from the raw samples before the first frame. */
    private val peakGForce: GForcePoint? = sampler.peakG()
    private val frameState = mutableStateOf(sampler.sampleAt(sampler.startMs))

    private val scene: ImageComposeScene = ImageComposeScene(
        width = width,
        height = height,
        density = Density(1f),
    ) {
        val frame = frameState.value
        ProvideOverlayHudTheme {
            DriveHudOverlay(
                frame = frame,
                route = routeSamples,
                layout = layout,
                gForceTrail = sampler.gForceTrail(frame.tMs),
                peakGForce = peakGForce,
                mapBackdrop = mapBackdrop,
                mapCredit = mapCredit,
                mapTiles = mapTiles,
                mapViewMeters = mapViewMeters,
            )
        }
    }

    private val rgbaBuffer: ByteArray = ByteArray(width * height * BYTES_PER_PIXEL)
    private var lastRenderNanos: Long = -1L
    private var closed: Boolean = false

    /**
     * One HUD frame at [tMs] as straight (non-premultiplied) RGBA_8888 bytes, `width*height*4`.
     *
     * Returns a reusable internal buffer that is overwritten on the next call to [renderFrameRgba].
     */
    public fun renderFrameRgba(tMs: Long): ByteArray {
        renderImage(tMs).use { image ->
            extractRgbaBytes(image, rgbaBuffer, width, height)
        }
        return rgbaBuffer
    }

    /** One HUD frame at [tMs] as PNG bytes. */
    public fun renderFramePng(tMs: Long): ByteArray {
        return renderImage(tMs).use { image ->
            image.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes }
                ?: error("Failed to encode rendered HUD frame at $tMs ms as PNG")
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        scene.close()
    }

    private fun renderImage(tMs: Long): Image {
        check(!closed) { "OverlayFrameRenderer has already been closed" }
        frameState.value = sampler.sampleAt(tMs)
        val requestedNanos = tMs.coerceAtLeast(0L) * NANOS_PER_MILLI
        val renderNanos = if (requestedNanos > lastRenderNanos) {
            requestedNanos
        } else {
            lastRenderNanos + NANOS_PER_MILLI
        }
        lastRenderNanos = renderNanos
        return scene.render(renderNanos)
    }
}

/**
 * Self-check confirming that Skia-to-RGBA extraction produces exact straight RGBA byte order and
 * transparent alpha on this host.
 *
 * Renders an 8×8 solid red scene and an 8×8 empty transparent scene and asserts pixel `(0, 0)` is
 * `(255, 0, 0, 255)` and `(0, 0, 0, 0)` respectively.
 */
public fun verifyPixelFormat(): String {
    val size = 8
    val redBytes = ByteArray(size * size * BYTES_PER_PIXEL)
    val transparentBytes = ByteArray(size * size * BYTES_PER_PIXEL)
    var detectedColorType: ColorType
    var detectedAlphaType: ColorAlphaType

    val redScene = ImageComposeScene(width = size, height = size, density = Density(1f)) {
        Box(modifier = Modifier.fillMaxSize().background(Color(0xFFFF0000)))
    }
    try {
        redScene.render(0L).use { image ->
            val info = extractRgbaBytes(image, redBytes, size, size)
            detectedColorType = info.first
            detectedAlphaType = info.second
        }
    } finally {
        redScene.close()
    }

    val emptyScene = ImageComposeScene(width = size, height = size, density = Density(1f)) {
        Box(modifier = Modifier.fillMaxSize())
    }
    try {
        emptyScene.render(0L).use { image ->
            extractRgbaBytes(image, transparentBytes, size, size)
        }
    } finally {
        emptyScene.close()
    }

    val redPixel = rgbaQuadAt(redBytes, 0)
    val expectedRed = listOf(255, 0, 0, 255)
    check(redPixel == expectedRed) {
        "Red pixel check failed (skia=$detectedColorType/$detectedAlphaType): expected $expectedRed, got $redPixel"
    }

    val emptyPixel = rgbaQuadAt(transparentBytes, 0)
    val expectedEmpty = listOf(0, 0, 0, 0)
    check(emptyPixel == expectedEmpty) {
        "Transparent pixel check failed (skia=$detectedColorType/$detectedAlphaType): expected $expectedEmpty, got $emptyPixel"
    }

    return "verifyPixelFormat OK: skia=$detectedColorType/$detectedAlphaType -> " +
        "red=(${redPixel.joinToString(",")}) transparent=(${emptyPixel.joinToString(",")})"
}

private fun rgbaQuadAt(bytes: ByteArray, offset: Int): List<Int> = listOf(
    bytes[offset].toInt() and 0xFF,
    bytes[offset + 1].toInt() and 0xFF,
    bytes[offset + 2].toInt() and 0xFF,
    bytes[offset + 3].toInt() and 0xFF,
)

private fun extractRgbaBytes(
    image: Image,
    destination: ByteArray,
    expectedWidth: Int,
    expectedHeight: Int,
): Pair<ColorType, ColorAlphaType> {
    val pixmap = image.peekPixels()
        ?: error("Unable to peek pixels from Skia image (${expectedWidth}x$expectedHeight)")
    return pixmap.use { pm ->
        val info = pm.info
        check(info.width == expectedWidth && info.height == expectedHeight) {
            "Rendered image size ${info.width}x${info.height} did not match expected ${expectedWidth}x$expectedHeight"
        }
        val swapRB = when (info.colorType) {
            ColorType.BGRA_8888 -> true
            ColorType.RGBA_8888 -> false
            else -> throw IllegalStateException("Unsupported Skia pixel colorType: ${info.colorType}")
        }
        val unpremultiply = info.colorAlphaType == ColorAlphaType.PREMUL
        val rowBytes = pm.rowBytes
        val expectedRowBytes = expectedWidth * BYTES_PER_PIXEL
        check(rowBytes >= expectedRowBytes) {
            "Pixmap rowBytes ($rowBytes) is smaller than width * 4 ($expectedRowBytes)"
        }
        val source = pm.buffer.use { it.bytes }
        val minSourceSize = if (expectedHeight == 0) 0 else (expectedHeight - 1) * rowBytes + expectedRowBytes
        check(source.size >= minSourceSize) {
            "Pixmap buffer (${source.size} bytes) is smaller than required ($minSourceSize bytes)"
        }

        var dstOffset = 0
        for (y in 0 until expectedHeight) {
            var srcOffset = y * rowBytes
            for (x in 0 until expectedWidth) {
                val a = source[srcOffset + 3].toInt() and 0xFF
                if (a == 0 && unpremultiply) {
                    destination[dstOffset] = 0
                    destination[dstOffset + 1] = 0
                    destination[dstOffset + 2] = 0
                    destination[dstOffset + 3] = 0
                } else {
                    val c0 = source[srcOffset].toInt() and 0xFF
                    val c1 = source[srcOffset + 1].toInt() and 0xFF
                    val c2 = source[srcOffset + 2].toInt() and 0xFF
                    var r = if (swapRB) c2 else c0
                    var g = c1
                    var b = if (swapRB) c0 else c2
                    if (unpremultiply && a < 255) {
                        val halfA = a ushr 1
                        r = ((r * 255 + halfA) / a).coerceAtMost(255)
                        g = ((g * 255 + halfA) / a).coerceAtMost(255)
                        b = ((b * 255 + halfA) / a).coerceAtMost(255)
                    }
                    destination[dstOffset] = r.toByte()
                    destination[dstOffset + 1] = g.toByte()
                    destination[dstOffset + 2] = b.toByte()
                    destination[dstOffset + 3] = a.toByte()
                }
                srcOffset += BYTES_PER_PIXEL
                dstOffset += BYTES_PER_PIXEL
            }
        }
        info.colorType to info.colorAlphaType
    }
}
