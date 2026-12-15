package tech.extrabox.exitmapwallpaper.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapScrimTest {

    private fun luma(rgb: Int) =
        0.2126 * (rgb shr 16 and 0xFF) + 0.7152 * (rgb shr 8 and 0xFF) + 0.0722 * (rgb and 0xFF)

    /** An OSM place name after the dark filter and the overlay, at [fraction] of the screen height. */
    private fun labelLuma(fraction: Float) = luma(MapScrim.apply(DarkTileFilter.apply(0x000000), fraction))

    @Test
    fun `stops and alphas line up and run top to bottom`() {
        assertEquals(MapScrim.STOPS.size, MapScrim.ALPHAS.size)
        assertEquals(0f, MapScrim.STOPS.first())
        assertEquals(1f, MapScrim.STOPS.last())
        for (i in 1 until MapScrim.STOPS.size) assertTrue(MapScrim.STOPS[i] > MapScrim.STOPS[i - 1])
        MapScrim.ALPHAS.forEach { assertTrue(it in 0..255) }
    }

    @Test
    fun `colors are black at each alpha`() {
        MapScrim.colors().forEachIndexed { i, argb ->
            assertEquals(0, argb and 0x00FFFFFF)
            assertEquals(MapScrim.ALPHAS[i], argb ushr 24)
        }
    }

    @Test
    fun `alpha interpolates between stops and clamps outside them`() {
        assertEquals(MapScrim.ALPHAS[0], MapScrim.alphaAt(-1f))
        assertEquals(MapScrim.ALPHAS.last(), MapScrim.alphaAt(2f))
        MapScrim.STOPS.forEachIndexed { i, stop -> assertEquals(MapScrim.ALPHAS[i], MapScrim.alphaAt(stop)) }
        val mid = (MapScrim.STOPS[4] + MapScrim.STOPS[5]) / 2
        assertEquals((MapScrim.ALPHAS[4] + MapScrim.ALPHAS[5]) / 2.0, MapScrim.alphaAt(mid).toDouble(), 1.0)
    }

    @Test
    fun `lightest around the pin, heaviest behind the app grid and dock`() {
        val pin = MapScrim.alphaAt(0.5f)
        assertTrue("status bar darker than the pin", MapScrim.alphaAt(0.02f) > pin)
        assertTrue("app grid darker than the pin", MapScrim.alphaAt(0.75f) > pin)
        assertTrue("dock is the darkest", MapScrim.alphaAt(0.95f) >= (0..100).maxOf { MapScrim.alphaAt(it / 100f) } - 10)
    }

    @Test
    fun `place names stay readable near the pin but quiet`() {
        val luma = labelLuma(0.5f)
        assertTrue("readable near the pin, luma $luma", luma > 80)
        assertTrue("well below app-label white, luma $luma", luma < 130)
    }

    @Test
    fun `place names all but vanish behind the dock and status bar`() {
        assertTrue("behind the dock, luma ${labelLuma(0.93f)}", labelLuma(0.93f) < 50)
        assertTrue("behind the status bar, luma ${labelLuma(0.01f)}", labelLuma(0.01f) < 60)
    }

    @Test
    fun `land stays near black and water stays apart from it under the overlay`() {
        val land = MapScrim.apply(DarkTileFilter.apply(0xF2EFE9), 0.5f)
        val water = MapScrim.apply(DarkTileFilter.apply(0xAAD3DF), 0.5f)
        assertTrue("land luma ${luma(land)}", luma(land) < 15)
        assertTrue("water should read apart from land", luma(water) > luma(land) + 8)
    }
}
