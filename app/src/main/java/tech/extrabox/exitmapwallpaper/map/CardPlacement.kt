package tech.extrabox.exitmapwallpaper.map

/**
 * Where the info card goes: just below the pin.
 *
 * The lock screen stacks notifications directly under its clock, so a card up there is hidden as soon
 * as one notification arrives, which is exactly when the exit details matter. Below the pin it stays clear
 * of a few notifications and keeps the card next to the place it describes.
 *
 * Kept free of Android types so the geometry is unit-testable on the JVM.
 */
object CardPlacement {

    /** Radius of the pin's outer halo, in dp. */
    const val PIN_HALO_DP = 40f

    /** Space between the halo and the top of the card, in dp. */
    const val GAP_DP = 14f

    /** Top edge of the card, in pixels, for a pin centred at [pinY]. */
    fun top(pinY: Float, density: Float): Float = pinY + (PIN_HALO_DP + GAP_DP) * density
}
