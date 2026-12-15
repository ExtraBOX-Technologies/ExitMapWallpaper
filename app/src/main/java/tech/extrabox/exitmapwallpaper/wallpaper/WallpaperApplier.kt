package tech.extrabox.exitmapwallpaper.wallpaper

import android.app.WallpaperManager
import android.content.Context
import android.util.Log
import tech.extrabox.exitmapwallpaper.data.WallpaperTarget
import java.io.ByteArrayInputStream
import java.io.IOException

class WallpaperApplier(private val context: Context) {

    /**
     * Applies an already-encoded image to the screens selected by [target]. Returns false if the system
     * refused. Passing bytes, not a Bitmap: setBitmap would PNG-encode the whole screen a second time.
     */
    fun apply(png: ByteArray, target: WallpaperTarget): Boolean {
        val manager = WallpaperManager.getInstance(context)
        if (!manager.isWallpaperSupported || !manager.isSetWallpaperAllowed) {
            Log.w(TAG, "wallpaper changes are not allowed on this device/profile")
            return false
        }
        return try {
            // allowBackup = false: the image shows IP, ISP and location; keep it out of system wallpaper backups.
            manager.setStream(ByteArrayInputStream(png), null, false, flagsFor(target)) != 0
        } catch (e: IOException) {
            Log.w(TAG, "setStream failed", e)
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "setStream denied", e)
            false
        }
    }

    companion object {
        private const val TAG = "WallpaperApplier"

        fun flagsFor(target: WallpaperTarget): Int = when (target) {
            WallpaperTarget.BOTH -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
            WallpaperTarget.LOCK_ONLY -> WallpaperManager.FLAG_LOCK
            WallpaperTarget.HOME_ONLY -> WallpaperManager.FLAG_SYSTEM
        }
    }
}
