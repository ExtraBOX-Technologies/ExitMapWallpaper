package tech.extrabox.exitmapwallpaper.core

import java.util.concurrent.TimeUnit

/** Why the monitor wants to check the exit. Several can be merged into one debounced check. */
enum class CheckTrigger { START, NETWORK, RETRY, SCREEN_ON, PERIODIC }

/** What a scheduled check should actually do. */
enum class CheckAction {
    NONE,

    /** Download the tiles a screen-off render had to skip; the exit itself needs no new lookup. */
    FINISH_RENDER,
    LOOKUP,
}

/**
 * The parts of the device's network state that can change the public exit IP: the network apps use
 * (a VPN, when one is up), its interface and routable addresses, and which networks exist at all,
 * since a VPN dropping from Wi-Fi to cellular often means it reconnected, maybe to another server.
 *
 * Deliberately left out: DNS servers, signal strength, and the addresses of networks not in use. A
 * background cellular network rotating its IPv6 address can't change where your traffic exits.
 */
data class NetworkSnapshot(
    val activeHandle: Long?,
    val activeInterface: String?,
    val activeAddresses: Set<String>,
    val networkHandles: Set<Long>,
)

/**
 * Decides whether a scheduled check is worth an IP lookup. Each lookup is an HTTPS request, which on
 * mobile data keeps the radio powered for several seconds, so lookups that can't reveal anything are skipped.
 */
object CheckPolicy {

    /** A lookup at least this often while the phone is awake, for exit changes Android can't see. */
    val PERIODIC_MS: Long = TimeUnit.MINUTES.toMillis(30)

    /**
     * Turning the screen on is when you need to know the exit is right, and a VPN can switch servers
     * without Android noticing, so the screen coming on re-checks unless a check ran this recently.
     */
    val SCREEN_ON_RECHECK_MS: Long = TimeUnit.MINUTES.toMillis(2)

    fun decide(
        triggers: Set<CheckTrigger>,
        networkChanged: Boolean,
        lastCheckFailed: Boolean,
        renderComplete: Boolean,
        sinceLastCheckMs: Long,
    ): CheckAction {
        // A clock set backwards makes the gap negative; treat that as overdue rather than "just checked".
        fun waited(ms: Long) = sinceLastCheckMs >= ms || sinceLastCheckMs < 0
        val lookUp = triggers.any { trigger ->
            when (trigger) {
                CheckTrigger.START, CheckTrigger.RETRY -> true
                CheckTrigger.NETWORK -> networkChanged || lastCheckFailed
                CheckTrigger.SCREEN_ON -> networkChanged || lastCheckFailed || waited(SCREEN_ON_RECHECK_MS)
                CheckTrigger.PERIODIC -> waited(PERIODIC_MS)
            }
        }
        return when {
            lookUp -> CheckAction.LOOKUP
            CheckTrigger.SCREEN_ON in triggers && !renderComplete -> CheckAction.FINISH_RENDER
            else -> CheckAction.NONE
        }
    }
}
