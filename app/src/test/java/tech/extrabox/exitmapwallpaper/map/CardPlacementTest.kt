package tech.extrabox.exitmapwallpaper.map

import org.junit.Assert.assertTrue
import org.junit.Test

class CardPlacementTest {

    /** Panel heights in pixels and densities, from a 16:9 720p phone up to a tall 1440p one. */
    private val screens = listOf(
        1280 to 2.0f, // 640 dp tall, the shortest phones still around
        1920 to 2.625f,
        2400 to 2.625f,
        2424 to 2.625f,
        2992 to 3.5f,
        3120 to 3.5f,
    )

    /** The card's height with its usual three lines (padding, two 15sp lines, one 12sp line, gaps). */
    private val cardHeightDp = 82f

    @Test
    fun `the card starts below the pin's halo`() {
        for ((height, density) in screens) {
            val pinY = height / 2f
            val top = CardPlacement.top(pinY, density)
            assertTrue("$height px: top $top vs halo ${pinY + CardPlacement.PIN_HALO_DP * density}",
                top > pinY + CardPlacement.PIN_HALO_DP * density)
        }
    }

    @Test
    fun `the card ends well above the lock-screen unlock icon and shortcuts`() {
        for ((height, density) in screens) {
            val bottom = CardPlacement.top(height / 2f, density) + cardHeightDp * density
            assertTrue("$height px: card ends at ${bottom / height} of the height", bottom < height * 0.75f)
        }
    }

    @Test
    fun `the card stays below where the lock screen stacks its first notification`() {
        // AOSP lock screens put the clock and the first notification in roughly the top 35% of the screen.
        for ((height, density) in screens) {
            assertTrue("$height px", CardPlacement.top(height / 2f, density) > height * 0.5f)
        }
    }
}
