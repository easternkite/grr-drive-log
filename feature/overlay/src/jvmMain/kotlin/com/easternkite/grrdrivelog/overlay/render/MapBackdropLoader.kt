package com.easternkite.grrdrivelog.overlay.render

import com.easternkite.grrdrivelog.core.DriveSample
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Where the route card gets its backdrop image from. */
public enum class MapBackdropMode {
    /** No backdrop: the card keeps its 3×3 reference grid (current look). */
    None,

    /** A local PNG supplied with `--map-image`; no network at all. */
    File,

    /** CARTO raster tiles (`dark_all` by default), stitched per session and cached on disk. */
    Carto,
}

/**
 * Everything the CARTO loader needs, independent of the CLI so tests can drive it directly.
 */
public data class MapBackdropConfig(
    /** CARTO style key: `dark_all`, `dark_nolabels`, `voyager`, … */
    val style: String = DEFAULT_STYLE,
    /** CARTO API key; when blank the loader returns `null` and the card keeps the grid. */
    val apiKey: String? = null,
    /** Fixed zoom, or `null` to fit the route bounding box automatically. */
    val zoom: Int? = null,
    /** Extra zoom levels fetched beyond the fit zoom (2 ⇒ @2x supersampled tiles). */
    val supersample: Int = 2,
    /** Root of the on-disk tile/composite cache. */
    val cacheDirectory: Path = defaultCacheDirectory(),
    /** Per-request connect/read timeout. The frame loop never waits on this. */
    val timeoutMillis: Int = 2_000,
    val userAgent: String = USER_AGENT,
) {
    public companion object {
        public const val DEFAULT_STYLE: String = "dark_all"

        /** OSM/CARTO ask for a distinct User-Agent; a library default gets blocked. */
        public const val USER_AGENT: String =
            "GRR-DriveLog/1.0 (+https://github.com/easternkite/grr-drive-log)"

        /** `~/Library/Caches/GRR/hud-map` on macOS, `$XDG_CACHE_HOME`/`~/.cache` elsewhere. */
        public fun defaultCacheDirectory(): Path {
            val os = System.getProperty("os.name").orEmpty().lowercase(Locale.US)
            val home = System.getProperty("user.home") ?: "."
            return if (os.contains("mac")) {
                Path.of(home, "Library", "Caches", "GRR", "hud-map")
            } else {
                val base = System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }
                    ?: Path.of(home, ".cache").toString()
                Path.of(base, "grr", "hud-map")
            }
        }
    }
}

/** A backdrop image ready to hand to the renderer, plus how it was obtained. */
public class LoadedMapBackdrop(
    public val pngBytes: ByteArray,
    public val fromCache: Boolean,
    public val zoom: Int,
    public val tileCount: Int,
)

/** One tile request; the only seam to the network, so tests can run fully offline. */
public fun interface MapTileFetcher {
    /** Returns the tile bytes for [url], or `null` when the request failed. */
    public fun fetch(url: String): ByteArray?
}

/**
 * Stitches CARTO raster tiles covering a drive's bounding box into one card-sized PNG and caches
 * both the tiles and the composite on disk.
 *
 * The renderer calls [prepare] once per output, before the frame loop; frames only ever draw the
 * returned image. Every failure path (no key, request timeout, a provider placeholder tile, an
 * over-wide box) returns `null` with one log line, and the caller keeps the grid card — network
 * problems never break a render.
 */
public class CartoMapBackdropLoader(
    private val config: MapBackdropConfig,
    private val fetcher: MapTileFetcher,
    private val logger: (String) -> Unit = {},
) {
    /** Builds the card backdrop for [samples] at [widthPx] × [heightPx], or `null` to keep the grid. */
    public fun prepare(samples: List<DriveSample>, widthPx: Int, heightPx: Int): LoadedMapBackdrop? {
        if (widthPx <= 0 || heightPx <= 0) return null
        val bounds = routeBounds(samples) ?: return null
        val cardPx = max(widthPx, heightPx)
        val fitZoom = fitZoom(bounds, cardPx)
        // @2x tiles already carry twice the detail of a 256 px tile, so one extra zoom level is the
        // "supersample 2" of the research spec; "1" fetches at the fit zoom itself.
        val extraZoom = if (config.supersample >= 2) 1 else 0
        val zoom = (config.zoom ?: (fitZoom + extraZoom)).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val range = tileRange(bounds, zoom) ?: run {
            logger("map: route spans more than $MAX_TILES tiles at z$zoom -> grid fallback")
            return null
        }
        val compositeCache = compositeCacheFile(bounds, zoom, range, widthPx, heightPx)
        if (Files.isRegularFile(compositeCache)) {
            val cached = runCatching { Files.readAllBytes(compositeCache) }.getOrNull()
            if (cached != null && cached.isNotEmpty()) {
                logger("map: carto ${config.style} z$zoom ${range.width}x${range.height} (composite cache)")
                return LoadedMapBackdrop(cached, fromCache = true, zoom = zoom, tileCount = 0)
            }
        }
        if (config.apiKey.isNullOrBlank()) {
            logger("map: no API key (--map-key or $MAP_KEY_ENV) -> grid fallback")
            return null
        }

        val tiles = ArrayList<ByteArray>(range.count)
        val coordinates = ArrayList<Pair<Int, Int>>(range.count)
        for (ty in range.y0..range.y1) {
            for (tx in range.x0..range.x1) {
                val bytes = loadTile(zoom, tx, ty) ?: run {
                    logger("map: tile $zoom/$tx/$ty unavailable -> grid fallback")
                    return null
                }
                tiles += bytes
                coordinates += tx to ty
            }
        }
        if (isPlaceholderTileSet(tiles)) {
            logger("map: provider returned placeholder tiles (API key required) -> grid fallback")
            return null
        }
        // Only real tiles reach the disk cache: a provider placeholder (or a partial failure) must
        // not poison later runs that do carry a working key.
        tiles.forEachIndexed { index, bytes -> cacheTile(zoom, coordinates[index].first, coordinates[index].second, bytes) }
        val png = runCatching { stitch(bounds, zoom, range, tiles, widthPx, heightPx) }.getOrElse { error ->
            logger("map: could not stitch tiles (${error.message}) -> grid fallback")
            return null
        }
        writeCache(compositeCache, png)
        logger("map: carto ${config.style} z$zoom ${range.width}x${range.height} (fetched)")
        return LoadedMapBackdrop(png, fromCache = false, zoom = zoom, tileCount = tiles.size)
    }

    private fun loadTile(zoom: Int, x: Int, y: Int): ByteArray? {
        val tileFile = tileCacheFile(zoom, x, y)
        if (Files.isRegularFile(tileFile)) {
            return runCatching { Files.readAllBytes(tileFile) }.getOrNull()?.takeIf { it.isNotEmpty() }
        }
        val url = tileUrl(zoom, x, y)
        return runCatching { fetcher.fetch(url) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun cacheTile(zoom: Int, x: Int, y: Int, bytes: ByteArray) {
        writeCache(tileCacheFile(zoom, x, y), bytes)
    }

    private fun tileUrl(zoom: Int, x: Int, y: Int): String {
        val base = "https://basemaps.cartocdn.com/rastertiles/${config.style}/$zoom/$x/$y@2x.png"
        val key = config.apiKey?.takeIf { it.isNotBlank() } ?: return base
        return "$base?api_key=$key"
    }

    private fun tileCacheFile(zoom: Int, x: Int, y: Int): Path =
        config.cacheDirectory.resolve(keySegment()).resolve("@2x").resolve(zoom.toString())
            .resolve(x.toString()).resolve("$y.png")

    private fun compositeCacheFile(
        bounds: LatLonBounds,
        zoom: Int,
        range: TileRange,
        widthPx: Int,
        heightPx: Int,
    ): Path {
        val box = String.format(
            Locale.US,
            "%.5f_%.5f_%.5f_%.5f",
            bounds.minLat,
            bounds.minLon,
            bounds.maxLat,
            bounds.maxLon,
        )
        return config.cacheDirectory.resolve(keySegment()).resolve(config.style)
            .resolve("z$zoom-${range.x0}-${range.y0}-${range.width}x${range.height}-${widthPx}x$heightPx-$box.png")
    }

    /** Style plus a short key fingerprint, so switching keys never reuses another key's images. */
    private fun keySegment(): String {
        val key = config.apiKey.orEmpty()
        val fingerprint = if (key.isBlank()) "nokey" else Integer.toHexString(key.hashCode())
        return "${config.style}-$fingerprint"
    }

    private fun writeCache(target: Path, bytes: ByteArray) {
        runCatching {
            Files.createDirectories(target.parent)
            Files.write(target, bytes)
        }
    }
}

/** Public helper so the CLI can decode a local `--map-image` without duplicating Skia handling. */
public fun decodeMapBitmap(pngBytes: ByteArray): ImageBitmap? = runCatching {
    Image.makeFromEncoded(pngBytes).toComposeImageBitmap()
}.getOrNull()

internal data class LatLonBounds(
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double,
) {
    val lonSpan: Double get() = maxLon - minLon
    val latSpan: Double get() = maxLat - minLat
}

internal data class TileRange(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
    val width: Int get() = x1 - x0 + 1
    val height: Int get() = y1 - y0 + 1
    val count: Int get() = width * height
}

internal const val MAP_TILE_PX: Int = 512
internal const val MIN_ZOOM: Int = 12
internal const val MAX_ZOOM: Int = 17
internal const val MAX_TILES: Int = 16
internal const val BBOX_MARGIN: Float = 0.06f
internal const val PLACEHOLDER_MAX_BYTES: Int = 4_096
internal const val MAP_KEY_ENV: String = "GRR_MAP_KEY"

/**
 * The route's bounding box widened by [BBOX_MARGIN] on every side, or `null` when the samples carry
 * no usable coordinate. The margin matches `normalizeRoute`'s default inset, so the image and the
 * projected track line up pixel for pixel.
 */
internal fun routeBounds(samples: List<DriveSample>): LatLonBounds? {
    var minLat = Double.POSITIVE_INFINITY
    var maxLat = Double.NEGATIVE_INFINITY
    var minLon = Double.POSITIVE_INFINITY
    var maxLon = Double.NEGATIVE_INFINITY
    for (sample in samples) {
        if (!sample.lat.isFinite() || !sample.lon.isFinite()) continue
        minLat = min(minLat, sample.lat)
        maxLat = max(maxLat, sample.lat)
        minLon = min(minLon, sample.lon)
        maxLon = max(maxLon, sample.lon)
    }
    if (!minLat.isFinite() || !minLon.isFinite()) return null
    var lonSpan = maxLon - minLon
    var latSpan = maxLat - minLat
    if (lonSpan > 180.0) return null
    // A standstill still needs a box: fall back to a ~200 m view.
    if (lonSpan < MIN_SPAN_DEG) {
        val center = (minLon + maxLon) / 2.0
        minLon = center - MIN_SPAN_DEG / 2.0
        maxLon = center + MIN_SPAN_DEG / 2.0
        lonSpan = MIN_SPAN_DEG
    }
    if (latSpan < MIN_SPAN_DEG) {
        val center = (minLat + maxLat) / 2.0
        minLat = center - MIN_SPAN_DEG / 2.0
        maxLat = center + MIN_SPAN_DEG / 2.0
        latSpan = MIN_SPAN_DEG
    }
    val lonPad = lonSpan * BBOX_MARGIN
    val latPad = latSpan * BBOX_MARGIN
    return LatLonBounds(
        minLat = minLat - latPad,
        maxLat = maxLat + latPad,
        minLon = minLon - lonPad,
        maxLon = maxLon + lonPad,
    )
}

private const val MIN_SPAN_DEG: Double = 0.002

/**
 * Integer zoom at which the box fills [cardPx] pixels of a 256 px tile grid, using the longer of the
 * box's two spans (longitude scaled by `cos(meanLatitude)`) so a north-south drive fits as well as
 * an east-west one.
 */
internal fun fitZoom(bounds: LatLonBounds, cardPx: Int): Int {
    if (cardPx <= 0) return MIN_ZOOM
    val meanLat = (bounds.minLat + bounds.maxLat) / 2.0 * PI / 180.0
    val lonSpanDeg = bounds.lonSpan * cos(meanLat).coerceAtLeast(1e-6)
    val spanDeg = max(lonSpanDeg, bounds.latSpan)
    if (!spanDeg.isFinite() || spanDeg <= 0.0) return MIN_ZOOM
    val zoom = log2(360.0 * cardPx / (256.0 * spanDeg))
    if (!zoom.isFinite()) return MIN_ZOOM
    return zoom.roundToInt().coerceIn(MIN_ZOOM, MAX_ZOOM)
}

/** Tile range covering [bounds] at [zoom], or `null` when it would need more than [MAX_TILES]. */
internal fun tileRange(bounds: LatLonBounds, zoom: Int): TileRange? {
    val x0 = floor(lonToWorldPixel(bounds.minLon, zoom) / MAP_TILE_PX).toInt()
    val x1 = floor(lonToWorldPixel(bounds.maxLon, zoom) / MAP_TILE_PX).toInt()
    val y0 = floor(latToWorldPixel(bounds.maxLat, zoom) / MAP_TILE_PX).toInt()
    val y1 = floor(latToWorldPixel(bounds.minLat, zoom) / MAP_TILE_PX).toInt()
    val range = TileRange(x0 = x0, y0 = y0, x1 = x1, y1 = y1)
    if (range.width <= 0 || range.height <= 0 || range.count > MAX_TILES) return null
    return range
}

internal fun lonToWorldPixel(lon: Double, zoom: Int): Double {
    val world = MAP_TILE_PX.toDouble() * (1 shl zoom)
    return (lon + 180.0) / 360.0 * world
}

internal fun latToWorldPixel(lat: Double, zoom: Int): Double {
    val world = MAP_TILE_PX.toDouble() * (1 shl zoom)
    val clamped = lat.coerceIn(-85.05112878, 85.05112878)
    val radians = clamped * PI / 180.0
    val mercator = ln(kotlin.math.tan(radians) + 1.0 / cos(radians))
    return (1.0 - mercator / PI) / 2.0 * world
}

/**
 * True when every tile is byte-identical and tiny: CARTO answers a key-less raster request with the
 * same `API KEY REQUIRED` PNG (about 2.5 KB) for every coordinate, which decodes fine and would
 * otherwise be stitched into the card as a solid watermark.
 */
internal fun isPlaceholderTileSet(tiles: List<ByteArray>): Boolean {
    if (tiles.isEmpty()) return true
    val first = tiles.first()
    if (first.size > PLACEHOLDER_MAX_BYTES) return false
    return tiles.all { it.contentEquals(first) }
}

internal fun stitch(
    bounds: LatLonBounds,
    zoom: Int,
    range: TileRange,
    tiles: List<ByteArray>,
    widthPx: Int,
    heightPx: Int,
): ByteArray {
    require(tiles.size == range.count) { "expected ${range.count} tiles, got ${tiles.size}" }
    val sheetWidth = range.width * MAP_TILE_PX
    val sheetHeight = range.height * MAP_TILE_PX
    val sheet = BufferedImage(sheetWidth, sheetHeight, BufferedImage.TYPE_INT_RGB)
    val sheetGraphics = sheet.createGraphics()
    try {
        for (row in 0 until range.height) {
            for (column in 0 until range.width) {
                val index = row * range.width + column
                val tile = ImageIO.read(tiles[index].inputStream()) ?: continue
                sheetGraphics.drawImage(tile, column * MAP_TILE_PX, row * MAP_TILE_PX, null)
            }
        }
    } finally {
        sheetGraphics.dispose()
    }

    val left = lonToWorldPixel(bounds.minLon, zoom) - range.x0 * MAP_TILE_PX.toDouble()
    val right = lonToWorldPixel(bounds.maxLon, zoom) - range.x0 * MAP_TILE_PX.toDouble()
    val top = latToWorldPixel(bounds.maxLat, zoom) - range.y0 * MAP_TILE_PX.toDouble()
    val bottom = latToWorldPixel(bounds.minLat, zoom) - range.y0 * MAP_TILE_PX.toDouble()
    val cropX = left.roundToInt().coerceIn(0, sheetWidth - 1)
    val cropY = top.roundToInt().coerceIn(0, sheetHeight - 1)
    val cropW = (right - left).roundToInt().coerceIn(1, sheetWidth - cropX)
    val cropH = (bottom - top).roundToInt().coerceIn(1, sheetHeight - cropY)

    val output = BufferedImage(widthPx, heightPx, BufferedImage.TYPE_INT_RGB)
    val graphics = output.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        graphics.drawImage(sheet.getSubimage(cropX, cropY, cropW, cropH), 0, 0, widthPx, heightPx, null)
    } finally {
        graphics.dispose()
    }

    return ByteArrayOutputStream().use { buffer ->
        ImageIO.write(output, "png", buffer)
        buffer.toByteArray()
    }
}

/** Default HTTP tile fetcher: plain `HttpURLConnection`, short timeouts, project User-Agent. */
public class HttpMapTileFetcher(
    private val timeoutMillis: Int = 2_000,
    private val userAgent: String = MapBackdropConfig.USER_AGENT,
) : MapTileFetcher {
    override fun fetch(url: String): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            connection = URI(url).toURL().openConnection() as HttpURLConnection
            connection.connectTimeout = timeoutMillis
            connection.readTimeout = timeoutMillis
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Accept", "image/png,image/*")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                null
            } else {
                connection.inputStream.use { it.readBytes() }.takeIf { it.isNotEmpty() }
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}
