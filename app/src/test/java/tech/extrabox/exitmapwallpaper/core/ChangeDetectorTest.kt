package tech.extrabox.exitmapwallpaper.core

import tech.extrabox.exitmapwallpaper.data.AlertMode
import tech.extrabox.exitmapwallpaper.model.ExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangeDetectorTest {

    private fun exit(ip: String, cc: String, lat: Double = 51.5, lon: Double = -0.12, source: String = "ipinfo.io", ts: Long = 0L) =
        ExitInfo(ip, "City", "Region", cc, cc, "AS1 ISP", lat, lon, ts, source)

    @Test
    fun providerSwitchOnSameIp_keepsPreviousGeo_andDoesNotAlert() {
        val previous = exit("185.1.1.1", "GB", 51.5, -0.12, source = "ipinfo.io", ts = 1L)
        val fromFallback = exit("185.1.1.1", "NL", 52.37, 4.9, source = "ipapi.co", ts = 2L)
        val reconciled = ChangeDetector.reconcile(previous, fromFallback)
        assertEquals("GB", reconciled.countryCode)
        assertEquals("ipinfo.io", reconciled.source)
        assertEquals(2L, reconciled.timestamp)
        val change = ChangeDetector.evaluate(previous, reconciled, AlertMode.COUNTRY_ONLY)
        assertFalse(change.shouldAlert)
        assertFalse(change.locationChanged)
    }

    @Test
    fun providerSwitchWithNewIp_isARealChange() {
        val previous = exit("185.1.1.1", "GB", source = "ipinfo.io")
        val next = exit("91.2.2.2", "NL", 52.37, 4.9, source = "ipapi.co")
        val reconciled = ChangeDetector.reconcile(previous, next)
        assertEquals(next, reconciled)
        assertTrue(ChangeDetector.evaluate(previous, reconciled, AlertMode.COUNTRY_ONLY).shouldAlert)
    }

    @Test
    fun sameProviderSameIp_takesFreshData() {
        val previous = exit("185.1.1.1", "GB", ts = 1L)
        val next = exit("185.1.1.1", "GB", 51.6, -0.2, ts = 2L)
        assertEquals(next, ChangeDetector.reconcile(previous, next))
        assertEquals(next, ChangeDetector.reconcile(null, next))
    }

    @Test
    fun firstObservation_neverAlerts() {
        val change = ChangeDetector.evaluate(null, exit("1.1.1.1", "GB"), AlertMode.ANY_IP)
        assertTrue(change.isFirstObservation)
        assertFalse(change.shouldAlert)
        assertTrue(change.locationChanged)
    }

    @Test
    fun countryOnly_alertsOnCountryChange() {
        val change = ChangeDetector.evaluate(exit("1.1.1.1", "GB"), exit("2.2.2.2", "NL", 52.37, 4.9), AlertMode.COUNTRY_ONLY)
        assertTrue(change.countryChanged)
        assertTrue(change.shouldAlert)
    }

    @Test
    fun countryOnly_ignoresSameCountryIpChange() {
        val change = ChangeDetector.evaluate(exit("1.1.1.1", "GB"), exit("1.1.1.2", "GB"), AlertMode.COUNTRY_ONLY)
        assertTrue(change.ipChanged)
        assertFalse(change.shouldAlert)
    }

    @Test
    fun anyIp_alertsOnSameCountryIpChange() {
        val change = ChangeDetector.evaluate(exit("1.1.1.1", "GB"), exit("1.1.1.2", "GB"), AlertMode.ANY_IP)
        assertTrue(change.shouldAlert)
    }

    @Test
    fun unchangedExit_isQuiet() {
        val change = ChangeDetector.evaluate(exit("1.1.1.1", "GB"), exit("1.1.1.1", "gb"), AlertMode.ANY_IP)
        assertFalse(change.ipChanged)
        assertFalse(change.countryChanged)
        assertFalse(change.locationChanged)
        assertFalse(change.shouldAlert)
    }

    @Test
    fun geoJitterBelowThreshold_isNotALocationChange() {
        val change = ChangeDetector.evaluate(exit("1.1.1.1", "GB", 51.5, -0.12), exit("1.1.1.1", "GB", 51.505, -0.125), AlertMode.ANY_IP)
        assertFalse(change.locationChanged)
    }
}
