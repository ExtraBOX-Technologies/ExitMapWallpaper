package com.exitmap.app.wallpaper

import android.app.WallpaperManager
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.exitmap.app.data.WallpaperTarget
import java.io.IOException

class WallpaperApplier(private val context: Context) {

    /** Applies [bitmap] to the screens selected by [target]. Returns false if the system refused. */
    fun apply(bitmap: Bitmap, target: WallpaperTarget): Boolean {
        val manager = WallpaperManager.getInstance(context)
        if (!manager.isWallpaperSupported || !manager.isSetWallpaperAllowed) {
            Log.w(TAG, "wallpaper changes are not allowed on this device/profile")
            return false
        }
        return try {
            // allowBackup = false: the image shows IP, ISP and location; keep it out of system wallpaper backups.
            manager.setBitmap(bitmap, null, false, flagsFor(target)) != 0
        } catch (e: IOException) {
            Log.w(TAG, "setBitmap failed", e)
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "setBitmap denied", e)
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
