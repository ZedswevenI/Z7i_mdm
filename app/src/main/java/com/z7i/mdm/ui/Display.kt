package com.z7i.mdm.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.z7i.mdm.service.MdmAccessibilityService
import com.z7i.mdm.sync.Mdm
import java.lang.ref.WeakReference

/** What the student chose for light, dark and reading mode. The school's rules do not depend on it. */
object Display {
    enum class Theme(val night: Int) {
        LIGHT(AppCompatDelegate.MODE_NIGHT_NO), DARK(AppCompatDelegate.MODE_NIGHT_YES), TABLET(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    }

    /** On our own screens. */
    const val HOME_TIMEOUT_MS = 3 * 60_000
    /** While an app is open: long enough to read or watch, but a forgotten tablet does not stay open and run empty. */
    const val APP_TIMEOUT_MS = 30 * 60_000

    private var visible = WeakReference<Activity>(null)
    private fun prefs(c: Context) = c.getSharedPreferences("display", Context.MODE_PRIVATE)

    fun start(app: Application) {
        AppCompatDelegate.setDefaultNightMode(theme(app).night)
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                visible = WeakReference(a); paint(a); hideSystemBar(a)
                runCatching { Mdm.get(a).enforcer.setScreenTimeout(HOME_TIMEOUT_MS) }
            }
            override fun onActivityPaused(a: Activity) { if (visible.get() === a) visible.clear() }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityStarted(a: Activity) = Unit
            override fun onActivityStopped(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
    }

    /** Our screen that the student or staff sees now. */
    val activity: Activity? get() = visible.get()

    /** Our screens show the time, battery and Wi-Fi themselves. Twice would be confusing. Other apps keep the system's bar. */
    private fun hideSystemBar(a: Activity) = WindowCompat.getInsetsController(a.window, a.window.decorView).run {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.statusBars())
    }

    fun theme(c: Context): Theme = runCatching { Theme.valueOf(prefs(c).getString("theme", null)!!) }.getOrDefault(Theme.TABLET)

    fun setTheme(c: Context, theme: Theme) {
        if (theme == theme(c)) return
        prefs(c).edit().putString("theme", theme.name).apply()
        AppCompatDelegate.setDefaultNightMode(theme.night)
        Backdrop.refresh(c.applicationContext)
        refresh()
    }

    fun reading(c: Context) = prefs(c).getBoolean("reading", false)
    fun warmth(c: Context) = prefs(c).getInt("warmth", 50)

    fun setReading(c: Context, on: Boolean, warmth: Int = warmth(c)) {
        prefs(c).edit().putBoolean("reading", on).putInt("warmth", warmth.coerceIn(10, 100)).apply()
        refresh()
    }

    /** The service can tint every app. Without it only MDM's own screens are tinted. */
    val coversEveryApp get() = MdmAccessibilityService.instance != null

    /** Amber lets less blue light through. Deeper in the dark, so that black stays dark. 0 when reading mode is off. */
    fun tint(c: Context): Int {
        if (!reading(c)) return Color.TRANSPARENT
        val strength = warmth(c) * 90 / 100
        return if (isDark(c)) Color.argb(strength, 110, 48, 0) else Color.argb(strength, 255, 120, 0)
    }

    fun isDark(c: Context) = when (theme(c)) {
        Theme.DARK -> true
        Theme.LIGHT -> false
        Theme.TABLET -> c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

    fun refresh() {
        MdmAccessibilityService.instance?.showTint()
        visible.get()?.let(::paint)
    }

    private fun paint(a: Activity) {
        val color = if (coversEveryApp) Color.TRANSPARENT else tint(a)
        a.window.decorView.foreground = if (color == Color.TRANSPARENT) null else ColorDrawable(color)
    }
}
