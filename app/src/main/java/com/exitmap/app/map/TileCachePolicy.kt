package com.exitmap.app.map

import java.util.concurrent.TimeUnit

/**
 * HTTP cache freshness for map tiles, as the OSM tile usage policy asks: honour Cache-Control / Expires,
 * revalidate with ETag / Last-Modified once stale, and cache for at least 7 days when the server sends
 * no usable headers.
 */
data class TileCacheEntry(
    /** Fresh until this time: no request at all before it. */
    val expiresAt: Long,
    /** A stale copy may still be shown until this time (stale-while-revalidate / stale-if-error). */
    val staleUntil: Long,
    val etag: String?,
    val lastModified: String?,
) {
    fun isFresh(now: Long) = now < expiresAt
    fun isUsableStale(now: Long) = now < staleUntil

    fun serialize(): String = buildString {
        append("expires=").append(expiresAt).append('\n')
        append("stale=").append(staleUntil).append('\n')
        etag?.let { append("etag=").append(it).append('\n') }
        lastModified?.let { append("modified=").append(it).append('\n') }
    }

    companion object {
        fun parse(text: String): TileCacheEntry? {
            val map = text.lineSequence()
                .mapNotNull { line -> line.indexOf('=').takeIf { it > 0 }?.let { line.substring(0, it) to line.substring(it + 1) } }
                .toMap()
            val expires = map["expires"]?.toLongOrNull() ?: return null
            val stale = map["stale"]?.toLongOrNull() ?: expires
            return TileCacheEntry(expires, stale, map["etag"], map["modified"])
        }
    }
}

object TileCachePolicy {

    /** Policy floor when the server's headers can't be used. */
    val DEFAULT_FRESHNESS_MS: Long = TimeUnit.DAYS.toMillis(7)

    /**
     * Builds the cache entry for a response received at [now].
     * [expiresHeaderMs] is the parsed `Expires` header (0 if absent), as URLConnection.getExpiration gives it.
     */
    fun entryFor(
        cacheControl: String?,
        expiresHeaderMs: Long,
        etag: String?,
        lastModified: String?,
        now: Long,
    ): TileCacheEntry {
        val directives = parseCacheControl(cacheControl)
        val maxAge = directives["max-age"]?.toLongOrNull()
        val expiresAt = when {
            directives.containsKey("no-store") || directives.containsKey("no-cache") -> now
            maxAge != null -> now + TimeUnit.SECONDS.toMillis(maxAge.coerceAtLeast(0))
            expiresHeaderMs > now -> expiresHeaderMs
            else -> now + DEFAULT_FRESHNESS_MS
        }
        val staleSeconds = maxOf(
            directives["stale-while-revalidate"]?.toLongOrNull() ?: 0L,
            directives["stale-if-error"]?.toLongOrNull() ?: 0L,
        )
        return TileCacheEntry(
            expiresAt = expiresAt,
            staleUntil = expiresAt + TimeUnit.SECONDS.toMillis(staleSeconds.coerceAtLeast(0)),
            etag = etag?.takeIf { it.isNotBlank() },
            lastModified = lastModified?.takeIf { it.isNotBlank() },
        )
    }

    /** "max-age=95289, stale-while-revalidate=604800, public" → {max-age=95289, stale-while-revalidate=604800, public=""}. */
    fun parseCacheControl(header: String?): Map<String, String> {
        if (header.isNullOrBlank()) return emptyMap()
        return header.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .associate { part ->
                val eq = part.indexOf('=')
                if (eq < 0) {
                    part.lowercase() to ""
                } else {
                    part.substring(0, eq).trim().lowercase() to part.substring(eq + 1).trim().trim('"')
                }
            }
    }
}
