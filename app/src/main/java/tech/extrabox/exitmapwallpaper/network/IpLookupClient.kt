package tech.extrabox.exitmapwallpaper.network

import tech.extrabox.exitmapwallpaper.model.Countries
import tech.extrabox.exitmapwallpaper.model.ExitInfo
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Raw HTTP result. Bodies are small JSON documents, so they are read fully into memory. */
data class HttpResponse(val code: Int, val body: String)

/** Seam for tests; the production implementation is [UrlConnectionFetcher]. */
fun interface HttpFetcher {
    @Throws(IOException::class)
    fun get(url: String): HttpResponse
}

class UrlConnectionFetcher(
    private val timeoutMs: Int = TIMEOUT_MS,
    private val userAgent: String = USER_AGENT,
) : HttpFetcher {

    override fun get(url: String): HttpResponse {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = true
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Accept", "application/json")
            // Never reuse a pooled socket: after a VPN switch it may still be routed via the old network,
            // which would report the previous exit IP.
            connection.setRequestProperty("Connection", "close")
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                val buffer = CharArray(4096)
                val out = StringBuilder()
                while (true) {
                    val n = reader.read(buffer)
                    if (n < 0) break
                    out.appendRange(buffer, 0, n)
                    if (out.length > MAX_BODY_CHARS) throw IOException("Response too large")
                }
                out.toString()
            }.orEmpty()
            return HttpResponse(code, body)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val TIMEOUT_MS = 10_000
        const val USER_AGENT = "ExitMapWallpaper-Android/1.0"
        private const val MAX_BODY_CHARS = 64 * 1024
    }
}

class IpParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

sealed interface LookupResult {
    data class Success(val info: ExitInfo, val source: String) : LookupResult
    data class Failure(val reason: String) : LookupResult
}

/**
 * Looks up the current public exit IP. Tries ipinfo.io first and falls back to ipapi.co when the
 * primary is unreachable, rate-limited (HTTP 429), returns any other non-2xx, or returns a body that
 * doesn't parse into a usable location.
 */
class IpLookupClient(
    private val fetcher: HttpFetcher = UrlConnectionFetcher(),
    private val clock: () -> Long = System::currentTimeMillis,
) {

    fun lookup(): LookupResult {
        val primary = attempt(PRIMARY_URL, IpResponseParser::parseIpInfo)
        if (primary is LookupResult.Success) return primary
        val fallback = attempt(FALLBACK_URL, IpResponseParser::parseIpApi)
        if (fallback is LookupResult.Success) return fallback
        return LookupResult.Failure(
            "ipinfo.io: ${(primary as LookupResult.Failure).reason}; " +
                "ipapi.co: ${(fallback as LookupResult.Failure).reason}",
        )
    }

    private fun attempt(url: String, parse: (String, Long) -> ExitInfo): LookupResult {
        val response = try {
            fetcher.get(url)
        } catch (e: IOException) {
            return LookupResult.Failure(e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""))
        }
        if (response.code == HTTP_TOO_MANY_REQUESTS) return LookupResult.Failure("HTTP 429 rate limited")
        if (response.code !in 200..299) return LookupResult.Failure("HTTP ${response.code}")
        return try {
            val info = parse(response.body, clock())
            LookupResult.Success(info, info.source.ifEmpty { hostOf(url) })
        } catch (e: IpParseException) {
            LookupResult.Failure(e.message ?: "unparseable response")
        }
    }

    private fun hostOf(url: String) = url.substringAfter("://").substringBefore('/')

    companion object {
        const val PRIMARY_URL = "https://ipinfo.io/json"
        const val FALLBACK_URL = "https://ipapi.co/json/"
        private const val HTTP_TOO_MANY_REQUESTS = 429
    }
}

/** Pure JSON → [ExitInfo] parsing for both providers. Throws [IpParseException] on anything unusable. */
object IpResponseParser {

    const val SOURCE_IPINFO = "ipinfo.io"
    const val SOURCE_IPAPI = "ipapi.co"

    /**
     * ipinfo.io: `{"ip":"…","city":"London","region":"England","country":"GB","loc":"51.50,-0.12","org":"AS9009 M247"}`.
     * Errors look like `{"status":429,"error":{…}}`; private addresses carry `"bogon":true` and no location.
     */
    fun parseIpInfo(body: String, timestamp: Long): ExitInfo {
        val json = parseObject(body)
        if (json.has("error")) throw IpParseException("ipinfo error: ${errorText(json.opt("error"))}")
        if (json.optBoolean("bogon", false)) throw IpParseException("ipinfo reports bogon address")
        val ip = requireIp(json)
        val loc = str(json, "loc")
        val parts = loc.split(',')
        if (parts.size != 2) throw IpParseException("ipinfo missing loc")
        val lat = parts[0].trim().toDoubleOrNull()
        val lon = parts[1].trim().toDoubleOrNull()
        val countryCode = cleanCountryCode(str(json, "country"))
        return build(
            ip = ip,
            city = str(json, "city"),
            region = str(json, "region"),
            countryCode = countryCode,
            countryName = Countries.displayName(countryCode),
            ispOrg = str(json, "org"),
            lat = lat,
            lon = lon,
            timestamp = timestamp,
            source = SOURCE_IPINFO,
        )
    }

    /**
     * ipapi.co: `{"ip":"…","city":"London","region":"England","country_code":"GB","country_name":"United Kingdom",
     * "latitude":51.5,"longitude":-0.12,"asn":"AS9009","org":"M247 Europe SRL"}`.
     * Errors look like `{"error":true,"reason":"RateLimited","message":"…"}`.
     */
    fun parseIpApi(body: String, timestamp: Long): ExitInfo {
        val json = parseObject(body)
        if (json.optBoolean("error", false)) {
            throw IpParseException("ipapi error: ${str(json, "reason").ifBlank { str(json, "message").ifBlank { "unknown" } }}")
        }
        val ip = requireIp(json)
        val countryCode = cleanCountryCode(str(json, "country_code").ifBlank { str(json, "country") })
        val asn = str(json, "asn").trim()
        val org = str(json, "org").trim()
        val isp = when {
            asn.isNotEmpty() && org.isNotEmpty() && !org.startsWith(asn) -> "$asn $org"
            org.isNotEmpty() -> org
            else -> asn
        }
        return build(
            ip = ip,
            city = str(json, "city"),
            region = str(json, "region"),
            countryCode = countryCode,
            countryName = str(json, "country_name").ifBlank { Countries.displayName(countryCode) },
            ispOrg = isp,
            lat = doubleOrNull(json, "latitude"),
            lon = doubleOrNull(json, "longitude"),
            timestamp = timestamp,
            source = SOURCE_IPAPI,
        )
    }

    private fun parseObject(body: String): JSONObject {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) throw IpParseException("empty response")
        if (!trimmed.startsWith("{")) throw IpParseException("response is not a JSON object")
        return try {
            JSONObject(trimmed)
        } catch (e: JSONException) {
            throw IpParseException("malformed JSON", e)
        }
    }

    private fun requireIp(json: JSONObject): String {
        val ip = str(json, "ip").trim()
        if (ip.isEmpty() || !IP_CHARS.matches(ip)) throw IpParseException("missing or invalid ip")
        return ip
    }

    /** Like optString, but JSON null (which Android's org.json renders as "null") becomes "". */
    private fun str(json: JSONObject, key: String): String =
        if (!json.has(key) || json.isNull(key)) "" else json.opt(key)?.toString().orEmpty()

    private fun doubleOrNull(json: JSONObject, key: String): Double? {
        if (!json.has(key) || json.isNull(key)) return null
        val value = json.opt(key)
        return (value as? Number)?.toDouble() ?: (value as? String)?.trim()?.toDoubleOrNull()
    }

    private fun cleanCountryCode(raw: String): String {
        val cc = raw.trim().uppercase(java.util.Locale.ROOT)
        return if (cc.length == 2 && cc.all { it in 'A'..'Z' }) cc else ""
    }

    private fun errorText(error: Any?): String = when (error) {
        is JSONObject -> error.optString("title", error.optString("message", error.toString()))
        null -> "unknown"
        else -> error.toString()
    }

    private fun build(
        ip: String,
        city: String,
        region: String,
        countryCode: String,
        countryName: String,
        ispOrg: String,
        lat: Double?,
        lon: Double?,
        timestamp: Long,
        source: String,
    ): ExitInfo {
        if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite()) {
            throw IpParseException("missing coordinates")
        }
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) throw IpParseException("coordinates out of range")
        return ExitInfo(
            ip = ip,
            city = city.trim(),
            region = region.trim(),
            countryCode = countryCode,
            countryName = countryName.trim(),
            ispOrg = ispOrg.trim(),
            latitude = lat,
            longitude = lon,
            timestamp = timestamp,
            source = source,
        )
    }

    /** Loose IPv4/IPv6 shape check: hex digits, dots, colons. Rejects HTML or prose in the ip field. */
    private val IP_CHARS = Regex("^[0-9A-Fa-f:.]{2,45}$")
}
