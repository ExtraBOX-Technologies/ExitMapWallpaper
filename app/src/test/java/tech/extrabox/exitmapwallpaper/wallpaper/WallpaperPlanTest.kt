package tech.extrabox.exitmapwallpaper.wallpaper

import org.junit.Assert.assertEquals
import org.junit.Test
import tech.extrabox.exitmapwallpaper.data.WallpaperTarget.BOTH
import tech.extrabox.exitmapwallpaper.data.WallpaperTarget.HOME_ONLY
import tech.extrabox.exitmapwallpaper.data.WallpaperTarget.LOCK_ONLY

class WallpaperPlanTest {

    @Test
    fun `both screens with the card - lock gets the card first, home gets the map alone`() {
        assertEquals(
            listOf(WallpaperImage(LOCK_ONLY, withCard = true), WallpaperImage(HOME_ONLY, withCard = false)),
            WallpaperPlan.images(BOTH, showCard = true),
        )
    }

    @Test
    fun `both screens without the card is one image for both`() {
        assertEquals(listOf(WallpaperImage(BOTH, withCard = false)), WallpaperPlan.images(BOTH, showCard = false))
    }

    @Test
    fun `a single screen gets the card when it is on`() {
        assertEquals(listOf(WallpaperImage(LOCK_ONLY, withCard = true)), WallpaperPlan.images(LOCK_ONLY, showCard = true))
        assertEquals(listOf(WallpaperImage(HOME_ONLY, withCard = true)), WallpaperPlan.images(HOME_ONLY, showCard = true))
    }

    @Test
    fun `a single screen without the card`() {
        assertEquals(listOf(WallpaperImage(LOCK_ONLY, withCard = false)), WallpaperPlan.images(LOCK_ONLY, showCard = false))
        assertEquals(listOf(WallpaperImage(HOME_ONLY, withCard = false)), WallpaperPlan.images(HOME_ONLY, showCard = false))
    }

    @Test
    fun `every plan covers exactly the selected screens, each once`() {
        for (target in listOf(BOTH, LOCK_ONLY, HOME_ONLY)) {
            for (card in listOf(true, false)) {
                val flags = WallpaperPlan.images(target, card).map { WallpaperApplier.flagsFor(it.screens) }
                assertEquals("$target/$card overlaps", flags.sum(), flags.reduce { a, b -> a or b })
                assertEquals("$target/$card coverage", WallpaperApplier.flagsFor(target), flags.reduce { a, b -> a or b })
            }
        }
    }
}
