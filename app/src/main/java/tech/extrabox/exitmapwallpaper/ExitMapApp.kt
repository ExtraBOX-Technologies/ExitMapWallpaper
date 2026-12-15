package tech.extrabox.exitmapwallpaper

import android.app.Application
import tech.extrabox.exitmapwallpaper.core.Notifier

class ExitMapWallpaperApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier(this).ensureChannels()
    }
}
