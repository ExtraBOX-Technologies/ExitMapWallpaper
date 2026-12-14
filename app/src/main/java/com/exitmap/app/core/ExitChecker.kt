package com.exitmap.app.core

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import com.exitmap.app.data.Prefs
import com.exitmap.app.map.TileMapRenderer
import com.exitmap.app.model.ExitInfo
import com.exitmap.app.network.IpLookupClient
import com.exitmap.app.network.LookupResult
import com.exitmap.app.wallpaper.WallpaperApplier
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService

sealed interface CheckOutcome {
    data class Updated(val info: ExitInfo, val change: ExitChange, val wallpaperApplied: Boolean?) : CheckOutcome
    data class Failed(val reason: String) : CheckOutcome
}

/**
 * Process-wide check engine shared by [com.exitmap.app.service.ExitMonitorService] and the UI.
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
        Thread(r, "ExitMap-Check").apply { isDaemon = true }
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
        val applied = if (exit == null) null else safely("rerender") { renderAndApply(exit, onlyIfImproved = false) }
        onDone?.let { callback -> mainHandler.post { callback(applied) } }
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
        val applied = if (exitMoved || retryIncomplete) renderAndApply(current, onlyIfImproved = retryIncomplete) else null

        // Written last: the UI listens for this key and reloads the preview when it changes.
        prefs.lastCheckAt = System.currentTimeMillis()
        return CheckOutcome.Updated(current, change, applied)
    }

    /** Returns whether the wallpaper was applied, or null if [onlyIfImproved] and nothing improved. */
    private fun renderAndApply(exit: ExitInfo, onlyIfImproved: Boolean): Boolean? {
        val renderedAt = System.currentTimeMillis()
        val options = TileMapRenderer.Options(prefs.zoomLevel, prefs.showHudStamp)
        // Tiles download only while someone can see the screen; otherwise the render uses cached tiles and
        // the screen-on check finishes it (see ExitMonitorService).
        val result = renderer.render(exit, options, renderedAt, allowNetwork = screenOn())
        try {
            if (onlyIfImproved && result.tilesDrawn <= prefs.renderedTiles) return null
            try {
                renderer.save(result.bitmap)
            } catch (e: IOException) {
                Log.w(TAG, "preview save failed", e)
            }
            val applied = applier.apply(result.bitmap, prefs.wallpaperTarget)
            prefs.renderedForIp = if (applied) exit.ip else null
            prefs.renderedTiles = result.tilesDrawn
            prefs.renderComplete = result.complete
            prefs.lastRenderAt = renderedAt
            return applied
        } finally {
            result.bitmap.recycle()
        }
    }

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
