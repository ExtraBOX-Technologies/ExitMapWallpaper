package tech.extrabox.exitmapwallpaper.core

import tech.extrabox.exitmapwallpaper.core.CheckAction.FINISH_RENDER
import tech.extrabox.exitmapwallpaper.core.CheckAction.LOOKUP
import tech.extrabox.exitmapwallpaper.core.CheckAction.NONE
import tech.extrabox.exitmapwallpaper.core.CheckTrigger.NETWORK
import tech.extrabox.exitmapwallpaper.core.CheckTrigger.PERIODIC
import tech.extrabox.exitmapwallpaper.core.CheckTrigger.RETRY
import tech.extrabox.exitmapwallpaper.core.CheckTrigger.SCREEN_ON
import tech.extrabox.exitmapwallpaper.core.CheckTrigger.START
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckPolicyTest {

    private val minute = 60_000L
    private val recent = 30_000L
    private val screenDue = CheckPolicy.SCREEN_ON_RECHECK_MS
    private val periodicDue = CheckPolicy.PERIODIC_MS

    /** Defaults describe a healthy idle state: same network, last check fine and recent, render done. */
    private fun decide(
        vararg triggers: CheckTrigger,
        networkChanged: Boolean = false,
        lastCheckFailed: Boolean = false,
        renderComplete: Boolean = true,
        sinceLastCheckMs: Long = recent,
    ) = CheckPolicy.decide(triggers.toSet(), networkChanged, lastCheckFailed, renderComplete, sinceLastCheckMs)

    @Test
    fun `start and retry always look up`() {
        assertEquals(LOOKUP, decide(START))
        assertEquals(LOOKUP, decide(RETRY))
    }

    @Test
    fun `network event with nothing changed does nothing`() {
        assertEquals(NONE, decide(NETWORK))
    }

    @Test
    fun `network event that changed the network looks up`() {
        assertEquals(LOOKUP, decide(NETWORK, networkChanged = true))
    }

    @Test
    fun `network event after a failed check looks up even if unchanged`() {
        assertEquals(LOOKUP, decide(NETWORK, lastCheckFailed = true))
    }

    @Test
    fun `network event doesn't look up just because a timed check is due`() {
        assertEquals(NONE, decide(NETWORK, sinceLastCheckMs = periodicDue))
    }

    @Test
    fun `screen on right after a check does nothing`() {
        assertEquals(NONE, decide(SCREEN_ON, sinceLastCheckMs = screenDue - 1))
    }

    @Test
    fun `screen on re-checks after a short while, since a VPN can switch servers silently`() {
        assertEquals(LOOKUP, decide(SCREEN_ON, sinceLastCheckMs = screenDue))
        assertTrue(screenDue <= 5 * minute)
    }

    @Test
    fun `screen on looks up when the network changed or the last check failed`() {
        assertEquals(LOOKUP, decide(SCREEN_ON, networkChanged = true))
        assertEquals(LOOKUP, decide(SCREEN_ON, lastCheckFailed = true))
    }

    @Test
    fun `screen on with an unfinished map only fetches tiles when no lookup is due`() {
        assertEquals(FINISH_RENDER, decide(SCREEN_ON, renderComplete = false))
        // A due lookup handles the unfinished map itself.
        assertEquals(LOOKUP, decide(SCREEN_ON, renderComplete = false, sinceLastCheckMs = screenDue))
    }

    @Test
    fun `an unfinished map is left alone while the screen stays off`() {
        assertEquals(NONE, decide(NETWORK, renderComplete = false))
        assertEquals(NONE, decide(PERIODIC, renderComplete = false))
    }

    @Test
    fun `periodic only looks up once its interval has passed`() {
        assertEquals(NONE, decide(PERIODIC, sinceLastCheckMs = periodicDue - 1))
        assertEquals(LOOKUP, decide(PERIODIC, sinceLastCheckMs = periodicDue))
        // A network change is the network event's job, not the timer's.
        assertEquals(NONE, decide(PERIODIC, networkChanged = true))
    }

    @Test
    fun `a clock set backwards counts as overdue`() {
        assertEquals(LOOKUP, decide(PERIODIC, sinceLastCheckMs = -5 * minute))
        assertEquals(LOOKUP, decide(SCREEN_ON, sinceLastCheckMs = -5 * minute))
    }

    @Test
    fun `merged triggers take the strongest action`() {
        assertEquals(LOOKUP, decide(NETWORK, PERIODIC, sinceLastCheckMs = periodicDue))
        assertEquals(LOOKUP, decide(NETWORK, RETRY))
        assertEquals(FINISH_RENDER, decide(NETWORK, SCREEN_ON, renderComplete = false))
        assertEquals(NONE, decide(NETWORK, PERIODIC, SCREEN_ON))
    }

    @Test
    fun `no triggers means nothing to do`() {
        assertEquals(NONE, decide())
    }

    @Test
    fun `snapshots ignore address and network order`() {
        val a = NetworkSnapshot(7L, "wlan0", setOf("192.168.1.5", "2001:db8::5"), setOf(7L, 9L))
        val b = NetworkSnapshot(7L, "wlan0", linkedSetOf("2001:db8::5", "192.168.1.5"), linkedSetOf(9L, 7L))
        assertEquals(a, b)
    }

    @Test
    fun `snapshots differ on a new address, interface, default network or network list`() {
        val base = NetworkSnapshot(7L, "wlan0", setOf("192.168.1.5"), setOf(7L, 9L))
        assertNotEquals(base, base.copy(activeAddresses = setOf("192.168.1.6")))
        assertNotEquals(base, base.copy(activeInterface = "tun0"))
        assertNotEquals(base, base.copy(activeHandle = 9L))
        assertNotEquals(base, base.copy(networkHandles = setOf(7L)))
    }
}
