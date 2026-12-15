package tech.extrabox.exitmapwallpaper.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ExitInfoTest {

    @Test
    fun flagEmoji_fromIsoCode() {
        assertEquals("🇬🇧", Countries.flagEmoji("GB"))
        assertEquals("🇲🇺", Countries.flagEmoji("mu"))
        assertEquals("", Countries.flagEmoji(""))
        assertEquals("", Countries.flagEmoji("GBR"))
        assertEquals("", Countries.flagEmoji("1A"))
    }

    @Test
    fun placeLabel_fallsBackGracefully() {
        fun exit(city: String, region: String, cc: String, name: String) =
            ExitInfo("1.2.3.4", city, region, cc, name, "", 0.0, 0.0, 0L)
        assertEquals("London, GB", exit("London", "England", "GB", "United Kingdom").placeLabel)
        assertEquals("England, GB", exit("", "England", "GB", "United Kingdom").placeLabel)
        assertEquals("United Kingdom, GB", exit("", "", "GB", "United Kingdom").placeLabel)
        assertEquals("GB", exit("", "", "GB", "").placeLabel)
        assertEquals("Unknown", exit("", "", "", "").placeLabel)
    }

    @Test
    fun ispName_stripsAsnPrefix() {
        val info = ExitInfo("1.2.3.4", "", "", "", "", "AS13335 Cloudflare, Inc.", 0.0, 0.0, 0L)
        assertEquals("Cloudflare, Inc.", info.ispName)
        assertEquals("AS13335", info.copy(ispOrg = "AS13335").ispName)
    }
}
