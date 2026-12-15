package tech.extrabox.exitmapwallpaper.map

/**
 * The black overlay between the map and everything on top of it: the pin, the info card, and the
 * launcher's own icons, labels and widgets. Without it the map's place names are about as bright and as
 * large as app labels, so the two read as one layer.
 *
 * A vertical profile, top to bottom: heavy behind the status bar, lighter through the middle where the pin
 * sits, and heaviest over the bottom of the screen, where the app grid and dock usually are.
 *
 * Kept free of Android types so the profile is unit-testable on the JVM.
 */
object MapScrim {

    /** Positions down the screen, 0 = top, 1 = bottom. */
    val STOPS = floatArrayOf(0f, 0.14f, 0.40f, 0.56f, 0.68f, 1f)

    /** Black overlay opacity (0..255) at each of [STOPS]. */
    val ALPHAS = intArrayOf(0xB3, 0x80, 0x59, 0x59, 0xB3, 0xD1)

    /** ARGB colours for a vertical LinearGradient over [STOPS]. */
    fun colors(): IntArray = IntArray(ALPHAS.size) { ALPHAS[it] shl 24 }

    /** Overlay opacity (0..255) at [fraction] of the screen height, interpolated as the gradient draws it. */
    fun alphaAt(fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        for (i in 1 until STOPS.size) {
            if (f <= STOPS[i]) {
                val t = (f - STOPS[i - 1]) / (STOPS[i] - STOPS[i - 1])
                return Math.round(ALPHAS[i - 1] + t * (ALPHAS[i] - ALPHAS[i - 1]))
            }
        }
        return ALPHAS.last()
    }

    /** What the overlay does to one opaque 0xRRGGBB colour at [fraction] of the screen height. */
    fun apply(rgb: Int, fraction: Float): Int {
        val keep = 1f - alphaAt(fraction) / 255f
        fun channel(shift: Int) = Math.round((rgb shr shift and 0xFF) * keep)
        return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
