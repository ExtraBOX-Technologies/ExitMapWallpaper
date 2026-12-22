package tech.extrabox.exitmapwallpaper.core

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import tech.extrabox.exitmapwallpaper.R
import tech.extrabox.exitmapwallpaper.data.Prefs
import tech.extrabox.exitmapwallpaper.model.ExitInfo
import tech.extrabox.exitmapwallpaper.service.ExitMonitorService
import tech.extrabox.exitmapwallpaper.ui.MainActivity
import android.text.format.DateFormat as AndroidDateFormat

/** Owns both notification channels and every notification ExitMapWallpaper posts. */
class Notifier(context: Context) {

    private val app = context.applicationContext
    private val manager = app.getSystemService(NotificationManager::class.java)

    fun ensureChannels() {
        val status = NotificationChannel(
            CHANNEL_STATUS,
            app.getString(R.string.channel_status_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = app.getString(R.string.channel_status_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        val oldAlert = manager.getNotificationChannel(CHANNEL_ALERT_WITH_DOT)
        val alert = NotificationChannel(
            CHANNEL_ALERT,
            app.getString(R.string.channel_alert_name),
            // Alerts the user turned off or down on the old channel stay that way.
            oldAlert?.importance ?: NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = app.getString(R.string.channel_alert_desc)
            // An alert stays in the shade until it's swiped away, so a launcher dot would rarely go out.
            setShowBadge(false)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 250, 150, 250)
            enableLights(true)
            lightColor = 0xFF00E676.toInt()
        }
        manager.createNotificationChannels(listOf(status, alert))
        // Also removes any alert still showing on it, and with it the dot.
        if (oldAlert != null) manager.deleteNotificationChannel(CHANNEL_ALERT_WITH_DOT)
    }

    /** POST_NOTIFICATIONS only exists from Android 13; on 12 the app-level toggle is all that matters. */
    fun canPost(): Boolean {
        val granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        return granted && manager.areNotificationsEnabled()
    }

    /** The ongoing foreground-service notification: "Exit: London, GB • 185.x.x.x". */
    fun buildStatus(prefs: Prefs): Notification {
        val exit = prefs.lastExit
        val failed = prefs.lastCheckFailed
        val title: String
        val text: String
        when {
            failed -> {
                title = app.getString(R.string.status_failed)
                text = exit?.let { app.getString(R.string.status_last_known, it.placeLabel, it.ip) }
                    ?: app.getString(R.string.status_no_exit_yet)
            }
            exit == null -> {
                title = app.getString(R.string.status_checking)
                text = app.getString(R.string.status_monitoring)
            }
            else -> {
                title = app.getString(R.string.status_exit, exit.placeLabel, exit.ip)
                val checked = AndroidDateFormat.getTimeFormat(app).format(prefs.lastCheckAt)
                text = listOf(exit.ispName, app.getString(R.string.status_checked_at, checked))
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
            }
        }
        return NotificationCompat.Builder(app, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_stat_exit)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, app.getString(R.string.action_check_now), serviceIntent(ExitMonitorService.ACTION_CHECK_NOW, 1))
            .addAction(0, app.getString(R.string.action_stop), serviceIntent(ExitMonitorService.ACTION_STOP, 2))
            .build()
    }

    /** Re-posts the status notification if the monitor is running. */
    @SuppressLint("MissingPermission") // guarded by canPost()
    fun refreshStatus(prefs: Prefs) {
        if (!canPost()) return
        val notification = buildStatus(prefs)
        // Checked under the lock onDestroy takes, so this can't land after the service removed it.
        synchronized(ExitMonitorService.statusLock) {
            if (!ExitMonitorService.isRunning) return
            manager.notify(STATUS_NOTIFICATION_ID, notification)
        }
    }

    /** Heads-up alert: "Exit Node Changed: London, GB". */
    @SuppressLint("MissingPermission") // guarded by canPost()
    fun alertChange(previous: ExitInfo, current: ExitInfo) {
        if (!canPost()) return
        val body = app.getString(
            R.string.alert_body,
            current.ip,
            current.ispName.ifBlank { "?" },
            previous.placeLabel,
            previous.ip,
        )
        val notification = NotificationCompat.Builder(app, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_stat_exit)
            .setContentTitle(app.getString(R.string.alert_title, "${current.flagEmoji} ${current.placeLabel}".trim()))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setWhen(current.timestamp)
            .setShowWhen(true)
            .build()
        manager.notify(ALERT_NOTIFICATION_ID, notification)
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        app,
        0,
        Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        app,
        requestCode,
        Intent(app, ExitMonitorService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val CHANNEL_STATUS = "exit_status"
        const val CHANNEL_ALERT = "exit_change"

        /**
         * The alert channel up to 1.0.2, which showed a launcher dot. Android fixes a channel's dot setting
         * when the channel is created, so turning it off took a new channel.
         */
        private const val CHANNEL_ALERT_WITH_DOT = "exit_alert"
        const val STATUS_NOTIFICATION_ID = 1
        const val ALERT_NOTIFICATION_ID = 2
    }
}
