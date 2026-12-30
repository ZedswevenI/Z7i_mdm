package com.z7i.mdm.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.z7i.mdm.LauncherActivity
import com.z7i.mdm.R

/**
 * Shown for some seconds after the tablet is switched on, instead of Android's own "Tablet is starting" with its buttons.
 * Nothing that this app has saved can be read yet, so this runs in a process of its own and uses nothing else of the app.
 * As soon as the storage is open, the home screen takes over.
 */
class BootScreen : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var left = false
    private val opened = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = look()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.boot)
        val mark = findViewById<ViewGroup>(R.id.bootMark)
        for (i in 0 until mark.childCount) (mark.getChildAt(i) as TextView).setTextColor(Color.WHITE)
        mark.alpha = 0.3f
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).run {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        registerReceiver(opened, IntentFilter(Intent.ACTION_USER_UNLOCKED))
        look()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        unregisterReceiver(opened)
        super.onDestroy()
    }

    /** The message about the open storage could be missed, so it also looks by itself. Never the end of the road. */
    private fun look() {
        main.removeCallbacksAndMessages(null)
        if (left) return
        if (getSystemService(UserManager::class.java).isUserUnlocked) {
            left = runCatching { startActivity(Intent(this, LauncherActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)) }.isSuccess
            if (left) return finish()
        }
        main.postDelayed(::look, 300)
    }

    @Deprecated("There is nothing to go back to")
    override fun onBackPressed() = Unit
}
