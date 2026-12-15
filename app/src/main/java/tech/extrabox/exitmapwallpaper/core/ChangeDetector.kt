package tech.extrabox.exitmapwallpaper.core

import tech.extrabox.exitmapwallpaper.data.AlertMode
import tech.extrabox.exitmapwallpaper.model.ExitInfo
import kotlin.math.abs

data class ExitChange(
    val isFirstObservation: Boolean,
    val ipChanged: Boolean,
    val countryChanged: Boolean,
    val locationChanged: Boolean,
    val shouldAlert: Boolean,
)

/** Pure comparison of two exit observations; decides whether the user must be alerted. */
object ChangeDetector {

    /** ~1 km at the equator. Smaller jitter between geo-DB answers is not worth a new wallpaper. */
    private const val LOCATION_EPSILON_DEG = 0.01

    /**
     * ipinfo.io and ipapi.co often disagree about where a VPN exit IP is (different city, sometimes a
     * different or blank country). When the IP is unchanged and only the answering provider differs
     * (e.g. ipinfo rate-limited a shared VPN exit and we fell back), keep the previous geolocation so the
     * provider switch doesn't masquerade as an exit change.
     */
    fun reconcile(previous: ExitInfo?, current: ExitInfo): ExitInfo {
        if (previous == null) return current
        val sameIp = previous.ip.equals(current.ip, ignoreCase = true)
        val providerSwitched = previous.source.isNotEmpty() && current.source.isNotEmpty() &&
            previous.source != current.source
        return if (sameIp && providerSwitched) previous.copy(timestamp = current.timestamp) else current
    }

    fun evaluate(previous: ExitInfo?, current: ExitInfo, mode: AlertMode): ExitChange {
        if (previous == null) {
            return ExitChange(
                isFirstObservation = true,
                ipChanged = true,
                countryChanged = true,
                locationChanged = true,
                shouldAlert = false,
            )
        }
        val ipChanged = !previous.ip.equals(current.ip, ignoreCase = true)
        val countryChanged = !previous.countryCode.equals(current.countryCode, ignoreCase = true)
        val locationChanged = abs(previous.latitude - current.latitude) > LOCATION_EPSILON_DEG ||
            abs(previous.longitude - current.longitude) > LOCATION_EPSILON_DEG
        val shouldAlert = when (mode) {
            AlertMode.COUNTRY_ONLY -> countryChanged
            AlertMode.ANY_IP -> ipChanged || countryChanged
        }
        return ExitChange(
            isFirstObservation = false,
            ipChanged = ipChanged,
            countryChanged = countryChanged,
            locationChanged = locationChanged,
            shouldAlert = shouldAlert,
        )
    }
}
