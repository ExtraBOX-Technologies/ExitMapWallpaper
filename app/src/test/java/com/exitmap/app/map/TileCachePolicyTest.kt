package com.exitmap.app.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TileCachePolicyTest {

    private val now = 1_800_000_000_000L

    @Test
    fun `max-age and stale windows from a real OSM response`() {
        val entry = TileCachePolicy.entryFor(
            cacheControl = "max-age=95289, stale-while-revalidate=604800, stale-if-error=604800",
            expiresHeaderMs = now + 1,
            etag = "\"0cdd030d859324fa398afe15ea57785c\"",
            lastModified = null,
            now = now,
        )
        assertEquals(now + 95_289_000L, entry.expiresAt)
        assertEquals(entry.expiresAt + 604_800_000L, entry.staleUntil)
        assertEquals("\"0cdd030d859324fa398afe15ea57785c\"", entry.etag)
        assertTrue(entry.isFresh(now + 1000))
        assertFalse(entry.isFresh(entry.expiresAt))
        assertTrue(entry.isUsableStale(entry.expiresAt + 1000))
        assertFalse(entry.isUsableStale(entry.staleUntil))
    }

    @Test
    fun `max-age wins over Expires`() {
        val entry = TileCachePolicy.entryFor("max-age=60", expiresHeaderMs = now + 999_999_000L, etag = null, lastModified = null, now = now)
        assertEquals(now + 60_000L, entry.expiresAt)
    }

    @Test
    fun `Expires is used when there is no max-age`() {
        val entry = TileCachePolicy.entryFor("public", expiresHeaderMs = now + 3_600_000L, etag = null, lastModified = null, now = now)
        assertEquals(now + 3_600_000L, entry.expiresAt)
        assertEquals(entry.expiresAt, entry.staleUntil)
    }

    @Test
    fun `no usable headers means the policy's 7 day floor`() {
        val entry = TileCachePolicy.entryFor(null, expiresHeaderMs = 0, etag = "", lastModified = " ", now = now)
        assertEquals(now + TileCachePolicy.DEFAULT_FRESHNESS_MS, entry.expiresAt)
        assertNull(entry.etag)
        assertNull(entry.lastModified)
    }

    @Test
    fun `an Expires date in the past also falls back to 7 days`() {
        val entry = TileCachePolicy.entryFor(null, expiresHeaderMs = now - 1000, etag = null, lastModified = null, now = now)
        assertEquals(now + TileCachePolicy.DEFAULT_FRESHNESS_MS, entry.expiresAt)
    }

    @Test
    fun `no-cache and no-store are stale immediately`() {
        for (header in listOf("no-cache", "No-Store, max-age=600")) {
            val entry = TileCachePolicy.entryFor(header, expiresHeaderMs = 0, etag = null, lastModified = null, now = now)
            assertFalse(header, entry.isFresh(now))
        }
    }

    @Test
    fun `cache-control parsing tolerates spacing, case and quotes`() {
        val parsed = TileCachePolicy.parseCacheControl(" Max-Age = 30 ,public,, stale-if-error=\"5\" ")
        assertEquals("30", parsed["max-age"])
        assertEquals("", parsed["public"])
        assertEquals("5", parsed["stale-if-error"])
    }

    @Test
    fun `negative max-age is treated as zero`() {
        val entry = TileCachePolicy.entryFor("max-age=-5", expiresHeaderMs = 0, etag = null, lastModified = null, now = now)
        assertEquals(now, entry.expiresAt)
    }

    @Test
    fun `entries survive a serialize round trip`() {
        val entry = TileCacheEntry(now + 5, now + 10, "W/\"a=b\"", "Mon, 14 Dec 2026 20:31:23 GMT")
        assertEquals(entry, TileCacheEntry.parse(entry.serialize()))
        val bare = TileCacheEntry(now + 5, now + 5, null, null)
        assertEquals(bare, TileCacheEntry.parse(bare.serialize()))
    }

    @Test
    fun `corrupt metadata parses to null`() {
        assertNull(TileCacheEntry.parse(""))
        assertNull(TileCacheEntry.parse("expires=soon"))
    }
}
