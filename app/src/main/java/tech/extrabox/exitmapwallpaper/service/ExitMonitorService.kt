package tech.extrabox.exitmapwallpaper.service

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.Display
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import tech.extrabox.exitmapwallpaper.core.CheckAction
import tech.extrabox.exitmapwallpaper.core.CheckOutcome
import tech.extrabox.exitmapwallpaper.core.CheckPolicy
import tech.extrabox.exitmapwallpaper.core.CheckTrigger
import tech.extrabox.exitmapwallpaper.core.ExitChecker
import tech.extrabox.exitmapwallpaper.core.NetworkSnapshot
import tech.extrabox.exitmapwallpaper.core.Notifier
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

    /**
     * Held from a network event until its check, render and wallpaper write are done. Without it the
     * phone can fall asleep during the 2.5 s debounce, and the check would only run once the screen is
     * back on, showing the old exit at exactly the moment it matters.
     */
    private lateinit var wakeLock: PowerManager.WakeLock

    private val lock = Any()

    // Guarded by [lock].
    private var pendingCheck: ScheduledFuture<*>? = null
    private var periodicCheck: ScheduledFuture<*>? = null

    /** Bumped every time a check is (re)scheduled; a finished check only retries if nothing newer was queued. */
    private var scheduleSeq = 0L

    /** Why the queued, not yet started check should run; empty while none is queued. */
    private val queuedTriggers = mutableSetOf<CheckTrigger>()

    /** Whether the queued check should keep the CPU awake until it has finished. */
    private var queuedKeepsAwake = false

    /** Handles of the networks the callback currently reports as up. */
    private val networkHandles = mutableSetOf<Long>()

    /** Network state at the last successful lookup. Only touched on the checker executor. */
    private var lastLookupNetwork: NetworkSnapshot? = null

    private var callbackRegistered = false
    private var screenReceiverRegistered = false
    private var displayListenerRegistered = false
    private var displayWasOn = false
    private lateinit var displays: DisplayManager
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

    /**
     * Screen on: the moment the exit has to be right. The display state change arrives well before
     * ACTION_SCREEN_ON, an ordered broadcast that queues behind every other app's receivers. The broadcast
     * stays as a fallback; when it arrives second, its check finds nothing left to do.
     */
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            val on = displays.getDisplay(displayId)?.state == Display.STATE_ON
            if (on && !displayWasOn) scheduleCheck(CheckTrigger.SCREEN_ON, delayMs = 0, onlyIfIdle = true, label = "display-on")
            displayWasOn = on
        }
    }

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
        displays = getSystemService(DisplayManager::class.java)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ExitMapWallpaper:check")
            .apply { setReferenceCounted(false) }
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
            queuedKeepsAwake = false
            if (wakeLock.isHeld) wakeLock.release()
        }
        if (callbackRegistered) {
            runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
            callbackRegistered = false
        }
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenOnReceiver) }
            screenReceiverRegistered = false
        }
        if (displayListenerRegistered) {
            displays.unregisterDisplayListener(displayListener)
            displayListenerRegistered = false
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
        displayWasOn = displays.getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_ON
        displays.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
        displayListenerRegistered = true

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
     * [onlyIfIdle] callers (periodic, screen-on) never displace a queued check, which would otherwise run
     * mid-transition; they join it instead.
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
            // A queued check is waiting out the debounce; don't make it run mid-transition. It answers for this
            // trigger too. (A check that's already running took its triggers; queue a fresh one behind it.)
            if (onlyIfIdle && pending != null && !pending.isDone && queuedTriggers.isNotEmpty()) {
                queuedTriggers += trigger
                if (trigger != CheckTrigger.PERIODIC) Log.d(TAG, "$label: joined the queued check")
                return
            }
            pending?.cancel(false)
            queuedTriggers += trigger
            // Short waits only: holding the CPU through the 30 s and 2 min retry backoffs would cost real battery.
            if (delayMs <= KEEP_AWAKE_MAX_DELAY_MS) {
                queuedKeepsAwake = true
                wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
            }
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
        try {
            runScheduledCheckAwake(seq, attempt)
        } finally {
            // Keep holding only if a newer queued check needs the CPU awake.
            synchronized(lock) {
                if (!queuedKeepsAwake && wakeLock.isHeld) wakeLock.release()
            }
        }
    }

    private fun runScheduledCheckAwake(seq: Long, attempt: Int) {
        val triggers = synchronized(lock) {
            // Superseded before it got going: the newer check carries these triggers.
            if (!isRunning || seq != scheduleSeq) return
            queuedKeepsAwake = false
            queuedTriggers.toSet().also { queuedTriggers.clear() }
        }
        val prefs = checker.prefs
        // Taken before the lookup: a change during it then still differs from this baseline next time.
        val network = snapshotNetwork()
        val action = CheckPolicy.decide(
            triggers,
            networkChanged = network == null || network != lastLookupNetwork,
            lastCheckFailed = prefs.lastCheckFailed,
            renderComplete = prefs.renderComplete,
            sinceLastCheckMs = System.currentTimeMillis() - prefs.lastCheckAt,
        )
        when (action) {
            CheckAction.NONE -> {
                if (triggers != setOf(CheckTrigger.PERIODIC)) Log.d(TAG, "skipped $triggers: nothing to do")
                return
            }
            CheckAction.FINISH_RENDER -> {
                Log.d(TAG, "finishing the map for $triggers, no lookup needed")
                checker.finishIncompleteRender()
                return
            }
            CheckAction.LOOKUP -> Unit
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

        const val ACTION_START = "tech.extrabox.exitmapwallpaper.action.START"
        const val ACTION_CHECK_NOW = "tech.extrabox.exitmapwallpaper.action.CHECK_NOW"
        const val ACTION_STOP = "tech.extrabox.exitmapwallpaper.action.STOP"

        const val DEBOUNCE_MS = 2_500L
        private const val KEEP_AWAKE_MAX_DELAY_MS = 5_000L

        /** Safety net: a lookup (two providers, 10 s timeouts) plus a render normally finish well within this. */
        private val WAKE_LOCK_TIMEOUT_MS = TimeUnit.SECONDS.toMillis(60)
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
