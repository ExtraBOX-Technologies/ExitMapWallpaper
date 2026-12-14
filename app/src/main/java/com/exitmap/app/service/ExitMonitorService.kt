package com.exitmap.app.service

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.exitmap.app.core.CheckOutcome
import com.exitmap.app.core.ExitChecker
import com.exitmap.app.core.Notifier
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Foreground service (type `specialUse`) that watches every network — VPN tunnels included — and
 * re-checks the public exit IP whenever routing changes.
 */
class ExitMonitorService : Service() {

    private lateinit var checker: ExitChecker
    private lateinit var connectivity: ConnectivityManager

    private val lock = Any()

    // Guarded by [lock].
    private var pendingCheck: ScheduledFuture<*>? = null
    private var periodicCheck: ScheduledFuture<*>? = null

    /** Bumped every time a check is (re)scheduled; a finished check only retries if nothing newer was queued. */
    private var scheduleSeq = 0L

    private var callbackRegistered = false
    private var screenReceiverRegistered = false
    private var inForeground = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = scheduleCheck("available", DEBOUNCE_MS)
        override fun onLost(network: Network) = scheduleCheck("lost", DEBOUNCE_MS)
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
            scheduleCheck("link-properties", DEBOUNCE_MS)
    }

    /** The executor can't count time in deep sleep; catch up when the user looks at the screen. */
    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val prefs = checker.prefs
            val lastSuccess = prefs.lastExit?.timestamp ?: 0L
            // An incomplete render usually means tiles were skipped while the screen was off: finish it now.
            val stale = prefs.lastCheckFailed || !prefs.renderComplete ||
                System.currentTimeMillis() - lastSuccess > SCREEN_ON_STALE_MS
            if (stale) scheduleCheck("screen-on", delayMs = 0, onlyIfIdle = true)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        synchronized(statusLock) { isRunning = true }
        checker = ExitChecker.get(this)
        connectivity = getSystemService(ConnectivityManager::class.java)
        checker.notifier.ensureChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must happen promptly after startForegroundService(), whatever the action.
        if (!promoteToForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                checker.prefs.monitoringEnabled = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CHECK_NOW -> checker.requestCheck(forceRender = true)
        }
        if (!checker.prefs.monitoringEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        startMonitoring()
        return START_STICKY
    }

    override fun onDestroy() {
        // Under statusLock so a check finishing right now can't re-post the ongoing notification after removal.
        synchronized(statusLock) { isRunning = false }
        synchronized(lock) {
            pendingCheck?.cancel(false)
            periodicCheck?.cancel(false)
            pendingCheck = null
            periodicCheck = null
        }
        if (callbackRegistered) {
            runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
            callbackRegistered = false
        }
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenOnReceiver) }
            screenReceiverRegistered = false
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun promoteToForeground(): Boolean {
        if (inForeground) return true
        return try {
            val notification = checker.notifier.buildStatus(checker.prefs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    Notifier.STATUS_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                // specialUse is an Android 14 type; older releases take the type from the manifest.
                startForeground(Notifier.STATUS_NOTIFICATION_ID, notification)
            }
            inForeground = true
            true
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException: started from the background without an exemption.
            Log.w(TAG, "not allowed to enter foreground", e)
            false
        }
    }

    private fun startMonitoring() {
        if (callbackRegistered) return

        // Immediate check on start. Registration below replays onAvailable/onLinkPropertiesChanged for
        // networks already up; those go through the normal debounce rather than being dropped, so a VPN
        // that comes up a moment after start (always-on VPN at boot) is never missed.
        scheduleCheck("start", delayMs = 0)

        // The default request carries NOT_VPN, which hides tunnel up/down/switch events. Remove it.
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        connectivity.registerNetworkCallback(request, networkCallback)
        callbackRegistered = true

        ContextCompat.registerReceiver(
            this,
            screenOnReceiver,
            IntentFilter(Intent.ACTION_SCREEN_ON),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        screenReceiverRegistered = true

        // Periodic fallback for silent upstream NAT/carrier changes.
        synchronized(lock) {
            periodicCheck = checker.executor.scheduleWithFixedDelay(
                { scheduleCheck("periodic", delayMs = 0, onlyIfIdle = true) },
                PERIODIC_CHECK_MINUTES,
                PERIODIC_CHECK_MINUTES,
                TimeUnit.MINUTES,
            )
        }
    }

    /**
     * Debounce: a newer event cancels a not-yet-started check and runs one [delayMs] after the last event,
     * giving routes and WireGuard handshakes time to settle. [onlyIfIdle] callers (periodic, screen-on)
     * never displace a pending network-event check, which would otherwise run mid-transition.
     */
    private fun scheduleCheck(reason: String, delayMs: Long, onlyIfIdle: Boolean = false, attempt: Int = 0) {
        synchronized(lock) {
            if (!isRunning) return
            val pending = pendingCheck
            if (onlyIfIdle && pending != null && !pending.isDone) return
            pending?.cancel(false)
            val seq = ++scheduleSeq
            Log.d(TAG, "check ($reason, attempt $attempt) in ${delayMs}ms")
            pendingCheck = checker.executor.schedule(
                { runScheduledCheck(seq, attempt) },
                delayMs,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    /**
     * Runs on the checker executor. A failed lookup during a VPN/Wi-Fi switch (DNS not up yet, tunnel
     * handshaking) is retried with backoff unless a newer event has already queued another check.
     */
    private fun runScheduledCheck(seq: Long, attempt: Int) {
        val outcome = checker.runCheck(forceRender = false)
        if (outcome !is CheckOutcome.Failed || attempt >= RETRY_DELAYS_MS.size) return
        synchronized(lock) {
            if (!isRunning || seq != scheduleSeq) return
        }
        scheduleCheck("retry", RETRY_DELAYS_MS[attempt], attempt = attempt + 1)
    }

    companion object {
        private const val TAG = "ExitMonitorService"

        const val ACTION_START = "com.exitmap.app.action.START"
        const val ACTION_CHECK_NOW = "com.exitmap.app.action.CHECK_NOW"
        const val ACTION_STOP = "com.exitmap.app.action.STOP"

        const val DEBOUNCE_MS = 2_500L
        const val PERIODIC_CHECK_MINUTES = 30L
        private val RETRY_DELAYS_MS = longArrayOf(5_000L, 30_000L, 120_000L)
        private val SCREEN_ON_STALE_MS = TimeUnit.MINUTES.toMillis(5)

        /** Serialises "is the monitor running?" with posting the ongoing status notification. */
        val statusLock = Any()

        @Volatile
        var isRunning = false
            private set

        /** Starts (or nudges) the monitor. Returns false if Android refused a background FGS start. */
        fun start(context: Context, action: String = ACTION_START): Boolean = try {
            ContextCompat.startForegroundService(
                context,
                Intent(context, ExitMonitorService::class.java).setAction(action),
            )
            true
        } catch (e: IllegalStateException) {
            Log.w(TAG, "could not start monitor", e)
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ExitMonitorService::class.java))
        }
    }
}
