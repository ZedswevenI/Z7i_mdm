package com.z7i.mdm.ui

import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.util.Log
import com.z7i.mdm.R
import com.z7i.mdm.core.Store
import com.z7i.mdm.sync.Mdm
import java.util.concurrent.Executors

/**
 * The tablet's own wallpaper is visible for a moment whenever an app closes. It gets the look of our home screen, so that
 * the change is not noticed and nothing of the manufacturer's home screen appears.
 */
object Backdrop {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "mdm-backdrop") }

    fun refresh(c: Context) = worker.execute {
        val mdm = Mdm.get(c)
        if (!mdm.enforcer.isDeviceOwner) return@execute
        val night = if (Display.isDark(c)) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        val themed = c.createConfigurationContext(Configuration(c.resources.configuration).apply { uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or night })
        val color = themed.getColor(R.color.bg)
        val picture = mdm.wallpaperFile
        val key = if (picture.exists()) "picture|${picture.lastModified()}" else "color|$color"
        val store = Store.get(c)
        if (store.applied("backdrop") == key) return@execute
        try {
            val manager = WallpaperManager.getInstance(c)
            val both = WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
            if (picture.exists()) picture.inputStream().use { manager.setStream(it, null, false, both) }
            else manager.setBitmap(Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }, null, false, both)
            store.setApplied("backdrop", key)
        } catch (e: Exception) {
            Log.w("Backdrop", "Wallpaper not changed: ${e.javaClass.simpleName}")
        }
    }
}
