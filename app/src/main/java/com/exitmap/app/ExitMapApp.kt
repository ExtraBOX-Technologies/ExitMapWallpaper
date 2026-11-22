package com.exitmap.app

import android.app.Application
import com.exitmap.app.core.Notifier

class ExitMapApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier(this).ensureChannels()
    }
}
