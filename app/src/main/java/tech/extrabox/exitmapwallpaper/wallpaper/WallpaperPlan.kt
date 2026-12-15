package tech.extrabox.exitmapwallpaper.wallpaper

import tech.extrabox.exitmapwallpaper.data.WallpaperTarget

/** One image to put on screen: which screens it goes to, and whether it carries the info card. */
data class WallpaperImage(val screens: WallpaperTarget, val withCard: Boolean)

object WallpaperPlan {

    /**
     * The images one update applies, in order.
     *
     * The lock screen is what shows the moment the screen turns on, so it keeps the card. With both screens
     * selected, the home screen gets its own copy without the card: launcher widgets (clocks, weather) sit
     * in the same spot and would draw over it. When only one screen is selected, the card goes there.
     *
     * Images with the card come first, since they're the ones the user needs to see soonest.
     */
    fun images(target: WallpaperTarget, showCard: Boolean): List<WallpaperImage> = when {
        !showCard -> listOf(WallpaperImage(target, withCard = false))
        target == WallpaperTarget.BOTH -> listOf(
            WallpaperImage(WallpaperTarget.LOCK_ONLY, withCard = true),
            WallpaperImage(WallpaperTarget.HOME_ONLY, withCard = false),
        )
        else -> listOf(WallpaperImage(target, withCard = true))
    }
}
