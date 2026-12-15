package tech.extrabox.exitmapwallpaper.map

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Web Mercator ("slippy map") math, as used by OpenStreetMap and most raster tile servers.
 *
 * "World" coordinates are fractional tile units at a zoom level: x in [0, 2^z), y in [0, 2^z).
 * The integer part is the tile index and the fractional part × 256 is the pixel inside that tile.
 */
object WebMercator {
    const val TILE_SIZE = 256

    /** Latitude where Web Mercator's square world ends (atan(sinh(π))). */
    const val MAX_LATITUDE = 85.0511287798066

    data class TilePosition(val zoom: Int, val worldX: Double, val worldY: Double) {
        val tileX: Int get() = floor(worldX).toInt()
        val tileY: Int get() = floor(worldY).toInt()

        /** Pixel offset of the point inside tile ([tileX], [tileY]), each in [0, 256). */
        val pixelX: Double get() = (worldX - floor(worldX)) * TILE_SIZE
        val pixelY: Double get() = (worldY - floor(worldY)) * TILE_SIZE
    }

    fun tileCount(zoom: Int): Int {
        require(zoom in 0..30) { "zoom out of range: $zoom" }
        return 1 shl zoom
    }

    /** Fractional tile X, wrapped into [0, 2^z) so that longitude 180 maps onto -180. */
    fun lonToWorldX(longitude: Double, zoom: Int): Double {
        val n = tileCount(zoom).toDouble()
        val x = (longitude + 180.0) / 360.0 * n
        return x - n * floor(x / n)
    }

    /** Fractional tile Y, with latitude clamped to ±[MAX_LATITUDE] and the result kept inside [0, 2^z). */
    fun latToWorldY(latitude: Double, zoom: Int): Double {
        val n = tileCount(zoom).toDouble()
        val rad = Math.toRadians(latitude.coerceIn(-MAX_LATITUDE, MAX_LATITUDE))
        val y = (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * n
        return y.coerceIn(0.0, Math.nextDown(n))
    }

    fun project(latitude: Double, longitude: Double, zoom: Int): TilePosition =
        TilePosition(zoom, lonToWorldX(longitude, zoom), latToWorldY(latitude, zoom))

    /** Inverse of [lonToWorldX]. */
    fun worldXToLon(worldX: Double, zoom: Int): Double = worldX / tileCount(zoom) * 360.0 - 180.0

    /** Inverse of [latToWorldY]. */
    fun worldYToLat(worldY: Double, zoom: Int): Double {
        val n = PI - 2.0 * PI * worldY / tileCount(zoom)
        return Math.toDegrees(atan(sinh(n)))
    }

    /** Tile X index wrapped around the antimeridian. */
    fun wrapTileX(tileX: Int, zoom: Int): Int = Math.floorMod(tileX, tileCount(zoom))
}

/** One tile placed on the output canvas. [left]/[top]/[size] are output pixels. */
data class PlacedTile(
    val zoom: Int,
    val x: Int,
    val y: Int,
    val left: Double,
    val top: Double,
    val size: Double,
)

/** Where every tile goes on a [width]×[height] canvas so that the exit coordinate lands at the centre. */
data class TileGridPlan(
    val width: Int,
    val height: Int,
    val focusX: Double,
    val focusY: Double,
    /** Output pixels per 256-px tile pixel. */
    val scale: Double,
    val position: WebMercator.TilePosition,
    /** Tiles that exist (Y within the world); X already wrapped. */
    val tiles: List<PlacedTile>,
) {
    val tileSizePx: Double get() = WebMercator.TILE_SIZE * scale
}

object TileGridPlanner {
    const val COLUMNS = 3
    const val ROWS = 5

    /**
     * Lays out a [COLUMNS]×[ROWS] grid centred on the tile that contains ([latitude], [longitude]).
     *
     * The scale is the smallest that still guarantees full coverage wherever the point falls inside its
     * centre tile: one full tile must reach each horizontal edge (W/2 ≤ 256·s) and two full tiles each
     * vertical edge (H/2 ≤ 512·s).
     */
    fun plan(latitude: Double, longitude: Double, zoom: Int, width: Int, height: Int): TileGridPlan {
        require(width > 0 && height > 0) { "invalid canvas ${width}x$height" }
        val position = WebMercator.project(latitude, longitude, zoom)
        val halfCols = COLUMNS / 2
        val halfRows = ROWS / 2
        val scale = max(
            width / (2.0 * halfCols * WebMercator.TILE_SIZE),
            height / (2.0 * halfRows * WebMercator.TILE_SIZE),
        )
        val tilePx = WebMercator.TILE_SIZE * scale
        val focusX = width / 2.0
        val focusY = height / 2.0
        val n = WebMercator.tileCount(zoom)
        val tiles = buildList {
            for (dy in -halfRows..halfRows) {
                val ty = position.tileY + dy
                if (ty !in 0 until n) continue
                for (dx in -halfCols..halfCols) {
                    val tx = position.tileX + dx
                    add(
                        PlacedTile(
                            zoom = zoom,
                            x = WebMercator.wrapTileX(tx, zoom),
                            y = ty,
                            left = focusX + (tx - position.worldX) * tilePx,
                            top = focusY + (ty - position.worldY) * tilePx,
                            size = tilePx,
                        ),
                    )
                }
            }
        }
        return TileGridPlan(width, height, focusX, focusY, scale, position, tiles)
    }
}
