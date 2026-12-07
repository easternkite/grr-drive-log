package com.easternkite.grrdrivelog.overlay.render

import androidx.compose.ui.graphics.ImageBitmap
import com.easternkite.grrdrivelog.core.DriveSample
import com.easternkite.grrdrivelog.overlay.FollowMapDefaults
import com.easternkite.grrdrivelog.overlay.GeoBox
import com.easternkite.grrdrivelog.overlay.MapTileImage
import com.easternkite.grrdrivelog.overlay.MapTileSource
import com.easternkite.grrdrivelog.overlay.bestCoveringIndex
import com.easternkite.grrdrivelog.overlay.mercatorLatitude
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln

/** CSS pixels one camera cell spans; the fetch grid steps by this much, so neighbours overlap. */
internal const val FOLLOW_CELL_CSS_PX: Double = 256.0

/** Static image edge in CSS pixels — 1280 x 1280 device pixels at the API's @2x. */
internal const val FOLLOW_IMAGE_CSS_PX: Int = 640

/** Ceiling on one session's tiles, so a very long drive cannot drain the monthly allowance. */
internal const val MAX_FOLLOW_TILES: Int = 128

/**
 * CSS pixels between the image centre and the furthest card edge it must still cover: half the
 * image (320) minus half a cell (128). A wider card view needs a lower tile zoom.
 */
internal const val FOLLOW_IMAGE_MARGIN_CSS_PX: Double =
    FOLLOW_IMAGE_CSS_PX / 2.0 - FOLLOW_CELL_CSS_PX / 2.0

/** Web Mercator's equatorial circumference in metres. */
private const val EQUATOR_METERS: Double = 40_075_016.686

/** Cell grid a follow tile belongs to; the disk cache and the logs name it. */
internal data class FollowCell(val zoom: Int, val cellX: Int, val cellY: Int)

/** One prepared follow tile: its cell, its geographic box, and its encoded image. */
internal class FollowTileRef(
    val cell: FollowCell,
    val box: GeoBox,
    val pngBytes: ByteArray,
)

/**
 * The tiles a follow-camera render may use, fetched once before the frame loop and kept encoded.
 *
 * The card asks [LazyFollowMapTiles] for the tile under the car on every frame; that is a memory
 * lookup plus, at a cell boundary, one decode — never a provider request. The API is billed per
 * tile, and each tile is requested at most once per session (the disk cache answers the next run),
 * so the monthly allowance survives a full-length clip.
 */
public class FollowMapBackdrop internal constructor(
    internal val tiles: List<FollowTileRef>,
    public val zoom: Int,
    public val fetchedTiles: Int,
    public val cachedTiles: Int,
    public val viewWidthMeters: Double = FollowMapDefaults.VIEW_WIDTH_METERS,
) {
    /** The per-frame source the HUD card draws from. */
    public fun tileSource(): MapTileSource = LazyFollowMapTiles(tiles)
}

/**
 * Decodes a tile only when the car enters it and keeps the last few, so a 25-minute render holds a
 * couple of megabytes of pixels rather than one decoded image per tile.
 */
private class LazyFollowMapTiles(private val tiles: List<FollowTileRef>) : MapTileSource {
    private val boxes: List<GeoBox> = tiles.map { it.box }
    private val decoded = LinkedHashMap<FollowCell, MapTileImage>()

    override fun tileAt(view: GeoBox): MapTileImage? {
        val index = boxes.bestCoveringIndex(view) ?: return null
        val ref = tiles[index]
        decoded[ref.cell]?.let { cached ->
            // Refresh recency.
            decoded.remove(ref.cell)
            decoded[ref.cell] = cached
            return cached
        }
        val image = decodeMapBitmap(ref.pngBytes) ?: return null
        val tile = MapTileImage(image, ref.box)
        decoded[ref.cell] = tile
        while (decoded.size > KEEP_DECODED_TILES) {
            val oldest = decoded.keys.first()
            decoded.remove(oldest)
        }
        return tile
    }

    private companion object {
        const val KEEP_DECODED_TILES: Int = 3
    }
}

/**
 * Fetches the follow-camera tiles covering [samples] — normally the render window, or the instant
 * around a still preview — and caches each one on disk under the map cache.
 *
 * Every tile is a single Mapbox Static Images request (`dark-v11` by default) of 640 x 640 CSS
 * pixels at @2x, centred on its camera cell: 1.2 km of map at zoom 15, which holds street and
 * district labels at their designed size for the card's 400 m window and still reaches past the
 * card wherever the car sits in its cell. Returns `null` when there is no key, no usable sample, or no tile could be obtained — the
 * caller then keeps the plain card rather than failing the render.
 */
public fun prepareFollowMapBackdrop(
    config: MapBackdropConfig,
    fetcher: MapTileFetcher,
    logger: (String) -> Unit,
    samples: List<DriveSample>,
    viewWidthMeters: Double = FollowMapDefaults.VIEW_WIDTH_METERS,
): FollowMapBackdrop? {
    if (config.provider != MapBackdropProvider.Mapbox) {
        logger("map: follow camera needs --map-backdrop mapbox -> grid fallback")
        return null
    }
    val apiKey = config.apiKey?.takeIf { it.isNotBlank() } ?: run {
        logger("map: no API key (--map-key or $MAP_KEY_ENV) -> grid fallback")
        return null
    }
    val usable = samples.filter { it.lat.isFinite() && it.lon.isFinite() }
    if (usable.isEmpty()) return null

    val zoom = (config.zoom ?: FollowMapDefaults.TILE_ZOOM).let { requested ->
        val cap = maxFollowZoom(usable.first().lat, viewWidthMeters).coerceAtLeast(MIN_ZOOM)
        val effective = requested.coerceIn(MIN_ZOOM, minOf(MAX_ZOOM, cap))
        if (effective != requested) {
            logger(
                "map: z$requested would leave a ${viewWidthMeters.toInt()} m card uncovered at a " +
                    "cell corner; using z$effective",
            )
        }
        effective
    }
    val allCells = LinkedHashSet<FollowCell>()
    for (sample in usable) {
        allCells += cellOf(sample.lat, sample.lon, zoom)
    }
    val cells = if (allCells.size > MAX_FOLLOW_TILES) {
        logger(
            "map: follow camera capped at $MAX_FOLLOW_TILES of ${allCells.size} tiles for this " +
                "render (the road past the cap keeps the plain card)",
        )
        allCells.take(MAX_FOLLOW_TILES)
    } else {
        allCells.toList()
    }

    val style = config.resolvedStyle
    val tiles = ArrayList<FollowTileRef>(cells.size)
    var fetched = 0
    var cached = 0
    for (cell in cells) {
        val box = cellBox(cell)
        val cacheFile = followCacheFile(config, cell)
        val cachedBytes = readCachedTile(cacheFile)
        if (cachedBytes != null) {
            tiles += FollowTileRef(cell, box, cachedBytes)
            cached += 1
            continue
        }
        val url = mapboxStaticUrl(style, apiKey, box, FOLLOW_IMAGE_CSS_PX, FOLLOW_IMAGE_CSS_PX)
        val bytes = runCatching { fetcher.fetch(url) }.getOrNull()?.takeIf { it.isNotEmpty() }
        if (bytes == null || decodeMapBitmap(bytes) == null) {
            // A failed or unauthorised request (Mapbox answers with JSON) is not cached: the next
            // run retries it, and this render simply has no map for that stretch.
            logger(
                "map: follow tile z${cell.zoom}/${cell.cellX}/${cell.cellY} unavailable " +
                    "-> plain card there",
            )
            continue
        }
        writeCache(cacheFile, bytes)
        tiles += FollowTileRef(cell, box, bytes)
        fetched += 1
    }
    if (tiles.isEmpty()) {
        logger("map: no follow tile could be fetched -> grid fallback")
        return null
    }
    logger(
        String.format(
            Locale.US,
            "map: mapbox %s follow z%d %d tile(s) (%d fetched, %d cached), %.0f m card",
            style,
            zoom,
            tiles.size,
            fetched,
            cached,
            viewWidthMeters,
        ),
    )
    return FollowMapBackdrop(
        tiles = tiles,
        zoom = zoom,
        fetchedTiles = fetched,
        cachedTiles = cached,
        viewWidthMeters = viewWidthMeters,
    )
}

/**
 * The highest tile zoom at which a [viewWidthMeters] card still falls entirely inside one fetched
 * image, wherever the car sits in its cell.
 *
 * A zoom level doubles the pixels per metre, so a view that fits at z15 can outgrow the image's
 * margin at z16; the loader lowers the zoom instead of rendering a card with a corner of plain
 * fill.
 */
internal fun maxFollowZoom(lat: Double, viewWidthMeters: Double): Int {
    if (!viewWidthMeters.isFinite() || viewWidthMeters <= 0.0) return MAX_ZOOM
    val metresPerCssPixelAtZoom0 = EQUATOR_METERS * cos(lat.coerceIn(-85.0, 85.0) * PI / 180.0) / MAP_TILE_PX
    val allowed = (viewWidthMeters / 2.0) / FOLLOW_IMAGE_MARGIN_CSS_PX
    if (allowed <= 0.0) return MAX_ZOOM
    val zoom = ln(metresPerCssPixelAtZoom0 / allowed) / ln(2.0)
    return floor(zoom).toInt()
}

/** The camera cell a fix lands in: a Web Mercator square of [FOLLOW_CELL_CSS_PX] at [zoom]. */
internal fun cellOf(lat: Double, lon: Double, zoom: Int): FollowCell {
    val world = worldCssPixels(zoom)
    val x = (lon + 180.0) / 360.0 * world
    val y = (1.0 - mercatorNorm(lat)) / 2.0 * world
    return FollowCell(
        zoom = zoom,
        cellX = floor(x / FOLLOW_CELL_CSS_PX).toInt(),
        cellY = floor(y / FOLLOW_CELL_CSS_PX).toInt(),
    )
}

/**
 * The geographic box of one requested image: [FOLLOW_IMAGE_CSS_PX] centred on the cell, so the
 * image reaches [FOLLOW_CELL_CSS_PX] beyond the cell centre in every direction — more than the
 * half-diagonal of a cell (181 px) plus the card's half-width at 400 m (about 105 px at zoom 15).
 */
internal fun cellBox(cell: FollowCell): GeoBox {
    val world = worldCssPixels(cell.zoom)
    val centerX = (cell.cellX + 0.5) * FOLLOW_CELL_CSS_PX
    val centerY = (cell.cellY + 0.5) * FOLLOW_CELL_CSS_PX
    val half = FOLLOW_IMAGE_CSS_PX / 2.0
    return GeoBox(
        minLat = pixelYToLat((centerY + half) / world),
        maxLat = pixelYToLat((centerY - half) / world),
        minLon = (centerX - half) / world * 360.0 - 180.0,
        maxLon = (centerX + half) / world * 360.0 - 180.0,
    )
}

private fun worldCssPixels(zoom: Int): Double = MAP_TILE_PX.toDouble() * (1 shl zoom)

/** Web Mercator y, normalised to `0..1` from the north edge (the tile grid's own units). */
private fun mercatorNorm(lat: Double): Double {
    val clamped = lat.coerceIn(-85.05112878, 85.05112878) * PI / 180.0
    return ln(kotlin.math.tan(clamped) + 1.0 / kotlin.math.cos(clamped)) / PI
}

private fun pixelYToLat(normalised: Double): Double = mercatorLatitude((1.0 - 2.0 * normalised) * PI)

private fun followCacheFile(config: MapBackdropConfig, cell: FollowCell): Path =
    config.cacheDirectory.resolve(keySegment(config)).resolve("follow")
        .resolve(cell.zoom.toString())
        .resolve(cell.cellX.toString())
        .resolve("${cell.cellY}.png")

/**
 * A cached tile only counts when it still decodes to the requested @2x size; a truncated download
 * is deleted so the next run fetches it again instead of drawing half a map forever.
 */
private fun readCachedTile(target: Path): ByteArray? {
    if (!Files.isRegularFile(target)) return null
    val bytes = runCatching { Files.readAllBytes(target) }.getOrNull() ?: return null
    val image: ImageBitmap = decodeMapBitmap(bytes) ?: run {
        runCatching { Files.deleteIfExists(target) }
        return null
    }
    if (image.width != FOLLOW_IMAGE_CSS_PX * 2 || image.height != FOLLOW_IMAGE_CSS_PX * 2) {
        runCatching { Files.deleteIfExists(target) }
        return null
    }
    return bytes
}
