package tech.extrabox.exitmapwallpaper.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import tech.extrabox.exitmapwallpaper.model.ExitInfo

enum class AlertMode { COUNTRY_ONLY, ANY_IP }

enum class WallpaperTarget { BOTH, LOCK_ONLY, HOME_ONLY }

/** All persisted state: user settings plus the last known exit. Thread-safe (SharedPreferences is). */
class Prefs(context: Context) {

    val raw: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    // region Settings

    var monitoringEnabled: Boolean
        get() = raw.getBoolean(KEY_MONITORING, false)
        set(value) = raw.edit { putBoolean(KEY_MONITORING, value) }

    var zoomLevel: Int
        get() = raw.getInt(KEY_ZOOM, DEFAULT_ZOOM).coerceIn(MIN_ZOOM, MAX_ZOOM)
        set(value) = raw.edit { putInt(KEY_ZOOM, value.coerceIn(MIN_ZOOM, MAX_ZOOM)) }

    var alertMode: AlertMode
        get() = enumOrDefault(raw.getString(KEY_ALERT_MODE, null), AlertMode.COUNTRY_ONLY)
        set(value) = raw.edit { putString(KEY_ALERT_MODE, value.name) }

    var wallpaperTarget: WallpaperTarget
        get() = enumOrDefault(raw.getString(KEY_WALLPAPER_TARGET, null), WallpaperTarget.BOTH)
        set(value) = raw.edit { putString(KEY_WALLPAPER_TARGET, value.name) }

    var showHudStamp: Boolean
        get() = raw.getBoolean(KEY_SHOW_HUD, true)
        set(value) = raw.edit { putBoolean(KEY_SHOW_HUD, value) }

    var startOnBoot: Boolean
        get() = raw.getBoolean(KEY_START_ON_BOOT, true)
        set(value) = raw.edit { putBoolean(KEY_START_ON_BOOT, value) }

    // endregion

    // region Runtime state

    /** Last successfully looked-up exit, or null before the first successful check. */
    var lastExit: ExitInfo?
        get() {
            val ip = raw.getString(KEY_EXIT_IP, null) ?: return null
            return ExitInfo(
                ip = ip,
                city = raw.getString(KEY_EXIT_CITY, "").orEmpty(),
                region = raw.getString(KEY_EXIT_REGION, "").orEmpty(),
                countryCode = raw.getString(KEY_EXIT_CC, "").orEmpty(),
                countryName = raw.getString(KEY_EXIT_COUNTRY, "").orEmpty(),
                ispOrg = raw.getString(KEY_EXIT_ISP, "").orEmpty(),
                latitude = Double.fromBits(raw.getLong(KEY_EXIT_LAT, 0L)),
                longitude = Double.fromBits(raw.getLong(KEY_EXIT_LON, 0L)),
                timestamp = raw.getLong(KEY_EXIT_TS, 0L),
                source = raw.getString(KEY_EXIT_SOURCE, "").orEmpty(),
            )
        }
        set(value) = raw.edit {
            if (value == null) {
                EXIT_KEYS.forEach { remove(it) }
            } else {
                putString(KEY_EXIT_IP, value.ip)
                putString(KEY_EXIT_CITY, value.city)
                putString(KEY_EXIT_REGION, value.region)
                putString(KEY_EXIT_CC, value.countryCode)
                putString(KEY_EXIT_COUNTRY, value.countryName)
                putString(KEY_EXIT_ISP, value.ispOrg)
                putLong(KEY_EXIT_LAT, value.latitude.toRawBits())
                putLong(KEY_EXIT_LON, value.longitude.toRawBits())
                putLong(KEY_EXIT_TS, value.timestamp)
                putString(KEY_EXIT_SOURCE, value.source)
            }
        }

    /** Wall-clock time of the most recent check attempt, successful or not. */
    var lastCheckAt: Long
        get() = raw.getLong(KEY_LAST_CHECK_AT, 0L)
        set(value) = raw.edit { putLong(KEY_LAST_CHECK_AT, value) }

    /** True when the most recent check could not reach any lookup endpoint. */
    var lastCheckFailed: Boolean
        get() = raw.getBoolean(KEY_LAST_CHECK_FAILED, false)
        set(value) = raw.edit { putBoolean(KEY_LAST_CHECK_FAILED, value) }

    /** Wall-clock time the wallpaper was last rendered (shown in the HUD stamp). */
    var lastRenderAt: Long
        get() = raw.getLong(KEY_LAST_RENDER_AT, 0L)
        set(value) = raw.edit { putLong(KEY_LAST_RENDER_AT, value) }

    /** IP the current wallpaper was rendered for; null if never rendered. */
    var renderedForIp: String?
        get() = raw.getString(KEY_RENDERED_FOR_IP, null)
        set(value) = raw.edit { putString(KEY_RENDERED_FOR_IP, value) }

    /** Tiles that made it into the current wallpaper, and whether that was the full grid. */
    var renderedTiles: Int
        get() = raw.getInt(KEY_RENDERED_TILES, 0)
        set(value) = raw.edit { putInt(KEY_RENDERED_TILES, value) }

    var renderComplete: Boolean
        get() = raw.getBoolean(KEY_RENDER_COMPLETE, false)
        set(value) = raw.edit { putBoolean(KEY_RENDER_COMPLETE, value) }

    /** Set once the notification permission dialog has been shown, to detect "don't ask again". */
    var notificationPermissionRequested: Boolean
        get() = raw.getBoolean(KEY_NOTIF_REQUESTED, false)
        set(value) = raw.edit { putBoolean(KEY_NOTIF_REQUESTED, value) }

    // endregion

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, default: T): T =
        name?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default

    companion object {
        const val FILE_NAME = "exitmapwallpaper_prefs"

        const val MIN_ZOOM = 4
        const val MAX_ZOOM = 11
        const val DEFAULT_ZOOM = 6

        const val KEY_MONITORING = "monitoring_enabled"
        const val KEY_ZOOM = "zoom_level"
        const val KEY_ALERT_MODE = "alert_mode"
        const val KEY_WALLPAPER_TARGET = "wallpaper_target"
        const val KEY_SHOW_HUD = "show_hud_stamp"
        const val KEY_START_ON_BOOT = "start_on_boot"

        const val KEY_EXIT_IP = "exit_ip"
        private const val KEY_EXIT_CITY = "exit_city"
        private const val KEY_EXIT_REGION = "exit_region"
        private const val KEY_EXIT_CC = "exit_cc"
        private const val KEY_EXIT_COUNTRY = "exit_country"
        private const val KEY_EXIT_ISP = "exit_isp"
        private const val KEY_EXIT_LAT = "exit_lat"
        private const val KEY_EXIT_LON = "exit_lon"
        const val KEY_EXIT_TS = "exit_ts"
        const val KEY_LAST_CHECK_AT = "last_check_at"
        const val KEY_LAST_CHECK_FAILED = "last_check_failed"
        const val KEY_LAST_RENDER_AT = "last_render_at"
        private const val KEY_RENDERED_FOR_IP = "rendered_for_ip"
        private const val KEY_EXIT_SOURCE = "exit_source"
        private const val KEY_RENDERED_TILES = "rendered_tiles"
        private const val KEY_RENDER_COMPLETE = "render_complete"
        private const val KEY_NOTIF_REQUESTED = "notif_permission_requested"

        private val EXIT_KEYS = listOf(
            KEY_EXIT_IP, KEY_EXIT_CITY, KEY_EXIT_REGION, KEY_EXIT_CC, KEY_EXIT_COUNTRY,
            KEY_EXIT_ISP, KEY_EXIT_LAT, KEY_EXIT_LON, KEY_EXIT_TS, KEY_EXIT_SOURCE,
        )
    }
}
