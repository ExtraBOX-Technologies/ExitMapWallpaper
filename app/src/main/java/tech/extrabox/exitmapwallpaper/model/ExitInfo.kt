package tech.extrabox.exitmapwallpaper.model

import java.util.Locale

/** One observation of the device's public internet exit point. */
data class ExitInfo(
    val ip: String,
    val city: String,
    val region: String,
    val countryCode: String,
    val countryName: String,
    val ispOrg: String,
    val latitude: Double,
    val longitude: Double,
    val timestamp: Long,
    /** Which lookup provider answered ("ipinfo.io" / "ipapi.co"); their geo databases can disagree. */
    val source: String = "",
) {
    val flagEmoji: String get() = Countries.flagEmoji(countryCode)

    /** "London, GB", falling back to region or country when the city is unknown. */
    val placeLabel: String
        get() {
            val place = city.ifBlank { region.ifBlank { countryName } }
            return when {
                place.isBlank() -> countryCode.ifBlank { "Unknown" }
                countryCode.isBlank() -> place
                else -> "$place, $countryCode"
            }
        }

    /** ISP name without the leading "AS1234 " that ipinfo.io prepends. */
    val ispName: String get() = ispOrg.replaceFirst(ASN_PREFIX, "").ifBlank { ispOrg }

    private companion object {
        val ASN_PREFIX = Regex("^AS\\d+\\s+")
    }
}

object Countries {
    private const val REGIONAL_INDICATOR_A = 0x1F1E6

    /** Two regional-indicator symbols, e.g. "GB" -> 🇬🇧. Empty string for anything that isn't ISO-3166 alpha-2. */
    fun flagEmoji(countryCode: String): String {
        val code = countryCode.trim().uppercase(Locale.ROOT)
        if (code.length != 2 || !code.all { it in 'A'..'Z' }) return ""
        return buildString {
            code.forEach { appendCodePoint(REGIONAL_INDICATOR_A + (it - 'A')) }
        }
    }

    /** Localised display name for an ISO country code, or the code itself if unknown. */
    fun displayName(countryCode: String, locale: Locale = Locale.getDefault()): String {
        val code = countryCode.trim().uppercase(Locale.ROOT)
        if (code.length != 2) return code
        return try {
            Locale.Builder().setRegion(code).build().getDisplayCountry(locale).ifBlank { code }
        } catch (_: java.util.IllformedLocaleException) {
            code
        }
    }
}
