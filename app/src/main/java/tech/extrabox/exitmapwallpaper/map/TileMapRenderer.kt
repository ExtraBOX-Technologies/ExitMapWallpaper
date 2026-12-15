package tech.extrabox.exitmapwallpaper.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import android.view.Display
import androidx.core.graphics.createBitmap
import tech.extrabox.exitmapwallpaper.R
import tech.extrabox.exitmapwallpaper.model.ExitInfo
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import android.text.format.DateFormat as AndroidDateFormat

/**
 * Renders the wallpaper: a 3×5 grid of OpenStreetMap tiles, darkened with [DarkTileFilter] and [MapScrim],
 * centred on the exit coordinate, plus a pin and the required map attribution. [addCard] puts the info card
 * with the exit details on top, and [removeCard] takes it off again, so one render serves a lock screen
 * with the card and a home screen without it.
 */
class TileMapRenderer(
    private val context: Context,
    private val tileSource: TileSource = TileSource(context),
) {

    data class Options(val zoom: Int)

    data class CanvasSpec(val width: Int, val height: Int, val density: Float)

    /** The wallpaper plus how many of the planned tiles actually made it in. Caller owns [bitmap]. */
    class RenderResult(val bitmap: Bitmap, val tilesDrawn: Int, val tilesPlanned: Int) {
        val complete: Boolean get() = tilesDrawn >= tilesPlanned
    }

    /** The pixels the info card covered, kept so [removeCard] can put them back. */
    class CardPatch internal constructor(internal val pixels: Bitmap, internal val left: Int, internal val top: Int)

    /**
     * Draws the map, overlay, pin and attribution; no info card (see [addCard]).
     * [allowNetwork] false draws only tiles already in the cache: the OSM tile policy forbids downloading
     * tiles nobody is looking at, so callers pass false while the screen is off.
     */
    fun render(
        info: ExitInfo,
        options: Options,
        allowNetwork: Boolean,
        spec: CanvasSpec = screenSpec(context),
    ): RenderResult {
        val plan = TileGridPlanner.plan(info.latitude, info.longitude, options.zoom, spec.width, spec.height)
        val bitmap = createBitmap(spec.width, spec.height)
        val canvas = Canvas(bitmap)
        val d = spec.density

        drawSlateGrid(canvas, plan)
        val tilesDrawn = drawTiles(canvas, plan, allowNetwork)
        if (tilesDrawn == 0) Log.i(TAG, "no tiles available, using slate grid background")
        drawScrim(canvas, spec)
        drawVignette(canvas, spec)
        drawMarker(canvas, plan.focusX.toFloat(), plan.focusY.toFloat(), d)
        drawAttribution(canvas, spec)
        return RenderResult(bitmap, tilesDrawn, plan.tiles.size)
    }

    /**
     * Draws the info card onto a finished [render]. Returns what was under it; pass that to [removeCard] to
     * take the card off, or recycle it with [discard].
     */
    fun addCard(bitmap: Bitmap, info: ExitInfo, renderedAt: Long, spec: CanvasSpec = screenSpec(context)): CardPatch {
        val card = layoutCard(info, renderedAt, spec)
        // Room for the border stroke and anti-aliasing just outside the card's rectangle.
        val margin = ceil(2f * spec.density).toInt() + 1
        val left = (floor(card.rect.left).toInt() - margin).coerceAtLeast(0)
        val top = (floor(card.rect.top).toInt() - margin).coerceAtLeast(0)
        val right = (ceil(card.rect.right).toInt() + margin).coerceAtMost(bitmap.width)
        val bottom = (ceil(card.rect.bottom).toInt() + margin).coerceAtMost(bitmap.height)
        val saved = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
        drawCard(Canvas(bitmap), card, spec)
        return CardPatch(saved, left, top)
    }

    /** Puts back what [addCard] covered, leaving the render as it was before the card. */
    fun removeCard(bitmap: Bitmap, patch: CardPatch) {
        Canvas(bitmap).drawBitmap(patch.pixels, patch.left.toFloat(), patch.top.toFloat(), null)
        discard(patch)
    }

    fun discard(patch: CardPatch) = patch.pixels.recycle()

    /**
     * Downloads whatever tiles a render of [info] would be missing into the cache, without drawing.
     * Lets the network work run while a cache-only render is being applied. Returns how many are cached.
     */
    fun downloadTiles(info: ExitInfo, options: Options, spec: CanvasSpec = screenSpec(context)): Int {
        val plan = TileGridPlanner.plan(info.latitude, info.longitude, options.zoom, spec.width, spec.height)
        val results = fetchTiles(plan, allowNetwork = true)
        results.forEach { (_, bitmap) -> bitmap?.recycle() }
        return results.count { (_, bitmap) -> bitmap != null }
    }

    /** Housekeeping for the tile cache; call when no render or download is running. */
    fun trimTileCache() = tileSource.trimCache()

    /** PNG-encodes [bitmap] once; the same bytes go to the wallpaper and the in-app preview. */
    fun encode(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream(1 shl 20)
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) throw IOException("PNG encode failed")
        return out.toByteArray()
    }

    /** Writes an encoded image atomically to [outputFile] for the in-app preview. */
    fun savePreview(png: ByteArray): File {
        val target = outputFile(context)
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeBytes(png)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IOException("could not move preview into place")
        }
        return target
    }

    // region Layers

    private fun drawSlateGrid(canvas: Canvas, plan: TileGridPlan) {
        canvas.drawColor(SLATE)
        val paint = Paint().apply { color = SLATE_GRID; strokeWidth = max(1f, plan.scale.toFloat()) }
        val step = plan.tileSizePx / 4.0
        // Align grid lines to tile boundaries so the fallback reads as "map without imagery".
        var x = plan.focusX - (plan.position.worldX * 4 % 1.0) * step
        while (x > 0) x -= step
        while (x < plan.width) {
            canvas.drawLine(x.toFloat(), 0f, x.toFloat(), plan.height.toFloat(), paint)
            x += step
        }
        var y = plan.focusY - (plan.position.worldY * 4 % 1.0) * step
        while (y > 0) y -= step
        while (y < plan.height) {
            canvas.drawLine(0f, y.toFloat(), plan.width.toFloat(), y.toFloat(), paint)
            y += step
        }
    }

    private fun fetchTiles(plan: TileGridPlan, allowNetwork: Boolean): List<Pair<PlacedTile, Bitmap?>> {
        val pool = Executors.newFixedThreadPool(TILE_THREADS) { r -> Thread(r, "ExitMapWallpaper-Tile") }
        try {
            val tasks = plan.tiles.map { tile ->
                Callable { tile to tileSource.fetch(tile.zoom, tile.x, tile.y, allowNetwork) }
            }
            return pool.invokeAll(tasks, TILE_BUDGET_SECONDS, TimeUnit.SECONDS)
                .mapNotNull { future -> runCatching { future.get() }.getOrNull() }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun drawTiles(canvas: Canvas, plan: TileGridPlan, allowNetwork: Boolean): Int {
        val results = fetchTiles(plan, allowNetwork)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(DarkTileFilter.MATRIX)
        }
        val dst = RectF()
        var drawn = 0
        for ((tile, tileBitmap) in results) {
            if (tileBitmap == null) continue
            // Overlap by a pixel so fractional placement never leaves hairline seams between tiles.
            dst.set(
                tile.left.toFloat(),
                tile.top.toFloat(),
                (tile.left + tile.size).toFloat() + 1f,
                (tile.top + tile.size).toFloat() + 1f,
            )
            canvas.drawBitmap(tileBitmap, null, dst, paint)
            tileBitmap.recycle()
            drawn++
        }
        return drawn
    }

    /** The [MapScrim] overlay: under the pin and card, over the map and slate fallback grid. */
    private fun drawScrim(canvas: Canvas, spec: CanvasSpec) {
        val paint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, 0f, spec.height.toFloat(),
                MapScrim.colors(), MapScrim.STOPS,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, spec.width.toFloat(), spec.height.toFloat(), paint)
    }

    private fun drawVignette(canvas: Canvas, spec: CanvasSpec) {
        val cx = spec.width / 2f
        val cy = spec.height / 2f
        val radius = max(spec.width, spec.height) * 0.75f
        val paint = Paint().apply {
            shader = RadialGradient(
                cx, cy, radius,
                intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, 0x99000000.toInt()),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, spec.width.toFloat(), spec.height.toFloat(), paint)
    }

    private fun drawMarker(canvas: Canvas, x: Float, y: Float, d: Float) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        fill.color = withAlpha(MARKER_GREEN, 0x26)
        canvas.drawCircle(x, y, 40f * d, fill)
        fill.color = withAlpha(MARKER_GREEN, 0x4D)
        canvas.drawCircle(x, y, 22f * d, fill)
        fill.color = 0xCC000000.toInt()
        canvas.drawCircle(x, y, 14f * d, fill)
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f * d
            color = Color.WHITE
        }
        canvas.drawCircle(x, y, 11.5f * d, ring)
        fill.color = MARKER_GREEN
        canvas.drawCircle(x, y, 7.5f * d, fill)
    }

    /** The info card's text, paints and position, measured but not yet drawn. */
    private class CardLayout(
        val lines: List<Pair<String, TextPaint>>,
        val widths: List<Float>,
        val metrics: List<Paint.FontMetrics>,
        val rect: RectF,
        val radius: Float,
        val padV: Float,
        val gap: Float,
    )

    private fun layoutCard(info: ExitInfo, renderedAt: Long, spec: CanvasSpec): CardLayout {
        val d = spec.density
        val primary = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 15f * d
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val secondary = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFB0BEC5.toInt()
            textSize = 12f * d
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }

        val padH = 18f * d
        val padV = 11f * d
        val gap = 4f * d
        val maxText = spec.width * 0.88f - 2 * padH

        val place = info.city.ifBlank { info.region.ifBlank { info.countryName } }.uppercase(Locale.getDefault())
        val head = listOf(info.flagEmoji, if (info.countryCode.isNotEmpty()) "$place, ${info.countryCode}" else place)
            .filter { it.isNotBlank() }
            .joinToString(" ")

        // Preferred: "🇬🇧 LONDON, GB • 185.x.x.x • ISP" on one line. If that doesn't fit (IPv6, long city),
        // split place and "IP • ISP" onto two lines, trimming only the ISP and never the IP.
        val lines = mutableListOf<Pair<String, TextPaint>>()
        val single = listOf(head, info.ip, info.ispName).filter { it.isNotBlank() }.joinToString(SEP)
        if (primary.measureText(single) <= maxText) {
            lines += single to primary
        } else {
            lines += TextUtils.ellipsize(head, primary, maxText, TextUtils.TruncateAt.END).toString() to primary
            val ipPaint = TextPaint(primary)
            val ipWidth = ipPaint.measureText(info.ip)
            if (ipWidth > maxText) ipPaint.textSize *= maxText / ipWidth
            val room = maxText - ipPaint.measureText(info.ip + SEP)
            val isp = if (info.ispName.isBlank() || room < ipPaint.textSize * 3) {
                ""
            } else {
                TextUtils.ellipsize(info.ispName, ipPaint, room, TextUtils.TruncateAt.END).toString()
            }
            lines += (if (isp.isEmpty()) info.ip else info.ip + SEP + isp) to ipPaint
        }
        lines += TextUtils.ellipsize(
            context.getString(R.string.hud_updated, formatStamp(renderedAt)),
            secondary, maxText, TextUtils.TruncateAt.END,
        ).toString() to secondary

        val widths = lines.map { (text, paint) -> paint.measureText(text) }
        val metrics = lines.map { (_, paint) -> paint.fontMetrics }
        val textHeight = metrics.sumOf { (it.descent - it.ascent).toDouble() }.toFloat() + gap * (lines.size - 1)
        val pillW = widths.max() + 2 * padH
        val pillH = padV * 2 + textHeight

        val cx = spec.width / 2f
        val cy = spec.height * HUD_VERTICAL_FRACTION
        val rect = RectF(cx - pillW / 2, cy - pillH / 2, cx + pillW / 2, cy + pillH / 2)
        val radius = min(pillH / 2, 22f * d)
        return CardLayout(lines, widths, metrics, rect, radius, padV, gap)
    }

    private fun drawCard(canvas: Canvas, card: CardLayout, spec: CanvasSpec) {
        val rect = card.rect
        canvas.drawRoundRect(rect, card.radius, card.radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = HUD_BG })
        canvas.drawRoundRect(
            rect, card.radius, card.radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1f * spec.density
                color = withAlpha(MARKER_GREEN, 0x59)
            },
        )
        var top = rect.top + card.padV
        card.lines.forEachIndexed { i, (text, paint) ->
            val fm = card.metrics[i]
            canvas.drawText(text, rect.centerX() - card.widths[i] / 2, top - fm.ascent, paint)
            top += fm.descent - fm.ascent + card.gap
        }
    }

    private fun drawAttribution(canvas: Canvas, spec: CanvasSpec) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x80B0BEC5.toInt()
            textSize = 9f * spec.density
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val text = context.getString(R.string.map_attribution)
        val w = paint.measureText(text)
        canvas.drawText(text, (spec.width - w) / 2f, spec.height * 0.985f, paint)
    }

    // endregion

    private fun formatStamp(time: Long): String {
        val date = Date(time)
        val timeText = AndroidDateFormat.getTimeFormat(context).format(date)
        val pattern = AndroidDateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEdMMM")
        val dateText = AndroidDateFormat.format(pattern, date).toString()
        return "$timeText · $dateText"
    }

    private fun withAlpha(color: Int, alpha: Int) = (color and 0x00FFFFFF) or (alpha shl 24)

    companion object {
        private const val TAG = "TileMapRenderer"
        const val OUTPUT_FILE_NAME = "current_exit_map.png"

        /** Below the lock-screen clock, above the centred pin. */
        private const val HUD_VERTICAL_FRACTION = 0.32f
        // Fewer than a browser opens to show the same map (6 per host); the OSM servers are a donated resource.
        private const val TILE_THREADS = 4
        private const val TILE_BUDGET_SECONDS = 45L
        private const val SEP = "  •  "

        private val SLATE = 0xFF0E1116.toInt()
        private val SLATE_GRID = 0xFF1A2029.toInt()
        private val HUD_BG = 0xD90B0E12.toInt()
        val MARKER_GREEN = 0xFF00E676.toInt()

        fun outputFile(context: Context) = File(context.filesDir, OUTPUT_FILE_NAME)

        /**
         * Real panel resolution in portrait orientation (e.g. 1080×2400), from the current display mode so
         * it is correct even from a Service context where window metrics aren't available.
         */
        fun screenSpec(context: Context): CanvasSpec {
            val density = context.resources.displayMetrics.density
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            val mode = display?.mode
            val (w, h) = if (mode != null && mode.physicalWidth > 0 && mode.physicalHeight > 0) {
                mode.physicalWidth to mode.physicalHeight
            } else {
                val dm = context.resources.displayMetrics
                dm.widthPixels to dm.heightPixels
            }
            val width = min(w, h).takeIf { it > 0 } ?: DEFAULT_WIDTH
            val height = max(w, h).takeIf { it > 0 } ?: DEFAULT_HEIGHT
            return CanvasSpec(width, height, density)
        }

        private const val DEFAULT_WIDTH = 1080
        private const val DEFAULT_HEIGHT = 2400
    }
}
