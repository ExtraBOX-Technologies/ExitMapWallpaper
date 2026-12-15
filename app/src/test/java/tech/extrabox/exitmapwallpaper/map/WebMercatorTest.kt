package tech.extrabox.exitmapwallpaper.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebMercatorTest {

    private val eps = 1e-3

    @Test
    fun nullIsland_zoom0_isCentreOfTheOnlyTile() {
        val p = WebMercator.project(0.0, 0.0, 0)
        assertEquals(0, p.tileX)
        assertEquals(0, p.tileY)
        assertEquals(128.0, p.pixelX, eps)
        assertEquals(128.0, p.pixelY, eps)
    }

    @Test
    fun nullIsland_sitsOnTheCornerOfTheCentreTiles() {
        for (zoom in 1..11) {
            val p = WebMercator.project(0.0, 0.0, zoom)
            val half = 1 shl (zoom - 1)
            assertEquals("tileX at z$zoom", half, p.tileX)
            assertEquals("tileY at z$zoom", half, p.tileY)
            assertEquals(0.0, p.pixelX, eps)
            assertEquals(0.0, p.pixelY, eps)
        }
    }

    @Test
    fun london_zoom10_matchesOsmTile() {
        // tile.openstreetmap.org/10/511/340.png covers central London.
        val p = WebMercator.project(51.5074, -0.1278, 10)
        assertEquals(511, p.tileX)
        assertEquals(340, p.tileY)
        assertEquals(511.636480, p.worldX, 1e-5)
        assertEquals(340.506135, p.worldY, 1e-5)
        assertEquals(162.939, p.pixelX, eps)
        assertEquals(129.571, p.pixelY, eps)
    }

    @Test
    fun singapore_zoom10() {
        val p = WebMercator.project(1.3521, 103.8198, 10)
        assertEquals(807, p.tileX)
        assertEquals(508, p.tileY)
        assertEquals(79.271, p.pixelX, eps)
        assertEquals(39.339, p.pixelY, eps)
    }

    @Test
    fun portLouisMauritius_zoom8_southernAndEasternHemisphere() {
        val p = WebMercator.project(-20.1609, 57.5012, 8)
        assertEquals(168, p.tileX)
        assertEquals(142, p.tileY)
        assertEquals(227.774, p.pixelX, eps)
        assertEquals(164.349, p.pixelY, eps)
    }

    @Test
    fun mauritius_zoom6() {
        val p = WebMercator.project(-20.348404, 57.552152, 6)
        assertEquals(42, p.tileX)
        assertEquals(35, p.tileY)
        assertEquals(59.262, p.pixelX, eps)
        assertEquals(178.183, p.pixelY, eps)
    }

    @Test
    fun pixelOffsetsAlwaysInsideTile() {
        val points = listOf(0.0 to 0.0, 51.5 to -0.12, -33.86 to 151.2, 64.1 to -21.9, -54.8 to -68.3, 89.0 to 179.99)
        for ((lat, lon) in points) for (zoom in 4..11) {
            val p = WebMercator.project(lat, lon, zoom)
            assertTrue("pixelX $lat,$lon z$zoom", p.pixelX >= 0.0 && p.pixelX < 256.0)
            assertTrue("pixelY $lat,$lon z$zoom", p.pixelY >= 0.0 && p.pixelY < 256.0)
            val n = WebMercator.tileCount(zoom)
            assertTrue(p.tileX in 0 until n)
            assertTrue(p.tileY in 0 until n)
        }
    }

    @Test
    fun antimeridian_wrapsTo180West() {
        val east = WebMercator.project(10.0, 180.0, 5)
        val west = WebMercator.project(10.0, -180.0, 5)
        assertEquals(west.worldX, east.worldX, 1e-9)
        assertEquals(0, east.tileX)
    }

    @Test
    fun polesClampIntoTheWorld() {
        val north = WebMercator.project(90.0, 0.0, 4)
        val south = WebMercator.project(-90.0, 0.0, 4)
        assertEquals(0, north.tileY)
        assertEquals(15, south.tileY)
    }

    @Test
    fun inverseRoundTrips() {
        for (zoom in listOf(4, 6, 11)) {
            for ((lat, lon) in listOf(51.5074 to -0.1278, 1.3521 to 103.8198, -20.1609 to 57.5012)) {
                val p = WebMercator.project(lat, lon, zoom)
                assertEquals(lat, WebMercator.worldYToLat(p.worldY, zoom), 1e-9)
                assertEquals(lon, WebMercator.worldXToLon(p.worldX, zoom), 1e-9)
            }
        }
    }

    @Test
    fun wrapTileX_handlesNegativeAndOverflow() {
        assertEquals(15, WebMercator.wrapTileX(-1, 4))
        assertEquals(0, WebMercator.wrapTileX(16, 4))
        assertEquals(7, WebMercator.wrapTileX(7, 4))
    }
}
