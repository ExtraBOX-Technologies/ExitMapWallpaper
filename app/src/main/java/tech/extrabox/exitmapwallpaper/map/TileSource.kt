package tech.extrabox.exitmapwallpaper.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import tech.extrabox.exitmapwallpaper.network.UrlConnectionFetcher
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Standard OpenStreetMap raster tiles (light style; [DarkTileFilter] darkens them at draw time), with an
 * on-disk HTTP cache that follows the OSMF tile usage policy:
 * - a distinct User-Agent naming the app,
 * - freshness from Cache-Control / Expires (7 days if absent), conditional revalidation via ETag /
 *   Last-Modified once stale, never `no-cache` request headers,
 * - no network at all unless the caller says someone is looking ([allowNetwork]). Then any cached copy is
 *   used, however old: it costs the tile servers nothing, and an expired copy is revalidated the next time
 *   the area renders with the screen on.
 *
 * Returns null for a tile it can't provide; the renderer shows its slate grid there instead.
 */
class TileSource(
    context: Context,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val tilesRoot = File(context.cacheDir, "tiles")
    private val cacheDir = File(tilesRoot, "osm")

    fun fetch(zoom: Int, x: Int, y: Int, allowNetwork: Boolean): Bitmap? {
        val image = File(cacheDir, "${zoom}_${x}_$y.png")
        val metaFile = File(cacheDir, "${zoom}_${x}_$y.meta")
        val entry = if (image.isFile) readEntry(metaFile) else null
        val now = clock()

        if (entry != null && entry.isFresh(now)) decode(image)?.let { return it }
        if (!allowNetwork) return cached(image)

        // Revalidate only if there's still an image to keep: decode() deletes one it can't read.
        val revalidate = entry?.takeIf { image.isFile }
        return try {
            when (val response = download(urlFor(zoom, x, y), revalidate)) {
                is Download.NotModified -> {
                    writeText(metaFile, response.entry.serialize())
                    image.setLastModified(now)
                    decode(image)
                }
                is Download.Fresh -> {
                    val bitmap = BitmapFactory.decodeByteArray(response.bytes, 0, response.bytes.size) ?: return null
                    writeBytes(image, response.bytes)
                    writeText(metaFile, response.entry.serialize())
                    bitmap
                }
            }
        } catch (e: IOException) {
            Log.w(TAG, "tile $zoom/$x/$y failed: ${e.message}")
            cached(image)
        }
    }

    /** Drops tiles older than [MAX_KEEP_MS] or without metadata, caps the cache size, removes the old CARTO cache. */
    fun trimCache() {
        File(tilesRoot, "1x").deleteRecursively()
        File(tilesRoot, "2x").deleteRecursively()
        val now = clock()
        // Anything written in the last few minutes may belong to a download still finishing (image is
        // written before its metadata, via a .tmp file), so the cleanup rules below leave it alone.
        val files = cacheDir.listFiles()?.filter { now - it.lastModified() > IN_FLIGHT_GRACE_MS }.orEmpty()
        // Leftovers from interrupted writes, and metadata whose image was dropped as undecodable.
        files.filter { it.name.endsWith(".tmp") }.forEach { it.delete() }
        files.filter { it.name.endsWith(".meta") && !File(it.path.removeSuffix(".meta") + ".png").exists() }
            .forEach { it.delete() }
        val images = files.filter { it.name.endsWith(".png") }
        val (dead, live) = images.partition { image ->
            val entry = readEntry(File(image.path.removeSuffix(".png") + ".meta"))
            entry == null || now - image.lastModified() > MAX_KEEP_MS
        }
        val excess = live.sortedBy { it.lastModified() }.take((live.size - MAX_CACHED_TILES).coerceAtLeast(0))
        (dead + excess).forEach { image ->
            image.delete()
            File(image.path.removeSuffix(".png") + ".meta").delete()
        }
    }

    private sealed interface Download {
        class Fresh(val bytes: ByteArray, val entry: TileCacheEntry) : Download
        class NotModified(val entry: TileCacheEntry) : Download
    }

    private fun download(url: String, cached: TileCacheEntry?): Download {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = UrlConnectionFetcher.TIMEOUT_MS
            connection.readTimeout = UrlConnectionFetcher.TIMEOUT_MS
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", UrlConnectionFetcher.USER_AGENT)
            connection.setRequestProperty("Accept", "image/png")
            cached?.etag?.let { connection.setRequestProperty("If-None-Match", it) }
            cached?.lastModified?.let { connection.setRequestProperty("If-Modified-Since", it) }

            val code = connection.responseCode
            val entry = TileCachePolicy.entryFor(
                cacheControl = connection.getHeaderField("Cache-Control"),
                expiresHeaderMs = connection.expiration,
                etag = connection.getHeaderField("ETag") ?: cached?.etag,
                lastModified = connection.getHeaderField("Last-Modified") ?: cached?.lastModified,
                now = clock(),
            )
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED && cached != null) return Download.NotModified(entry)
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
            val bytes = connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_TILE_BYTES) throw IOException("tile too large")
                }
                out.toByteArray()
            }
            return Download.Fresh(bytes, entry)
        } finally {
            connection.disconnect()
        }
    }

    private fun readEntry(file: File): TileCacheEntry? =
        if (file.isFile) runCatching { TileCacheEntry.parse(file.readText()) }.getOrNull() else null

    private fun cached(image: File): Bitmap? = if (image.isFile) decode(image) else null

    private fun decode(file: File): Bitmap? = BitmapFactory.decodeFile(file.path) ?: run {
        file.delete()
        null
    }

    private fun writeBytes(file: File, bytes: ByteArray) = atomicWrite(file) { it.writeBytes(bytes) }

    private fun writeText(file: File, text: String) = atomicWrite(file) { it.writeText(text) }

    private fun atomicWrite(file: File, write: (File) -> Unit) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            write(tmp)
            if (!tmp.renameTo(file)) tmp.delete()
        } catch (e: IOException) {
            Log.w(TAG, "tile cache write failed: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "TileSource"
        const val URL_TEMPLATE = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
        private const val MAX_TILE_BYTES = 2 * 1024 * 1024
        private const val MAX_CACHED_TILES = 400
        private val MAX_KEEP_MS = TimeUnit.DAYS.toMillis(30)
        private val IN_FLIGHT_GRACE_MS = TimeUnit.MINUTES.toMillis(2)

        fun urlFor(zoom: Int, x: Int, y: Int): String = URL_TEMPLATE
            .replace("{z}", zoom.toString())
            .replace("{x}", x.toString())
            .replace("{y}", y.toString())
    }
}
