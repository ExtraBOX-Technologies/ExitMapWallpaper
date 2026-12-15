package tech.extrabox.exitmapwallpaper.core

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import tech.extrabox.exitmapwallpaper.data.Prefs
import tech.extrabox.exitmapwallpaper.map.TileMapRenderer
import tech.extrabox.exitmapwallpaper.model.ExitInfo
import tech.extrabox.exitmapwallpaper.network.IpLookupClient
import tech.extrabox.exitmapwallpaper.network.LookupResult
import tech.extrabox.exitmapwallpaper.wallpaper.WallpaperApplier
import tech.extrabox.exitmapwallpaper.wallpaper.WallpaperPlan
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

sealed interface CheckOutcome {
    data class Updated(val info: ExitInfo, val change: ExitChange, val wallpaperApplied: Boolean?) : CheckOutcome
    data class Failed(val reason: String) : CheckOutcome
}

/**
 * Process-wide check engine shared by [tech.extrabox.exitmapwallpaper.service.ExitMonitorService] and the UI.
 *
 * Every lookup, render, and wallpaper write runs on one single-thread [executor], so checks never
 * overlap no matter whether they were triggered by a network event, the periodic fallback, the
 * notification action, or the "Check & Refresh Now" button.
 */
class ExitChecker private constructor(context: Context) {

    private val app = context.applicationContext
    val prefs = Prefs(app)
    val notifier = Notifier(app)
    private val lookupClient = IpLookupClient()
    private val renderer = TileMapRenderer(app)
    private val applier = WallpaperApplier(app)
    private val mainHandler = Handler(Looper.getMainLooper())

    val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "ExitMapWallpaper-Check").apply { isDaemon = true }
    }

    /** Downloads tiles while [executor] puts a cache-only render on screen (see [showChangedExit]). */
    private val downloader = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ExitMapWallpaper-Download").apply { isDaemon = true }
    }

    /** Queues a lookup; [forceRender] re-renders and re-applies the wallpaper even if nothing changed. */
    fun requestCheck(forceRender: Boolean, onDone: ((CheckOutcome) -> Unit)? = null): Future<*> =
        executor.submit {
            val outcome = runCheck(forceRender)
            onDone?.let { callback -> mainHandler.post { callback(outcome) } }
        }

    /** Re-renders from the last known exit after a settings change; no network lookup for the IP. */
    fun requestRerender(onDone: ((Boolean?) -> Unit)? = null): Future<*> = executor.submit {
        val exit = prefs.lastExit
        val applied = if (exit == null) {
            null
        } else {
            safely("rerender") {
                renderAndApply(exit, System.currentTimeMillis(), allowNetwork = screenOn(), onlyIfImproved = false)
                    .also { renderer.trimTileCache() }
            }
        }
        onDone?.let { callback -> mainHandler.post { callback(applied) } }
    }

    /**
     * Fetches the tiles a render had to leave out while the screen was off, and re-applies if more came
     * through. No IP lookup: the exit itself was already checked. Must be called on [executor].
     */
    fun finishIncompleteRender(): Boolean? {
        val exit = prefs.lastExit ?: return null
        if (prefs.renderComplete || !screenOn()) return null
        return safely("finish render") {
            // Stamped with the last lookup, since that's when this exit was confirmed.
            renderAndApply(exit, exit.timestamp, allowNetwork = true, onlyIfImproved = true)
                .also { renderer.trimTileCache() }
        }
    }

    /**
     * Runs one complete check. Must be called on [executor]. Never throws: a failure here would
     * otherwise silently cancel the periodic schedule.
     */
    fun runCheck(forceRender: Boolean): CheckOutcome {
        val outcome = try {
            doCheck(forceRender)
        } catch (e: Exception) {
            Log.e(TAG, "check crashed", e)
            CheckOutcome.Failed(e.javaClass.simpleName)
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "check ran out of memory", e)
            CheckOutcome.Failed("out of memory")
        }
        if (outcome is CheckOutcome.Failed) {
            prefs.lastCheckFailed = true
            prefs.lastCheckAt = System.currentTimeMillis()
        }
        safely("status notification") { notifier.refreshStatus(prefs) }
        return outcome
    }

    private fun doCheck(forceRender: Boolean): CheckOutcome {
        val looked = when (val result = lookupClient.lookup()) {
            is LookupResult.Failure -> {
                // Keep the last valid wallpaper; only the status notification changes.
                Log.w(TAG, "lookup failed: ${result.reason}")
                return CheckOutcome.Failed(result.reason)
            }
            is LookupResult.Success -> result.info
        }

        val previous = prefs.lastExit
        val current = ChangeDetector.reconcile(previous, looked)
        val change = ChangeDetector.evaluate(previous, current, prefs.alertMode)
        prefs.lastExit = current
        prefs.lastCheckFailed = false
        if (change.shouldAlert && previous != null) notifier.alertChange(previous, current)

        val previewExists = TileMapRenderer.outputFile(app).exists()
        val exitMoved = forceRender || change.locationChanged || prefs.renderedForIp != current.ip || !previewExists
        // Same exit, but the last render was missing tiles (offline, timeouts): try again, and only
        // re-apply if more tiles came through, so an offline device doesn't re-set the wallpaper every check.
        // With the screen off no tiles may be downloaded, so a retry could not improve anything.
        val retryIncomplete = !exitMoved && !prefs.renderComplete && screenOn()
        val now = System.currentTimeMillis()
        val applied = when {
            change.ipChanged || change.locationChanged -> showChangedExit(current, now)
            exitMoved || retryIncomplete ->
                renderAndApply(current, now, allowNetwork = screenOn(), onlyIfImproved = retryIncomplete)
            else -> null
        }
        if (exitMoved || retryIncomplete) renderer.trimTileCache()

        // Written last: the UI listens for this key and reloads the preview when it changes.
        prefs.lastCheckAt = System.currentTimeMillis()
        return CheckOutcome.Updated(current, change, applied)
    }

    /**
     * The exit changed, and the new pin and info card matter more than the map behind them. Put up a
     * render from cached tiles right away; with the screen on, download the missing tiles meanwhile and
     * re-apply once they're in. (Screen off: tiles may not be downloaded, and the screen-on check fills
     * them in; see ExitMonitorService.)
     */
    private fun showChangedExit(exit: ExitInfo, renderedAt: Long): Boolean? {
        if (!screenOn()) return renderAndApply(exit, renderedAt, allowNetwork = false, onlyIfImproved = false)
        val options = options()
        val download = downloader.submit<Int> { renderer.downloadTiles(exit, options) }
        try {
            val first = renderAndApply(exit, renderedAt, allowNetwork = false, onlyIfImproved = false)
            if (prefs.renderComplete) return first
            runCatching { download.get(DOWNLOAD_WAIT_SECONDS, TimeUnit.SECONDS) }
            return renderAndApply(exit, renderedAt, allowNetwork = false, onlyIfImproved = true) ?: first
        } finally {
            download.cancel(true)
        }
    }

    /**
     * Renders once and applies each image of the [WallpaperPlan]: with both screens selected, the lock
     * screen (with the card) first, then the home screen (the same render with the card taken off).
     * [allowNetwork] false draws only cached tiles: the OSM tile policy forbids downloading tiles nobody is
     * looking at. Returns whether every image was applied, or null if [onlyIfImproved] and no more tiles
     * came through than last time.
     */
    private fun renderAndApply(exit: ExitInfo, renderedAt: Long, allowNetwork: Boolean, onlyIfImproved: Boolean): Boolean? {
        val start = SystemClock.elapsedRealtime()
        val result = renderer.render(exit, options(), allowNetwork)
        val timings = StringBuilder("render ${SystemClock.elapsedRealtime() - start} ms")
        var applied = true
        var preview: ByteArray? = null
        try {
            if (onlyIfImproved && result.tilesDrawn <= prefs.renderedTiles) return null
            var card: TileMapRenderer.CardPatch? = null
            try {
                for (image in WallpaperPlan.images(prefs.wallpaperTarget, prefs.showHudStamp)) {
                    val t0 = SystemClock.elapsedRealtime()
                    if (image.withCard && card == null) card = renderer.addCard(result.bitmap, exit, renderedAt)
                    if (!image.withCard && card != null) {
                        renderer.removeCard(result.bitmap, card)
                        card = null
                    }
                    val png = renderer.encode(result.bitmap)
                    val t1 = SystemClock.elapsedRealtime()
                    applied = applier.apply(png, image.screens) && applied
                    timings.append(", ${image.screens}: encode ${t1 - t0} ms, apply ${SystemClock.elapsedRealtime() - t1} ms")
                    // The in-app preview shows the first image: the one with the card, when there is one.
                    if (preview == null) preview = png
                }
            } finally {
                card?.let(renderer::discard)
            }
        } finally {
            result.bitmap.recycle()
        }
        Log.d(TAG, "wallpaper ${result.tilesDrawn}/${result.tilesPlanned} tiles: $timings")
        try {
            preview?.let(renderer::savePreview)
        } catch (e: IOException) {
            Log.w(TAG, "preview save failed", e)
        }
        prefs.renderedForIp = if (applied) exit.ip else null
        prefs.renderedTiles = result.tilesDrawn
        prefs.renderComplete = result.complete
        // Written last, and new on every apply: the UI reloads the preview when this key changes.
        prefs.lastRenderAt = System.currentTimeMillis()
        return applied
    }

    private fun options() = TileMapRenderer.Options(prefs.zoomLevel)

    private fun screenOn(): Boolean = app.getSystemService(PowerManager::class.java)?.isInteractive ?: true

    private fun <T> safely(label: String, block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        Log.e(TAG, "$label failed", e)
        null
    } catch (e: OutOfMemoryError) {
        Log.e(TAG, "$label ran out of memory", e)
        null
    }

    companion object {
        private const val TAG = "ExitChecker"

        /** How long the second phase of [showChangedExit] waits for downloads (the renderer's own budget is 45 s). */
        private const val DOWNLOAD_WAIT_SECONDS = 50L

        // Holds only the application context, so this cannot leak an Activity.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: ExitChecker? = null

        fun get(context: Context): ExitChecker =
            instance ?: synchronized(this) {
                instance ?: ExitChecker(context.applicationContext).also { instance = it }
            }
    }
}
