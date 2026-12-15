package tech.extrabox.exitmapwallpaper.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class IpLookupClientTest {

    private val ipinfoOk = """{"ip":"185.199.108.153","city":"London","country":"GB","loc":"51.5085,-0.1257","org":"AS9009 M247"}"""
    private val ipapiOk = """{"ip":"185.199.108.153","city":"London","country_code":"GB","latitude":51.5,"longitude":-0.12}"""

    private class FakeFetcher(private val responses: Map<String, () -> HttpResponse>) : HttpFetcher {
        val requested = mutableListOf<String>()
        override fun get(url: String): HttpResponse {
            requested += url
            return responses.getValue(url).invoke()
        }
    }

    private fun client(fetcher: HttpFetcher) = IpLookupClient(fetcher) { 42L }

    @Test
    fun primarySuccess_doesNotTouchFallback() {
        val fetcher = FakeFetcher(mapOf(IpLookupClient.PRIMARY_URL to { HttpResponse(200, ipinfoOk) }))
        val result = client(fetcher).lookup()
        assertTrue(result is LookupResult.Success)
        result as LookupResult.Success
        assertEquals("ipinfo.io", result.source)
        assertEquals(42L, result.info.timestamp)
        assertEquals(listOf(IpLookupClient.PRIMARY_URL), fetcher.requested)
    }

    @Test
    fun primary429_fallsBackToIpapi() {
        val fetcher = FakeFetcher(
            mapOf(
                IpLookupClient.PRIMARY_URL to { HttpResponse(429, """{"status":429}""") },
                IpLookupClient.FALLBACK_URL to { HttpResponse(200, ipapiOk) },
            ),
        )
        val result = client(fetcher).lookup() as LookupResult.Success
        assertEquals("ipapi.co", result.source)
        assertEquals(listOf(IpLookupClient.PRIMARY_URL, IpLookupClient.FALLBACK_URL), fetcher.requested)
    }

    @Test
    fun primaryNetworkError_fallsBack() {
        val fetcher = FakeFetcher(
            mapOf(
                IpLookupClient.PRIMARY_URL to { throw SocketTimeoutException("connect timed out") },
                IpLookupClient.FALLBACK_URL to { HttpResponse(200, ipapiOk) },
            ),
        )
        assertTrue(client(fetcher).lookup() is LookupResult.Success)
    }

    @Test
    fun primaryGarbage200_fallsBack() {
        val fetcher = FakeFetcher(
            mapOf(
                IpLookupClient.PRIMARY_URL to { HttpResponse(200, "<html>captive portal</html>") },
                IpLookupClient.FALLBACK_URL to { HttpResponse(200, ipapiOk) },
            ),
        )
        assertEquals("ipapi.co", (client(fetcher).lookup() as LookupResult.Success).source)
    }

    @Test
    fun bothFail_reportsBothReasons() {
        val fetcher = FakeFetcher(
            mapOf(
                IpLookupClient.PRIMARY_URL to { throw UnknownHostException("ipinfo.io") },
                IpLookupClient.FALLBACK_URL to { HttpResponse(503, "") },
            ),
        )
        val result = client(fetcher).lookup()
        assertTrue(result is LookupResult.Failure)
        val reason = (result as LookupResult.Failure).reason
        assertTrue(reason, reason.contains("UnknownHostException"))
        assertTrue(reason, reason.contains("HTTP 503"))
    }

    @Test
    fun fallbackRateLimitedToo_isFailure() {
        val fetcher = FakeFetcher(
            mapOf(
                IpLookupClient.PRIMARY_URL to { HttpResponse(429, "") },
                IpLookupClient.FALLBACK_URL to { throw IOException("reset") },
            ),
        )
        val reason = (client(fetcher).lookup() as LookupResult.Failure).reason
        assertTrue(reason, reason.contains("429"))
    }
}
