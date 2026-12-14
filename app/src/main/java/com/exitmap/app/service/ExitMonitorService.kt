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
import com.exitmap.app.core.CheckPolicy
import com.exitmap.app.core.CheckTrigger
import com.exitmap.app.core.ExitChecker
import com.exitmap.app.core.NetworkSnapshot
import com.exitmap.app.core.Notifier
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Foreground service (type `specialUse`) that watches every network — VPN tunnels included — and
 * re-checks the public exit IP whenever routing changes. [CheckPolicy] decides which of those checks
 * are worth an IP lookup.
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

    /** Why the queued, not yet started check should run; empty while none is queued. */
    private val queuedTriggers = mutableSetOf<CheckTrigger>()

    /** Handles of the networks the callback currently reports as up. */
    private val networkHandles = mutableSetOf<Long>()

    /** Network state at the last successful lookup. Only touched on the checker executor. */
    private var lastLookupNetwork: NetworkSnapshot? = null

    private var callbackRegistered = false
    private var screenReceiverRegistered = false
    private var inForeground = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(lock) { networkHandles += network.networkHandle }
            scheduleCheck(CheckTrigger.NETWORK, DEBOUNCE_MS, label = "available")
        }

        override fun onLost(network: Network) {
            synchronized(lock) { networkHandles -= network.networkHandle }
            scheduleCheck(CheckTrigger.NETWORK, DEBOUNCE_MS, label = "lost")
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
            scheduleCheck(CheckTrigger.NETWORK, DEBOUNCE_MS, label = "link-properties")
    }

    /** The executor can't count time in deep sleep; catch up when the user looks at the screen. */
    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) =
            scheduleCheck(CheckTrigger.SCREEN_ON, delayMs = 0, onlyIfIdle = true)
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
            queuedTriggers.clear()
            networkHandles.clear()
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
        // that comes up a moment after start (always-on VPN at boot) is never missed. That replay usually
        // costs one extra lookup per start, since the start check ran before the network list was known.
        scheduleCheck(CheckTrigger.START, delayMs = 0)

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

        // Periodic fallback for exit changes Android can't see (VPN server switch inside one tunnel, carrier
        // NAT). A tick costs nothing (no wakeup, no I/O); CheckPolicy spends a lookup only once
        // PERIODIC_MS has passed since the last check of any kind.
        synchronized(lock) {
            periodicCheck = checker.executor.scheduleWithFixedDelay(
                { scheduleCheck(CheckTrigger.PERIODIC, delayMs = 0, onlyIfIdle = true) },
                PERIODIC_TICK_MINUTES,
                PERIODIC_TICK_MINUTES,
                TimeUnit.MINUTES,
            )
        }
    }

    /**
     * Debounce: a newer event cancels a not-yet-started check and runs one [delayMs] after the last event,
     * giving routes and WireGuard handshakes time to settle. The cancelled check's triggers carry over.
     * [onlyIfIdle] callers (periodic, screen-on) never displace a pending check, which would otherwise
     * run mid-transition; they join a queued one instead, or are dropped if a check is already running.
     */
    private fun scheduleCheck(
        trigger: CheckTrigger,
        delayMs: Long,
        onlyIfIdle: Boolean = false,
        attempt: Int = 0,
        label: String = trigger.name.lowercase(),
    ) {
        synchronized(lock) {
            if (!isRunning) return
            val pending = pendingCheck
            if (onlyIfIdle && pending != null && !pending.isDone) {
                if (queuedTriggers.isNotEmpty()) queuedTriggers += trigger
                return
            }
            pending?.cancel(false)
            queuedTriggers += trigger
            val seq = ++scheduleSeq
            if (trigger != CheckTrigger.PERIODIC) Log.d(TAG, "check ($label, attempt $attempt) in ${delayMs}ms")
            pendingCheck = checker.executor.schedule(
                { runScheduledCheck(seq, attempt) },
                delayMs,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    /**
     * Runs on the checker executor. Skips the lookup when nothing could have changed the exit. A failed
     * lookup during a VPN/Wi-Fi switch (DNS not up yet, tunnel handshaking) is retried with backoff unless
     * a newer event has already queued another check.
     */
    private fun runScheduledCheck(seq: Long, attempt: Int) {
        val triggers = synchronized(lock) {
            // Superseded before it got going: the newer check carries these triggers.
            if (!isRunning || seq != scheduleSeq) return
            queuedTriggers.toSet().also { queuedTriggers.clear() }
        }
        val prefs = checker.prefs
        // Taken before the lookup: a change during it then still differs from this baseline next time.
        val network = snapshotNetwork()
        val lookUp = CheckPolicy.shouldLookUp(
            triggers,
            networkChanged = network == null || network != lastLookupNetwork,
            lastCheckFailed = prefs.lastCheckFailed,
            renderComplete = prefs.renderComplete,
            sinceLastCheckMs = System.currentTimeMillis() - prefs.lastCheckAt,
        )
        if (!lookUp) {
            if (triggers != setOf(CheckTrigger.PERIODIC)) Log.d(TAG, "skipped $triggers: network unchanged")
            return
        }
        val outcome = checker.runCheck(forceRender = false)
        if (outcome !is CheckOutcome.Failed) {
            lastLookupNetwork = network
            return
        }
        if (attempt >= RETRY_DELAYS_MS.size) return
        synchronized(lock) {
            if (!isRunning || seq != scheduleSeq) return
        }
        scheduleCheck(CheckTrigger.RETRY, RETRY_DELAYS_MS[attempt], attempt = attempt + 1)
    }

    /** Null if Android won't say, which counts as "changed" so the lookup still happens. */
    private fun snapshotNetwork(): NetworkSnapshot? = runCatching {
        val active = connectivity.activeNetwork
        val props = active?.let { connectivity.getLinkProperties(it) }
        NetworkSnapshot(
            activeHandle = active?.networkHandle,
            activeInterface = props?.interfaceName,
            activeAddresses = props?.linkAddresses.orEmpty()
                .map { it.address }
                .filterNot { it.isLinkLocalAddress || it.isLoopbackAddress }
                .mapNotNull { it.hostAddress }
                .toSet(),
            networkHandles = synchronized(lock) { networkHandles.toSet() },
        )
    }.getOrNull()

    companion object {
        private const val TAG = "ExitMonitorService"

        const val ACTION_START = "com.exitmap.app.action.START"
        const val ACTION_CHECK_NOW = "com.exitmap.app.action.CHECK_NOW"
        const val ACTION_STOP = "com.exitmap.app.action.STOP"

        const val DEBOUNCE_MS = 2_500L
        private const val PERIODIC_TICK_MINUTES = 5L
        private val RETRY_DELAYS_MS = longArrayOf(5_000L, 30_000L, 120_000L)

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
