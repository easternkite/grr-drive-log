package com.easternkite.grrdrivelog.overlay.render

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.overlay.GeoBox
import com.easternkite.grrdrivelog.overlay.routeProjection
import org.jetbrains.skia.Image
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.roundToInt

/** Where the route card gets its backdrop image from. */
public enum class MapBackdropMode {
    /** No backdrop: the card keeps its 3×3 reference grid (current look). */
    None,

    /** A local PNG supplied with `--map-image`; no network at all. */
    File,

    /** CARTO raster tiles (`dark_all` by default), stitched per session and cached on disk. */
    Carto,

    /** One Mapbox Static Images request (`dark-v11` by default) for the card's box. */
    Mapbox,
}

/** Which service answers the backdrop request. */
public enum class MapBackdropProvider {
    /** `basemaps.cartocdn.com` raster tiles, stitched into one card-sized image. */
    Carto,

    /** `api.mapbox.com` Static Images API, one image per card. */
    Mapbox,
}

/**
 * Everything the CARTO and Mapbox loaders need, independent of the CLI so tests can drive them
 * directly.
 */
public data class MapBackdropConfig(
    /** Which service to ask; the loader class only names the intent. */
    val provider: MapBackdropProvider = MapBackdropProvider.Carto,
    /** Style key: CARTO `dark_all`, `dark_nolabels`, `voyager`, … or a Mapbox style id such as
     * `dark-v11` or `owner/style`. Blank means the provider's default. */
    val style: String = "",
    /** Provider API key; when blank the loader returns `null` and the card keeps the grid. */
    val apiKey: String? = null,
    /** Fixed CARTO zoom, or `null` to fit the card's box automatically. Ignored by Mapbox. */
    val zoom: Int? = null,
    /** Extra zoom levels fetched beyond the fit zoom (2 ⇒ @2x supersampled tiles). */
    val supersample: Int = 2,
    /** Root of the on-disk tile/composite cache. */
    val cacheDirectory: Path = defaultCacheDirectory(),
    /** Per-request connect/read timeout. The frame loop never waits on this. */
    val timeoutMillis: Int = 2_000,
    val userAgent: String = USER_AGENT,
) {
    /** The style actually requested and cached under. */
    public val resolvedStyle: String
        get() = style.takeIf { it.isNotBlank() } ?: defaultStyleFor(provider)

    public companion object {
        /** CARTO's dark basemap. */
        public const val DEFAULT_CARTO_STYLE: String = "dark_all"

        /** Mapbox's dark basemap. */
        public const val DEFAULT_MAPBOX_STYLE: String = "dark-v11"

        /** Backwards-compatible alias for the CARTO default. */
        public const val DEFAULT_STYLE: String = DEFAULT_CARTO_STYLE

        /** OSM/CARTO/Mapbox ask for a distinct User-Agent; a library default gets blocked. */
        public const val USER_AGENT: String =
            "GRR-DriveLog/1.0 (+https://github.com/easternkite/grr-drive-log)"

        /** The style a provider uses when `--map-style` is not given. */
        public fun defaultStyleFor(provider: MapBackdropProvider): String = when (provider) {
            MapBackdropProvider.Carto -> DEFAULT_CARTO_STYLE
            MapBackdropProvider.Mapbox -> DEFAULT_MAPBOX_STYLE
        }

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
    /** Tile zoom, or `0` for a single Mapbox static image. */
    public val zoom: Int,
    /** Tiles stitched into the image, or `1` for a single static image. */
    public val tileCount: Int,
)

/** One provider request; the only seam to the network, so tests can run fully offline. */
public fun interface MapTileFetcher {
    /** Returns the bytes for [url] (a tile or a static image), or `null` when the request failed. */
    public fun fetch(url: String): ByteArray?
}

/** What the renderer needs from a backdrop provider, whichever service answers. */
public interface MapBackdropSource {
    /** Builds the card backdrop for [samples] at [widthPx] × [heightPx], or `null` to keep the grid. */
    public fun prepare(samples: List<DriveSample>, widthPx: Int, heightPx: Int): LoadedMapBackdrop?
}

/**
 * The CARTO tile loader; [prepare] dispatches on [MapBackdropConfig.provider] so either loader class
 * can carry either provider.
 *
 * Stitches CARTO raster tiles covering the route card's projected box into one card-sized PNG and
 * caches both the tiles and the composite on disk.
 *
 * The renderer calls [prepare] once per output, before the frame loop; frames only ever draw the
 * returned image. Every failure path (no key, request timeout, a provider placeholder tile, an
 * undecodable tile, an over-wide box) returns `null` with one log line, and the caller keeps the
 * grid card — network problems never break a render.
 */
public class CartoMapBackdropLoader(
    private val config: MapBackdropConfig,
    private val fetcher: MapTileFetcher,
    private val logger: (String) -> Unit = {},
) : MapBackdropSource {
    override fun prepare(samples: List<DriveSample>, widthPx: Int, heightPx: Int): LoadedMapBackdrop? =
        prepareMapBackdrop(config, fetcher, logger, samples, widthPx, heightPx)
}

/** The Mapbox Static Images loader; see [CartoMapBackdropLoader] for the shared contract. */
public class MapboxStaticBackdropLoader(
    private val config: MapBackdropConfig,
    private val fetcher: MapTileFetcher,
    private val logger: (String) -> Unit = {},
) : MapBackdropSource {
    override fun prepare(samples: List<DriveSample>, widthPx: Int, heightPx: Int): LoadedMapBackdrop? =
        prepareMapBackdrop(config, fetcher, logger, samples, widthPx, heightPx)
}

/** Shared entry point: project the route card's box, then ask the configured provider for it. */
internal fun prepareMapBackdrop(
    config: MapBackdropConfig,
    fetcher: MapTileFetcher,
    logger: (String) -> Unit,
    samples: List<DriveSample>,
    widthPx: Int,
    heightPx: Int,
): LoadedMapBackdrop? {
    if (widthPx <= 0 || heightPx <= 0) return null
    val projection = routeProjection(samples) ?: return null
    // The image covers exactly the area the route projection stretches over the card, so the track
    // lands on the roads instead of on a differently stretched copy of them.
    val box = projection.backdropBox()
    if (!(box.lonSpan > 0.0) || !(box.latSpan > 0.0)) return null
    return when (config.provider) {
        MapBackdropProvider.Carto -> prepareCarto(config, fetcher, logger, box, widthPx, heightPx)
        MapBackdropProvider.Mapbox -> prepareMapbox(config, fetcher, logger, box, widthPx, heightPx)
    }
}

private fun prepareCarto(
    config: MapBackdropConfig,
    fetcher: MapTileFetcher,
    logger: (String) -> Unit,
    box: GeoBox,
    widthPx: Int,
    heightPx: Int,
): LoadedMapBackdrop? {
    val cardPx = max(widthPx, heightPx)
    // @2x tiles already carry twice the detail of a 256 px tile, so one extra zoom level is the
    // "supersample 2" of the research spec; "1" fetches at the fit zoom itself.
    val extraZoom = if (config.supersample >= 2) 1 else 0
    val requestedZoom = config.zoom?.coerceIn(MIN_ZOOM, MAX_ZOOM)
    val zoom: Int
    val range: TileRange?
    if (requestedZoom != null) {
        // An explicit zoom is the caller's choice: keep it and fall back when it is too wide.
        zoom = requestedZoom
        range = tileRange(box, zoom, MAX_TILES)
    } else {
        // Automatic zoom: reduce it before giving up, so a supersampled box that overshoots
        // MAX_TILES still renders at the next level down instead of dropping to the grid.
        var candidate = (fitZoom(box, cardPx) + extraZoom).coerceIn(MIN_ZOOM, MAX_ZOOM)
        var fitted = tileRange(box, candidate, MAX_TILES)
        while (fitted == null && candidate > MIN_ZOOM) {
            candidate -= 1
            fitted = tileRange(box, candidate, MAX_TILES)
        }
        zoom = candidate
        range = fitted
    }
    val fittedRange = range ?: run {
        logger("map: route spans more than $MAX_TILES tiles at z$zoom -> grid fallback")
        return null
    }
    val cacheFile = compositeCacheFile(
        config = config,
        key = "z$zoom-${fittedRange.x0}-${fittedRange.y0}-${fittedRange.width}x${fittedRange.height}",
        box = box,
        widthPx = widthPx,
        heightPx = heightPx,
    )
    readComposite(cacheFile, widthPx, heightPx)?.let { cached ->
        logger("map: ${config.provider.name.lowercase(Locale.US)} ${config.resolvedStyle} z$zoom " +
            "${fittedRange.width}x${fittedRange.height} (composite cache)")
        return LoadedMapBackdrop(cached, fromCache = true, zoom = zoom, tileCount = 0)
    }
    if (config.apiKey.isNullOrBlank()) {
        logger("map: no API key (--map-key or $MAP_KEY_ENV) -> grid fallback")
        return null
    }

    val tiles = ArrayList<ByteArray>(fittedRange.count)
    val coordinates = ArrayList<Pair<Int, Int>>(fittedRange.count)
    val fromCache = BooleanArray(fittedRange.count)
    for (ty in fittedRange.y0..fittedRange.y1) {
        for (tx in fittedRange.x0..fittedRange.x1) {
            val tile = loadTile(config, fetcher, zoom, tx, ty) ?: run {
                logger("map: tile $zoom/$tx/$ty unavailable -> grid fallback")
                return null
            }
            fromCache[tiles.size] = tile.fromCache
            tiles += tile.bytes
            coordinates += tx to ty
        }
    }
    val placeholders = placeholderTileIndices(tiles)
    if (placeholders.isNotEmpty()) {
        // A provider placeholder (or a cached one) must not be stitched and must not stay on disk:
        // it would poison every later run that does carry a working key.
        placeholders.forEach { index ->
            if (fromCache[index]) {
                val (tx, ty) = coordinates[index]
                runCatching { Files.deleteIfExists(tileCacheFile(config, zoom, tx, ty)) }
            }
        }
        logger("map: provider returned placeholder tiles (API key required) -> grid fallback")
        return null
    }
    tiles.forEachIndexed { index, bytes ->
        if (!fromCache[index]) {
            val (tx, ty) = coordinates[index]
            cacheTile(config, zoom, tx, ty, bytes)
        }
    }
    val png = runCatching { stitch(box, zoom, fittedRange, tiles, widthPx, heightPx) }.getOrElse { error ->
        logger("map: could not stitch tiles (${error.message}) -> grid fallback")
        return null
    }
    writeCache(cacheFile, png)
    logger("map: carto ${config.resolvedStyle} z$zoom ${fittedRange.width}x${fittedRange.height} (fetched)")
    return LoadedMapBackdrop(png, fromCache = false, zoom = zoom, tileCount = tiles.size)
}

private fun prepareMapbox(
    config: MapBackdropConfig,
    fetcher: MapTileFetcher,
    logger: (String) -> Unit,
    box: GeoBox,
    widthPx: Int,
    heightPx: Int,
): LoadedMapBackdrop? {
    val style = config.resolvedStyle
    val (imageWidth, imageHeight) = mapboxImageSize(box)
    val cacheFile = compositeCacheFile(
        config = config,
        key = "static-${imageWidth}x$imageHeight",
        box = box,
        widthPx = widthPx,
        heightPx = heightPx,
    )
    readComposite(cacheFile, widthPx, heightPx)?.let { cached ->
        logger("map: mapbox $style ${imageWidth}x$imageHeight (composite cache)")
        return LoadedMapBackdrop(cached, fromCache = true, zoom = 0, tileCount = 0)
    }
    val apiKey = config.apiKey?.takeIf { it.isNotBlank() } ?: run {
        logger("map: no API key (--map-key or $MAP_KEY_ENV) -> grid fallback")
        return null
    }
    val url = mapboxStaticUrl(style, apiKey, box, imageWidth, imageHeight)
    val bytes = runCatching { fetcher.fetch(url) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: run {
        logger("map: mapbox request failed -> grid fallback")
        return null
    }
    val image = decodeImage(bytes) ?: run {
        // Mapbox answers an unauthorized or malformed request with a JSON error body.
        logger("map: mapbox response is not an image -> grid fallback")
        return null
    }
    val png = runCatching { scaleToPng(image, widthPx, heightPx) }.getOrElse { error ->
        logger("map: could not scale the mapbox image (${error.message}) -> grid fallback")
        return null
    }
    writeCache(cacheFile, png)
    logger("map: mapbox $style ${imageWidth}x$imageHeight (fetched)")
    return LoadedMapBackdrop(png, fromCache = false, zoom = 0, tileCount = 1)
}

private class LoadedTile(val bytes: ByteArray, val fromCache: Boolean)

/**
 * A tile from the disk cache or the provider, or `null` when neither yields a decodable 512 px
 * tile. A cache entry that does not decode (an interrupted write, a truncated download) is deleted
 * so the next run fetches it again instead of reading the same broken file forever.
 */
private fun loadTile(
    config: MapBackdropConfig,
    fetcher: MapTileFetcher,
    zoom: Int,
    x: Int,
    y: Int,
): LoadedTile? {
    val tileFile = tileCacheFile(config, zoom, x, y)
    if (Files.isRegularFile(tileFile)) {
        val cached = runCatching { Files.readAllBytes(tileFile) }.getOrNull()
        if (cached != null && isDecodableTile(cached)) return LoadedTile(cached, fromCache = true)
        runCatching { Files.deleteIfExists(tileFile) }
    }
    val fetched = runCatching { fetcher.fetch(tileUrl(config, zoom, x, y)) }.getOrNull()
        ?.takeIf { it.isNotEmpty() }
        ?: return null
    // Reject anything that is not an image before it can reach the tile cache.
    if (!isDecodableTile(fetched)) return null
    return LoadedTile(fetched, fromCache = false)
}

private fun cacheTile(config: MapBackdropConfig, zoom: Int, x: Int, y: Int, bytes: ByteArray) {
    writeCache(tileCacheFile(config, zoom, x, y), bytes)
}

private fun tileUrl(config: MapBackdropConfig, zoom: Int, x: Int, y: Int): String {
    val base = "https://basemaps.cartocdn.com/rastertiles/${config.resolvedStyle}/$zoom/$x/$y@2x.png"
    val key = config.apiKey?.takeIf { it.isNotBlank() } ?: return base
    return "$base?api_key=$key"
}

/** Mapbox Static Images URL for [box] at [width] × [height] CSS pixels, with @2x pixels. */
internal fun mapboxStaticUrl(
    style: String,
    apiKey: String,
    box: GeoBox,
    width: Int,
    height: Int,
): String {
    val styleId = if ('/' in style) style else "mapbox/$style"
    // The bbox has to be bracketed, and brackets are not legal path characters: percent-encode the
    // pair (Mapbox reads both forms) so the request survives a strict URL parser.
    val bbox = String.format(
        Locale.US,
        "%%5B%.6f,%.6f,%.6f,%.6f%%5D",
        box.minLon,
        box.minLat,
        box.maxLon,
        box.maxLat,
    )
    // logo/attribution are drawn by the HUD's own credit line ("© Mapbox © OpenStreetMap"), so the
    // request does not stamp them into the card; padding=0 keeps the bbox exactly filling the image.
    return "https://api.mapbox.com/styles/v1/$styleId/static/$bbox/${width}x$height@2x" +
        "?access_token=$apiKey&padding=0&logo=false&attribution=false"
}

/**
 * Image size for a Mapbox request: the box's Web Mercator aspect ratio, so the returned image covers
 * exactly [box] with no padding (a mismatch would let Mapbox letterbox and shift the map under the
 * route).
 */
internal fun mapboxImageSize(box: GeoBox, longestSidePx: Int = MAPBOX_IMAGE_PX): Pair<Int, Int> {
    val spanX = lonToWorldPixel(box.maxLon, 0) - lonToWorldPixel(box.minLon, 0)
    val spanY = latToWorldPixel(box.minLat, 0) - latToWorldPixel(box.maxLat, 0)
    if (!(spanX > 0.0) || !(spanY > 0.0)) return longestSidePx to longestSidePx
    val aspect = spanX / spanY
    val width: Int
    val height: Int
    if (aspect >= 1.0) {
        width = longestSidePx
        height = (longestSidePx / aspect).roundToInt()
    } else {
        width = (longestSidePx * aspect).roundToInt()
        height = longestSidePx
    }
    return width.coerceIn(1, MAX_MAPBOX_IMAGE_PX) to height.coerceIn(1, MAX_MAPBOX_IMAGE_PX)
}

private fun tileCacheFile(config: MapBackdropConfig, zoom: Int, x: Int, y: Int): Path =
    config.cacheDirectory.resolve(keySegment(config)).resolve("tiles").resolve(zoom.toString())
        .resolve(x.toString()).resolve("$y.png")

private fun compositeCacheFile(
    config: MapBackdropConfig,
    key: String,
    box: GeoBox,
    widthPx: Int,
    heightPx: Int,
): Path {
    val boxKey = String.format(
        Locale.US,
        "%.5f_%.5f_%.5f_%.5f",
        box.minLat,
        box.minLon,
        box.maxLat,
        box.maxLon,
    )
    return config.cacheDirectory.resolve(keySegment(config))
        .resolve("$key-${widthPx}x$heightPx-$boxKey.png")
}

/** Provider, style and a short key fingerprint, so switching either never reuses another's images. */
private fun keySegment(config: MapBackdropConfig): String {
    val key = config.apiKey.orEmpty()
    val fingerprint = if (key.isBlank()) "nokey" else Integer.toHexString(key.hashCode())
    val style = config.resolvedStyle.replace('/', '_').replace('\\', '_')
    return "${config.provider.name.lowercase(Locale.US)}-$style-$fingerprint"
}

/** Reads a cached composite only when it still decodes to the expected card size. */
private fun readComposite(target: Path, widthPx: Int, heightPx: Int): ByteArray? {
    if (!Files.isRegularFile(target)) return null
    val bytes = runCatching { Files.readAllBytes(target) }.getOrNull() ?: return null
    val image = decodeImage(bytes)
    if (image == null || image.width != widthPx || image.height != heightPx) {
        // A partial write (interrupted run, full disk) must not become a permanent cache hit.
        runCatching { Files.deleteIfExists(target) }
        return null
    }
    return bytes
}

/** Writes through a temporary file and an atomic move, so a partial file is never a cache entry. */
private fun writeCache(target: Path, bytes: ByteArray) {
    runCatching {
        Files.createDirectories(target.parent)
        val temp = Files.createTempFile(target.parent, target.fileName.toString(), ".part")
        try {
            Files.write(temp, bytes)
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(temp) }
        }
    }
}

/** Public helper so the CLI can decode a local `--map-image` without duplicating Skia handling. */
public fun decodeMapBitmap(pngBytes: ByteArray): ImageBitmap? = runCatching {
    Image.makeFromEncoded(pngBytes).toComposeImageBitmap()
}.getOrNull()

private fun decodeImage(bytes: ByteArray): BufferedImage? =
    runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull()

/** A provider tile is a 512 px square; anything else is an error page, not map imagery. */
private fun isDecodableTile(bytes: ByteArray): Boolean {
    val image = decodeImage(bytes) ?: return false
    return image.width == MAP_TILE_PX && image.height == MAP_TILE_PX
}

private fun scaleToPng(image: BufferedImage, widthPx: Int, heightPx: Int): ByteArray {
    val output = BufferedImage(widthPx, heightPx, BufferedImage.TYPE_INT_RGB)
    val graphics = output.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        graphics.drawImage(image, 0, 0, widthPx, heightPx, null)
    } finally {
        graphics.dispose()
    }
    return ByteArrayOutputStream().use { buffer ->
        ImageIO.write(output, "png", buffer)
        buffer.toByteArray()
    }
}

internal data class TileRange(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
    val width: Int get() = x1 - x0 + 1
    val height: Int get() = y1 - y0 + 1

    /** Tile count as a Long: the range alone can be tens of billions of tiles. */
    val countLong: Long get() = width.toLong() * height.toLong()

    /** Tile count, only valid once [countLong] has been checked against the limit. */
    val count: Int get() = width * height
}

internal const val MAP_TILE_PX: Int = 512
internal const val MIN_ZOOM: Int = 12
internal const val MAX_ZOOM: Int = 17
internal const val MAX_TILES: Int = 16
internal const val MAPBOX_IMAGE_PX: Int = 640
internal const val MAX_MAPBOX_IMAGE_PX: Int = 1280
internal const val PLACEHOLDER_MAX_BYTES: Int = 4_096
internal const val MAP_KEY_ENV: String = "GRR_MAP_KEY"

/**
 * Integer zoom at which the box fills [cardPx] pixels of a 256 px tile grid, using the longer of the
 * box's two spans (longitude scaled by `cos(meanLatitude)`) so a north-south drive fits as well as
 * an east-west one.
 */
internal fun fitZoom(bounds: GeoBox, cardPx: Int): Int {
    if (cardPx <= 0) return MIN_ZOOM
    val meanLat = bounds.meanLat * PI / 180.0
    val lonSpanDeg = bounds.lonSpan * cos(meanLat).coerceAtLeast(1e-6)
    val spanDeg = max(lonSpanDeg, bounds.latSpan)
    if (!spanDeg.isFinite() || spanDeg <= 0.0) return MIN_ZOOM
    val zoom = log2(360.0 * cardPx / (256.0 * spanDeg))
    if (!zoom.isFinite()) return MIN_ZOOM
    return zoom.roundToInt().coerceIn(MIN_ZOOM, MAX_ZOOM)
}

/**
 * Tile range covering [bounds] at [zoom], or `null` when it would need more than [maxTiles].
 *
 * The count is compared as a Long: `width * height` overflows an Int for a box that spans half the
 * world at z17 (73402 × 49444 wraps to a negative number and would slip past an Int guard).
 */
internal fun tileRange(bounds: GeoBox, zoom: Int, maxTiles: Int = MAX_TILES): TileRange? {
    val x0 = floor(lonToWorldPixel(bounds.minLon, zoom) / MAP_TILE_PX).toInt()
    val x1 = floor(lonToWorldPixel(bounds.maxLon, zoom) / MAP_TILE_PX).toInt()
    val y0 = floor(latToWorldPixel(bounds.maxLat, zoom) / MAP_TILE_PX).toInt()
    val y1 = floor(latToWorldPixel(bounds.minLat, zoom) / MAP_TILE_PX).toInt()
    val range = TileRange(x0 = x0, y0 = y0, x1 = x1, y1 = y1)
    if (range.width <= 0 || range.height <= 0) return null
    if (range.countLong > maxTiles.toLong()) return null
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

/**
 * Indices of provider placeholder tiles in [tiles], whether they came from the network or from an
 * earlier cache write.
 *
 * A prior render can cache real tiles and a later one receive placeholders for other coordinates;
 * those tiles are not all identical, so [isPlaceholderTileSet] would pass them. Any tiny payload
 * that repeats in the set is the watermark (real imagery for two different coordinates is never
 * byte-identical), and the caller rejects the whole preparation and drops the cached copies.
 */
internal fun placeholderTileIndices(tiles: List<ByteArray>): Set<Int> {
    if (tiles.isEmpty()) return emptySet()
    if (isPlaceholderTileSet(tiles)) return tiles.indices.toSet()
    val indices = mutableSetOf<Int>()
    for (index in tiles.indices) {
        val tile = tiles[index]
        if (tile.size > PLACEHOLDER_MAX_BYTES) continue
        for (other in tiles.indices) {
            if (other != index && tiles[other].contentEquals(tile)) {
                indices += index
                break
            }
        }
    }
    return indices
}

internal fun stitch(
    bounds: GeoBox,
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
                val tile = decodeImage(tiles[index])
                    ?: error("tile ${range.x0 + column}/${range.y0 + row} is not an image")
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

    return scaleToPng(sheet.getSubimage(cropX, cropY, cropW, cropH), widthPx, heightPx)
}

/** Default HTTP fetcher: plain `HttpURLConnection`, short timeouts, project User-Agent. */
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
