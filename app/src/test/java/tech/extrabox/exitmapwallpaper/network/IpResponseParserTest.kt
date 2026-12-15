package tech.extrabox.exitmapwallpaper.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IpResponseParserTest {

    private val now = 1_763_800_000_000L

    // region ipinfo.io

    @Test
    fun ipinfo_validResponse() {
        val body = """
            {
              "ip": "185.199.108.153",
              "hostname": "example.m247.com",
              "city": "London",
              "region": "England",
              "country": "GB",
              "loc": "51.5085,-0.1257",
              "org": "AS9009 M247 Europe SRL",
              "postal": "EC1A",
              "timezone": "Europe/London",
              "readme": "https://ipinfo.io/missingauth"
            }
        """.trimIndent()
        val info = IpResponseParser.parseIpInfo(body, now)
        assertEquals("185.199.108.153", info.ip)
        assertEquals("London", info.city)
        assertEquals("England", info.region)
        assertEquals("GB", info.countryCode)
        assertTrue(info.countryName.isNotBlank())
        assertEquals("AS9009 M247 Europe SRL", info.ispOrg)
        assertEquals("M247 Europe SRL", info.ispName)
        assertEquals(51.5085, info.latitude, 1e-9)
        assertEquals(-0.1257, info.longitude, 1e-9)
        assertEquals(now, info.timestamp)
        assertEquals("London, GB", info.placeLabel)
        assertEquals(IpResponseParser.SOURCE_IPINFO, info.source)
        assertEquals("🇬🇧", info.flagEmoji)
    }

    @Test
    fun ipinfo_ipv6AndMissingOptionalFields() {
        val body = """{"ip":"2a02:6ea0:c501:5143::12","country":"mu","loc":"-20.1619,57.4989"}"""
        val info = IpResponseParser.parseIpInfo(body, now)
        assertEquals("2a02:6ea0:c501:5143::12", info.ip)
        assertEquals("MU", info.countryCode)
        assertEquals("", info.city)
        assertEquals("", info.ispOrg)
        assertEquals(-20.1619, info.latitude, 1e-9)
    }

    @Test
    fun ipinfo_rateLimitBody_isRejected() {
        val body = """{"status":429,"error":{"title":"Rate limit exceeded","message":"Upgrade to increase your usage limits"}}"""
        val e = assertThrows(IpParseException::class.java) { IpResponseParser.parseIpInfo(body, now) }
        assertTrue(e.message!!.contains("Rate limit"))
    }

    @Test
    fun ipinfo_bogon_isRejected() {
        assertThrows(IpParseException::class.java) {
            IpResponseParser.parseIpInfo("""{"ip":"10.0.0.2","bogon":true}""", now)
        }
    }

    @Test
    fun ipinfo_missingOrBadLoc_isRejected() {
        val cases = listOf(
            """{"ip":"1.2.3.4","country":"US"}""",
            """{"ip":"1.2.3.4","loc":""}""",
            """{"ip":"1.2.3.4","loc":"abc,def"}""",
            """{"ip":"1.2.3.4","loc":"51.5"}""",
            """{"ip":"1.2.3.4","loc":"95.0,10.0"}""",
            """{"ip":"1.2.3.4","loc":"10.0,-190.0"}""",
        )
        for (body in cases) {
            assertThrows(body, IpParseException::class.java) { IpResponseParser.parseIpInfo(body, now) }
        }
    }

    @Test
    fun ipinfo_missingOrInvalidIp_isRejected() {
        assertThrows(IpParseException::class.java) {
            IpResponseParser.parseIpInfo("""{"loc":"1.0,2.0"}""", now)
        }
        assertThrows(IpParseException::class.java) {
            IpResponseParser.parseIpInfo("""{"ip":"<b>nope</b>","loc":"1.0,2.0"}""", now)
        }
    }

    // endregion

    // region ipapi.co

    @Test
    fun ipapi_validResponse() {
        val body = """
            {
              "ip": "103.216.220.18",
              "network": "103.216.220.0/24",
              "version": "IPv4",
              "city": "Singapore",
              "region": "Singapore",
              "region_code": "01",
              "country": "SG",
              "country_name": "Singapore",
              "country_code": "SG",
              "country_code_iso3": "SGP",
              "latitude": 1.2897,
              "longitude": 103.8501,
              "timezone": "Asia/Singapore",
              "asn": "AS136787",
              "org": "TEFINCOM S.A."
            }
        """.trimIndent()
        val info = IpResponseParser.parseIpApi(body, now)
        assertEquals("103.216.220.18", info.ip)
        assertEquals("Singapore", info.city)
        assertEquals("SG", info.countryCode)
        assertEquals("Singapore", info.countryName)
        assertEquals("AS136787 TEFINCOM S.A.", info.ispOrg)
        assertEquals("TEFINCOM S.A.", info.ispName)
        assertEquals(1.2897, info.latitude, 1e-9)
        assertEquals(103.8501, info.longitude, 1e-9)
        assertEquals(IpResponseParser.SOURCE_IPAPI, info.source)
    }

    @Test
    fun jsonNullFields_becomeBlankNotTheStringNull() {
        val body = """{"ip":"1.2.3.4","city":null,"region":null,"country_code":"US","country_name":null,"latitude":37.7,"longitude":-122.4,"asn":null,"org":null}"""
        val info = IpResponseParser.parseIpApi(body, now)
        assertEquals("", info.city)
        assertEquals("", info.ispOrg)
        assertTrue(info.countryName.isNotBlank())
    }

    @Test
    fun ipapi_coordinatesAsStrings_areAccepted() {
        val body = """{"ip":"1.2.3.4","country_code":"MU","latitude":"-20.16","longitude":"57.50","org":"Emtel"}"""
        val info = IpResponseParser.parseIpApi(body, now)
        assertEquals(-20.16, info.latitude, 1e-9)
        assertEquals("Emtel", info.ispOrg)
    }

    @Test
    fun ipapi_errorPayload_isRejected() {
        val body = """{"error":true,"reason":"RateLimited","message":"Visit https://ipapi.co/ratelimited/ for details"}"""
        val e = assertThrows(IpParseException::class.java) { IpResponseParser.parseIpApi(body, now) }
        assertTrue(e.message!!.contains("RateLimited"))
    }

    @Test
    fun ipapi_reservedAddress_withoutCoordinates_isRejected() {
        val body = """{"ip":"192.168.1.1","error":true,"reason":"Reserved IP Address","reserved":true}"""
        assertThrows(IpParseException::class.java) { IpResponseParser.parseIpApi(body, now) }
        assertThrows(IpParseException::class.java) {
            IpResponseParser.parseIpApi("""{"ip":"1.2.3.4","latitude":null,"longitude":null}""", now)
        }
    }

    // endregion

    // region Malformed input (both parsers)

    @Test
    fun malformedBodies_areRejectedByBothParsers() {
        val bodies = listOf(
            "",
            "   ",
            "<html><body>Too Many Requests</body></html>",
            "{\"ip\": \"1.2.3.4\", ",
            "[1,2,3]",
            "null",
            "Rate limit exceeded",
        )
        for (body in bodies) {
            assertThrows("ipinfo: $body", IpParseException::class.java) { IpResponseParser.parseIpInfo(body, now) }
            assertThrows("ipapi: $body", IpParseException::class.java) { IpResponseParser.parseIpApi(body, now) }
        }
    }

    @Test
    fun invalidCountryCode_isBlankedNotTrusted() {
        val info = IpResponseParser.parseIpInfo("""{"ip":"1.2.3.4","country":"XYZ1","loc":"1,2"}""", now)
        assertEquals("", info.countryCode)
        assertEquals("", info.flagEmoji)
    }

    // endregion
}
