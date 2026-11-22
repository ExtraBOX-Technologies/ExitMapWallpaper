package com.exitmap.app.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.exitmap.app.network.UrlConnectionFetcher
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Fetches CARTO "Dark Matter" raster tiles with a small on-disk cache so repeated renders of the same
 * area don't hit the network again. Returns null on any failure; the renderer draws a slate grid instead.
 */
class TileSource(context: Context) {

    private val cacheDir = File(context.cacheDir, "tiles")

    fun fetch(zoom: Int, x: Int, y: Int, retina: Boolean): Bitmap? {
        val cacheFile = File(cacheDir, "${if (retina) "2x" else "1x"}/${zoom}_${x}_$y.png")
        readCached(cacheFile)?.let { return it }
        val bytes = try {
            download(urlFor(zoom, x, y, retina))
        } catch (e: IOException) {
            Log.w(TAG, "tile $zoom/$x/$y failed: ${e.message}")
            return null
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        writeCache(cacheFile, bytes)
        return bitmap
    }

    /** Drops the oldest cached tiles once the cache grows past [MAX_CACHED_TILES]. */
    fun trimCache() {
        val files = cacheDir.walkTopDown().filter { it.isFile }.toList()
        if (files.size <= MAX_CACHED_TILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_CACHED_TILES)
            .forEach { it.delete() }
    }

    private fun readCached(file: File): Bitmap? {
        if (!file.isFile) return null
        if (System.currentTimeMillis() - file.lastModified() > MAX_CACHE_AGE_MS) {
            file.delete()
            return null
        }
        return BitmapFactory.decodeFile(file.path) ?: run {
            file.delete()
            null
        }
    }

    private fun writeCache(file: File, bytes: ByteArray) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) tmp.delete()
        } catch (e: IOException) {
            Log.w(TAG, "tile cache write failed: ${e.message}")
        }
    }

    private fun download(url: String): ByteArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = UrlConnectionFetcher.TIMEOUT_MS
            connection.readTimeout = UrlConnectionFetcher.TIMEOUT_MS
            connection.setRequestProperty("User-Agent", UrlConnectionFetcher.USER_AGENT)
            connection.setRequestProperty("Accept", "image/png")
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
            return connection.inputStream.use { input ->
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
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val TAG = "TileSource"
        const val URL_TEMPLATE = "https://a.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png"
        private const val MAX_TILE_BYTES = 2 * 1024 * 1024
        private const val MAX_CACHED_TILES = 400
        private val MAX_CACHE_AGE_MS = TimeUnit.DAYS.toMillis(30)

        /** `{r}` is CARTO's retina suffix: "@2x" serves the same tile at 512×512. */
        fun urlFor(zoom: Int, x: Int, y: Int, retina: Boolean): String = URL_TEMPLATE
            .replace("{z}", zoom.toString())
            .replace("{x}", x.toString())
            .replace("{y}", y.toString())
            .replace("{r}", if (retina) "@2x" else "")
    }
}
