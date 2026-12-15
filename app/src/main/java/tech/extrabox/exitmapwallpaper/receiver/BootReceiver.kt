package tech.extrabox.exitmapwallpaper.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import tech.extrabox.exitmapwallpaper.data.Prefs
import tech.extrabox.exitmapwallpaper.service.ExitMonitorService

/**
 * Restarts monitoring after a reboot (when "Start on boot" is on) and after an app update, which kills
 * the running service. Both broadcasts are exempt from the background FGS-start restriction, and
 * `specialUse` is not one of the types Android 15 blocks from BOOT_COMPLETED.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val prefs = Prefs(context)
        val shouldStart = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> prefs.monitoringEnabled && prefs.startOnBoot
            Intent.ACTION_MY_PACKAGE_REPLACED -> prefs.monitoringEnabled
            else -> false
        }
        if (shouldStart) ExitMonitorService.start(context)
    }
}
