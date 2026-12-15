package tech.extrabox.exitmapwallpaper.map

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkTileFilterTest {

    private fun r(rgb: Int) = rgb shr 16 and 0xFF
    private fun g(rgb: Int) = rgb shr 8 and 0xFF
    private fun b(rgb: Int) = rgb and 0xFF
    private fun luma(rgb: Int) = 0.2126 * r(rgb) + 0.7152 * g(rgb) + 0.0722 * b(rgb)

    @Test
    fun `OSM land background becomes near black`() {
        val land = DarkTileFilter.apply(0xF2EFE9)
        assertTrue("land luma ${luma(land)}", luma(land) < 30)
    }

    @Test
    fun `OSM water stays blue and dark`() {
        val water = DarkTileFilter.apply(0xAAD3DF)
        assertTrue("water should be bluish: ${Integer.toHexString(water)}", b(water) > r(water))
        assertTrue("water luma ${luma(water)}", luma(water) < 70)
        assertTrue("water should read apart from land", luma(water) > luma(DarkTileFilter.apply(0xF2EFE9)) + 15)
    }

    @Test
    fun `dark label text becomes a muted blue-grey, not white`() {
        val text = DarkTileFilter.apply(0x000000)
        assertTrue("text should still read on near-black land, luma ${luma(text)}", luma(text) > 140)
        assertTrue("text should stay well short of app-label white, luma ${luma(text)}", luma(text) < 195)
        assertTrue("text should be tinted blue: ${Integer.toHexString(text)}", b(text) > g(text) && g(text) > r(text))
    }

    @Test
    fun `white road casing becomes dark and colours are muted`() {
        val motorway = DarkTileFilter.apply(0xE892A2) // OSM motorway pink
        val spread = maxOf(r(motorway), g(motorway), b(motorway)) - minOf(r(motorway), g(motorway), b(motorway))
        assertTrue("motorway should be desaturated, spread $spread", spread < 40)
    }

    @Test
    fun `concat with identity is a no-op`() {
        val identity = floatArrayOf(
            1f, 0f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
        assertArrayEquals(DarkTileFilter.MATRIX, DarkTileFilter.concat(identity, DarkTileFilter.MATRIX), 1e-5f)
        assertArrayEquals(DarkTileFilter.MATRIX, DarkTileFilter.concat(DarkTileFilter.MATRIX, identity), 1e-5f)
    }

    @Test
    fun `concat applies the right matrix first`() {
        val addTen = floatArrayOf(
            1f, 0f, 0f, 0f, 10f,
            0f, 1f, 0f, 0f, 10f,
            0f, 0f, 1f, 0f, 10f,
            0f, 0f, 0f, 1f, 0f,
        )
        val double = floatArrayOf(
            2f, 0f, 0f, 0f, 0f,
            0f, 2f, 0f, 0f, 0f,
            0f, 0f, 2f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
        // double ∘ addTen: (5 + 10) * 2 = 30, not 5 * 2 + 10 = 20.
        assertEquals(0x1E1E1E, DarkTileFilter.apply(0x050505, DarkTileFilter.concat(double, addTen)))
    }

    @Test
    fun `alpha passes through untouched`() {
        val m = DarkTileFilter.MATRIX
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 1f, 0f), m.copyOfRange(15, 20), 1e-6f)
    }
}
