package tech.extrabox.exitmapwallpaper.map

/**
 * Turns standard (light) OpenStreetMap tiles into a dark map on the device.
 *
 * Pipeline: invert → rotate hue 180° (puts water back to blue and parks green/pink near their
 * original hues) → mostly desaturate → dim with a cool tint. Land ends up near-black, water slate-blue,
 * roads faint lines, and dark label text becomes a muted blue-grey: readable, but clearly map rather than
 * the white text of app labels. [MapScrim] then dims all of it further under the launcher's icons.
 *
 * Matrices are 4×5 row-major in [android.graphics.ColorMatrix]'s convention (offsets in 0..255), kept
 * as plain FloatArrays so the maths is unit-testable on the JVM.
 */
object DarkTileFilter {

    val MATRIX: FloatArray = concat(
        scaleOffset(red = 0.60f, green = 0.68f, blue = 0.80f, offset = 4f),
        concat(saturation(0.20f), concat(hueRotate180(), invert())),
    )

    /** Applies [MATRIX] to one opaque RGB colour; returns 0xRRGGBB. For tests and documentation. */
    fun apply(rgb: Int, matrix: FloatArray = MATRIX): Int {
        val r = (rgb shr 16 and 0xFF).toFloat()
        val g = (rgb shr 8 and 0xFF).toFloat()
        val b = (rgb and 0xFF).toFloat()
        fun row(i: Int) = (matrix[i * 5] * r + matrix[i * 5 + 1] * g + matrix[i * 5 + 2] * b + matrix[i * 5 + 4])
            .toInt().coerceIn(0, 255)
        return (row(0) shl 16) or (row(1) shl 8) or row(2)
    }

    /** Returns `a ∘ b`: the matrix that applies [b] first, then [a]. */
    fun concat(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(20)
        for (i in 0 until 4) {
            for (j in 0 until 5) {
                var sum = if (j == 4) a[i * 5 + 4] else 0f
                for (k in 0 until 4) sum += a[i * 5 + k] * b[k * 5 + j]
                out[i * 5 + j] = sum
            }
        }
        return out
    }

    private fun invert() = floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    )

    /** W3C filter-effects hue-rotate(180deg) (cos = -1, sin = 0). */
    private fun hueRotate180() = floatArrayOf(
        -0.574f, 1.430f, 0.144f, 0f, 0f,
        0.426f, 0.430f, 0.144f, 0f, 0f,
        0.426f, 1.430f, -0.856f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f,
    )

    private fun saturation(s: Float): FloatArray {
        val r = 0.213f * (1 - s)
        val g = 0.715f * (1 - s)
        val b = 0.072f * (1 - s)
        return floatArrayOf(
            r + s, g, b, 0f, 0f,
            r, g + s, b, 0f, 0f,
            r, g, b + s, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    private fun scaleOffset(red: Float, green: Float, blue: Float, offset: Float) = floatArrayOf(
        red, 0f, 0f, 0f, offset,
        0f, green, 0f, 0f, offset,
        0f, 0f, blue, 0f, offset,
        0f, 0f, 0f, 1f, 0f,
    )
}
