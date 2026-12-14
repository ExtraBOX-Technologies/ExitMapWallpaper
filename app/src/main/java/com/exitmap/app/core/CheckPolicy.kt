package com.exitmap.app.core

import java.util.concurrent.TimeUnit

/** Why the monitor wants to check the exit. Several can be merged into one debounced check. */
enum class CheckTrigger { START, NETWORK, RETRY, SCREEN_ON, PERIODIC }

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

    fun shouldLookUp(
        triggers: Set<CheckTrigger>,
        networkChanged: Boolean,
        lastCheckFailed: Boolean,
        renderComplete: Boolean,
        sinceLastCheckMs: Long,
    ): Boolean {
        // A clock set backwards makes the gap negative; treat that as overdue rather than "just checked".
        val overdue = sinceLastCheckMs >= PERIODIC_MS || sinceLastCheckMs < 0
        return triggers.any { trigger ->
            when (trigger) {
                CheckTrigger.START, CheckTrigger.RETRY -> true
                CheckTrigger.NETWORK -> networkChanged || lastCheckFailed
                // Also finishes a render whose tiles were skipped while the screen was off.
                CheckTrigger.SCREEN_ON -> networkChanged || lastCheckFailed || !renderComplete || overdue
                CheckTrigger.PERIODIC -> overdue
            }
        }
    }
}
