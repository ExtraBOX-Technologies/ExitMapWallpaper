package com.exitmap.app.core

import com.exitmap.app.core.CheckTrigger.NETWORK
import com.exitmap.app.core.CheckTrigger.PERIODIC
import com.exitmap.app.core.CheckTrigger.RETRY
import com.exitmap.app.core.CheckTrigger.SCREEN_ON
import com.exitmap.app.core.CheckTrigger.START
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckPolicyTest {

    private val minute = 60_000L
    private val recent = 2 * minute
    private val overdue = CheckPolicy.PERIODIC_MS

    /** Defaults describe a healthy idle state: same network, last check fine and recent, render done. */
    private fun lookUp(
        vararg triggers: CheckTrigger,
        networkChanged: Boolean = false,
        lastCheckFailed: Boolean = false,
        renderComplete: Boolean = true,
        sinceLastCheckMs: Long = recent,
    ) = CheckPolicy.shouldLookUp(triggers.toSet(), networkChanged, lastCheckFailed, renderComplete, sinceLastCheckMs)

    @Test
    fun `start and retry always look up`() {
        assertTrue(lookUp(START))
        assertTrue(lookUp(RETRY))
    }

    @Test
    fun `network event with nothing changed is skipped`() {
        assertFalse(lookUp(NETWORK))
    }

    @Test
    fun `network event that changed the network looks up`() {
        assertTrue(lookUp(NETWORK, networkChanged = true))
    }

    @Test
    fun `network event after a failed check looks up even if unchanged`() {
        assertTrue(lookUp(NETWORK, lastCheckFailed = true))
    }

    @Test
    fun `network event doesn't look up just because the periodic check is due`() {
        assertFalse(lookUp(NETWORK, sinceLastCheckMs = overdue))
    }

    @Test
    fun `screen on within the periodic window is skipped`() {
        assertFalse(lookUp(SCREEN_ON, sinceLastCheckMs = overdue - 1))
    }

    @Test
    fun `screen on looks up when overdue, changed, failed, or the render is unfinished`() {
        assertTrue(lookUp(SCREEN_ON, sinceLastCheckMs = overdue))
        assertTrue(lookUp(SCREEN_ON, networkChanged = true))
        assertTrue(lookUp(SCREEN_ON, lastCheckFailed = true))
        assertTrue(lookUp(SCREEN_ON, renderComplete = false))
    }

    @Test
    fun `periodic only looks up once the interval has passed`() {
        assertFalse(lookUp(PERIODIC, sinceLastCheckMs = overdue - 1))
        assertTrue(lookUp(PERIODIC, sinceLastCheckMs = overdue))
        // A network change is the network event's job, not the timer's.
        assertFalse(lookUp(PERIODIC, networkChanged = true))
    }

    @Test
    fun `a clock set backwards counts as overdue`() {
        assertTrue(lookUp(PERIODIC, sinceLastCheckMs = -5 * minute))
    }

    @Test
    fun `merged triggers look up if any one of them would`() {
        assertTrue(lookUp(NETWORK, PERIODIC, sinceLastCheckMs = overdue))
        assertTrue(lookUp(NETWORK, RETRY))
        assertFalse(lookUp(NETWORK, PERIODIC, SCREEN_ON))
    }

    @Test
    fun `no triggers means no lookup`() {
        assertFalse(lookUp())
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
